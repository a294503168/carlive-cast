package com.carlive.cast

import android.app.Activity
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class CarLinkAppSpec(
    val id: String,
    val name: String,
    val subtitle: String,
    val category: String, // "carlink" | "nav" | "media"
    val accentHex: String,
    val iconText: String,
    val candidatePackages: List<String>,
    val fallbackActivities: List<Pair<String, String>> = emptyList()
)

data class ResolvedCarLinkApp(
    val id: String,
    val name: String,
    val subtitle: String,
    val category: String,
    val accentHex: String,
    val iconText: String,
    val packageName: String,
    val installed: Boolean
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("subtitle", subtitle)
        put("category", category)
        put("accentHex", accentHex)
        put("iconText", iconText)
        put("packageName", packageName)
        put("installed", installed)
    }
}

object CarLinkLauncher {

    private var foregroundActivityRef: WeakReference<Activity>? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun attachForegroundActivity(activity: Activity?) {
        foregroundActivityRef = if (activity != null) WeakReference(activity) else null
    }

    private val SETTINGS_TILE_ACTIONS = listOf(
        "miui.intent.action.UCAR_CONNECT_SETTINGS",
        "com.android.settings.action.EXTRA_SETTINGS",
        "com.android.settings.action.IA_SETTINGS",
        "miui.intent.action.CARLINK_SETTINGS",
        "com.miui.carlink.action.SETTINGS",
        "com.miui.carlink.action.MAIN"
    )

    private val CURATED_APPS = listOf(
        CarLinkAppSpec(
            id = "carlife",
            name = "百度 CarLife+",
            subtitle = "全品牌车载互联",
            category = "carlink",
            accentHex = "#3B82F6",
            iconText = "CL",
            candidatePackages = listOf(
                "com.baidu.carlife",
                "com.baidu.carlife.xiaomi",
                "com.baidu.carlife.samsung",
                "com.baidu.carlifevehicle"
            )
        ),
        CarLinkAppSpec(
            id = "carwith",
            name = "小米 CarWith",
            subtitle = "仅支持系统设置/连接页",
            category = "carlink",
            accentHex = "#F97316",
            iconText = "CW",
            candidatePackages = listOf("com.miui.carlink", "com.xiaomi.carlink", "com.xiaomi.ucar"),
            fallbackActivities = listOf(
                // Verified live on Xiaomi HyperOS (com.miui.carlink 4.x):
                // NOTE: CarWith car desktop requires system signature (START_CARLINKSERVICE) + 7-ch CarLife 4.1 receiver;
                // third-party apps can ONLY invoke these exported phone-side Settings/Connect/CarLife entry pages!
                "com.miui.carlink" to "com.carwith.launcher.settings.phone.UCarConnectInfoActivity",
                "com.miui.carlink" to "com.carwith.launcher.settings.phone.UCarScreenSettingsActivity",
                "com.miui.carlink" to "com.carwith.launcher.settings.phone.UCarCastAppManagerActivity",
                "com.miui.carlink" to "com.miui.carlink.castfwk.usb.CarlifeAdbActivity",
                "com.miui.carlink" to "com.miui.carlink.setting.CarWithSettingActivity",
                "com.miui.carlink" to "com.miui.carlink.ui.CarWithSettingActivity",
                "com.miui.carlink" to "com.miui.carlink.ui.CarLinkSettingActivity"
            )
        ),
        CarLinkAppSpec(
            id = "hicar",
            name = "华为 HiCar / 荣耀车联",
            subtitle = "鸿蒙智慧车载",
            category = "carlink",
            accentHex = "#EF4444",
            iconText = "HC",
            candidatePackages = listOf("com.huawei.hicar", "com.hihonor.carlink"),
            fallbackActivities = listOf(
                "com.huawei.hicar" to "com.huawei.hicar.ui.GuideActivity",
                "com.hihonor.carlink" to "com.hihonor.carlink.ui.MainActivity"
            )
        ),
        CarLinkAppSpec(
            id = "oppo_car",
            name = "OPPO Car+ 车联",
            subtitle = "OPPO / 一加 / 真我",
            category = "carlink",
            accentHex = "#10B981",
            iconText = "C+",
            candidatePackages = listOf("com.heytap.carlink", "com.oplus.carlink", "com.coloros.carlink")
        ),
        CarLinkAppSpec(
            id = "vivo_jovi",
            name = "vivo Jovi InCar",
            subtitle = "vivo / iQOO 智能车载",
            category = "carlink",
            accentHex = "#6366F1",
            iconText = "JV",
            candidatePackages = listOf("com.vivo.car.networking", "com.vivo.carlauncher")
        ),
        CarLinkAppSpec(
            id = "flyme_link",
            name = "Flyme Link / 车联",
            subtitle = "魅族车载互联",
            category = "carlink",
            accentHex = "#06B6D4",
            iconText = "FL",
            candidatePackages = listOf("com.flyme.link", "com.meizu.carlink", "com.iccoa.carlink")
        ),
        CarLinkAppSpec(
            id = "easyconn",
            name = "亿连驾驶助手",
            subtitle = "CarbitLink 车机互联",
            category = "carlink",
            accentHex = "#14B8A6",
            iconText = "亿",
            candidatePackages = listOf("net.easyconn", "net.easyconn.carman")
        ),
        CarLinkAppSpec(
            id = "android_auto",
            name = "Android Auto",
            subtitle = "Google 车载模式",
            category = "carlink",
            accentHex = "#60A5FA",
            iconText = "AA",
            candidatePackages = listOf("com.google.android.projection.gearhead")
        ),

        // Navigation apps
        CarLinkAppSpec(
            id = "amap",
            name = "高德地图",
            subtitle = "车载 / 手机导航",
            category = "nav",
            accentHex = "#38BDF8",
            iconText = "高",
            candidatePackages = listOf("com.autonavi.amapauto", "com.autonavi.minimap")
        ),
        CarLinkAppSpec(
            id = "baidumap",
            name = "百度地图",
            subtitle = "实景车道导航",
            category = "nav",
            accentHex = "#2563EB",
            iconText = "百",
            candidatePackages = listOf("com.baidu.BaiduMap")
        ),
        CarLinkAppSpec(
            id = "tencentmap",
            name = "腾讯地图",
            subtitle = "实时路况导航",
            category = "nav",
            accentHex = "#0EA5E9",
            iconText = "腾",
            candidatePackages = listOf("com.tencent.map")
        ),

        // Media & audio apps
        CarLinkAppSpec(
            id = "qqmusic",
            name = "QQ 音乐",
            subtitle = "高品质车载曲库",
            category = "media",
            accentHex = "#22C55E",
            iconText = "Q",
            candidatePackages = listOf("com.tencent.qqmusiccar", "com.tencent.qqmusic")
        ),
        CarLinkAppSpec(
            id = "netease",
            name = "网易云音乐",
            subtitle = "歌单与播客",
            category = "media",
            accentHex = "#DC2626",
            iconText = "云",
            candidatePackages = listOf("com.netease.cloudmusic")
        ),
        CarLinkAppSpec(
            id = "kugou",
            name = "酷狗音乐",
            subtitle = "车载蝰蛇音效",
            category = "media",
            accentHex = "#3B82F6",
            iconText = "酷",
            candidatePackages = listOf("com.kugou.android")
        ),
        CarLinkAppSpec(
            id = "qishui",
            name = "汽水音乐",
            subtitle = "发现好音乐",
            category = "media",
            accentHex = "#A855F7",
            iconText = "汽",
            candidatePackages = listOf("com.luna.music")
        ),
        CarLinkAppSpec(
            id = "ximalaya",
            name = "喜马拉雅",
            subtitle = "有声书与广播",
            category = "media",
            accentHex = "#FB923C",
            iconText = "喜",
            candidatePackages = listOf("com.ximalaya.ting.android")
        ),
        CarLinkAppSpec(
            id = "bilibili",
            name = "哔哩哔哩",
            subtitle = "视频与弹幕",
            category = "media",
            accentHex = "#EC4899",
            iconText = "B",
            candidatePackages = listOf("tv.danmaku.bili")
        ),
        CarLinkAppSpec(
            id = "douyin",
            name = "抖音",
            subtitle = "短视频与直播",
            category = "media",
            accentHex = "#E2E8F0",
            iconText = "抖",
            candidatePackages = listOf("com.ss.android.ugc.aweme")
        )
    )

    fun isXiaomiDevice(): Boolean {
        val m = (Build.MANUFACTURER ?: "").lowercase()
        val b = (Build.BRAND ?: "").lowercase()
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ||
            b.contains("xiaomi") || b.contains("redmi") || b.contains("poco")
    }

    /**
     * Checks MIUI/HyperOS OP_BACKGROUND_START_ACTIVITY (10021).
     * Returns true if allowed or non-Xiaomi; false when explicitly denied on Xiaomi.
     */
    fun isMiuiBackgroundPopupAllowed(context: Context): Boolean {
        if (!isXiaomiDevice()) return true
        return try {
            val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val method = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java
            )
            val mode = method.invoke(ops, 10021, Process.myUid(), context.packageName) as Int
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * Opens Xiaomi MIUI/HyperOS Permission Editor directly so the user can grant "后台弹出界面".
     */
    fun openXiaomiBackgroundPopupSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
                putExtra("extra_pkgname", context.packageName)
            },
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.AppPermissionsEditorActivity")
                putExtra("extra_pkgname", context.packageName)
            },
            Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                putExtra("extra_pkgname", context.packageName)
            },
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.parse("package:${context.packageName}")
            }
        )
        for (intent in candidates) {
            if (tryStartOnMain(context, intent, "已打开权限页").first) return true
        }
        return false
    }

    fun scanApps(context: Context): List<ResolvedCarLinkApp> {
        val pm = context.applicationContext.packageManager
        return CURATED_APPS.map { spec ->
            val matchedPkg = spec.candidatePackages.firstOrNull { isPackageInstalled(pm, it) }
            ResolvedCarLinkApp(
                id = spec.id,
                name = spec.name,
                subtitle = spec.subtitle,
                category = spec.category,
                accentHex = spec.accentHex,
                iconText = spec.iconText,
                packageName = matchedPkg ?: spec.candidatePackages.first(),
                installed = matchedPkg != null
            )
        }.sortedWith(compareByDescending<ResolvedCarLinkApp> { it.installed }.thenBy { categoryRank(it.category) })
    }

    fun scanAppsJson(context: Context): JSONArray {
        val arr = JSONArray()
        scanApps(context).forEach { arr.put(it.toJson()) }
        return arr
    }

    fun launchApp(context: Context, packageName: String): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        val fgAct = foregroundActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }
        val launchCtx: Context = fgAct ?: CarTouchAccessibilityService.instance ?: appCtx
        val pm = appCtx.packageManager
        val spec = CURATED_APPS.firstOrNull { it.candidatePackages.contains(packageName) }
        val displayName = spec?.name ?: "应用"
        val isCarWith = packageName == "com.miui.carlink" || packageName == "com.xiaomi.carlink" || packageName == "com.xiaomi.ucar"

        // Warn clearly if triggered from background on Xiaomi without OP_BACKGROUND_START_ACTIVITY (10021)
        val launchedFromBg = (fgAct == null)
        val bgPopupHint = if (launchedFromBg && !isMiuiBackgroundPopupAllowed(appCtx)) {
            "（检测到小米未开「后台弹出界面」，请在手机 App 点「后台弹出」开启后再试）"
        } else ""

        // 1. Standard launcher intent (for normal apps like AMap, Bilibili, QQ Music, CarLife+)
        if (!isCarWith) {
            val launchIntent = pm.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                val res = tryStartOnMain(launchCtx, launchIntent, "已打开 $displayName$bgPopupHint")
                if (res.first) return res
            }
        }

        // 2. OEM Settings Tile Discovery (EXACT mechanism Xiaomi Settings -> 更多连接 -> CarWith uses!)
        val settingsTileEntries = discoverSettingsTileActivities(pm, packageName)
        for ((action, actName) in settingsTileEntries) {
            val tileIntent = Intent(action).apply {
                component = ComponentName(packageName, actName)
            }
            if (tryStartOnMain(launchCtx, tileIntent, "已打开 $displayName$bgPopupHint").first) {
                return Pair(true, "已打开 $displayName$bgPopupHint")
            }
        }

        // 3. Try launcher intent for CarWith as well (in case newer HyperOS builds added one)
        if (isCarWith) {
            val launchIntent = pm.getLaunchIntentForPackage(packageName)
            if (launchIntent != null) {
                val res = tryStartOnMain(launchCtx, launchIntent, "已打开 $displayName$bgPopupHint")
                if (res.first) return res
            }
        }

        // 4. Try curated phone-UI fallback activities (preferring Setting/Guide/Connect over Car-Display stubs!)
        val carWithNote = if (isCarWith) "（注：CarWith车机桌面受系统签名限制无法由第三方直接渲染，如需后台投屏任意应用请用「后台流转」）" else ""
        if (spec != null) {
            for ((pkg, act) in spec.fallbackActivities) {
                if (!isActivityCallable(pm, pkg, act)) continue
                val explicit = Intent().apply {
                    component = ComponentName(pkg, act)
                }
                if (tryStartOnMain(launchCtx, explicit, "已打开 $displayName$carWithNote$bgPopupHint").first) {
                    return Pair(true, "已打开 $displayName$carWithNote$bgPopupHint")
                }
            }
        }

        // 5. Inspect AndroidManifest activities with GET_ACTIVITIES | GET_META_DATA and smart Phone-UI ranking
        val exportedCandidates = discoverExportedActivities(pm, packageName, preferSettingsUi = isCarWith)
        for (actName in exportedCandidates) {
            val explicit = Intent().apply {
                component = ComponentName(packageName, actName)
            }
            if (tryStartOnMain(launchCtx, explicit, "已打开 $displayName$bgPopupHint").first) {
                return Pair(true, "已打开 $displayName$bgPopupHint")
            }
        }

        // 6. Resolve any MAIN or VIEW activity declared for that package
        for (action in listOf(Intent.ACTION_MAIN, Intent.ACTION_VIEW)) {
            try {
                val intent = Intent(action).apply { `package` = packageName }
                val resolvedList = pm.queryIntentActivities(intent, 0)
                for (ri in resolvedList) {
                    val info = ri.activityInfo ?: continue
                    if (!info.exported || !info.permission.isNullOrBlank()) continue
                    val explicit = Intent(action).apply {
                        component = ComponentName(info.packageName, info.name)
                    }
                    if (tryStartOnMain(launchCtx, explicit, "已打开 $displayName$bgPopupHint").first) {
                        return Pair(true, "已打开 $displayName$bgPopupHint")
                    }
                }
            } catch (_: Exception) {}
        }

        // 7. Xiaomi CarWith graceful fallback: open HyperOS "更多连接" Settings page directly!
        if (isCarWith) {
            val xiaomiFallbacks = listOf(
                Intent("miui.intent.action.CARLINK_SETTINGS"),
                Intent().apply {
                    component = ComponentName("com.android.settings", "com.android.settings.SubSettings")
                    putExtra(":settings:show_fragment", "com.android.settings.connection.MoreConnectivitySettings")
                },
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$MoreConnectivitySettingsActivity")),
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$MiuiMoreConnectivitySettingsActivity")),
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$WirelessSettingsActivity")),
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
            )
            for (fallback in xiaomiFallbacks) {
                if (tryStartOnMain(launchCtx, fallback, "已跳转系统「更多连接」").first) {
                    return Pair(true, "已打开系统「更多连接」，请点 CarWith 进入$bgPopupHint")
                }
            }
        }

        return Pair(false, "无法拉起 $displayName$bgPopupHint")
    }

    fun inspectPackageJson(context: Context, packageName: String): JSONObject {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val isCarWith = packageName == "com.miui.carlink" || packageName == "com.xiaomi.carlink" || packageName == "com.xiaomi.ucar"
        val tileArr = JSONArray()
        discoverSettingsTileActivities(pm, packageName).forEach { (act, cls) ->
            tileArr.put(JSONObject().put("action", act).put("activity", cls))
        }
        val expArr = JSONArray()
        discoverExportedActivities(pm, packageName, preferSettingsUi = isCarWith).forEach { expArr.put(it) }
        return JSONObject().apply {
            put("packageName", packageName)
            put("installed", isPackageInstalled(pm, packageName))
            put("isXiaomi", isXiaomiDevice())
            put("miuiBackgroundPopupAllowed", isMiuiBackgroundPopupAllowed(appCtx))
            put("settingsTileActivities", tileArr)
            put("exportedActivities", expArr)
        }
    }

    private fun discoverSettingsTileActivities(pm: PackageManager, packageName: String): List<Pair<String, String>> {
        val results = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()
        for (action in SETTINGS_TILE_ACTIONS) {
            try {
                val query = Intent(action).apply { `package` = packageName }
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.queryIntentActivities(query, PackageManager.GET_META_DATA)
                }
                for (ri in list) {
                    val info = ri.activityInfo ?: continue
                    if (!info.exported || !info.enabled || !info.permission.isNullOrBlank()) continue
                    if (seen.add(info.name)) {
                        results.add(Pair(action, info.name))
                    }
                }
            } catch (_: Throwable) {}
        }
        return results
    }

    private fun isActivityCallable(pm: PackageManager, pkg: String, className: String): Boolean {
        return try {
            val info = pm.getActivityInfo(ComponentName(pkg, className), 0)
            info.exported && info.enabled && info.permission.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    private fun discoverExportedActivities(
        pm: PackageManager,
        packageName: String,
        preferSettingsUi: Boolean = false
    ): List<String> {
        return try {
            val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, flags)
            }
            val activities = pkgInfo.activities ?: return emptyList()
            activities.mapIndexedNotNull { idx, info ->
                if (!info.exported || !info.enabled || !info.permission.isNullOrBlank()) return@mapIndexedNotNull null
                Pair(info.name, scoreActivityInfo(info, idx, preferSettingsUi))
            }
                .sortedByDescending { it.second }
                .map { it.first }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun scoreActivityInfo(info: ActivityInfo, manifestIndex: Int, preferSettingsUi: Boolean): Int {
        val fullName = info.name
        val simple = fullName.substringAfterLast('.').lowercase()
        val lower = fullName.lowercase()
        var score = 50 - manifestIndex.coerceAtMost(30)

        // Activities registered with Settings category meta-data are the REAL phone Settings entries!
        val hasSettingsMeta = info.metaData?.containsKey("com.android.settings.category") == true ||
            info.metaData?.containsKey("com.android.settings.title") == true
        if (hasSettingsMeta) score += 250

        if (preferSettingsUi) {
            // For Xiaomi CarWith: phone-side Settings/Connect/Guide UI wins; Car-Display dashboard stubs lose!
            if (simple.contains("setting") || simple.contains("guide") || simple.contains("connect") || simple.contains("pair")) score += 130
            if (simple.contains("phone") || simple.contains("portal") || simple.contains("carwith")) score += 85
            if (simple == "mainactivity") score += 45
            if (simple == "homeactivity" || lower.contains("cardisplay") || lower.contains("carscreen") || lower.contains("projection") || lower.contains("virtual") || lower.contains("launcher")) {
                score -= 110
            }
        } else {
            if (simple == "mainactivity" || simple == "homeactivity") score += 120
            if (simple.contains("carwith") || simple.contains("carlink")) score += 70
            if (simple.contains("main") || simple.contains("home")) score += 60
            if (simple.contains("setting") || simple.contains("guide") || simple.contains("connect")) score += 45
        }

        if (simple.contains("index") || simple.contains("entry")) score += 35

        val badKeywords = listOf(
            "dialog", "permission", "debug", "test", "transparent", "proxy", "bridge",
            "share", "auth", "oauth", "webview", "webactivity", "about", "privacy",
            "feedback", "protocol", "error", "notification", "overlay", "float",
            "popup", "picker", "select", "voice", "music", "map", "call", "phonecall",
            "update", "upgrade", "log", "dump", "demo", "mock", "stub", "empty", "ble", "nfc", "qr",
            "wxentry", "passport", "sns", "receiveractivity"
        )
        for (kw in badKeywords) {
            if (lower.contains(kw)) score -= 95
        }
        return score
    }

    private fun tryStartOnMain(context: Context, intent: Intent, okMsg: String): Pair<Boolean, String> {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                context.startActivity(intent)
                Pair(true, okMsg)
            } catch (e: Exception) {
                Pair(false, e.message ?: "启动失败")
            }
        }
        var result = Pair(false, "启动超时")
        val latch = CountDownLatch(1)
        mainHandler.post {
            result = try {
                context.startActivity(intent)
                Pair(true, okMsg)
            } catch (e: Exception) {
                Pair(false, e.message ?: "启动失败")
            } finally {
                latch.countDown()
            }
        }
        try {
            latch.await(1200L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}
        return result
    }

    private fun isPackageInstalled(pm: PackageManager, packageName: String): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun categoryRank(category: String): Int = when (category) {
        "carlink" -> 0
        "nav" -> 1
        else -> 2
    }
}
