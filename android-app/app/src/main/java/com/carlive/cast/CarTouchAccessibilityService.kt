package com.carlive.cast

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

class CarTouchAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        CastRuntime.notifyTouchControlStateChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not reading screen content; only performing user-initiated car touch gestures.
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) {
            instance = null
            CastRuntime.notifyTouchControlStateChanged()
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
            CastRuntime.notifyTouchControlStateChanged()
        }
        super.onDestroy()
    }

    private fun getScreenDimensions(): Pair<Float, Float> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            return Pair(b.width().toFloat().coerceAtLeast(1f), b.height().toFloat().coerceAtLeast(1f))
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        return Pair(dm.widthPixels.toFloat().coerceAtLeast(1f), dm.heightPixels.toFloat().coerceAtLeast(1f))
    }

    fun performTap(nx: Float, ny: Float, durationMs: Long = 55L): Boolean {
        val (w, h) = getScreenDimensions()
        val px = (nx.coerceIn(0f, 1f) * w).coerceIn(1f, w - 1f)
        val py = (ny.coerceIn(0f, 1f) * h).coerceIn(1f, h - 1f)
        val dur = durationMs.coerceIn(30L, 1800L)

        val path = Path().apply { moveTo(px, py) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, dur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        mainHandler.post {
            try {
                dispatchGesture(gesture, null, null)
            } catch (_: Exception) {}
        }
        return true
    }

    fun performSwipe(points: List<Pair<Float, Float>>, durationMs: Long = 220L): Boolean {
        if (points.size < 2) return false
        val (w, h) = getScreenDimensions()
        val path = Path()
        points.forEachIndexed { idx, (nx, ny) ->
            val px = (nx.coerceIn(0f, 1f) * w).coerceIn(1f, w - 1f)
            val py = (ny.coerceIn(0f, 1f) * h).coerceIn(1f, h - 1f)
            if (idx == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        val dur = durationMs.coerceIn(50L, 1800L)
        val stroke = GestureDescription.StrokeDescription(path, 0L, dur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        mainHandler.post {
            try {
                dispatchGesture(gesture, null, null)
            } catch (_: Exception) {}
        }
        return true
    }

    fun performNavKey(key: String): Boolean {
        val action = when (key.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            else -> return false
        }
        mainHandler.post {
            try {
                performGlobalAction(action)
            } catch (_: Exception) {}
        }
        return true
    }

    companion object {
        @Volatile
        var instance: CarTouchAccessibilityService? = null
            private set

        val isEnabled: Boolean
            get() = instance != null
    }
}
