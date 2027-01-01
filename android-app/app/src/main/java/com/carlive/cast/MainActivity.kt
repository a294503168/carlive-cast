package com.carlive.cast

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var topHeaderBar: LinearLayout
    private lateinit var bottomNavBar: LinearLayout
    private lateinit var pageConnect: ScrollView
    private lateinit var pageApps: ScrollView
    private lateinit var pageMedia: ScrollView
    private lateinit var pageSettings: ScrollView
    private lateinit var navTabConnect: MaterialButton
    private lateinit var navTabApps: MaterialButton
    private lateinit var navTabMedia: MaterialButton
    private lateinit var navTabSettings: MaterialButton

    private lateinit var tvConnectionPill: TextView
    private lateinit var tvCastStateTitle: TextView
    private lateinit var tvCastStateSub: TextView
    private lateinit var tvSecurityPin: TextView
    private lateinit var btnRefreshPin: MaterialButton
    private lateinit var btnTogglePin: MaterialButton
    private lateinit var btnToggleCast: MaterialButton
    private lateinit var btnToggleBgCast: MaterialButton
    private lateinit var btnToggleScreenOff: MaterialButton
    private lateinit var btnAutoScreenOff: MaterialButton
    private lateinit var tvBgCastHint: TextView
    private lateinit var btnShizukuAuth: MaterialButton
    private lateinit var tvPrimaryLabel: TextView
    private lateinit var tvPrimaryUrl: TextView
    private lateinit var etPort: EditText
    private lateinit var btnBatteryKeepAlive: MaterialButton
    private lateinit var btnOpenAccessibility: MaterialButton
    private lateinit var tvDlnaTitle: TextView
    private lateinit var tvDlnaSub: TextView
    private lateinit var btnToggleDlna: MaterialButton
    private lateinit var tvMediaSummary: TextView
    private lateinit var hsvWallpapers: HorizontalScrollView
    private lateinit var chipGroupWallpapers: ChipGroup
    private lateinit var tvCarLinkAppsHint: TextView
    private lateinit var btnMiuiBgPopup: MaterialButton
    private lateinit var chipGroupCarLinkApps: ChipGroup
    private lateinit var spinnerRes: Spinner
    private lateinit var spinnerFps: Spinner
    private lateinit var spinnerQuality: Spinner
    private lateinit var tvPpiValue: TextView
    private lateinit var seekCustomPpi: SeekBar
    private lateinit var chipGroupPpiPresets: ChipGroup

    private var activeTabIdx = 0
    private val ppiPresets = listOf(0, 160, 200, 240, 280, 320, 360)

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

    private val screenCaptureLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK && result.data != null) {
                CastForegroundService.startCasting(this, result.resultCode, result.data!!)
                Toast.makeText(this, "已开始屏幕镜像，车机浏览器将自动显示画面", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "已取消屏幕镜像授权", Toast.LENGTH_SHORT).show()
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
            val msg = if (granted) "已授权扫描手机视频，车机播放器可直接浏览" else "未授予相册权限，可使用「选视频共享」"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }

    private val pickWallpaperLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            uris.forEach { uri ->
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {}
                CastRuntime.settings.addWallpaperMediaUri(uri.toString())
            }
            val list = CastRuntime.mediaRepository.listWallpapers()
            refreshWallpapersUi()
            CastRuntime.notifyMediaChanged()
            list.firstOrNull()?.let { first ->
                CastRuntime.pushWallpaperToCar(first)
                Toast.makeText(this, "已设为车机动态壁纸：${first.title}", Toast.LENGTH_SHORT).show()
            }
        }

    private val pickVideoLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            var added = 0
            uris.forEach { uri ->
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {}
                CastRuntime.settings.addManualVideoUri(uri.toString())
                added++
            }
            refreshMediaSummary()
            CastRuntime.notifyMediaChanged()
            Toast.makeText(this, "已添加 $added 个视频到车机共享片单", Toast.LENGTH_SHORT).show()
        }

    private val runtimeListener: (RuntimeSnapshot) -> Unit = { snap ->
        runOnUiThread { renderSnapshot(snap) }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        runOnUiThread { CastRuntime.notifyListeners() }
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        runOnUiThread { CastRuntime.notifyListeners() }
    }

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        runOnUiThread {
            if (requestCode == REQ_SHIZUKU_PERM) {
                val granted = grantResult == PackageManager.PERMISSION_GRANTED
                Toast.makeText(
                    this,
                    if (granted) "Shizuku 授权成功！现在可一键开启后台虚拟屏流转" else "未授予 Shizuku 权限",
                    Toast.LENGTH_SHORT
                ).show()
                CastRuntime.notifyListeners()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        CastRuntime.init(this)
        CastRuntime.ensureServerStarted(this)

        // Start permanent DATA_SYNC foreground service immediately so background playback & DLNA never stop
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            CastForegroundService.ensureKeepAlive(this)
        }

        bindViews()
        applySystemBarInsets()
        setupSpinners()
        setupPpiControls()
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
        CarLinkLauncher.attachForegroundActivity(this)
        CastRuntime.addListener(runtimeListener)
        try {
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
            Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Throwable) {}
        refreshNetworkAddresses()
        refreshMediaSummary()
        refreshWallpapersUi()
        refreshCarLinkApps()
        refreshBatteryStatus()
        refreshMiuiBgPopupStatus()
    }

    override fun onStop() {
        CarLinkLauncher.attachForegroundActivity(null)
        CastRuntime.removeListener(runtimeListener)
        try {
            Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
            Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
        } catch (_: Throwable) {}
        super.onStop()
    }

    private fun bindViews() {
        topHeaderBar = findViewById(R.id.topHeaderBar)
        bottomNavBar = findViewById(R.id.bottomNavBar)
        pageConnect = findViewById(R.id.pageConnect)
        pageApps = findViewById(R.id.pageApps)
        pageMedia = findViewById(R.id.pageMedia)
        pageSettings = findViewById(R.id.pageSettings)
        navTabConnect = findViewById(R.id.navTabConnect)
        navTabApps = findViewById(R.id.navTabApps)
        navTabMedia = findViewById(R.id.navTabMedia)
        navTabSettings = findViewById(R.id.navTabSettings)

        tvConnectionPill = findViewById(R.id.tvConnectionPill)
        tvCastStateTitle = findViewById(R.id.tvCastStateTitle)
        tvCastStateSub = findViewById(R.id.tvCastStateSub)
        tvSecurityPin = findViewById(R.id.tvSecurityPin)
        btnRefreshPin = findViewById(R.id.btnRefreshPin)
        btnTogglePin = findViewById(R.id.btnTogglePin)
        btnToggleCast = findViewById(R.id.btnToggleCast)
        btnToggleBgCast = findViewById(R.id.btnToggleBgCast)
        btnToggleScreenOff = findViewById(R.id.btnToggleScreenOff)
        btnAutoScreenOff = findViewById(R.id.btnAutoScreenOff)
        tvBgCastHint = findViewById(R.id.tvBgCastHint)
        btnShizukuAuth = findViewById(R.id.btnShizukuAuth)
        tvPrimaryLabel = findViewById(R.id.tvPrimaryLabel)
        tvPrimaryUrl = findViewById(R.id.tvPrimaryUrl)
        etPort = findViewById(R.id.etPort)
        btnBatteryKeepAlive = findViewById(R.id.btnBatteryKeepAlive)
        btnOpenAccessibility = findViewById(R.id.btnOpenAccessibility)
        tvDlnaTitle = findViewById(R.id.tvDlnaTitle)
        tvDlnaSub = findViewById(R.id.tvDlnaSub)
        btnToggleDlna = findViewById(R.id.btnToggleDlna)
        tvMediaSummary = findViewById(R.id.tvMediaSummary)
        hsvWallpapers = findViewById(R.id.hsvWallpapers)
        chipGroupWallpapers = findViewById(R.id.chipGroupWallpapers)
        tvCarLinkAppsHint = findViewById(R.id.tvCarLinkAppsHint)
        btnMiuiBgPopup = findViewById(R.id.btnMiuiBgPopup)
        chipGroupCarLinkApps = findViewById(R.id.chipGroupCarLinkApps)
        spinnerRes = findViewById(R.id.spinnerRes)
        spinnerFps = findViewById(R.id.spinnerFps)
        spinnerQuality = findViewById(R.id.spinnerQuality)
        tvPpiValue = findViewById(R.id.tvPpiValue)
        seekCustomPpi = findViewById(R.id.seekCustomPpi)
        chipGroupPpiPresets = findViewById(R.id.chipGroupPpiPresets)
    }

    /**
     * Fixes Android 15 (targetSdk 35) Edge-to-Edge overlap with status bar & gesture nav bar.
     */
    private fun applySystemBarInsets() {
        val root = findViewById<View>(R.id.rootContainer)
        val baseTop = topHeaderBar.paddingTop
        val baseBottom = bottomNavBar.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            topHeaderBar.setPadding(
                topHeaderBar.paddingLeft,
                baseTop + bars.top,
                topHeaderBar.paddingRight,
                topHeaderBar.paddingBottom
            )
            bottomNavBar.setPadding(
                bottomNavBar.paddingLeft,
                bottomNavBar.paddingTop,
                bottomNavBar.paddingRight,
                baseBottom + bars.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun selectBottomTab(index: Int) {
        activeTabIdx = index.coerceIn(0, 3)
        val pages = listOf(pageConnect, pageApps, pageMedia, pageSettings)
        val tabs = listOf(navTabConnect, navTabApps, navTabMedia, navTabSettings)
        val mint = ContextCompat.getColor(this, R.color.accent_mint)
        val darkText = ContextCompat.getColor(this, R.color.accent_dark_text)
        val mutedText = ContextCompat.getColor(this, R.color.text_secondary)
        val transparent = android.graphics.Color.TRANSPARENT

        pages.forEachIndexed { i, p ->
            p.visibility = if (i == activeTabIdx) View.VISIBLE else View.GONE
        }
        tabs.forEachIndexed { i, btn ->
            val selected = (i == activeTabIdx)
            btn.backgroundTintList = ColorStateList.valueOf(if (selected) mint else transparent)
            btn.setTextColor(if (selected) darkText else mutedText)
        }
    }

    private fun setupPpiControls() {
        // SeekBar progress 0 = Auto; progress 1..37 maps to 120..480 (step 10)
        seekCustomPpi.max = 37
        seekCustomPpi.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val dpi = if (progress <= 0) 0 else (120 + (progress - 1) * 10).coerceIn(120, 480)
                tvPpiValue.text = if (dpi == 0) "自动适配" else "$dpi PPI"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val progress = seekBar?.progress ?: 0
                val dpi = if (progress <= 0) 0 else (120 + (progress - 1) * 10).coerceIn(120, 480)
                if (CastRuntime.settings.config.customDpi != dpi) {
                    CastRuntime.updateConfig(CastRuntime.settings.config.copy(customDpi = dpi))
                    Toast.makeText(
                        this@MainActivity,
                        if (dpi == 0) "虚拟屏 PPI 已设为自动适配" else "虚拟屏 PPI 已设为 $dpi（已实时生效）",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        })

        chipGroupPpiPresets.removeAllViews()
        ppiPresets.forEach { preset ->
            val chip = Chip(this).apply {
                text = if (preset == 0) "自动" else "${preset}"
                isCheckable = false
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.bg_card))
                chipStrokeWidth = dp(1).toFloat()
                chipStrokeColor = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.border_subtle))
                setOnClickListener {
                    CastRuntime.updateConfig(CastRuntime.settings.config.copy(customDpi = preset))
                    Toast.makeText(
                        this@MainActivity,
                        if (preset == 0) "虚拟屏 PPI 已恢复自动" else "虚拟屏 PPI 已设为 $preset（已实时生效）",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            chipGroupPpiPresets.addView(chip)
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
        navTabConnect.setOnClickListener { selectBottomTab(0) }
        navTabApps.setOnClickListener { selectBottomTab(1) }
        navTabMedia.setOnClickListener { selectBottomTab(2) }
        navTabSettings.setOnClickListener { selectBottomTab(3) }

        btnRefreshPin.setOnClickListener {
            val code = CastRuntime.regeneratePin()
            applySelectedLanAddress()
            Toast.makeText(this, "已更换安全连接码：$code（旧车机会话已失效）", Toast.LENGTH_SHORT).show()
        }

        btnTogglePin.setOnClickListener {
            val next = !CastRuntime.settings.pinEnabled
            CastRuntime.setPinSecurityEnabled(next)
            applySelectedLanAddress()
            Toast.makeText(
                this,
                if (next) "已开启局域网 6 位安全连接码保护" else "已关闭局域网连接码（仅建议个人热点环境使用）",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnToggleCast.setOnClickListener {
            if (CastRuntime.captureEngine.isRunning) {
                CastForegroundService.stopCasting(this)
                Toast.makeText(this, "已停止屏幕镜像（车机保留壁纸/视频直推，不中断播放）", Toast.LENGTH_SHORT).show()
            } else {
                requestScreenCaptureConsent()
            }
        }

        btnToggleBgCast.setOnClickListener {
            if (CastRuntime.bgVirtualDisplay.isRunning) {
                showRunningBgSlotsDialog()
            } else {
                showBgCastAppPickerDialog(slotId = 0)
            }
        }

        findViewById<MaterialButton>(R.id.btnAddStreamApp).setOnClickListener {
            showAddCustomAppsDialog()
        }

        findViewById<MaterialButton>(R.id.btnManageSlots).setOnClickListener {
            if (CastRuntime.bgVirtualDisplay.isRunning) {
                showRunningBgSlotsDialog()
            } else {
                showBgCastAppPickerDialog(slotId = 0)
            }
        }

        btnToggleScreenOff.setOnClickListener {
            if (!CastRuntime.bgVirtualDisplay.hasShizukuPermission()) {
                handleShizukuAuthClick()
                return@setOnClickListener
            }
            val nextOff = !CastRuntime.bgVirtualDisplay.isPhysicalScreenOff
            Thread {
                val (_, msg) = CastRuntime.setPhysicalScreenOff(nextOff)
                runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
            }.start()
        }

        btnAutoScreenOff.setOnClickListener {
            val next = !CastRuntime.settings.autoScreenOffOnBgCast
            CastRuntime.setAutoScreenOff(next)
            Toast.makeText(
                this,
                if (next) "已开启：启动后台流转后手机自动息屏（不锁屏不冻结）" else "已关闭后台流转自动息屏",
                Toast.LENGTH_SHORT
            ).show()
        }

        btnShizukuAuth.setOnClickListener {
            handleShizukuAuthClick()
        }

        btnToggleDlna.setOnClickListener {
            val next = !CastRuntime.dlnaReceiver.isRunning
            CastRuntime.setDlnaEnabled(next)
            Toast.makeText(
                this,
                if (next) "已开启视频直推接收（DLNA）" else "已关闭视频直推接收",
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<MaterialButton>(R.id.btnDlnaHelp).setOnClickListener {
            showDlnaGuideDialog()
        }

        findViewById<MaterialButton>(R.id.btnRefreshNet).setOnClickListener {
            val prevCount = lanList.size
            val fresh = NetworkUtils.discoverLanAddresses()
            selectedLanIdx = if (fresh.size > 1 && fresh.size == prevCount) {
                (selectedLanIdx + 1) % fresh.size
            } else {
                0
            }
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
                try {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                } catch (_: Exception) {}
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
                    val msg = if (ok) "服务已切换至端口 $port" else "端口 $port 启动失败，请更换"
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            }.start()
        }

        findViewById<MaterialButton>(R.id.btnOpenLicense).setOnClickListener {
            showOpenSourceDialog()
        }

        btnBatteryKeepAlive.setOnClickListener {
            requestBatteryExemption()
        }

        btnMiuiBgPopup.setOnClickListener {
            CarLinkLauncher.openXiaomiBackgroundPopupSettings(this)
            Toast.makeText(
                this,
                "请在权限管理中开启「后台弹出界面」，以便在车机端远程拉起 CarWith 和导航",
                Toast.LENGTH_LONG
            ).show()
        }

        btnOpenAccessibility.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(
                    this,
                    "请在「已下载的应用」中开启「极屏投屏 · 车机反向触控」",
                    Toast.LENGTH_LONG
                ).show()
            } catch (_: Exception) {
                Toast.makeText(this, "请在系统设置中手动进入无障碍设置", Toast.LENGTH_SHORT).show()
            }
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
                Toast.makeText(this, "相册视频已授权并刷新", Toast.LENGTH_SHORT).show()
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

    private fun handleShizukuAuthClick() {
        val vd = CastRuntime.bgVirtualDisplay
        if (!vd.isShizukuInstalled()) {
            AlertDialog.Builder(this)
                .setTitle("安装并启动 Shizuku")
                .setMessage(
                    "后台虚拟屏流转使用官方 Shizuku 授权（免 Root、免开 5555 端口、安全可靠）：\n\n" +
                        "1. 安装 Shizuku（https://shizuku.rikka.app/download/）\n" +
                        "2. 打开 Shizuku 并通过本机「无线调试」启动服务\n" +
                        "3. 返回极屏投屏点「授权 Shizuku」并点「始终允许」即可！"
                )
                .setPositiveButton("打开官网下载") { _, _ ->
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/")))
                    } catch (_: Exception) {}
                }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        if (!vd.isShizukuRunning()) {
            Toast.makeText(this, "请先在 Shizuku 中点击「启动」激活服务", Toast.LENGTH_LONG).show()
            vd.openShizukuApp(this)
            return
        }
        val (_, msg) = vd.requestShizukuPermission(REQ_SHIZUKU_PERM)
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun showRunningBgSlotsDialog() {
        val vd = CastRuntime.bgVirtualDisplay
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        // Offer starting a new concurrent app in the next free slot (up to 4 slots)
        val freeSlot = (0 until com.carlive.cast.vdisplay.BgVirtualDisplayBridge.MAX_SLOTS)
            .firstOrNull { !vd.isSlotRunning(it) }
        if (freeSlot != null) {
            items.add("+ 再添加流转一个 App（模块 #${freeSlot + 1}）")
            actions.add { showBgCastAppPickerDialog(slotId = freeSlot) }
        }

        for (slotId in 0 until com.carlive.cast.vdisplay.BgVirtualDisplayBridge.MAX_SLOTS) {
            val info = vd.getSlotInfo(slotId) ?: continue
            val name = info.activeAppName.ifBlank { "虚拟屏 #${info.displayId}" }
            items.add("切换模块 #${slotId + 1} 应用（当前：$name ${info.width}×${info.height}）")
            actions.add { showBgCastAppPickerDialog(slotId = slotId) }
            items.add("停止模块 #${slotId + 1}（$name）")
            actions.add {
                CastRuntime.stopBgVirtualDisplaySlot(slotId)
                Toast.makeText(this, "已停止模块 #${slotId + 1}", Toast.LENGTH_SHORT).show()
            }
        }

        items.add("停止全部后台流转")
        actions.add {
            CastRuntime.stopBgVirtualDisplay()
            Toast.makeText(this, "已停止全部后台虚拟屏并释放资源", Toast.LENGTH_SHORT).show()
        }

        AlertDialog.Builder(this)
            .setTitle("后台多应用流转管理（运行中 ${vd.activeSlotCount} 个）")
            .setItems(items.toTypedArray()) { _, which -> actions.getOrNull(which)?.invoke() }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showBgCastAppPickerDialog(slotId: Int = 0) {
        val vd = CastRuntime.bgVirtualDisplay
        if (!vd.hasShizukuPermission()) {
            handleShizukuAuthClick()
            return
        }
        val installed = CarLinkLauncher.scanApps(this, CastRuntime.settings).filter { it.installed && it.id != "carwith" }
        val labels = installed.map {
            val tag = if (it.pinned) "★ 已添加" else "后台流转"
            "${it.name}（$tag）"
        }.toMutableList()
        labels.add("仅启动空白后台虚拟屏（随后在车机首页模块选应用）")

        AlertDialog.Builder(this)
            .setTitle("选择流转应用 → 模块 #${slotId + 1}（Shizuku 虚拟屏）")
            .setItems(labels.toTypedArray()) { _, which ->
                val targetApp = installed.getOrNull(which)
                Toast.makeText(this, "正在模块 #${slotId + 1} 启动后台虚拟屏…", Toast.LENGTH_SHORT).show()
                Thread {
                    val (ok, msg) = CastRuntime.startBgVirtualDisplay(
                        context = this,
                        packageName = targetApp?.packageName,
                        appName = targetApp?.name ?: "后台虚拟屏",
                        slotId = slotId
                    )
                    runOnUiThread {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        if (!ok && msg.contains("Shizuku")) {
                            handleShizukuAuthClick()
                        }
                    }
                }.start()
            }
            .setNeutralButton("+ 添加更多App") { _, _ -> showAddCustomAppsDialog() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAddCustomAppsDialog() {
        val allApps = CarLinkLauncher.scanAllLaunchableApps(this, CastRuntime.settings)
            .filter { it.id != "carwith" }
        if (allApps.isEmpty()) {
            Toast.makeText(this, "未读取到本机其他应用，请在系统权限中允许「获取应用列表」", Toast.LENGTH_LONG).show()
            return
        }
        val selectedPkgs = CastRuntime.settings.getCustomStreamApps().toMutableSet()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(4))
        }
        val etSearch = EditText(this).apply {
            hint = "搜索应用名或包名（共 ${allApps.size} 个应用）"
            setSingleLine(true)
        }
        val listView = android.widget.ListView(this).apply {
            choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
        }
        container.addView(etSearch)
        container.addView(
            listView,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(360)).apply {
                topMargin = dp(8)
            }
        )

        var filtered = allApps
        fun bindFiltered(query: String) {
            val q = query.trim().lowercase()
            filtered = if (q.isEmpty()) {
                allApps
            } else {
                allApps.filter { it.name.lowercase().contains(q) || it.packageName.lowercase().contains(q) }
            }
            val names = filtered.map { "${it.name}  (${it.packageName})" }
            listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_multiple_choice, names)
            filtered.forEachIndexed { idx, app ->
                listView.setItemChecked(idx, selectedPkgs.contains(app.packageName))
            }
        }
        bindFiltered("")

        listView.setOnItemClickListener { _, _, position, _ ->
            val app = filtered.getOrNull(position) ?: return@setOnItemClickListener
            if (listView.isItemChecked(position)) selectedPkgs.add(app.packageName)
            else selectedPkgs.remove(app.packageName)
        }

        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                bindFiltered(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        AlertDialog.Builder(this)
            .setTitle("添加可流转应用（同步到车机首页）")
            .setView(container)
            .setPositiveButton("保存已选") { _, _ ->
                CastRuntime.settings.setCustomStreamApps(selectedPkgs.toList())
                refreshCarLinkApps()
                CastRuntime.notifyAppsChanged()
                Toast.makeText(this, "已保存 ${selectedPkgs.size} 个自定义流转应用，车机首页已同步", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showDlnaGuideDialog() {
        AlertDialog.Builder(this)
            .setTitle("Shizuku 后台流转 / DLNA 收藏 / CarWith 说明")
            .setMessage(
                "1. 【Shizuku 后台虚拟屏流转（防冻结 + 独立触控）】：\n" +
                    "• 通过官方 Shizuku UserService（零 TCP 端口、零 5555、无任意 Shell 接口、内存匿名管道传帧）创建独立后台虚拟屏。\n" +
                    "• B站/高德/音乐在独立副屏全速运行，手机锁屏、切微信都不冻结，车机触控仅作用于后台虚拟屏，不干扰手机前台！\n\n" +
                    "2. 【视频直推 (DLNA) 与 命名收藏切换】：\n" +
                    "• 在 B站/腾讯/爱奇艺/优酷 点 TV 图标选「${CastRuntime.settings.dlnaDeviceName}」；投屏时在车机顶部点「★ 保存推流」命名收藏，可在右侧悬浮栏与片单随时切换，断联也能独立续播。\n\n" +
                    "3. 【关于小米 CarWith 的真实结论】：\n" +
                    "• CarWith 车机主桌面受系统签名权限与 7 通道加密握手限制，第三方无法直接渲染，仅能打开系统设置/连接页；后台投屏任意应用请直接使用「后台流转(防冻结)」！"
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

    private fun requestScreenCaptureConsent() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        // Preserve native system choice (including Xiaomi single-app mirroring & full-screen mirroring)
        screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
    }

    private fun renderSnapshot(snap: RuntimeSnapshot) {
        val serverStatus = if (snap.serverRunning) "后台常驻" else "服务未启动"
        tvConnectionPill.text = "$serverStatus · ${snap.clientCount} 台车机"

        val green = ContextCompat.getColor(this, R.color.status_green)
        val coral = ContextCompat.getColor(this, R.color.status_coral)
        val mint = ContextCompat.getColor(this, R.color.accent_mint)
        val violet = ContextCompat.getColor(this, R.color.accent_violet)
        val secondary = ContextCompat.getColor(this, R.color.text_secondary)

        // Security PIN bar
        if (snap.pinEnabled) {
            tvSecurityPin.text = "🔒 安全连接码: ${snap.accessPin}"
            tvSecurityPin.setTextColor(mint)
            btnTogglePin.text = "安全锁:开"
            btnTogglePin.setTextColor(green)
        } else {
            tvSecurityPin.text = "🔓 安全连接码已关闭（免密直连）"
            tvSecurityPin.setTextColor(secondary)
            btnTogglePin.text = "安全锁:关"
            btnTogglePin.setTextColor(coral)
        }

        // Physical Screen-Off Streaming buttons
        if (snap.physicalScreenOff) {
            btnToggleScreenOff.text = "☀ 点亮手机屏幕"
            btnToggleScreenOff.setTextColor(green)
        } else {
            btnToggleScreenOff.text = "🌙 手机息屏流转"
            btnToggleScreenOff.setTextColor(mint)
        }
        if (snap.autoScreenOff) {
            btnAutoScreenOff.text = "流转自动息屏:开"
            btnAutoScreenOff.setTextColor(green)
        } else {
            btnAutoScreenOff.text = "流转自动息屏:关"
            btnAutoScreenOff.setTextColor(secondary)
        }

        val shizukuInstalled = CastRuntime.bgVirtualDisplay.isShizukuInstalled()
        val shizukuRunning = CastRuntime.bgVirtualDisplay.isShizukuRunning()
        val shizukuGranted = CastRuntime.bgVirtualDisplay.hasShizukuPermission()

        when {
            shizukuGranted -> {
                btnShizukuAuth.text = "Shizuku:已授权"
                btnShizukuAuth.setTextColor(green)
            }
            shizukuRunning -> {
                btnShizukuAuth.text = "点此授权Shizuku"
                btnShizukuAuth.setTextColor(mint)
            }
            shizukuInstalled -> {
                btnShizukuAuth.text = "启动Shizuku"
                btnShizukuAuth.setTextColor(coral)
            }
            else -> {
                btnShizukuAuth.text = "安装Shizuku"
                btnShizukuAuth.setTextColor(coral)
            }
        }

        if (snap.bgCastActive) {
            val appLabel = snap.bgActiveAppName.ifBlank { "独立虚拟屏 #${snap.bgDisplayId}" }
            val multiTag = if (snap.bgActiveSlotCount > 1) "等 ${snap.bgActiveSlotCount} 个应用" else ""
            tvCastStateTitle.text = "后台流转中 · $appLabel $multiTag".trim()
            tvCastStateSub.text = "Shizuku 多屏 (${snap.bgActiveSlotCount}/4) · ${snap.captureWidth}×${snap.captureHeight} · 防冻结"
            btnToggleBgCast.text = "管理流转(${snap.bgActiveSlotCount}屏)"
            btnToggleBgCast.setTextColor(coral)
            tvBgCastHint.text = "Shizuku 虚拟屏运行中（${snap.bgActiveSlotCount} 路并发 · 匿名内核管道）"
            tvBgCastHint.setTextColor(green)
        } else {
            btnToggleBgCast.text = "后台流转(防冻结)"
            btnToggleBgCast.setTextColor(violet)
            tvBgCastHint.text = when {
                shizukuGranted -> "Shizuku 已就绪 · 点上方「后台流转」即可后台不冻结播放"
                shizukuRunning -> "检测到 Shizuku 已运行 · 点右侧授权后即可一键后台流转"
                shizukuInstalled -> "请先点右侧打开 Shizuku 并启动服务"
                else -> "后台虚拟屏（Shizuku 驱动）：防冻结 + 独立触控"
            }
            tvBgCastHint.setTextColor(secondary)
        }

        if (CastRuntime.captureEngine.isRunning) {
            val bgPaused = !CastRuntime.captureEngine.capturedContentVisible
            tvCastStateTitle.text = if (bgPaused) {
                "单应用切后台已暂停渲染"
            } else {
                "屏幕镜像中 · ${snap.captureWidth}×${snap.captureHeight}"
            }
            tvCastStateSub.text = if (bgPaused) {
                "建议改用右侧「后台流转(防冻结)」或挂「小米迷你小窗」"
            } else {
                "上限 ${snap.config.fps}Hz · 画质 ${snap.config.quality}%（支持单应用/整屏）"
            }
            btnToggleCast.text = "停止屏幕镜像"
            btnToggleCast.backgroundTintList = ColorStateList.valueOf(coral)
            btnToggleCast.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
        } else {
            if (!snap.bgCastActive) {
                tvCastStateTitle.text = "屏幕镜像 / 后台流转待开启"
                tvCastStateSub.text = "端口 ${snap.port} 已常驻（支持整屏镜像、后台虚拟屏与 DLNA）"
            }
            btnToggleCast.text = "开始屏幕镜像"
            btnToggleCast.backgroundTintList = ColorStateList.valueOf(mint)
            btnToggleCast.setTextColor(ContextCompat.getColor(this, R.color.accent_dark_text))
        }

        // DLNA Video Push Status Strip
        if (snap.dlna.running) {
            btnToggleDlna.text = "视频直推:开"
            btnToggleDlna.setTextColor(green)
            if (snap.dlna.transportState == "PLAYING" && snap.dlna.currentTitle.isNotBlank()) {
                tvDlnaTitle.text = "视频直推中：${snap.dlna.currentTitle}"
                tvDlnaTitle.setTextColor(green)
                tvDlnaSub.text = "车机优先直连片源：切后台/息屏/断联均可继续播"
            } else if (snap.dlna.transportState == "PAUSED_PLAYBACK" && snap.dlna.currentTitle.isNotBlank()) {
                tvDlnaTitle.text = "视频直推已暂停：${snap.dlna.currentTitle}"
                tvDlnaTitle.setTextColor(mint)
                tvDlnaSub.text = "可在手机视频 App 或车机浏览器恢复播放"
            } else {
                tvDlnaTitle.text = "视频直推接收已就绪 (DLNA)"
                tvDlnaTitle.setTextColor(mint)
                tvDlnaSub.text = "在视频App点TV图标选「${snap.dlna.deviceName}」（支持多手机）"
            }
        } else {
            btnToggleDlna.text = "视频直推:关"
            btnToggleDlna.setTextColor(coral)
            tvDlnaTitle.text = "视频直推接收已关闭"
            tvDlnaTitle.setTextColor(secondary)
            tvDlnaSub.text = "点击右侧开启后，任意同网手机均可直推视频到车机"
        }

        if (snap.touchControlEnabled) {
            btnOpenAccessibility.text = "触控:已开"
            btnOpenAccessibility.setTextColor(green)
        } else {
            btnOpenAccessibility.text = "触控:未开"
            btnOpenAccessibility.setTextColor(coral)
        }

        syncSpinners(snap.config)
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

    private fun refreshMiuiBgPopupStatus() {
        if (!CarLinkLauncher.isXiaomiDevice()) {
            btnMiuiBgPopup.visibility = View.GONE
            return
        }
        btnMiuiBgPopup.visibility = View.VISIBLE
        if (CarLinkLauncher.isMiuiBackgroundPopupAllowed(this)) {
            btnMiuiBgPopup.text = "后台弹出:已开"
            btnMiuiBgPopup.setTextColor(ContextCompat.getColor(this, R.color.status_green))
        } else {
            btnMiuiBgPopup.text = "后台弹出:点此开"
            btnMiuiBgPopup.setTextColor(ContextCompat.getColor(this, R.color.status_coral))
        }
    }

    private fun requestBatteryExemption() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            Toast.makeText(this, "已处于电池优化白名单，后台服务不会被系统冻结", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "请在系统设置 -> 应用省电策略中将本应用设为「无限制」", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showOpenSourceDialog() {
        AlertDialog.Builder(this)
            .setTitle("极屏投屏 Live v2.8.0 · 开源声明")
            .setMessage(
                "本软件为免费开源项目，遵循 MIT License 开源协议。\n" +
                    "GitHub 仓库：https://github.com/a294503168/carlive-cast\n\n" +
                    "v2.6.0 核心特性：\n" +
                    "• 完全本地局域网运行，6位安全连接码配对 + 防暴力破解限流 + DLNA SSRF防护\n" +
                    "• 官方 Shizuku UserService 后台虚拟屏流转（借鉴 Easycontrol_For_Car，一键授权、零5555端口、内存匿名管道传帧、无任意Shell接口）\n" +
                    "• DLNA 视频直推一键命名收藏与右侧随时切换，手机断联独立续播\n\n" +
                    "第三方开源组件致谢：\n" +
                    "• Shizuku API (Apache-2.0)\n" +
                    "• hls.js (Apache-2.0) & ZXing Core (Apache-2.0)\n" +
                    "• AndroidX, Material Components & Kotlin Coroutines (Apache-2.0)\n" +
                    "• 后台虚拟屏思路致谢开源社区 scrcpy / Easycontrol_For_Car"
            )
            .setPositiveButton("确定", null)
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
        val dpiProgress = if (cfg.customDpi <= 0) 0 else (((cfg.customDpi - 120) / 10) + 1).coerceIn(1, 37)
        if (seekCustomPpi.progress != dpiProgress) seekCustomPpi.progress = dpiProgress
        tvPpiValue.text = if (cfg.customDpi <= 0) "自动适配" else "${cfg.customDpi} PPI"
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
            tvPrimaryLabel.text = "请开启手机热点或连入车机 Wi-Fi 后点击「刷新/切IP」"
            return
        }
        val addr = lanList[selectedLanIdx]
        selectedUrl = "http://${addr.ip}:$port"
        tvPrimaryUrl.text = selectedUrl
        val multiHint = if (lanList.size > 1) "（${selectedLanIdx + 1}/${lanList.size}，点「刷新/切IP」切换）" else ""
        tvPrimaryLabel.text = "${addr.label}$multiHint"
    }

    private fun refreshMediaSummary() {
        val count = CastRuntime.mediaRepository.listMedia().size
        tvMediaSummary.text = "共享视频 $count 个"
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
                    Toast.makeText(this@MainActivity, "已切换车机动态壁纸：${item.title}", Toast.LENGTH_SHORT).show()
                }
                setOnLongClickListener {
                    CastRuntime.settings.removeWallpaperMediaUri(item.uri.toString())
                    refreshWallpapersUi()
                    CastRuntime.notifyMediaChanged()
                    Toast.makeText(this@MainActivity, "已移除壁纸：${item.title}", Toast.LENGTH_SHORT).show()
                    true
                }
            }
            chipGroupWallpapers.addView(chip)
        }
    }

    private fun refreshCarLinkApps() {
        val installed = CarLinkLauncher.scanApps(this, CastRuntime.settings).filter { it.installed }
        chipGroupCarLinkApps.removeAllViews()

        if (installed.isEmpty()) {
            tvCarLinkAppsHint.text = "流转应用快捷栏（点右侧「+ 添加App」加入任意手机应用）"
            return
        }

        val customCount = installed.count { it.pinned }
        tvCarLinkAppsHint.text = if (customCount > 0) {
            "流转与车联应用（共 ${installed.size} 个 · 已添 $customCount 个）"
        } else {
            "流转与车联应用（已装 ${installed.size} 个，点击流转/打开）"
        }
        installed.forEach { app ->
            val chip = Chip(this).apply {
                text = if (app.pinned) "★ ${app.name}" else app.name
                isCheckable = false
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                chipBackgroundColor = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.bg_input))
                chipStrokeWidth = dp(1).toFloat()
                chipStrokeColor = ColorStateList.valueOf(
                    ContextCompat.getColor(
                        this@MainActivity,
                        if (app.pinned || app.category == "carlink") R.color.border_accent else R.color.border_subtle
                    )
                )
                setOnClickListener {
                    if (CastRuntime.bgVirtualDisplay.hasShizukuPermission() && app.id != "carwith") {
                        val freeSlot = (0 until com.carlive.cast.vdisplay.BgVirtualDisplayBridge.MAX_SLOTS)
                            .firstOrNull { !CastRuntime.bgVirtualDisplay.isSlotRunning(it) } ?: 0
                        Toast.makeText(this@MainActivity, "正在模块 #${freeSlot + 1} 后台流转「${app.name}」…", Toast.LENGTH_SHORT).show()
                        Thread {
                            val (_, msg) = CastRuntime.startBgVirtualDisplay(
                                context = this@MainActivity,
                                packageName = app.packageName,
                                appName = app.name,
                                slotId = freeSlot
                            )
                            runOnUiThread { Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show() }
                        }.start()
                    } else {
                        val (ok, msg) = CarLinkLauncher.launchApp(this@MainActivity, app.packageName)
                        if (!ok) {
                            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                if (app.pinned) {
                    setOnLongClickListener {
                        CastRuntime.settings.removeCustomStreamApp(app.packageName)
                        refreshCarLinkApps()
                        CastRuntime.notifyAppsChanged()
                        Toast.makeText(this@MainActivity, "已从自定义流转移除：${app.name}", Toast.LENGTH_SHORT).show()
                        true
                    }
                }
            }
            chipGroupCarLinkApps.addView(chip)
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("CarLiveCastUrl", text))
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQ_SHIZUKU_PERM = 9201
    }
}
