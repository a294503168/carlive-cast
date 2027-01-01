package com.carlive.cast

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

data class CastConfig(
    val maxSide: Int = 0, // 0 = auto match car browser viewport size; otherwise short-side target (480/540/720/1080)
    val fps: Int = 30,
    val quality: Int = 85,
    val customDpi: Int = 0 // 0 = auto adaptive DPI/PPI; otherwise 120..480 custom PPI
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("maxSide", maxSide)
        put("fps", fps)
        put("quality", quality)
        put("customDpi", customDpi)
    }
}

class CastSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("carlive_cast_prefs", Context.MODE_PRIVATE)

    var port: Int
        get() = prefs.getInt(KEY_PORT, 8080).coerceIn(1024, 65535)
        set(value) {
            prefs.edit().putInt(KEY_PORT, value.coerceIn(1024, 65535)).apply()
        }

    var pinEnabled: Boolean
        get() = prefs.getBoolean(KEY_PIN_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_PIN_ENABLED, value).apply()
        }

    var accessPin: String
        get() {
            val saved = prefs.getString(KEY_ACCESS_PIN, null)
            if (saved != null && saved.matches(Regex("^\\d{6}$"))) return saved
            return regenerateAccessPin()
        }
        set(value) {
            if (value.matches(Regex("^\\d{6}$"))) {
                prefs.edit().putString(KEY_ACCESS_PIN, value).apply()
            }
        }

    fun regenerateAccessPin(): String {
        val code = String.format("%06d", SecureRandom().nextInt(1_000_000))
        prefs.edit().putString(KEY_ACCESS_PIN, code).apply()
        return code
    }

    fun getSavedDlnaStreamsJson(): String {
        return prefs.getString(KEY_DLNA_SAVED, "[]") ?: "[]"
    }

    fun saveDlnaStreamsJson(rawJson: String) {
        val arr = try {
            JSONArray(rawJson)
        } catch (_: Exception) {
            JSONArray()
        }
        // Sanitize & cap saved items to prevent storage bloat
        val clean = JSONArray()
        for (i in 0 until minOf(arr.length(), 100)) {
            val item = arr.optJSONObject(i) ?: continue
            val url = item.optString("url", "").trim()
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) continue
            clean.put(JSONObject().apply {
                put("id", item.optString("id", "dlna_saved_$i"))
                put("title", item.optString("title", "收藏推流").trim().take(80).ifBlank { "收藏推流" })
                put("url", url)
                put("isHls", item.optBoolean("isHls", url.contains(".m3u8", true)))
                put("savedAt", item.optLong("savedAt", System.currentTimeMillis()))
                put("tag", item.optString("tag", "DLNA 收藏").take(24))
            })
        }
        prefs.edit().putString(KEY_DLNA_SAVED, clean.toString()).apply()
    }

    var dlnaEnabled: Boolean
        get() = prefs.getBoolean(KEY_DLNA_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_DLNA_ENABLED, value).apply()
        }

    var dlnaDeviceName: String
        get() {
            val saved = prefs.getString(KEY_DLNA_NAME, null)
            if (saved.isNullOrBlank() || saved == LEGACY_DLNA_NAME) return DEFAULT_DLNA_NAME
            return saved
        }
        set(value) {
            val clean = value.trim().ifBlank { DEFAULT_DLNA_NAME }
            prefs.edit().putString(KEY_DLNA_NAME, clean).apply()
        }

    fun getOrCreateDlnaUuid(): String {
        val existing = prefs.getString(KEY_DLNA_UUID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = java.util.UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DLNA_UUID, created).apply()
        return created
    }

    var config: CastConfig
        get() {
            // One-time upgrade migration so existing v1.0/v1.1 users get Auto Viewport Resolution & 85% quality
            if (!prefs.getBoolean(KEY_MIGRATED_AUTO_V13, false)) {
                val editor = prefs.edit().putBoolean(KEY_MIGRATED_AUTO_V13, true)
                if (prefs.getInt(KEY_MAX_SIDE, 0) == 720) editor.putInt(KEY_MAX_SIDE, 0)
                if (prefs.getInt(KEY_QUALITY, 85) == 72) editor.putInt(KEY_QUALITY, 85)
                editor.apply()
            }
            val savedQual = prefs.getInt(KEY_QUALITY, 85)
            val rawMax = prefs.getInt(KEY_MAX_SIDE, 0)
            val normalizedMax = if (rawMax <= 0) 0 else rawMax.coerceIn(360, 1440)
            val rawDpi = prefs.getInt(KEY_CUSTOM_DPI, 0)
            val normalizedDpi = if (rawDpi <= 0) 0 else rawDpi.coerceIn(120, 480)
            return CastConfig(
                maxSide = normalizedMax,
                fps = prefs.getInt(KEY_FPS, 30).coerceIn(10, 60),
                quality = savedQual.coerceIn(45, 96),
                customDpi = normalizedDpi
            )
        }
        set(value) {
            val storedMax = if (value.maxSide <= 0) 0 else value.maxSide.coerceIn(360, 1440)
            val storedDpi = if (value.customDpi <= 0) 0 else value.customDpi.coerceIn(120, 480)
            prefs.edit()
                .putInt(KEY_MAX_SIDE, storedMax)
                .putInt(KEY_FPS, value.fps.coerceIn(10, 60))
                .putInt(KEY_QUALITY, value.quality.coerceIn(45, 96))
                .putInt(KEY_CUSTOM_DPI, storedDpi)
                .apply()
        }

    var autoScreenOffOnBgCast: Boolean
        get() = prefs.getBoolean(KEY_AUTO_SCREEN_OFF, false)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_SCREEN_OFF, value).apply()
        }

    fun getPlaylistJson(): String {
        return prefs.getString(KEY_PLAYLIST, "[]") ?: "[]"
    }

    fun savePlaylistJson(rawJson: String) {
        val arr = try {
            JSONArray(rawJson)
        } catch (_: Exception) {
            JSONArray()
        }
        prefs.edit().putString(KEY_PLAYLIST, arr.toString()).apply()
    }

    fun prependStreamToPlaylist(title: String, url: String, isLive: Boolean) {
        val current = try {
            JSONArray(getPlaylistJson())
        } catch (_: Exception) {
            JSONArray()
        }
        val next = JSONArray()
        next.put(JSONObject().apply {
            put("id", "phone_${System.currentTimeMillis()}")
            put("title", title)
            put("url", url)
            put("isLive", isLive)
        })
        for (i in 0 until current.length()) {
            val item = current.optJSONObject(i) ?: continue
            if (item.optString("url") != url) {
                next.put(item)
            }
        }
        prefs.edit().putString(KEY_PLAYLIST, next.toString()).apply()
    }

    fun getManualVideoUris(): List<String> {
        val raw = prefs.getString(KEY_MANUAL_VIDEOS, "[]") ?: "[]"
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val uri = arr.optString(i)
            if (uri.isNotBlank()) out.add(uri)
        }
        return out
    }

    fun addManualVideoUri(uriString: String) {
        val list = getManualVideoUris().toMutableList()
        if (!list.contains(uriString)) {
            list.add(0, uriString)
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            prefs.edit().putString(KEY_MANUAL_VIDEOS, arr.toString()).apply()
        }
    }

    fun getWallpaperMediaUris(): List<String> {
        val raw = prefs.getString(KEY_WALLPAPER_URIS, "[]") ?: "[]"
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val uri = arr.optString(i)
            if (uri.isNotBlank()) out.add(uri)
        }
        return out
    }

    fun addWallpaperMediaUri(uriString: String) {
        val list = getWallpaperMediaUris().toMutableList()
        list.remove(uriString)
        list.add(0, uriString)
        val arr = JSONArray()
        list.take(30).forEach { arr.put(it) }
        prefs.edit().putString(KEY_WALLPAPER_URIS, arr.toString()).apply()
    }

    fun removeWallpaperMediaUri(uriString: String) {
        val list = getWallpaperMediaUris().toMutableList()
        if (list.remove(uriString)) {
            val arr = JSONArray()
            list.forEach { arr.put(it) }
            prefs.edit().putString(KEY_WALLPAPER_URIS, arr.toString()).apply()
        }
    }

    fun getCustomStreamApps(): List<String> {
        val raw = prefs.getString(KEY_CUSTOM_STREAM_APPS, "[]") ?: "[]"
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<String>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val pkg = arr.optString(i, "").trim()
            if (pkg.isNotEmpty() && PKG_REGEX.matches(pkg) && seen.add(pkg)) {
                out.add(pkg)
            }
        }
        return out
    }

    fun setCustomStreamApps(packages: List<String>) {
        val clean = JSONArray()
        val seen = HashSet<String>()
        for (raw in packages) {
            val pkg = raw.trim()
            if (pkg.isNotEmpty() && PKG_REGEX.matches(pkg) && seen.add(pkg)) {
                clean.put(pkg)
            }
        }
        prefs.edit().putString(KEY_CUSTOM_STREAM_APPS, clean.toString()).apply()
    }

    fun addCustomStreamApp(packageName: String) {
        val pkg = packageName.trim()
        if (!PKG_REGEX.matches(pkg)) return
        val list = getCustomStreamApps().toMutableList()
        list.remove(pkg)
        list.add(0, pkg)
        setCustomStreamApps(list)
    }

    fun removeCustomStreamApp(packageName: String) {
        val list = getCustomStreamApps().toMutableList()
        if (list.remove(packageName.trim())) {
            setCustomStreamApps(list)
        }
    }

    companion object {
        private const val KEY_PORT = "server_port"
        private const val KEY_MAX_SIDE = "cast_max_side"
        private const val KEY_FPS = "cast_fps"
        private const val KEY_QUALITY = "cast_quality"
        private const val KEY_CUSTOM_DPI = "cast_custom_dpi"
        private const val KEY_AUTO_SCREEN_OFF = "bg_auto_screen_off"
        private const val KEY_PLAYLIST = "custom_playlist_json"
        private const val KEY_MANUAL_VIDEOS = "manual_video_uris_json"
        private const val KEY_WALLPAPER_URIS = "wallpaper_media_uris_json"
        private const val KEY_MIGRATED_AUTO_V13 = "migrated_auto_v13"
        private const val KEY_DLNA_ENABLED = "dlna_enabled"
        private const val KEY_DLNA_NAME = "dlna_device_name"
        private const val KEY_DLNA_UUID = "dlna_device_uuid"
        private const val KEY_DLNA_SAVED = "dlna_saved_streams_json"
        private const val KEY_PIN_ENABLED = "security_pin_enabled"
        private const val KEY_ACCESS_PIN = "security_access_pin"
        private const val KEY_CUSTOM_STREAM_APPS = "custom_stream_apps_json"
        private const val LEGACY_DLNA_NAME = "极屏投屏 Live (车载)"
        private const val DEFAULT_DLNA_NAME = "极屏影音 · 车载 (DLNA)"
        private val PKG_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    }
}
