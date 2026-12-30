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
import android.widget.ImageView
import android.widget.LinearLayout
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

class MainActivity : AppCompatActivity() {

    private lateinit var tvConnectionPill: TextView
    private lateinit var tvCastStateTitle: TextView
    private lateinit var tvCastStateSub: TextView
    private lateinit var tvSecurityPin: TextView
    private lateinit var btnRefreshPin: MaterialButton
    private lateinit var btnTogglePin: MaterialButton
    private lateinit var btnToggleCast: MaterialButton
    private lateinit var btnToggleBgCast: MaterialButton
    private lateinit var tvBgCastHint: TextView
    private lateinit var btnPairWirelessAdb: MaterialButton
    private lateinit var ivQrCode: ImageView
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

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
        setupSpinners()
        bindActions()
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
        super.onStop()
    }

    private fun bindViews() {
        tvConnectionPill = findViewById(R.id.tvConnectionPill)
        tvCastStateTitle = findViewById(R.id.tvCastStateTitle)
        tvCastStateSub = findViewById(R.id.tvCastStateSub)
        tvSecurityPin = findViewById(R.id.tvSecurityPin)
        btnRefreshPin = findViewById(R.id.btnRefreshPin)
        btnTogglePin = findViewById(R.id.btnTogglePin)
        btnToggleCast = findViewById(R.id.btnToggleCast)
        btnToggleBgCast = findViewById(R.id.btnToggleBgCast)
        tvBgCastHint = findViewById(R.id.tvBgCastHint)
        btnPairWirelessAdb = findViewById(R.id.btnPairWirelessAdb)
        ivQrCode = findViewById(R.id.ivQrCode)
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
                CastRuntime.stopBgVirtualDisplay()
                Toast.makeText(this, "已销毁后台虚拟屏并释放资源", Toast.LENGTH_SHORT).show()
            } else {
                showBgCastAppPickerDialog()
            }
        }

        btnPairWirelessAdb.setOnClickListener {
            showWirelessAdbPairDialog()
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

    private fun showBgCastAppPickerDialog() {
        val installed = CarLinkLauncher.scanApps(this).filter { it.installed && it.id != "carwith" }
        val labels = installed.map { "${it.name}（后台独立运行）" }.toMutableList()
        labels.add("仅启动空白后台虚拟屏（随后在车机选应用）")

        AlertDialog.Builder(this)
            .setTitle("选择要后台流转的应用（易控虚拟屏模式）")
            .setItems(labels.toTypedArray()) { _, which ->
                val targetApp = installed.getOrNull(which)
                Toast.makeText(this, "正在通过本机安全通道启动后台虚拟屏…", Toast.LENGTH_SHORT).show()
                Thread {
                    val (ok, msg) = CastRuntime.startBgVirtualDisplay(
                        context = this,
                        packageName = targetApp?.packageName,
                        appName = targetApp?.name ?: "后台虚拟屏"
                    )
                    runOnUiThread {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        if (!ok && (msg.contains("配对") || msg.contains("无线调试"))) {
                            showWirelessAdbPairDialog()
                        }
                    }
                }.start()
            }
            .setNeutralButton("配对无线调试") { _, _ -> showWirelessAdbPairDialog() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showWirelessAdbPairDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val tvInfo = TextView(this).apply {
            text = "安全后台虚拟屏（借鉴易控车机版，零 Root / 不开 5555 局域网端口）：\n" +
                "1. 打开「开发者选项 → 无线调试」；\n" +
                "2. 点「使用配对码配对设备」，分屏查看 5 位配对端口与 6 位配对码；\n" +
                "3. 仅连本机 127.0.0.1 启动受限虚拟屏进程后立即断开 ADB，无任意 Shell 接口。"
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
        }
        val etPairPort = EditText(this).apply {
            hint = "配对端口（如 37123，可点自动探测）"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        val etPairCode = EditText(this).apply {
            hint = "6 位无线调试配对码"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
        }
        val etConnectPort = EditText(this).apply {
            hint = "无线调试连接端口（留空则自动探测）"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setSingleLine(true)
            val savedPort = CastRuntime.settings.adbConnectPort
            if (savedPort in 1024..65535) setText(savedPort.toString())
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        val btnOpenDev = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "打开开发者选项"
            textSize = 11.5f
            setOnClickListener {
                try {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                } catch (_: Exception) {
                    try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
                }
            }
        }
        val btnAutoDetect = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "自动探测端口"
            textSize = 11.5f
            setOnClickListener {
                Toast.makeText(this@MainActivity, "正在探测本机无线调试端口…", Toast.LENGTH_SHORT).show()
                Thread {
                    val pPort = CastRuntime.bgVirtualDisplay.discoverPairingPort()
                    val cPort = CastRuntime.bgVirtualDisplay.discoverConnectPort()
                    runOnUiThread {
                        if (pPort in 1024..65535) etPairPort.setText(pPort.toString())
                        if (cPort in 1024..65535) etConnectPort.setText(cPort.toString())
                        val summary = buildString {
                            append(if (pPort > 0) "配对端口 $pPort" else "未发现配对端口")
                            append(" · ")
                            append(if (cPort > 0) "连接端口 $cPort" else "未发现连接端口")
                        }
                        Toast.makeText(this@MainActivity, summary, Toast.LENGTH_SHORT).show()
                    }
                }.start()
            }
        }
        row.addView(btnOpenDev)
        row.addView(btnAutoDetect)

        box.addView(tvInfo)
        box.addView(etPairPort)
        box.addView(etPairCode)
        box.addView(etConnectPort)
        box.addView(row)

        AlertDialog.Builder(this)
            .setTitle("本机安全无线调试配对（仅 127.0.0.1）")
            .setView(box)
            .setPositiveButton("立即配对") { _, _ ->
                val cPort = etConnectPort.text.toString().trim().toIntOrNull() ?: 0
                CastRuntime.settings.adbConnectPort = cPort
                val pPort = etPairPort.text.toString().trim().toIntOrNull() ?: -1
                val pCode = etPairCode.text.toString().trim()
                if (pPort !in 1024..65535 || pCode.length != 6) {
                    Toast.makeText(this, "已保存连接端口；如需首次配对请填入 5 位配对端口和 6 位配对码", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                Toast.makeText(this, "正在配对本机 127.0.0.1:$pPort …", Toast.LENGTH_SHORT).show()
                Thread {
                    val (ok, msg) = CastRuntime.bgVirtualDisplay.pairWirelessDebugging(pPort, pCode)
                    if (ok) CastRuntime.settings.adbPaired = true
                    runOnUiThread {
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                        CastRuntime.notifyListeners()
                    }
                }.start()
            }
            .setNeutralButton("重置本地密钥") { _, _ ->
                Thread {
                    CastRuntime.bgVirtualDisplay.regenerateKeys()
                    CastRuntime.settings.adbPaired = false
                    runOnUiThread {
                        Toast.makeText(this, "已重新生成本机 RSA-2048 调试密钥，需重新配对", Toast.LENGTH_SHORT).show()
                        CastRuntime.notifyListeners()
                    }
                }.start()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showDlnaGuideDialog() {
        AlertDialog.Builder(this)
            .setTitle("后台流转 / DLNA 直推 / CarWith 说明")
            .setMessage(
                "1. 【后台虚拟屏流转（参考易控车机版 · 最强后台方案）】：\n" +
                    "• 通过 Android 11+ 本机无线调试（仅连 127.0.0.1，绝不开放 5555 局域网端口，启动后立刻断开 ADB）创建独立后台虚拟屏。\n" +
                    "• B站/高德/音乐在独立副屏全速运行，手机锁屏、切微信都不冻结，车机触控仅控制后台虚拟屏，不干扰手机前台！\n\n" +
                    "2. 【视频直推 (DLNA) 与 收藏切换】：\n" +
                    "• 在 B站/腾讯/爱奇艺/优酷 点 TV 图标选「${CastRuntime.settings.dlnaDeviceName}」；投屏时可在车机顶部点「★ 保存推流」命名收藏，并在右侧随时切换，手机断联也能独立续播。\n\n" +
                    "3. 【关于小米 CarWith 的真实技术结论】：\n" +
                    "• 经对 com.miui.carlink 4.x 与真机检测确认：CarWith 车机主界面受系统签名权限（START_CARLINKSERVICE）和 7 通道加密握手保护，普通第三方 App 无法直接拉起其车机桌面，仅能打开系统设置/连接引导页（且需开启小米「后台弹出界面」）。如需将任意 App 投到车机后台播放，请直接使用本软件的「后台流转(防冻结)」！"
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
            tvSecurityPin.text = "🔒 安全连接码: ${snap.accessPin}（扫码免输）"
            tvSecurityPin.setTextColor(mint)
            btnTogglePin.text = "安全锁:开"
            btnTogglePin.setTextColor(green)
        } else {
            tvSecurityPin.text = "🔓 安全连接码已关闭（免密直连）"
            tvSecurityPin.setTextColor(secondary)
            btnTogglePin.text = "安全锁:关"
            btnTogglePin.setTextColor(coral)
        }

        if (snap.bgCastActive) {
            val appLabel = snap.bgActiveAppName.ifBlank { "独立虚拟屏 #${snap.bgDisplayId}" }
            tvCastStateTitle.text = "后台流转中 · $appLabel"
            tvCastStateSub.text = "虚拟屏 ${snap.captureWidth}×${snap.captureHeight} · 切后台/锁屏不冻结 · 触控独立"
            btnToggleBgCast.text = "停止后台流转"
            btnToggleBgCast.setTextColor(coral)
            tvBgCastHint.text = "虚拟屏 #${snap.bgDisplayId} 运行中（ADB已断开 · 仅本地UID通道）"
            tvBgCastHint.setTextColor(green)
        } else {
            btnToggleBgCast.text = "后台流转(防冻结)"
            btnToggleBgCast.setTextColor(violet)
            tvBgCastHint.text = if (CastRuntime.settings.adbPaired) {
                "无线调试已配对 · 点上方「后台流转」即可后台播放/反控"
            } else {
                "后台虚拟屏（易控模式）：先点右侧配对本机 127.0.0.1 无线调试"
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
            .setTitle("极屏投屏 Live v2.5.0 · 开源声明")
            .setMessage(
                "本软件为免费开源项目，遵循 MIT License 开源协议。\n" +
                    "GitHub 仓库：https://github.com/a294503168/carlive-cast\n\n" +
                    "v2.5.0 核心特性：\n" +
                    "• 完全本地局域网运行，6位安全连接码配对 + 暴力破解限流 + DLNA SSRF防护\n" +
                    "• 安全后台虚拟屏流转（借鉴 Easycontrol_For_Car 思路，仅连本机127.0.0.1，启动即断ADB，无任意Shell接口）\n" +
                    "• DLNA 视频直推一键命名收藏与右侧随时切换，手机断联独立续播\n\n" +
                    "第三方开源组件致谢：\n" +
                    "• libadb-android (Apache-2.0) & Conscrypt (Apache-2.0)\n" +
                    "• hls.js (Apache-2.0) & ZXing Core (Apache-2.0)\n" +
                    "• AndroidX, Material Components & Kotlin Coroutines (Apache-2.0)\n" +
                    "• 后台虚拟屏架构致谢开源社区 scrcpy / Easycontrol_For_Car"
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
            ivQrCode.setImageBitmap(QrCodeGenerator.generate(selectedUrl, 320))
            return
        }
        val addr = lanList[selectedLanIdx]
        selectedUrl = "http://${addr.ip}:$port"
        val qrUrl = if (CastRuntime.settings.pinEnabled) "$selectedUrl/?pin=${CastRuntime.settings.accessPin}" else selectedUrl
        tvPrimaryUrl.text = selectedUrl
        val multiHint = if (lanList.size > 1) "（${selectedLanIdx + 1}/${lanList.size}，点「刷新/切IP」切换）" else ""
        tvPrimaryLabel.text = "${addr.label}$multiHint"
        ivQrCode.setImageBitmap(QrCodeGenerator.generate(qrUrl, 320))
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
        val installed = CarLinkLauncher.scanApps(this).filter { it.installed }
        chipGroupCarLinkApps.removeAllViews()

        if (installed.isEmpty()) {
            tvCarLinkAppsHint.text = "车联快捷拉起（暂未检测到 CarLife+/CarWith/高德等应用）"
            return
        }

        tvCarLinkAppsHint.text = "车联与导航快捷拉起（已装 ${installed.size} 个，点击启动）"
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
                    val (ok, msg) = CarLinkLauncher.launchApp(this@MainActivity, app.packageName)
                    if (!ok) {
                        Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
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
}
