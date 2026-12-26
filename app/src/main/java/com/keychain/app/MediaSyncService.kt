package com.keychain.app

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

class MediaSyncService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())
    private var lastSent = ""

    private val syncRunnable = object : Runnable {
        override fun run() {
            syncActiveMedia()
            handler.postDelayed(this, 1000) // Update OLED every 1 second
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        handler.post(syncRunnable)
    }

    override fun onListenerDisconnected() {
        handler.removeCallbacks(syncRunnable)
        super.onListenerDisconnected()
    }

    private fun syncActiveMedia() {
        val prefs = getSharedPreferences("keychain_prefs", Context.MODE_PRIVATE)
        val espIp = prefs.getString("esp_ip", "192.168.29.35")?.trim() ?: return
        if (espIp.isEmpty()) return

        try {
            val msm = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val sessions = msm.getActiveSessions(ComponentName(this, MediaSyncService::class.java))
            val controller = sessions.firstOrNull {
                it.playbackState?.state == PlaybackState.STATE_PLAYING
            } ?: sessions.firstOrNull() ?: return

            val meta = controller.metadata ?: return
            val title = meta.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "No Track"
            val durSec = (meta.getLong(MediaMetadata.METADATA_KEY_DURATION) / 1000L).coerceAtLeast(1L)
            val posSec = ((controller.playbackState?.position ?: 0L) / 1000L).coerceIn(0L, durSec)

            val encodedTitle = URLEncoder.encode(title, "UTF-8")
            val query = "/meta?title=$encodedTitle&pos=$posSec&dur=$durSec"
            if (query == lastSent) return
            lastSent = query

            thread {
                try {
                    val conn = URL("http://$espIp$query").openConnection() as HttpURLConnection
                    conn.connectTimeout = 1500
                    conn.readTimeout = 1500
                    conn.responseCode
                    conn.disconnect()
                } catch (_: Exception) {}
            }
        } catch (_: SecurityException) {
            // Notification access not granted yet
        }
    }
}
