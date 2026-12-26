package com.keychain.app

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class MediaSyncService : NotificationListenerService() {

    companion object {
        @Volatile
        private var instance: MediaSyncService? = null

        @Volatile
        var currentTrackTitle: String = "No Track"
            private set

        @Volatile
        var isConnected: Boolean = false
            private set

        fun dispatchMediaAction(cmd: String): Boolean {
            val service = instance ?: return false
            val controller = service.getPreferredController() ?: return false
            val controls = controller.transportControls
            val state = controller.playbackState?.state
            return try {
                when (cmd) {
                    "play" -> {
                        if (state == PlaybackState.STATE_PLAYING) controls.pause()
                        else controls.play()
                    }
                    "next" -> controls.skipToNext()
                    "prev" -> controls.skipToPrevious()
                    else -> return false
                }
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val sendInFlight = AtomicBoolean(false)

    @Volatile
    private var lastSentQuery = ""

    @Volatile
    private var lastSentHost = ""

    private val syncRunnable = object : Runnable {
        override fun run() {
            syncActiveMedia()
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        isConnected = true
        lastSentQuery = ""
        lastSentHost = ""
        handler.removeCallbacks(syncRunnable)
        handler.post(syncRunnable)
    }

    override fun onListenerDisconnected() {
        handler.removeCallbacks(syncRunnable)
        isConnected = false
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        handler.removeCallbacks(syncRunnable)
        isConnected = false
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun getPreferredController(): MediaController? {
        return try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val sessions = msm.getActiveSessions(ComponentName(this, MediaSyncService::class.java))
            sessions.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            } ?: sessions.firstOrNull()
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun syncActiveMedia() {
        val espIp = KeychainHttp.getSavedEspIp(this)
        if (espIp.isEmpty()) return

        val controller = getPreferredController() ?: return
        val meta = controller.metadata ?: return
        val pb = controller.playbackState

        val rawTitle = meta.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
        val title = if (rawTitle.isNullOrEmpty()) "No Track" else rawTitle
        currentTrackTitle = title

        val durSec = (meta.getLong(MediaMetadata.METADATA_KEY_DURATION) / 1000L).coerceAtLeast(1L)

        var posMs = pb?.position ?: 0L
        if (pb != null && pb.state == PlaybackState.STATE_PLAYING && pb.lastPositionUpdateTime > 0L) {
            val elapsedMs = (SystemClock.elapsedRealtime() - pb.lastPositionUpdateTime).coerceAtLeast(0L)
            val speed = if (pb.playbackSpeed > 0f) pb.playbackSpeed else 1f
            posMs += (elapsedMs * speed).toLong()
        }
        val posSec = (posMs / 1000L).coerceIn(0L, durSec)

        val encodedTitle = KeychainHttp.encodeParam(title)
        val query = "/meta?title=$encodedTitle&pos=$posSec&dur=$durSec"

        if (espIp == lastSentHost && query == lastSentQuery) return
        if (!sendInFlight.compareAndSet(false, true)) return

        thread {
            try {
                val code = KeychainHttp.sendGet(espIp, query, timeoutMs = 1500)
                if (code in 200..299) {
                    lastSentHost = espIp
                    lastSentQuery = query
                }
            } catch (_: Exception) {
                // Leave lastSent unchanged so the next tick retries automatically
            } finally {
                sendInFlight.set(false)
            }
        }
    }
}
