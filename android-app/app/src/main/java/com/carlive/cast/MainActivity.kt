package com.carlive.cast

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var tvConnectionPill: TextView
    private lateinit var tvCastStateTitle: TextView
    private lateinit var tvCastStateSub: TextView
    private lateinit var tvShizukuBadge: TextView
    private lateinit var btnStartVirtualCast: MaterialButton
    private lateinit var btnToggleCast: MaterialButton
    private lateinit var ivQrCode: ImageView
    private lateinit var tvPrimaryLabel: TextView
    private lateinit var tvPrimaryUrl: TextView
    private lateinit var etPort: EditText
    private lateinit var btnGrantShizuku: MaterialButton
    private lateinit var btnBatteryKeepAlive: MaterialButton
    private lateinit var btnOpenAccessibility: MaterialButton
    private lateinit var tvMediaSummary: TextView
    private lateinit var hsvWallpapers: HorizontalScrollView
    private lateinit var chipGroupWallpapers: ChipGroup
    private lateinit var tvCarLinkAppsHint: TextView
    private lateinit var chipGroupCarLinkApps: ChipGroup
    private lateinit var spinnerRes: Spinner
    private lateinit var spinnerFps: Spinner
    private lateinit var spinnerQuality: Spinner

    private lateinit var pageCast: ScrollView
    private lateinit var pageMedia: ScrollView
    private lateinit var pageSettings: ScrollView
    private lateinit var tabCast: MaterialButton
    private lateinit var tabMedia: MaterialButton
    private lateinit var tabSettings: MaterialButton

    private val resValues = listOf(0, 480, 540, 720, 1080)
    private val resLabels = listOf("自动适配界面", "480p 省流", "540p 流畅", "720p 高清", "1080p 超清")
    private val fpsValues = listOf(15, 24, 30, 45, 60)
    private val fpsLabels = listOf("15Hz", "24Hz", "30Hz", "45Hz", "60Hz 丝滑")
    private val qualValues = listOf(70, 85, 92)
    private val qualLabels = listOf("70% 流畅", "85% 高清", "92% 原画")

    private var lanList: List<LanAddress> = emptyList()
    private var selectedLanIdx = 0
    private var selectedUrl: String = ""
    private var suppressSpinnerCallbacks = false

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        runOnUiThread {
            CastRuntime.notifyListeners()
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            Toast.makeText(
                this,
                if (granted) "Shizuku 已授权！现在可以开启独立后台虚拟屏投屏" else "未获得 Shizuku 授权",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                CastForegroundService.startCasting(this, result.resultCode, result.data!!)
                Toast.makeText(this, "已开启普通主屏镜像投屏", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "已取消屏幕录制授权", Toast.LENGTH_SHORT).show()
            }
        }

    private val notificationPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            CastForegroundService.ensureKeepAlive(this)
        }

    private val mediaPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            refreshMediaSummary()
            CastRuntime.notifyMediaChanged()
            Toast.makeText(
                this,
                if (granted) "已授权扫描相册视频" else "未授予相册权限，可使用「手动选片」",
                Toast.LENGTH_SHORT
            ).show()
        }

    private val pickWallpaperLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            uris.forEach { uri ->
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                CastRuntime.settings.addWallpaperMediaUri(uri.toString())
            }
            val list = CastRuntime.mediaRepository.listWallpapers()
            refreshWallpapersUi()
            CastRuntime.notifyMediaChanged()
            list.firstOrNull()?.let { first ->
                CastRuntime.pushWallpaperToCar(first)
                Toast.makeText(this, "已设为车机离线动态壁纸：${first.title}", Toast.LENGTH_SHORT).show()
            }
        }

    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            uris.forEach { uri ->
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                CastRuntime.settings.addManualVideoUri(uri.toString())
            }
            refreshMediaSummary()
            CastRuntime.notifyMediaChanged()
            Toast.makeText(this, "已添加 ${uris.size} 个视频到车机片单", Toast.LENGTH_SHORT).show()
        }

    private val runtimeListener: (RuntimeSnapshot) -> Unit = { snap ->
        runOnUiThread { renderSnapshot(snap) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        CastRuntime.init(this)
        CastRuntime.ensureServerStarted(this)

        // Immediately start permanent DATA_SYNC foreground service so going to background NEVER stops playback!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            CastForegroundService.ensureKeepAlive(this)
        }

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Throwable) {}

        bindViews()
        setupSpinners()
        bindActions()
        selectBottomTab(0)
        syncSpinners(CastRuntime.settings.config)
        etPort.setText(CastRuntime.settings.port.toString())
        refreshNetworkAddresses()
        refreshMediaSummary()
        refreshWallpapersUi()
        refreshCarLinkApps()
        refreshBatteryStatus()
    }

    override fun onStart() {
        super.onStart()
        CastRuntime.addListener(runtimeListener)
        refreshNetworkAddresses()
        refreshMediaSummary()
        refreshWallpapersUi()
        refreshCarLinkApps()
        refreshBatteryStatus()
    }

    override fun onStop() {
        CastRuntime.removeListener(runtimeListener)
        super.onStop()
    }

    override fun onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    private fun bindViews() {
        tvConnectionPill = findViewById(R.id.tvConnectionPill)
        tvCastStateTitle = findViewById(R.id.tvCastStateTitle)
        tvCastStateSub = findViewById(R.id.tvCastStateSub)
        tvShizukuBadge = findViewById(R.id.tvShizukuBadge)
        btnStartVirtualCast = findViewById(R.id.btnStartVirtualCast)
        btnToggleCast = findViewById(R.id.btnToggleCast)
        ivQrCode = findViewById(R.id.ivQrCode)
        tvPrimaryLabel = findViewById(R.id.tvPrimaryLabel)
        tvPrimaryUrl = findViewById(R.id.tvPrimaryUrl)
        etPort = findViewById(R.id.etPort)
        btnGrantShizuku = findViewById(R.id.btnGrantShizuku)
        btnBatteryKeepAlive = findViewById(R.id.btnBatteryKeepAlive)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)
        tvMediaSummary = findViewById(R.id.tvMediaSummary)
        hsvWallpapers = findViewById(R.id.hsvWallpapers)
        chipGroupWallpapers = findViewById(R.id.chipGroupWallpapers)
        tvCarLinkAppsHint = findViewById(R.id.tvCarLinkAppsHint)
        chipGroupCarLinkApps = findViewById(R.id.chipGroupCarLinkApps)
        spinnerRes = findViewById(R.id.spinnerRes)
        spinnerFps = findViewById(R.id.spinnerFps)
        spinnerQuality = findViewById(R.id.spinnerQuality)

        pageCast = findViewById(R.id.pageCast)
        pageMedia = findViewById(R.id.pageMedia)
        pageSettings = findViewById(R.id.pageSettings)
        tabCast = findViewById(R.id.tabCast)
        tabMedia = findViewById(R.id.tabMedia)
        tabSettings = findViewById(R.id.tabSettings)
    }

    private fun selectBottomTab(idx: Int) {
        pageCast.visibility = if (idx == 0) View.VISIBLE else View.GONE
        pageMedia.visibility = if (idx == 1) View.VISIBLE else View.GONE
        pageSettings.visibility = if (idx == 2) View.VISIBLE else View.GONE

        val mint = ContextCompat.getColor(this, R.color.accent_mint)
        val darkTxt = ContextCompat.getColor(this, R.color.accent_dark_text)
        val subTxt = ContextCompat.getColor(this, R.color.text_secondary)

        listOf(tabCast, tabMedia, tabSettings).forEachIndexed { i, btn ->
            if (i == idx) {
                btn.backgroundTintList = ColorStateList.valueOf(mint)
                btn.setTextColor(darkTxt)
            } else {
                btn.backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
                btn.setTextColor(subTxt)
            }
        }
    }

    private fun setupSpinners() {
        fun makeAdapter(items: List<String>) = ArrayAdapter(
            this,
            R.layout.item_spinner_dark,
            items
        ).apply {
            setDropDownViewResource(R.layout.item_spinner_dropdown)
        }

        spinnerRes.adapter = makeAdapter(resLabels)
        spinnerFps.adapter = makeAdapter(fpsLabels)
        spinnerQuality.adapter = makeAdapter(qualLabels)

        spinnerRes.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallbacks) return
                val target = resValues.getOrElse(position) { 0 }
                if (CastRuntime.settings.config.maxSide != target) {
                    CastRuntime.updateConfig(CastRuntime.settings.config.copy(maxSide = target))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spinnerFps.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallbacks) return
                val target = fpsValues.getOrElse(position) { 30 }
                if (CastRuntime.settings.config.fps != target) {
                    CastRuntime.updateConfig(CastRuntime.settings.config.copy(fps = target))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spinnerQuality.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerCallbacks) return
                val target = qualValues.getOrElse(position) { 85 }
                if (CastRuntime.settings.config.quality != target) {
                    CastRuntime.updateConfig(CastRuntime.settings.config.copy(quality = target))
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun bindActions() {
        tabCast.setOnClickListener { selectBottomTab(0) }
        tabMedia.setOnClickListener { selectBottomTab(1) }
        tabSettings.setOnClickListener { selectBottomTab(2) }

        btnStartVirtualCast.setOnClickListener {
            if (CastRuntime.virtualDisplay.isRunning) {
                CastForegroundService.stopCasting(this)
                Toast.makeText(this, "已关闭后台独立虚拟屏（后台播放服务继续保活）", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!CastRuntime.virtualDisplay.isShizukuAvailable()) {
                showShizukuGuideDialog()
                return@setOnClickListener
            }
            if (!CastRuntime.virtualDisplay.isShizukuGranted()) {
                CastRuntime.virtualDisplay.requestShizukuPermission()
                return@setOnClickListener
            }
            CastRuntime.startVirtualDisplayCast(this) { ok, msg ->
                runOnUiThread {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                }
            }
        }

        btnToggleCast.setOnClickListener {
            if (CastRuntime.isAnyCastActive()) {
                CastForegroundService.stopCasting(this)
                Toast.makeText(this, "已停止投屏（车机自动保留壁纸，后台播放不中断）", Toast.LENGTH_SHORT).show()
            } else {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
            }
        }

        btnGrantShizuku.setOnClickListener {
            if (!CastRuntime.virtualDisplay.isShizukuAvailable()) {
                showShizukuGuideDialog()
            } else if (CastRuntime.virtualDisplay.isShizukuGranted()) {
                Toast.makeText(this, "Shizuku 已授权就绪，可在「投屏」页一键开启后台虚拟屏", Toast.LENGTH_SHORT).show()
            } else {
                CastRuntime.virtualDisplay.requestShizukuPermission()
            }
        }

        findViewById<MaterialButton>(R.id.btnRefreshNet).setOnClickListener {
            val prevCount = lanList.size
            val fresh = NetworkUtils.discoverLanAddresses()
            selectedLanIdx = if (fresh.size > 1 && fresh.size == prevCount) (selectedLanIdx + 1) % fresh.size else 0
            lanList = fresh
            applySelectedLanAddress()
            Toast.makeText(this, "当前地址：$selectedUrl", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.btnCopyUrl).setOnClickListener {
            if (selectedUrl.isNotBlank()) {
                copyToClipboard(selectedUrl)
                Toast.makeText(this, "已复制：$selectedUrl", Toast.LENGTH_SHORT).show()
            }
        }

        tvPrimaryUrl.setOnClickListener {
            if (selectedUrl.isNotBlank()) {
                copyToClipboard(selectedUrl)
                Toast.makeText(this, "已复制：$selectedUrl", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<MaterialButton>(R.id.btnOpenHotspot).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            } catch (_: Exception) {
                try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) } catch (_: Exception) {}
            }
        }

        findViewById<MaterialButton>(R.id.btnApplyPort).setOnClickListener {
            val port = etPort.text.toString().trim().toIntOrNull()
            if (port == null || port !in 1024..65535) {
                Toast.makeText(this, "请输入 1024 ~ 65535 之间的端口", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Thread {
                val ok = CastRuntime.restartServer(port)
                runOnUiThread {
                    refreshNetworkAddresses()
                    Toast.makeText(this, if (ok) "服务已切换至端口 $port" else "端口 $port 启动失败", Toast.LENGTH_SHORT).show()
                }
            }.start()
        }

        findViewById<MaterialButton>(R.id.btnOpenLicense).setOnClickListener { showOpenSourceDialog() }
        btnBatteryKeepAlive.setOnClickListener { requestBatteryExemption() }

        btnOpenAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this, "请在「已下载的应用」中开启「极屏投屏 · 车机反向触控」", Toast.LENGTH_LONG).show()
            } catch (_: Exception) {
                Toast.makeText(this, "请在系统设置中进入无障碍服务", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<MaterialButton>(R.id.btnBgMusicPrev).setOnClickListener {
            PhoneMediaController.dispatchAction(this, "prev")
        }
        findViewById<MaterialButton>(R.id.btnBgMusicPlay).setOnClickListener {
            PhoneMediaController.dispatchAction(this, "play_pause")
        }
        findViewById<MaterialButton>(R.id.btnBgMusicNext).setOnClickListener {
            PhoneMediaController.dispatchAction(this, "next")
        }

        findViewById<MaterialButton>(R.id.btnPickWallpaperVideo).setOnClickListener {
            pickWallpaperLauncher.launch(arrayOf("video/*"))
        }
        findViewById<MaterialButton>(R.id.btnPickWallpaperImage).setOnClickListener {
            pickWallpaperLauncher.launch(arrayOf("image/*"))
        }
        findViewById<MaterialButton>(R.id.btnGrantMedia).setOnClickListener {
            val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_VIDEO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            if (ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED) {
                refreshMediaSummary()
                CastRuntime.notifyMediaChanged()
                Toast.makeText(this, "相册视频已刷新", Toast.LENGTH_SHORT).show()
            } else {
                mediaPermLauncher.launch(perm)
            }
        }
        findViewById<MaterialButton>(R.id.btnPickVideo).setOnClickListener {
            pickVideoLauncher.launch(arrayOf("video/*"))
        }
        findViewById<MaterialButton>(R.id.btnOpenPushDialog).setOnClickListener {
            showPushUrlDialog()
        }
    }

    private fun renderSnapshot(snap: RuntimeSnapshot) {
        val srv = if (snap.serverRunning) "后台常驻中" else "未启动"
        tvConnectionPill.text = "$srv · ${snap.clientCount} 台"

        val coral = ContextCompat.getColor(this, R.color.status_coral)
        val green = ContextCompat.getColor(this, R.color.status_green)
        val mint = ContextCompat.getColor(this, R.color.accent_mint)
        val darkTxt = ContextCompat.getColor(this, R.color.accent_dark_text)
        val primaryTxt = ContextCompat.getColor(this, R.color.text_primary)

        when {
            snap.virtualDisplayActive -> {
                tvCastStateTitle.text = "后台独立虚拟屏运行中 · Display #${snap.virtualDisplayId}"
                tvCastStateSub.text = "当前窗口 ${snap.captureWidth}×${snap.captureHeight} · ${snap.config.fps}Hz（手机前台自由使用互不干扰）"
                btnStartVirtualCast.text = "关闭后台独立虚拟屏"
                btnStartVirtualCast.backgroundTintList = ColorStateList.valueOf(coral)
                btnStartVirtualCast.setTextColor(primaryTxt)
                btnToggleCast.text = "切换为普通主屏镜像"
            }
            snap.mirrorActive -> {
                tvCastStateTitle.text = "主屏实时镜像中 · ${snap.captureWidth}×${snap.captureHeight}"
                tvCastStateSub.text = "上限 ${snap.config.fps}Hz · 画质 ${snap.config.quality}%（已开启后台保活）"
                btnStartVirtualCast.text = "切换为后台独立虚拟屏（Shizuku）"
                btnStartVirtualCast.backgroundTintList = ColorStateList.valueOf(mint)
                btnStartVirtualCast.setTextColor(darkTxt)
                btnToggleCast.text = "停止当前投屏"
            }
            else -> {
                tvCastStateTitle.text = "局域网后台服务已常驻（端口 ${snap.port}）"
                tvCastStateSub.text = "切到后台车机视频/壁纸仍持续播放，点击下方一键开启投屏"
                btnStartVirtualCast.text = "开启后台独立虚拟屏投屏（推荐）"
                btnStartVirtualCast.backgroundTintList = ColorStateList.valueOf(mint)
                btnStartVirtualCast.setTextColor(darkTxt)
                btnToggleCast.text = "开启普通主屏镜像投屏"
            }
        }

        if (snap.shizukuGranted) {
            tvShizukuBadge.text = "Shizuku 已就绪"
            tvShizukuBadge.setTextColor(green)
            btnGrantShizuku.text = "Shizuku 已授权（支持后台独立副屏）"
            btnGrantShizuku.setTextColor(green)
        } else if (snap.shizukuAvailable) {
            tvShizukuBadge.text = "Shizuku 待授权"
            tvShizukuBadge.setTextColor(mint)
            btnGrantShizuku.text = "点击授权 Shizuku（解锁后台虚拟屏）"
            btnGrantShizuku.setTextColor(mint)
        } else {
            tvShizukuBadge.text = "Shizuku 未运行"
            tvShizukuBadge.setTextColor(coral)
            btnGrantShizuku.text = "如何免 Root 激活 Shizuku 后台副屏"
            btnGrantShizuku.setTextColor(coral)
        }

        if (CarTouchAccessibilityService.isEnabled) {
            btnOpenAccessibility.text = "无障碍触控:已开"
            btnOpenAccessibility.setTextColor(green)
        } else {
            btnOpenAccessibility.text = "无障碍触控:未开"
            btnOpenAccessibility.setTextColor(coral)
        }

        syncSpinners(snap.config)
    }

    private fun showShizukuGuideDialog() {
        AlertDialog.Builder(this)
            .setTitle("免 Root 开启后台独立虚拟屏（类似小米互联）")
            .setMessage(
                "由于 Android 系统限制，只有获得 Shell 权限（Shizuku）才能创建独立后台副屏并精准注入触控而不干扰手机前台。\n\n" +
                    "3 步免 Root 激活（无需电脑）：\n" +
                    "1. 手机安装并打开「Shizuku」App\n" +
                    "2. 在手机开发者选项中开启「无线调试」并配对启动 Shizuku\n" +
                    "3. 回到本软件点击「开启后台独立虚拟屏投屏」并点击允许授权\n\n" +
                    "提示：即使暂不启用 Shizuku，本软件现已默认开启 DataSync 常驻保活，切后台车机视频/音乐与普通投屏均不会中断。"
            )
            .setPositiveButton("我知道了", null)
            .show()
    }

    private fun showPushUrlDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(6))
        }
        val etTitle = EditText(this).apply {
            hint = "名称（可选，如：CCTV-1 / 电影）"
            setSingleLine(true)
        }
        val etUrl = EditText(this).apply {
            hint = "粘贴 MP4 / M3U8 地址 (http://...)"
            setSingleLine(true)
        }
        box.addView(etTitle)
        box.addView(etUrl)

        AlertDialog.Builder(this)
            .setTitle("推送视频/直播链接到车机播放器")
            .setView(box)
            .setPositiveButton("推送并播放") { _, _ ->
                val url = etUrl.text.toString().trim()
                if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) {
                    Toast.makeText(this, "请输入 http:// 或 https:// 开头的链接", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val title = etTitle.text.toString().trim().ifBlank {
                    url.substringAfterLast('/').substringBefore('?').ifBlank { "手机推送视频" }
                }
                CastRuntime.pushUrlToCarPlayer(title, url, saveToPlaylist = true)
                Toast.makeText(this, "已推送「$title」到车机播放器", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun syncSpinners(cfg: CastConfig) {
        suppressSpinnerCallbacks = true
        val rIdx = resValues.indexOfFirst { it == cfg.maxSide }.let { if (it >= 0) it else 0 }
        val fIdx = fpsValues.indexOfFirst { it == cfg.fps }.let { if (it >= 0) it else 2 }
        val qIdx = when {
            cfg.quality <= 76 -> 0
            cfg.quality >= 89 -> 2
            else -> 1
        }
        if (spinnerRes.selectedItemPosition != rIdx) spinnerRes.setSelection(rIdx, false)
        if (spinnerFps.selectedItemPosition != fIdx) spinnerFps.setSelection(fIdx, false)
        if (spinnerQuality.selectedItemPosition != qIdx) spinnerQuality.setSelection(qIdx, false)
        suppressSpinnerCallbacks = false
    }

    private fun refreshNetworkAddresses() {
        lanList = NetworkUtils.discoverLanAddresses()
        if (selectedLanIdx >= lanList.size) selectedLanIdx = 0
        applySelectedLanAddress()
    }

    private fun applySelectedLanAddress() {
        val port = CastRuntime.settings.port
        if (lanList.isEmpty()) {
            selectedUrl = "http://192.168.43.1:$port"
            tvPrimaryUrl.text = "未检测到热点或 Wi-Fi"
            tvPrimaryLabel.text = "请开启热点或连接车机 Wi-Fi"
            ivQrCode.setImageBitmap(QrCodeGenerator.generate(selectedUrl, 320))
            return
        }
        val addr = lanList[selectedLanIdx]
        selectedUrl = "http://${addr.ip}:$port"
        tvPrimaryUrl.text = selectedUrl
        val multiHint = if (lanList.size > 1) " (${selectedLanIdx + 1}/${lanList.size})" else ""
        tvPrimaryLabel.text = "${addr.label}$multiHint"
        ivQrCode.setImageBitmap(QrCodeGenerator.generate(selectedUrl, 320))
    }

    private fun refreshMediaSummary() {
        val count = CastRuntime.mediaRepository.listMedia().size
        tvMediaSummary.text = "已共享 $count 个"
    }

    private fun refreshWallpapersUi() {
        val wallpapers = CastRuntime.mediaRepository.listWallpapers()
        chipGroupWallpapers.removeAllViews()
        hsvWallpapers.visibility = if (wallpapers.isEmpty()) View.GONE else View.VISIBLE
        wallpapers.forEach { item ->
            val chip = Chip(this).apply {
                text = (if (item.mimeType.startsWith("image/")) "🖼 " else "🎬 ") + item.title
                isCheckable = false
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.bg_input))
                chipStrokeWidth = dp(1).toFloat()
                chipStrokeColor = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.border_accent))
                setOnClickListener {
                    CastRuntime.pushWallpaperToCar(item)
                    Toast.makeText(this@MainActivity, "已切换车机动态壁纸", Toast.LENGTH_SHORT).show()
                }
                setOnLongClickListener {
                    CastRuntime.settings.removeWallpaperMediaUri(item.uri.toString())
                    refreshWallpapersUi()
                    CastRuntime.notifyMediaChanged()
                    Toast.makeText(this@MainActivity, "已移除壁纸", Toast.LENGTH_SHORT).show()
                    true
                }
            }
            chipGroupWallpapers.addView(chip)
        }
    }

    private fun refreshCarLinkApps() {
        val installed = CarLinkLauncher.scanApps(this).filter { it.installed }
        chipGroupCarLinkApps.removeAllViews()

        if (installed.isEmpty()) {
            tvCarLinkAppsHint.text = "车联快捷拉起（暂未检测到 CarLife+/CarWith/高德）"
            return
        }

        tvCarLinkAppsHint.text = "车联与应用拉起（已装 ${installed.size} 个，虚拟屏模式下后台打开）"
        installed.forEach { app ->
            val chip = Chip(this).apply {
                text = app.name
                isCheckable = false
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.bg_input))
                chipStrokeWidth = dp(1).toFloat()
                chipStrokeColor = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (app.category == "carlink") R.color.border_accent else R.color.border_subtle
                    )
                )
                setOnClickListener {
                    if (CastRuntime.virtualDisplay.isRunning) {
                        val ok = CastRuntime.virtualDisplay.launchApp(app.packageName)
                        Toast.makeText(
                            this@MainActivity,
                            if (ok) "已在后台独立虚拟屏打开「${app.name}」" else "后台打开失败，尝试前台拉起",
                            Toast.LENGTH_SHORT
                        ).show()
                        if (!ok) CarLinkLauncher.launchApp(this@MainActivity, app.packageName)
                    } else {
                        val (ok, msg) = CarLinkLauncher.launchApp(this@MainActivity, app.packageName)
                        if (!ok) Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            chipGroupCarLinkApps.addView(chip)
        }
    }

    private fun refreshBatteryStatus() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        if (ignoring) {
            btnBatteryKeepAlive.text = "防冻结:已开"
            btnBatteryKeepAlive.setTextColor(ContextCompat.getColor(this, R.color.status_green))
        } else {
            btnBatteryKeepAlive.text = "防冻结:点此开"
            btnBatteryKeepAlive.setTextColor(ContextCompat.getColor(this, R.color.status_coral))
        }
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "已处于电池优化白名单，后台不会被系统冻结", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            })
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) {}
        }
    }

    private fun showOpenSourceDialog() {
        AlertDialog.Builder(this)
            .setTitle("极屏投屏 Live v2.0.0 · 开源声明")
            .setMessage(
                "本软件为免费开源项目，遵循 MIT License 开源协议。\n" +
                    "GitHub：https://github.com/a294503168/carlive-cast\n\n" +
                    "第三方开源组件致谢：\n" +
                    "• Shizuku API (Apache-2.0)\n" +
                    "• hls.js (Apache-2.0)\n" +
                    "• ZXing Core (Apache-2.0)\n" +
                    "• AndroidX / Material / Kotlin (Apache-2.0)"
            )
            .setPositiveButton("确定", null)
            .show()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("CarLiveCastUrl", text))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
