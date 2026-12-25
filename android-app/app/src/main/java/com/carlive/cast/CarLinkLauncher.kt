package com.carlive.cast

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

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

    private val CURATED_APPS = listOf(
        // Major Chinese & global phone car-connectivity platforms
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
            subtitle = "澎湃智联 / MIUI 车联",
            category = "carlink",
            accentHex = "#F97316",
            iconText = "CW",
            candidatePackages = listOf("com.miui.carlink", "com.xiaomi.carlink"),
            fallbackActivities = listOf(
                "com.miui.carlink" to "com.xiaomi.carlink.ui.MainActivity",
                "com.miui.carlink" to "com.miui.carlink.HomeActivity",
                "com.miui.carlink" to "com.miui.carlink.ui.MainActivity",
                "com.miui.carlink" to "com.miui.carlink.MainActivity",
                "com.miui.carlink" to "com.miui.carlink.setting.CarWithSettingActivity",
                "com.miui.carlink" to "com.miui.carlink.connect.ConnectActivity",
                "com.miui.carlink" to "com.miui.carlink.ui.GuideActivity"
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
        // Prefer active AccessibilityService context when available (more reliable for background start on HyperOS/MIUI)
        val launchCtx = CarTouchAccessibilityService.instance ?: context.applicationContext
        val pm = context.applicationContext.packageManager
        val spec = CURATED_APPS.firstOrNull { it.candidatePackages.contains(packageName) }
        val displayName = spec?.name ?: "应用"

        // 1. Standard launcher intent
        val launchIntent = pm.getLaunchIntentForPackage(packageName)
        if (launchIntent != null) {
            val res = tryStart(launchCtx, launchIntent, "已打开 $displayName")
            if (res.first) return res
        }

        // 2. Try curated fallback activities for OEM system CarLink modules
        if (spec != null) {
            for ((pkg, act) in spec.fallbackActivities) {
                if (!isActivityCallable(pm, pkg, act)) continue
                val explicit = Intent().apply {
                    component = ComponentName(pkg, act)
                }
                if (tryStart(launchCtx, explicit, "已打开 $displayName").first) {
                    return Pair(true, "已打开 $displayName")
                }
            }
        }

        // 3. Dynamically inspect all exported activities in AndroidManifest via GET_ACTIVITIES
        // Crucial for Xiaomi CarWith (com.miui.carlink), Huawei HiCar, OPPO Car+, vivo Jovi which have no launcher icon!
        val exportedCandidates = discoverExportedActivities(pm, packageName)
        for (actName in exportedCandidates) {
            val explicit = Intent().apply {
                component = ComponentName(packageName, actName)
            }
            if (tryStart(launchCtx, explicit, "已打开 $displayName").first) {
                return Pair(true, "已打开 $displayName")
            }
        }

        // 4. Try resolving any MAIN or VIEW activity declared for that package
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
                    if (tryStart(launchCtx, explicit, "已打开 $displayName").first) {
                        return Pair(true, "已打开 $displayName")
                    }
                }
            } catch (_: Exception) {}
        }

        // 5. Xiaomi CarWith graceful fallback: open system "更多连接" settings page where CarWith lives
        if (packageName == "com.miui.carlink" || packageName == "com.xiaomi.carlink") {
            val xiaomiSettingsFallbacks = listOf(
                Intent("miui.intent.action.CARLINK_SETTINGS"),
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$MoreConnectivitySettingsActivity")),
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$WirelessSettingsActivity")),
                Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)
            )
            for (fallback in xiaomiSettingsFallbacks) {
                if (tryStart(launchCtx, fallback, "已打开系统「更多连接」").first) {
                    return Pair(true, "已跳转系统「更多连接」，请点击 CarWith 进入（若从车机点击无响应，请在小米权限管理开启「后台弹出界面」）")
                }
            }
        }

        return Pair(false, "无法直接拉起 $displayName（小米手机若在车机端触发，请先在应用权限管理开启「后台弹出界面」）")
    }

    fun inspectExportedActivitiesJson(context: Context, packageName: String): JSONArray {
        val pm = context.applicationContext.packageManager
        val arr = JSONArray()
        discoverExportedActivities(pm, packageName).forEach { arr.put(it) }
        return arr
    }

    private fun isActivityCallable(pm: PackageManager, pkg: String, className: String): Boolean {
        return try {
            val info = pm.getActivityInfo(ComponentName(pkg, className), 0)
            info.exported && info.enabled && info.permission.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    private fun discoverExportedActivities(pm: PackageManager, packageName: String): List<String> {
        return try {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_ACTIVITIES)
            }
            val activities = pkgInfo.activities ?: return emptyList()
            activities.mapIndexedNotNull { idx, info ->
                if (!info.exported || !info.enabled || !info.permission.isNullOrBlank()) return@mapIndexedNotNull null
                Pair(info.name, scoreActivityName(info.name, idx))
            }
                .sortedByDescending { it.second }
                .map { it.first }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun scoreActivityName(fullName: String, manifestIndex: Int): Int {
        val simple = fullName.substringAfterLast('.').lowercase()
        val lower = fullName.lowercase()
        var score = 50 - manifestIndex.coerceAtMost(30)

        // Strongly prefer main / home / settings / connect entry points
        if (simple == "mainactivity" || simple == "homeactivity") score += 120
        if (simple.contains("carwith") || simple.contains("carlink")) score += 70
        if (simple.contains("main") || simple.contains("home")) score += 60
        if (simple.contains("setting") || simple.contains("guide") || simple.contains("connect")) score += 45
        if (simple.contains("index") || simple.contains("entry") || simple.contains("portal") || simple.contains("launch")) score += 40
        if (simple.contains("splash")) score += 15

        // Deprioritize helper, dialog, debug, permission, overlay, share, webview or secondary activities
        val badKeywords = listOf(
            "dialog", "permission", "debug", "test", "transparent", "proxy", "bridge",
            "share", "auth", "oauth", "webview", "webactivity", "about", "privacy",
            "feedback", "protocol", "error", "notification", "overlay", "float",
            "popup", "picker", "select", "voice", "music", "map", "call", "phone",
            "update", "upgrade", "log", "dump", "demo", "mock", "stub"
        )
        for (kw in badKeywords) {
            if (lower.contains(kw)) score -= 90
        }
        return score
    }

    private fun tryStart(context: Context, intent: Intent, okMsg: String): Pair<Boolean, String> {
        return try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            context.startActivity(intent)
            Pair(true, okMsg)
        } catch (e: Exception) {
            Pair(false, e.message ?: "启动失败")
        }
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
