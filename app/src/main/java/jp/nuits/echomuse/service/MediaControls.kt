package jp.nuits.echomuse.service

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject

// Android grants session access to enabled notification listeners. No notification callbacks are needed.
class MediaAccessService : NotificationListenerService()

internal object MediaControls {
    val descriptions = mapOf(
        "media.play" to "Play or resume the active Android media player.",
        "media.pause" to "Pause the active Android media player.",
        "media.next" to "Skip to the next track in the active player.",
        "media.previous" to "Skip to the previous track in the active player.",
        "media.now_playing" to "Get playback state, track title and artist from the active player when available.",
    )

    fun hasAccess(context: Context): Boolean =
        context.getSystemService(NotificationManager::class.java)
            ?.isNotificationListenerAccessGranted(ComponentName(context, MediaAccessService::class.java)) == true

    fun execute(context: Context, name: String): JSONObject {
        val manager = context.getSystemService(MediaSessionManager::class.java)
            ?: throw CommandFailure("unavailable", "media service unavailable")
        val controller = try {
            manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java)).firstOrNull()
        } catch (_: SecurityException) {
            throw CommandFailure(CommandPermissions.REQUIRED, "Allow notification access for Echo Muse in Android Settings")
        } ?: throw CommandFailure("no_active_media_session", "no active media session")
        val state = controller.playbackState
        val payload = JSONObject().put("package", controller.packageName)
        if (name == "media.now_playing") {
            val metadata = controller.metadata
            val status = when (state?.state) {
                PlaybackState.STATE_PLAYING -> "playing"
                PlaybackState.STATE_PAUSED -> "paused"
                PlaybackState.STATE_STOPPED -> "stopped"
                PlaybackState.STATE_BUFFERING -> "buffering"
                PlaybackState.STATE_ERROR -> "error"
                else -> "unknown"
            }
            return payload.put("state", status)
                .put("title", metadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
                .put("artist", metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST))
        }
        if (state == null) throw CommandFailure("unavailable", "playback state unavailable")
        if ((name == "media.play" && state.state == PlaybackState.STATE_PLAYING) ||
            (name == "media.pause" && state.state == PlaybackState.STATE_PAUSED)
        ) return payload.put("result", "already in requested state")
        val action = when (name) {
            "media.play" -> PlaybackState.ACTION_PLAY
            "media.pause" -> PlaybackState.ACTION_PAUSE
            "media.next" -> PlaybackState.ACTION_SKIP_TO_NEXT
            "media.previous" -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
            else -> throw CommandFailure("unsupported", "unknown media command")
        }
        if (state.actions and action == 0L) throw CommandFailure("unsupported", "player does not support $name")
        val controls = controller.transportControls
        when (action) {
            PlaybackState.ACTION_PLAY -> controls.play()
            PlaybackState.ACTION_PAUSE -> controls.pause()
            PlaybackState.ACTION_SKIP_TO_NEXT -> controls.skipToNext()
            PlaybackState.ACTION_SKIP_TO_PREVIOUS -> controls.skipToPrevious()
        }
        return payload.put("result", "sent")
    }

    /**
     * Ducking for video (1.0): pause a playing video session instead of
     * lowering its volume. Returns the paused package, or null when there
     * is no playing video session or notification access is not granted
     * (caller then falls back to volume ducking).
     */
    fun pauseVideoIfPlaying(context: Context): String? {
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
        val sessions = try {
            manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
        } catch (_: SecurityException) {
            return null
        }
        val controller = sessions.firstOrNull {
            isVideoPackage(it.packageName) &&
                it.playbackState?.state == PlaybackState.STATE_PLAYING &&
                (it.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PAUSE != 0L
        } ?: return null
        return try {
            controller.transportControls.pause()
            controller.packageName
        } catch (_: Exception) {
            null
        }
    }

    /** Resume a video session paused by [pauseVideoIfPlaying]. */
    fun resumeVideo(context: Context, packageName: String): Boolean {
        val manager = context.getSystemService(MediaSessionManager::class.java) ?: return false
        val sessions = try {
            manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
        } catch (_: SecurityException) {
            return false
        }
        val controller = sessions.firstOrNull {
            it.packageName == packageName &&
                it.playbackState?.state == PlaybackState.STATE_PAUSED &&
                (it.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY != 0L
        } ?: return false
        return try {
            controller.transportControls.play()
            true
        } catch (_: Exception) {
            false
        }
    }
}
