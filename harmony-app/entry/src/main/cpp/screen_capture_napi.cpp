/**
 * CarLive Cast (极屏投屏 Live) - HarmonyOS NEXT (API 12+) Native Screen Capture & JPEG Encoder
 *
 * Uses official HarmonyOS NDK APIs:
 * - OH_AVScreenCapture (OH_CAPTURE_HOME_SCREEN + OH_ORIGINAL_STREAM RGBA frames)
 * - OH_PixelmapNative + OH_PixelmapNative_Scale (encoder-side viewport resolution adaptation)
 * - OH_ImagePackerNative_PackToDataFromPixelmap (hardware-accelerated JPEG compression)
 */

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <vector>

#include <hilog/log.h>
#include <multimedia/image_framework/image/image_packer_native.h>
#include <multimedia/image_framework/image/pixelmap_native.h>
#include <multimedia/player_framework/native_avbuffer.h>
#include <multimedia/player_framework/native_avscreen_capture.h>
#include <native_buffer/native_buffer.h>
#include <napi/native_api.h>

#undef LOG_DOMAIN
#define LOG_DOMAIN 0x3200
#undef LOG_TAG
#define LOG_TAG "CarLiveCapture"

namespace {

struct EncodedFrame {
    uint64_t frameId = 0;
    int32_t width = 0;
    int32_t height = 0;
    int64_t timestampMs = 0;
    std::vector<uint8_t> jpeg;
};

struct CaptureState {
    std::mutex captureMutex;
    OH_AVScreenCapture* capture = nullptr;

    std::atomic<bool> running{false};
    std::atomic<int32_t> maxSide{0};       // 0 = auto match car viewport
    std::atomic<int32_t> targetFps{30};
    std::atomic<int32_t> jpegQuality{85};
    std::atomic<int32_t> viewportHintW{0};
    std::atomic<int32_t> viewportHintH{0};

    std::atomic<int32_t> activeWidth{720};
    std::atomic<int32_t> activeHeight{1600};
    std::atomic<int32_t> currentFps{0};
    std::atomic<uint64_t> frameSeq{0};

    std::atomic<int64_t> lastEncodeNs{0};
    std::atomic<int64_t> fpsWindowStartMs{0};
    std::atomic<int32_t> fpsFrameCount{0};

    std::mutex frameMutex;
    std::shared_ptr<EncodedFrame> latestFrame;
};

CaptureState g_state;

int64_t NowNs() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(
               std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

int64_t NowMs() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::system_clock::now().time_since_epoch())
        .count();
}

void ComputeOutputSize(int32_t srcW, int32_t srcH, int32_t& outW, int32_t& outH) {
    const int32_t shortSide = std::max(1, std::min(srcW, srcH));
    const int32_t longSide = std::max(1, std::max(srcW, srcH));
    const int32_t cfgMax = g_state.maxSide.load();
    const int32_t vpW = g_state.viewportHintW.load();
    const int32_t vpH = g_state.viewportHintH.load();

    float scale = 1.0f;
    if (cfgMax <= 0 && vpW > 0 && vpH > 0) {
        const float fitScale = std::min(static_cast<float>(vpW) / static_cast<float>(srcW),
                                        static_cast<float>(vpH) / static_cast<float>(srcH));
        const float minScale = 320.0f / static_cast<float>(shortSide);
        scale = std::clamp(fitScale * 1.1f, minScale, 1.0f);
    } else {
        const int32_t targetShort = (cfgMax <= 0) ? 720 : std::clamp(cfgMax, 360, 1440);
        scale = (shortSide > targetShort) ? (static_cast<float>(targetShort) / static_cast<float>(shortSide)) : 1.0f;
    }

    if (static_cast<float>(longSide) * scale > 2160.0f) {
        scale = 2160.0f / static_cast<float>(longSide);
    }

    outW = std::clamp(static_cast<int32_t>(std::lround(srcW * scale)) & ~1, 240, srcW);
    outH = std::clamp(static_cast<int32_t>(std::lround(srcH * scale)) & ~1, 240, srcH);
}

void EncodeRgbaToJpeg(const uint8_t* srcData, int32_t width, int32_t height, int32_t rowStrideBytes) {
    if (srcData == nullptr || width <= 0 || height <= 0) return;

    const int32_t tightRowBytes = width * 4;
    const uint8_t* tightPtr = srcData;
    std::vector<uint8_t> tightBuffer;
    const size_t tightTotal = static_cast<size_t>(tightRowBytes) * static_cast<size_t>(height);

    if (rowStrideBytes > tightRowBytes) {
        tightBuffer.resize(tightTotal);
        for (int32_t y = 0; y < height; ++y) {
            std::memcpy(tightBuffer.data() + static_cast<size_t>(y) * tightRowBytes,
                        srcData + static_cast<size_t>(y) * rowStrideBytes,
                        static_cast<size_t>(tightRowBytes));
        }
        tightPtr = tightBuffer.data();
    }

    OH_Pixelmap_InitializationOptions* initOpts = nullptr;
    if (OH_PixelmapInitializationOptions_Create(&initOpts) != IMAGE_SUCCESS || initOpts == nullptr) {
        return;
    }
    OH_PixelmapInitializationOptions_SetWidth(initOpts, static_cast<uint32_t>(width));
    OH_PixelmapInitializationOptions_SetHeight(initOpts, static_cast<uint32_t>(height));
    OH_PixelmapInitializationOptions_SetPixelFormat(initOpts, PIXEL_FORMAT_RGBA_8888);
    OH_PixelmapInitializationOptions_SetAlphaType(initOpts, PIXELMAP_ALPHA_TYPE_OPAQUE);

    OH_PixelmapNative* pixelmap = nullptr;
    Image_ErrorCode err = OH_PixelmapNative_CreatePixelmap(
        const_cast<uint8_t*>(tightPtr), tightTotal, initOpts, &pixelmap);
    OH_PixelmapInitializationOptions_Release(initOpts);
    if (err != IMAGE_SUCCESS || pixelmap == nullptr) {
        return;
    }

    int32_t outW = width;
    int32_t outH = height;
    ComputeOutputSize(width, height, outW, outH);
    if (outW != width || outH != height) {
        const float sx = static_cast<float>(outW) / static_cast<float>(width);
        const float sy = static_cast<float>(outH) / static_cast<float>(height);
        OH_PixelmapNative_Scale(pixelmap, sx, sy);
    }

    OH_ImagePackerNative* packer = nullptr;
    OH_PackingOptions* packOpts = nullptr;
    if (OH_ImagePackerNative_Create(&packer) == IMAGE_SUCCESS &&
        OH_PackingOptions_Create(&packOpts) == IMAGE_SUCCESS) {
        char mime[] = "image/jpeg";
        Image_MimeType mimeType = {mime, std::strlen(mime)};
        OH_PackingOptions_SetMimeType(packOpts, &mimeType);
        OH_PackingOptions_SetQuality(packOpts, static_cast<uint32_t>(std::clamp(g_state.jpegQuality.load(), 45, 96)));

        size_t outCapacity = std::max<size_t>(262144, static_cast<size_t>(outW) * static_cast<size_t>(outH) * 2);
        std::vector<uint8_t> jpegOut(outCapacity);
        size_t packedSize = outCapacity;

        err = OH_ImagePackerNative_PackToDataFromPixelmap(packer, packOpts, pixelmap, jpegOut.data(), &packedSize);
        if (err == IMAGE_SUCCESS && packedSize > 0 && packedSize <= outCapacity) {
            jpegOut.resize(packedSize);
            auto packet = std::make_shared<EncodedFrame>();
            packet->frameId = g_state.frameSeq.fetch_add(1) + 1;
            packet->width = outW;
            packet->height = outH;
            packet->timestampMs = NowMs();
            packet->jpeg = std::move(jpegOut);

            g_state.activeWidth.store(outW);
            g_state.activeHeight.store(outH);

            {
                std::lock_guard<std::mutex> lock(g_state.frameMutex);
                g_state.latestFrame = std::move(packet);
            }

            const int64_t nowMs = NowMs();
            const int32_t cnt = g_state.fpsFrameCount.fetch_add(1) + 1;
            const int64_t winStart = g_state.fpsWindowStartMs.load();
            if (winStart == 0) {
                g_state.fpsWindowStartMs.store(nowMs);
            } else if (nowMs - winStart >= 1000) {
                g_state.currentFps.store(static_cast<int32_t>((cnt * 1000LL) / (nowMs - winStart)));
                g_state.fpsFrameCount.store(0);
                g_state.fpsWindowStartMs.store(nowMs);
            }
        }
    }

    if (packOpts != nullptr) OH_PackingOptions_Release(packOpts);
    if (packer != nullptr) OH_ImagePackerNative_Release(packer);
    OH_PixelmapNative_Release(pixelmap);
}

void OnCaptureStateChange(OH_AVScreenCapture* /*capture*/, OH_AVScreenCaptureStateCode stateCode, void* /*userData*/) {
    OH_LOG_INFO(LOG_APP, "AVScreenCapture state changed: %{public}d", static_cast<int>(stateCode));
    switch (stateCode) {
        case OH_SCREEN_CAPTURE_STATE_STARTED:
            g_state.running.store(true);
            break;
        case OH_SCREEN_CAPTURE_STATE_CANCELED:
        case OH_SCREEN_CAPTURE_STATE_STOPPED_BY_USER:
        case OH_SCREEN_CAPTURE_STATE_STOPPED_BY_CALL:
        case OH_SCREEN_CAPTURE_STATE_INTERRUPTED_BY_OTHER:
            g_state.running.store(false);
            g_state.currentFps.store(0);
            break;
        default:
            break;
    }
}

void OnCaptureError(OH_AVScreenCapture* /*capture*/, int32_t errorCode, void* /*userData*/) {
    OH_LOG_ERROR(LOG_APP, "AVScreenCapture error: %{public}d", errorCode);
    g_state.running.store(false);
    g_state.currentFps.store(0);
}

void OnCaptureBufferAvailable(OH_AVScreenCapture* /*capture*/,
                              OH_AVBuffer* buffer,
                              OH_AVScreenCaptureBufferType bufferType,
                              int64_t /*timestamp*/,
                              void* /*userData*/) {
    if (!g_state.running.load() || buffer == nullptr || bufferType != OH_SCREEN_CAPTURE_BUFFERTYPE_VIDEO) {
        return;
    }

    const int32_t fps = std::clamp(g_state.targetFps.load(), 10, 60);
    const int64_t minIntervalNs = 1000000000LL / fps;
    const int64_t nowNs = NowNs();
    const int64_t prevNs = g_state.lastEncodeNs.load();
    if (nowNs - prevNs < minIntervalNs) {
        return;
    }
    if (!g_state.lastEncodeNs.compare_exchange_strong(prevNs, nowNs)) {
        return;
    }

    uint8_t* addr = OH_AVBuffer_GetAddr(buffer);
    OH_NativeBuffer* nativeBuf = OH_AVBuffer_GetNativeBuffer(buffer);
    if (addr == nullptr || nativeBuf == nullptr) {
        return;
    }

    OH_NativeBuffer_Config nbCfg;
    std::memset(&nbCfg, 0, sizeof(nbCfg));
    OH_NativeBuffer_GetConfig(nativeBuf, &nbCfg);

    const int32_t width = nbCfg.width;
    const int32_t height = nbCfg.height;
    const int32_t stride = (nbCfg.stride >= width * 4) ? nbCfg.stride : (width * 4);
    if (width > 0 && height > 0) {
        EncodeRgbaToJpeg(addr, width, height, stride);
    }
}

void StopCaptureInternal() {
    std::lock_guard<std::mutex> lock(g_state.captureMutex);
    g_state.running.store(false);
    g_state.currentFps.store(0);
    if (g_state.capture != nullptr) {
        OH_AVScreenCapture_StopScreenCapture(g_state.capture);
        OH_AVScreenCapture_Release(g_state.capture);
        g_state.capture = nullptr;
    }
    {
        std::lock_guard<std::mutex> fl(g_state.frameMutex);
        g_state.latestFrame.reset();
    }
}

// ==================== NAPI Bindings ====================

napi_value NapiStartCapture(napi_env env, napi_callback_info info) {
    size_t argc = 3;
    napi_value args[3] = {nullptr};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int32_t maxSide = 0;
    int32_t fps = 30;
    int32_t quality = 85;
    if (argc >= 1) napi_get_value_int32(env, args[0], &maxSide);
    if (argc >= 2) napi_get_value_int32(env, args[1], &fps);
    if (argc >= 3) napi_get_value_int32(env, args[2], &quality);

    g_state.maxSide.store(maxSide);
    g_state.targetFps.store(std::clamp(fps, 10, 60));
    g_state.jpegQuality.store(std::clamp(quality, 45, 96));

    StopCaptureInternal();

    bool started = false;
    {
        std::lock_guard<std::mutex> lock(g_state.captureMutex);
        OH_AVScreenCapture* cap = OH_AVScreenCapture_Create();
        if (cap != nullptr) {
            OH_AVScreenCaptureConfig config;
            std::memset(&config, 0, sizeof(config));
            config.captureMode = OH_CAPTURE_HOME_SCREEN;
            config.dataType = OH_ORIGINAL_STREAM;
            config.videoInfo.videoCapInfo.videoFrameWidth = 1080;
            config.videoInfo.videoCapInfo.videoFrameHeight = 2340;
            config.videoInfo.videoCapInfo.videoSource = OH_VIDEO_SOURCE_SURFACE_RGBA;

            OH_AVScreenCapture_SetStateCallback(cap, OnCaptureStateChange, nullptr);
            OH_AVScreenCapture_SetErrorCallback(cap, OnCaptureError, nullptr);
            OH_AVScreenCapture_SetDataCallback(cap, OnCaptureBufferAvailable, nullptr);

            OH_AVSCREEN_CAPTURE_ErrCode err = OH_AVScreenCapture_Init(cap, config);
            if (err == AV_SCREEN_CAPTURE_ERR_OK) {
                g_state.running.store(true);
                g_state.fpsWindowStartMs.store(NowMs());
                g_state.fpsFrameCount.store(0);
                err = OH_AVScreenCapture_StartScreenCapture(cap);
                if (err == AV_SCREEN_CAPTURE_ERR_OK) {
                    g_state.capture = cap;
                    started = true;
                } else {
                    g_state.running.store(false);
                    OH_AVScreenCapture_Release(cap);
                }
            } else {
                OH_AVScreenCapture_Release(cap);
            }
        }
    }

    napi_value result = nullptr;
    napi_get_boolean(env, started, &result);
    return result;
}

napi_value NapiStopCapture(napi_env env, napi_callback_info /*info*/) {
    StopCaptureInternal();
    napi_value undef = nullptr;
    napi_get_undefined(env, &undef);
    return undef;
}

napi_value NapiUpdateConfig(napi_env env, napi_callback_info info) {
    size_t argc = 3;
    napi_value args[3] = {nullptr};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int32_t maxSide = g_state.maxSide.load();
    int32_t fps = g_state.targetFps.load();
    int32_t quality = g_state.jpegQuality.load();
    if (argc >= 1) napi_get_value_int32(env, args[0], &maxSide);
    if (argc >= 2) napi_get_value_int32(env, args[1], &fps);
    if (argc >= 3) napi_get_value_int32(env, args[2], &quality);

    g_state.maxSide.store(maxSide);
    g_state.targetFps.store(std::clamp(fps, 10, 60));
    g_state.jpegQuality.store(std::clamp(quality, 45, 96));

    napi_value undef = nullptr;
    napi_get_undefined(env, &undef);
    return undef;
}

napi_value NapiUpdateViewportHint(napi_env env, napi_callback_info info) {
    size_t argc = 2;
    napi_value args[2] = {nullptr};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int32_t w = 0;
    int32_t h = 0;
    if (argc >= 1) napi_get_value_int32(env, args[0], &w);
    if (argc >= 2) napi_get_value_int32(env, args[1], &h);

    if (w >= 200 && h >= 200) {
        g_state.viewportHintW.store(std::clamp(w, 220, 3840));
        g_state.viewportHintH.store(std::clamp(h, 220, 3840));
    }

    napi_value undef = nullptr;
    napi_get_undefined(env, &undef);
    return undef;
}

napi_value NapiIsCapturing(napi_env env, napi_callback_info /*info*/) {
    napi_value res = nullptr;
    napi_get_boolean(env, g_state.running.load(), &res);
    return res;
}

napi_value NapiGetCaptureStats(napi_env env, napi_callback_info /*info*/) {
    napi_value obj = nullptr;
    napi_create_object(env, &obj);

    napi_value vActive = nullptr, vWidth = nullptr, vHeight = nullptr, vFps = nullptr, vFrameId = nullptr;
    napi_get_boolean(env, g_state.running.load(), &vActive);
    napi_create_int32(env, g_state.activeWidth.load(), &vWidth);
    napi_create_int32(env, g_state.activeHeight.load(), &vHeight);
    napi_create_int32(env, g_state.currentFps.load(), &vFps);
    napi_create_int64(env, static_cast<int64_t>(g_state.frameSeq.load()), &vFrameId);

    napi_set_named_property(env, obj, "active", vActive);
    napi_set_named_property(env, obj, "width", vWidth);
    napi_set_named_property(env, obj, "height", vHeight);
    napi_set_named_property(env, obj, "fps", vFps);
    napi_set_named_property(env, obj, "frameId", vFrameId);
    return obj;
}

napi_value NapiGetLatestFrame(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1] = {nullptr};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);

    int64_t lastFrameId = -1;
    if (argc >= 1) napi_get_value_int64(env, args[0], &lastFrameId);

    std::shared_ptr<EncodedFrame> snap;
    {
        std::lock_guard<std::mutex> lock(g_state.frameMutex);
        snap = g_state.latestFrame;
    }

    if (!snap || static_cast<int64_t>(snap->frameId) == lastFrameId || snap->jpeg.empty()) {
        napi_value nullVal = nullptr;
        napi_get_null(env, &nullVal);
        return nullVal;
    }

    napi_value obj = nullptr;
    napi_create_object(env, &obj);

    void* abData = nullptr;
    napi_value arrayBuffer = nullptr;
    if (napi_create_arraybuffer(env, snap->jpeg.size(), &abData, &arrayBuffer) != napi_ok || abData == nullptr) {
        napi_value nullVal = nullptr;
        napi_get_null(env, &nullVal);
        return nullVal;
    }
    std::memcpy(abData, snap->jpeg.data(), snap->jpeg.size());

    napi_value vId = nullptr, vW = nullptr, vH = nullptr, vTs = nullptr;
    napi_create_int64(env, static_cast<int64_t>(snap->frameId), &vId);
    napi_create_int32(env, snap->width, &vW);
    napi_create_int32(env, snap->height, &vH);
    napi_create_int64(env, snap->timestampMs, &vTs);

    napi_set_named_property(env, obj, "frameId", vId);
    napi_set_named_property(env, obj, "width", vW);
    napi_set_named_property(env, obj, "height", vH);
    napi_set_named_property(env, obj, "timestampMs", vTs);
    napi_set_named_property(env, obj, "data", arrayBuffer);
    return obj;
}

EXTERN_C_START
static napi_value Init(napi_env env, napi_value exports) {
    napi_property_descriptor desc[] = {
        {"startCapture", nullptr, NapiStartCapture, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"stopCapture", nullptr, NapiStopCapture, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"updateConfig", nullptr, NapiUpdateConfig, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"updateViewportHint", nullptr, NapiUpdateViewportHint, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"isCapturing", nullptr, NapiIsCapturing, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getCaptureStats", nullptr, NapiGetCaptureStats, nullptr, nullptr, nullptr, napi_default, nullptr},
        {"getLatestFrame", nullptr, NapiGetLatestFrame, nullptr, nullptr, nullptr, napi_default, nullptr},
    };
    napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);
    return exports;
}
EXTERN_C_END

static napi_module g_carliveCaptureModule = {
    .nm_version = 1,
    .nm_flags = 0,
    .nm_filename = nullptr,
    .nm_register_func = Init,
    .nm_modname = "carlive_capture",
    .nm_priv = nullptr,
    .reserved = {0},
};

}  // namespace

extern "C" __attribute__((constructor)) void RegisterCarLiveCaptureModule(void) {
    napi_module_register(&g_carliveCaptureModule);
}
