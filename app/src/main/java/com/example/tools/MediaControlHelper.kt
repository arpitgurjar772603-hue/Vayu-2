package com.example.tools

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.view.KeyEvent
import com.example.features.MessageNotificationListener

data class NowPlayingInfo(
    val packageName: String,
    val title: String,
    val artist: String,
    val isPlaying: Boolean
)

/**
 * Direct MediaSession & AudioManager media controls (play, pause, toggle, next, prev, now playing)
 * so Vayu controls Spotify, YouTube Music, etc. without tapping UI buttons.
 */
object MediaControlHelper {

    fun sendMediaKey(context: Context, command: String): Pair<Boolean, String> {
        val keyCode = when (command.trim().lowercase()) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "toggle", "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return false to "Unknown media command: $command"
        }
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return false to "AudioManager unavailable"
        return runCatching {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
            true to "Media $command sent"
        }.getOrElse { false to "Media control failed: ${it.message}" }
    }

    fun getNowPlaying(context: Context): NowPlayingInfo? {
        val msm = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return null
        val cn = ComponentName(context, MessageNotificationListener::class.java)
        val controllers = runCatching { msm.getActiveSessions(cn) }.getOrDefault(emptyList())
        val active = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull() ?: return null
        val md = active.metadata
        return NowPlayingInfo(
            packageName = active.packageName,
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty(),
            artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            isPlaying = active.playbackState?.state == PlaybackState.STATE_PLAYING
        )
    }
}
