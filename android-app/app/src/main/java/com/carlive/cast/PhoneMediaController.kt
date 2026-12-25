package com.carlive.cast

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent

/**
 * Controls background media playback on the phone (QQ Music, NetEase Cloud Music, Qishui Music,
 * Himalaya, Bilibili background audio, etc.) cleanly from the car browser without bringing the app
 * to the foreground.
 */
object PhoneMediaController {

    fun dispatchAction(context: Context, action: String): Boolean {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false

        return when (action.lowercase()) {
            "play_pause" -> sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "play" -> sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PLAY)
            "pause" -> sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PAUSE)
            "next" -> sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_NEXT)
            "prev" -> sendMediaKey(am, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "vol_up" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0)
                true
            }
            "vol_down" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0)
                true
            }
            "mute" -> {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0)
                true
            }
            else -> false
        }
    }

    private fun sendMediaKey(am: AudioManager, keyCode: Int): Boolean {
        return try {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now + 15, KeyEvent.ACTION_UP, keyCode, 0))
            true
        } catch (_: Throwable) {
            false
        }
    }
}
