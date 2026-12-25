package com.carlive.cast

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import java.io.BufferedReader
import java.io.InputStreamReader
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's shell-privileged (UID 2000) process to provide Xiaomi-Interconnectivity-style
 * independent background VirtualDisplay casting & display-targeted touch/key injection without touching
 * the phone's physical foreground screen (Display 0).
 */
class ShizukuVirtualDisplayService : IVirtualDisplayBridge.Stub() {

    private var virtualDisplay: VirtualDisplay? = null
    private var currentDisplayId: Int = -1
    private var currentWidth: Int = 720
    private var currentHeight: Int = 1280

    private fun resolveSystemContext(): Context? {
        return try {
            val atClass = Class.forName("android.app.ActivityThread")
            var currentThread = atClass.getMethod("currentActivityThread").invoke(null)
            if (currentThread == null) {
                currentThread = atClass.getMethod("systemMain").invoke(null)
            }
            atClass.getMethod("getSystemContext").invoke(currentThread) as? Context
        } catch (_: Throwable) {
            null
        }
    }

    override fun createDisplay(width: Int, height: Int, dpi: Int, surface: Surface?): Int {
        destroyDisplay()
        if (surface == null) return -1
        val safeW = (width and 0x7FFFFFFE).coerceIn(320, 2160)
        val safeH = (height and 0x7FFFFFFE).coerceIn(320, 2160)
        val safeDpi = dpi.coerceIn(140, 480)
        currentWidth = safeW
        currentHeight = safeH

        val ctx = resolveSystemContext() ?: return -1
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return -1

        // Try trusted interactive virtual display flags (Android 10 - 15)
        val flagCandidates = listOf(
            // PUBLIC | PRESENTATION | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | ROTATES_WITH_CONTENT | DESTROY_CONTENT_ON_REMOVAL | TRUSTED | OWN_DISPLAY_GROUP
            1 or 2 or 8 or 64 or 128 or 256 or 1024,
            // Fallback without PRESENTATION/DESTROY_CONTENT_ON_REMOVAL
            1 or 8 or 64 or 128 or 1024,
            // Minimal public interactive fallback
            1 or 8 or 64 or 128
        )

        for (flags in flagCandidates) {
            try {
                val vd = dm.createVirtualDisplay(
                    "CarLiveBackgroundDisplay",
                    safeW,
                    safeH,
                    safeDpi,
                    surface,
                    flags
                )
                if (vd != null && vd.display != null) {
                    virtualDisplay = vd
                    currentDisplayId = vd.display.displayId
                    return currentDisplayId
                }
            } catch (_: Throwable) {
                // Try next flag set
            }
        }
        return -1
    }

    override fun resizeDisplay(width: Int, height: Int, dpi: Int, surface: Surface?): Boolean {
        val vd = virtualDisplay ?: return false
        val safeW = (width and 0x7FFFFFFE).coerceIn(320, 2160)
        val safeH = (height and 0x7FFFFFFE).coerceIn(320, 2160)
        val safeDpi = dpi.coerceIn(140, 480)
        currentWidth = safeW
        currentHeight = safeH
        return try {
            vd.resize(safeW, safeH, safeDpi)
            if (surface != null) {
                vd.surface = surface
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    override fun getDisplayId(): Int = currentDisplayId

    override fun destroyDisplay() {
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {}
        virtualDisplay = null
        currentDisplayId = -1
    }

    override fun launchPackageOnDisplay(packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || currentDisplayId <= 0) return false
        // Resolve main launcher component for the package
        val comp = resolveLaunchComponent(pkg)
        val cmd = if (comp != null) {
            arrayOf(
                "am", "start",
                "--display", currentDisplayId.toString(),
                "--windowingMode", "1",
                "-f", "0x10200000",
                "-n", comp
            )
        } else {
            arrayOf(
                "monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1"
            )
        }
        if (runShellCommand(cmd)) return true
        // Fallback: am start without windowingMode flag on older ROMs
        if (comp != null) {
            return runShellCommand(
                arrayOf("am", "start", "--display", currentDisplayId.toString(), "-n", comp)
            )
        }
        return false
    }

    private fun resolveLaunchComponent(packageName: String): String? {
        return try {
            val proc = Runtime.getRuntime().exec(
                arrayOf("cmd", "package", "resolve-activity", "--brief", packageName)
            )
            val lines = BufferedReader(InputStreamReader(proc.inputStream)).readLines()
            proc.waitFor()
            lines.lastOrNull { it.contains("/") && !it.startsWith("priority=") }?.trim()
        } catch (_: Throwable) {
            null
        }
    }

    override fun injectTouch(action: Int, x: Float, y: Float, downTime: Long): Boolean {
        val did = currentDisplayId
        if (did <= 0) return false
        val now = SystemClock.uptimeMillis()
        val effectiveDown = if (action == MotionEvent.ACTION_DOWN || downTime <= 0L) now else downTime
        val px = x.coerceIn(0f, currentWidth.toFloat())
        val py = y.coerceIn(0f, currentHeight.toFloat())

        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_FINGER
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = px
            this.y = py
            pressure = if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) 0f else 1f
            size = 1f
        })

        val event = MotionEvent.obtain(
            effectiveDown,
            now,
            action,
            1,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            InputDevice.SOURCE_TOUCHSCREEN,
            0
        )
        return try {
            setEventDisplayId(event, did)
            injectViaInputManager(event)
        } finally {
            event.recycle()
        }
    }

    override fun injectKey(keyCode: Int): Boolean {
        val did = currentDisplayId
        if (did <= 0) return false
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(
            now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
        )
        val up = KeyEvent(
            now, now + 20, KeyEvent.ACTION_UP, keyCode, 0, 0,
            KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD
        )
        setEventDisplayId(down, did)
        setEventDisplayId(up, did)
        val ok = injectViaInputManager(down) && injectViaInputManager(up)
        if (ok) return true
        // Fallback via `input -d <displayId> keyevent`
        return runShellCommand(arrayOf("input", "-d", did.toString(), "keyevent", keyCode.toString()))
    }

    private fun setEventDisplayId(event: InputEvent, displayId: Int) {
        try {
            val m = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            m.invoke(event, displayId)
        } catch (_: Throwable) {}
    }

    private fun injectViaInputManager(event: InputEvent): Boolean {
        return try {
            val imClass = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    Class.forName("android.hardware.input.InputManagerGlobal")
                } catch (_: Throwable) {
                    InputManager::class.java
                }
            } else {
                InputManager::class.java
            }
            val instance = imClass.getMethod("getInstance").invoke(null)
            val injectMethod = imClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            // INJECT_INPUT_EVENT_MODE_ASYNC = 0
            (injectMethod.invoke(instance, event, 0) as? Boolean) ?: true
        } catch (_: Throwable) {
            false
        }
    }

    private fun runShellCommand(cmd: Array<String>): Boolean {
        return try {
            val proc = Runtime.getRuntime().exec(cmd)
            proc.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }

    override fun destroyService() {
        destroyDisplay()
        exitProcess(0)
    }
}
