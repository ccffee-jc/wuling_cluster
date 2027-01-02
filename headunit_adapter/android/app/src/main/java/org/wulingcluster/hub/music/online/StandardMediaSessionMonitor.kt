package org.wulingcluster.hub.music.online

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import org.wulingcluster.hub.ClusterHubRuntime
import org.wulingcluster.hub.ClusterPower
import org.wulingcluster.sdk.L31MusicSnapshot

/** The only standard MediaSession state the Hub uses: track metadata, position and speed. */
data class StandardMediaState(
    val packageName: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mediaId: String,
    val playbackState: Int,
    val positionMs: Long,
    val playbackSpeed: Float,
    val capturedElapsedMs: Long,
)

/**
 * Reads active third-party sessions using the user-granted NotificationListenerService
 * component. Never reads notification titles/text, never sends commands to another app.
 */
class StandardMediaSessionMonitor(
    context: Context,
    private val onState: (StandardMediaState?) -> Unit,
    private val onAccessChanged: (Boolean) -> Unit,
) {
    private val appContext = context.applicationContext
    private val component = ComponentName(appContext, StandardMediaSessionListenerService::class.java)
    private val notificationManager = appContext.getSystemService(NotificationManager::class.java)
    private val sessionManager = appContext.getSystemService(MediaSessionManager::class.java)

    @Volatile private var current: Watch? = null

    @Synchronized
    fun start() {
        if (current != null) return
        val watch = Watch()
        current = watch
        watch.refresh()
    }

    fun refreshNow() {
        current?.refresh()
    }

    @Synchronized
    fun stop() {
        val watch = current ?: return
        current = null
        watch.close()
        onState(null)
    }

    // All registrations and mutable state are confined to this run's handler. Delayed callbacks
    // from a previous run must never unregister the new listeners or publish an old session.
    private inner class Watch {
        private val thread = HandlerThread("ClusterStandardMedia").apply { start() }
        private val handler = Handler(thread.looper)
        private val sessions = LinkedHashMap<MediaSession.Token, Session>()
        private var listening = false
        private var lastAccess: Boolean? = null
        private var lastPublished: StandardMediaState? = null
        private val sessionChanges = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
            if (current === this && listening) reconcile(controllers)
        }
        private val fallback = Runnable { reconcile(null) }

        fun refresh() {
            handler.removeCallbacks(fallback)
            handler.post(fallback)
        }

        fun close() {
            handler.removeCallbacksAndMessages(null)
            handler.post {
                unregister()
                thread.quitSafely()
            }
        }

        private fun unregister() {
            if (listening) {
                runCatching { sessionManager.removeOnActiveSessionsChangedListener(sessionChanges) }
                listening = false
            }
            sessions.values.forEach { it.detach() }
            sessions.clear()
        }

        private fun updateAccess(granted: Boolean) {
            if (!granted) unregister()
            if (current !== this) return
            if (granted != lastAccess) {
                lastAccess = granted
                onAccessChanged(granted)
            }
            if (!granted) publish(null)
        }

        private fun reconcile(controllers: List<MediaController>?) {
            if (current !== this) return
            try {
                if (!notificationManager.isNotificationListenerAccessGranted(component)) {
                    updateAccess(false)
                    return
                }
                // Some head units allow reads but fail listener registration. Keep polling there.
                if (!listening) {
                    listening = runCatching {
                        sessionManager.addOnActiveSessionsChangedListener(sessionChanges, component, handler)
                    }.isSuccess
                }
                val active = controllers ?: sessionManager.getActiveSessions(component)
                updateAccess(true)
                val ordered = LinkedHashMap<MediaSession.Token, Session>()
                for (controller in active) {
                    val token = controller.sessionToken
                    val session = sessions[token] ?: Session(controller)
                    ordered[token] = session
                    session.refresh()
                }
                for ((token, session) in sessions) if (token !in ordered) session.detach()
                sessions.clear()
                sessions.putAll(ordered)
                select()
            } catch (_: SecurityException) {
                updateAccess(false)
            } catch (_: RuntimeException) {
                // A transient system service failure is retried by the fallback.
            } finally {
                if (current === this) {
                    handler.removeCallbacks(fallback)
                    val degraded = lastAccess == true && (!listening || sessions.values.any { !it.registered })
                    handler.postDelayed(fallback, if (degraded) RETRY_MS else FALLBACK_MS)
                }
            }
        }

        private inner class Session(private val controller: MediaController) : MediaController.Callback() {
            var registered = false
                private set
            var candidate: StandardSessionCandidate? = null
                private set
            private var playback: PlaybackState? = null
            private var capturedMs = 0L

            private fun attached() =
                current === this@Watch && sessions[controller.sessionToken] === this

            fun refresh() {
                if (!registered) registered = runCatching { controller.registerCallback(this, handler) }.isSuccess
                val metadata = runCatching { controller.metadata }.getOrNull()
                updateMetadata(metadata)
                updatePlayback(runCatching { controller.playbackState }.getOrNull())
            }

            fun detach() {
                if (registered) runCatching { controller.unregisterCallback(this) }
                registered = false
            }

            override fun onSessionDestroyed() {
                if (!attached()) return
                sessions.remove(controller.sessionToken)
                detach()
                select()
            }

            override fun onMetadataChanged(metadata: MediaMetadata?) {
                if (!attached()) return
                updateMetadata(metadata)
                select()
            }

            override fun onPlaybackStateChanged(state: PlaybackState?) {
                if (!attached()) return
                updatePlayback(state)
                select()
            }

            private fun updateMetadata(metadata: MediaMetadata?) {
                val next = metadata?.let { parseMetadata(it, controller.packageName.orEmpty(), playback?.state) }
                if (candidate != next) {
                    val now = SystemClock.elapsedRealtime()
                    capturedMs = playback?.lastPositionUpdateTime?.takeIf { it in 1..now } ?: now
                    candidate = next
                }
            }

            private fun updatePlayback(next: PlaybackState?) {
                val state = next?.state ?: PlaybackState.STATE_NONE
                val previous = playback
                val now = SystemClock.elapsedRealtime()
                // Keep the original position anchor across polls. Replacing it with "now" every
                // time a player returns the same position makes lyrics jump backwards.
                capturedMs = next?.lastPositionUpdateTime?.takeIf { it in 1..now }
                    ?: capturedMs.takeIf {
                        it > 0L && next != null && previous?.state == state && previous.position == next.position &&
                            previous.playbackSpeed == next.playbackSpeed
                    } ?: now
                playback = next
                candidate?.let { if (it.playbackState != state) candidate = it.copy(playbackState = state) }
            }

            fun snapshot(best: StandardSessionCandidate): StandardMediaState {
                val rawSpeed = playback?.playbackSpeed ?: 1f
                return StandardMediaState(
                    packageName = best.packageName,
                    title = best.title,
                    artist = best.artist,
                    album = best.album,
                    durationMs = best.durationMs,
                    mediaId = best.mediaId,
                    playbackState = if (best.playbackState == PlaybackState.STATE_PAUSED)
                        L31MusicSnapshot.PLAYBACK_PAUSED else L31MusicSnapshot.PLAYBACK_PLAYING,
                    positionMs = playback?.position?.coerceAtLeast(0L) ?: 0L,
                    playbackSpeed = if (rawSpeed.isFinite() && rawSpeed > 0f) rawSpeed.coerceIn(0.25f, 3f) else 1f,
                    capturedElapsedMs = capturedMs.takeIf { it > 0L } ?: SystemClock.elapsedRealtime(),
                )
            }
        }

        private fun select() {
            val best = StandardSessionSelector.choose(sessions.values.mapNotNull { it.candidate })
            // Distinct sessions may have identical titles, media IDs and package names.
            val session = if (best == null) null else sessions.values.first { it.candidate === best }
            publish(if (session == null || best == null) null else session.snapshot(best))
        }

        private fun publish(next: StandardMediaState?) {
            if (current !== this || sameMediaPlayback(lastPublished, next)) return
            lastPublished = next
            onState(next)
        }
    }

    private fun parseMetadata(metadata: MediaMetadata, pkg: String, state: Int?): StandardSessionCandidate? {
        val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE)?.trim().orEmpty()
            .ifEmpty { metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)?.trim().orEmpty() }
        if (title.isEmpty()) return null
        return StandardSessionCandidate(
            packageName = pkg,
            title = title.take(160),
            artist = (metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)).orEmpty().trim().take(120),
            album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty().trim().take(120),
            durationMs = metadata.getLong(MediaMetadata.METADATA_KEY_DURATION).coerceAtLeast(0L),
            mediaId = metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty().take(256),
            playbackState = state ?: PlaybackState.STATE_NONE,
        )
    }

    companion object {
        private const val FALLBACK_MS = 15_000L
        private const val RETRY_MS = 5_000L
    }
}

/**
 * System-bound permission gateway. The service does not post notifications or inspect their
 * content; it only lets MediaSessionManager return ordinary third-party active sessions.
 */
class StandardMediaSessionListenerService : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        ClusterHubRuntime.onStandardMediaAccessChanged()
        ClusterPower.onNotificationListenerConnected(applicationContext)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        ClusterHubRuntime.onStandardMediaAccessChanged()
    }
}
