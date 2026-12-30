package com.carlive.cast.vdisplay

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.sun.security.x509.AlgorithmId
import android.sun.security.x509.CertificateAlgorithmId
import android.sun.security.x509.CertificateExtensions
import android.sun.security.x509.CertificateIssuerName
import android.sun.security.x509.CertificateSerialNumber
import android.sun.security.x509.CertificateSubjectName
import android.sun.security.x509.CertificateValidity
import android.sun.security.x509.CertificateVersion
import android.sun.security.x509.CertificateX509Key
import android.sun.security.x509.KeyIdentifier
import android.sun.security.x509.PrivateKeyUsageExtension
import android.sun.security.x509.SubjectKeyIdentifierExtension
import android.sun.security.x509.X500Name
import android.sun.security.x509.X509CertImpl
import android.sun.security.x509.X509CertInfo
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.File
import java.io.FileInputStream
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Localhost-Only (127.0.0.1) Android 11+ Wireless Debugging TLS Controller.
 *
 * Security hardening compared to generic ADB tools:
 * - Strictly dials 127.0.0.1 (NEVER opens adb tcpip 5555 or connects to LAN peers).
 * - RSA-2048 X.509 identity stored in app-private filesDir, regeneratable anytime.
 * - Used ONLY to bootstrap BgCastDaemon from Android's immutable base.apk, then IMMEDIATELY disconnected.
 */
class LocalAdbController(context: Context) : AbsAdbConnectionManager() {

    private val appContext = context.applicationContext
    private val privKeyFile = File(appContext.filesDir, "carlive_adb_priv.pk8")
    private val certFile = File(appContext.filesDir, "carlive_adb_cert.der")

    private var privateKey: PrivateKey
    private var certificate: Certificate
    private var deviceLabel: String = "CarLiveCast-Local"

    init {
        setApi(Build.VERSION.SDK_INT.coerceAtLeast(Build.VERSION_CODES.R))
        setHostAddress(LOOPBACK_HOST)
        setTimeout(8, TimeUnit.SECONDS)
        val (k, c) = loadOrGenerateKeyPair()
        privateKey = k
        certificate = c
    }

    override fun getPrivateKey(): PrivateKey = privateKey
    override fun getCertificate(): Certificate = certificate
    override fun getDeviceName(): String = deviceLabel

    @Synchronized
    fun regenerateIdentity() {
        try { disconnect() } catch (_: Exception) {}
        privKeyFile.delete()
        certFile.delete()
        val (k, c) = loadOrGenerateKeyPair()
        privateKey = k
        certificate = c
    }

    fun pairLoopback(pairingPort: Int, pairingCode: String): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Pair(false, "无线调试自配对需要 Android 11 及以上系统")
        }
        val cleanCode = pairingCode.trim()
        if (pairingPort !in 1024..65535) {
            return Pair(false, "配对端口无效（需在 1024 ~ 65535 之间）")
        }
        if (!cleanCode.matches(Regex("^\\d{6}$"))) {
            return Pair(false, "配对码必须为 6 位数字")
        }
        return try {
            val ok = pair(LOOPBACK_HOST, pairingPort, cleanCode)
            if (ok) Pair(true, "本机无线调试配对成功！后续可一键启动后台虚拟屏")
            else Pair(false, "配对失败，请核对配对端口与 6 位配对码是否仍有效")
        } catch (t: Throwable) {
            Pair(false, "配对失败: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /**
     * Connects strictly to 127.0.0.1 TLS ADB port (auto-discovered via NSD if connectPort == 0),
     * launches our immutable base.apk BgCastDaemon targeting socketName, and closes ADB cleanly.
     */
    fun bootstrapDaemon(connectPort: Int, apkPath: String, socketName: String): Pair<Boolean, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return Pair(false, "后台虚拟屏需要 Android 11 及以上系统")
        }
        if (!socketName.matches(Regex("^carlive_vd_[a-f0-9]{16,32}$"))) {
            return Pair(false, "非法本地通道标识")
        }
        val apkFile = File(apkPath)
        if (!apkFile.exists() || !apkPath.endsWith(".apk")) {
            return Pair(false, "无法定位应用安装路径")
        }

        val targetPort = if (connectPort in 1024..65535) {
            connectPort
        } else {
            discoverLocalServicePort("_adb-tls-connect._tcp.", 3200L)
        }
        if (targetPort !in 1024..65535) {
            return Pair(false, "未检测到本机无线调试端口，请确认已在开发者选项开启「无线调试」")
        }

        return try {
            setHostAddress(LOOPBACK_HOST)
            val connected = connect(LOOPBACK_HOST, targetPort)
            if (!connected) {
                return Pair(false, "连接本机无线调试($targetPort)失败，请先完成一次配对码配对")
            }

            // Launch BgCastDaemon detached from ADB shell stream using immutable base.apk
            val escapedApk = apkPath.replace("'", "")
            val shellCmd = "shell:nohup env CLASSPATH='$escapedApk' /system/bin/app_process /system/bin " +
                "com.carlive.cast.vdisplay.BgCastDaemon $socketName </dev/null >/dev/null 2>&1 &"
            val stream = openStream(shellCmd)
            try {
                // Brief pause so adbd forks the detached app_process before stream closes
                Thread.sleep(280L)
            } finally {
                try { stream.close() } catch (_: Exception) {}
            }
            Pair(true, "已拉起安全后台虚拟屏进程")
        } catch (t: Throwable) {
            val msg = t.message ?: t.javaClass.simpleName
            if (msg.contains("pair", ignoreCase = true) || msg.contains("auth", ignoreCase = true)) {
                Pair(false, "本机尚未完成无线调试配对，请先点「配对无线调试」输入 6 位配对码")
            } else {
                Pair(false, "启动失败: $msg")
            }
        } finally {
            // Security best practice: NEVER keep an active ADB session open after bootstrapping!
            try { disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * Discovers local Android Wireless Debugging pairing or connect port via NsdManager.
     * Strictly filters for services belonging to this device (loopback or own interface IP).
     */
    fun discoverLocalServicePort(serviceType: String, timeoutMs: Long = 2800L): Int {
        val nsd = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return -1
        val foundPort = AtomicInteger(-1)
        val latch = CountDownLatch(1)
        val localIps = com.carlive.cast.NetworkUtils.discoverLanAddresses().map { it.ip }.toSet() + setOf("127.0.0.1", "::1")

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (foundPort.get() > 0) return
                try {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            val hostIp = info.host?.hostAddress ?: ""
                            if (info.port in 1024..65535 && (hostIp in localIps || hostIp.isBlank())) {
                                if (foundPort.compareAndSet(-1, info.port)) {
                                    latch.countDown()
                                }
                            }
                        }
                    })
                } catch (_: Throwable) {}
            }
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { latch.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }

        return try {
            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            foundPort.get()
        } catch (_: Throwable) {
            -1
        } finally {
            try { nsd.stopServiceDiscovery(discoveryListener) } catch (_: Throwable) {}
        }
    }

    private fun loadOrGenerateKeyPair(): Pair<PrivateKey, Certificate> {
        try {
            if (privKeyFile.exists() && certFile.exists()) {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privKeyFile.readBytes()))
                val cf = CertificateFactory.getInstance("X.509")
                val cert = FileInputStream(certFile).use { cf.generateCertificate(it) }
                return Pair(priv, cert)
            }
        } catch (_: Throwable) {}

        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.generateKeyPair()

        val subject = X500Name("CN=$deviceLabel")
        val now = Date()
        val expiry = Date(now.time + 3650L * 24L * 3600L * 1000L) // 10 years local identity
        val exts = CertificateExtensions().apply {
            set(SubjectKeyIdentifierExtension.NAME, SubjectKeyIdentifierExtension(KeyIdentifier(pair.public).identifier))
            set(PrivateKeyUsageExtension.NAME, PrivateKeyUsageExtension(now, expiry))
        }
        val sigAlg = "SHA512withRSA"
        val info = X509CertInfo().apply {
            set(X509CertInfo.VERSION, CertificateVersion(CertificateVersion.V3))
            set(X509CertInfo.SERIAL_NUMBER, CertificateSerialNumber(SecureRandom().nextInt() and Int.MAX_VALUE))
            set(X509CertInfo.ALGORITHM_ID, CertificateAlgorithmId(AlgorithmId.get(sigAlg)))
            set(X509CertInfo.SUBJECT, CertificateSubjectName(subject))
            set(X509CertInfo.KEY, CertificateX509Key(pair.public))
            set(X509CertInfo.VALIDITY, CertificateValidity(now, expiry))
            set(X509CertInfo.ISSUER, CertificateIssuerName(subject))
            set(X509CertInfo.EXTENSIONS, exts)
        }
        val cert = X509CertImpl(info)
        cert.sign(pair.private, sigAlg)

        privKeyFile.writeBytes(pair.private.encoded)
        certFile.writeBytes(cert.encoded)
        return Pair(pair.private, cert)
    }

    companion object {
        const val LOOPBACK_HOST = "127.0.0.1"
    }
}
