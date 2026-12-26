package com.keychain.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private companion object {
        const val PREFS_NAME = "keychain_prefs"
        const val KEY_ESP_IP = "esp_ip"
        const val DEFAULT_ESP_IP = "192.168.29.35"
        const val SERVER_PORT = 8080
    }

    private lateinit var phoneIpView: TextView
    private lateinit var espIpInput: EditText
    private lateinit var deskyMsgInput: EditText
    private lateinit var statusText: TextView

    private var serverSocket: ServerSocket? = null
    @Volatile
    private var serverRunning = true
    private var activeRingtone: Ringtone? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedIp = prefs.getString(KEY_ESP_IP, DEFAULT_ESP_IP) ?: DEFAULT_ESP_IP

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }

        phoneIpView = TextView(this).apply {
            text = "Phone IP (put in ESP32): ${getLocalIpAddress()}:$SERVER_PORT"
            textSize = 15f
        }

        espIpInput = EditText(this).apply {
            hint = "ESP32 IP (e.g. $DEFAULT_ESP_IP)"
            setSingleLine(true)
            setText(savedIp)
        }

        val btnMusicPerm = Button(this).apply {
            text = "Enable Auto Music Sync Permission"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        val btnSyncClock = Button(this).apply {
            text = "Sync Clock & Date to Keychain"
            setOnClickListener {
                val cal = Calendar.getInstance()
                val h = cal.get(Calendar.HOUR_OF_DAY)
                val m = cal.get(Calendar.MINUTE)
                val s = cal.get(Calendar.SECOND)
                val d = cal.get(Calendar.DAY_OF_MONTH)
                val mo = cal.get(Calendar.MONTH) + 1
                val y = cal.get(Calendar.YEAR)
                sendToEsp("/clock?h=$h&m=$m&s=$s&d=$d&mo=$mo&y=$y")
            }
        }

        deskyMsgInput = EditText(this).apply {
            hint = "Message for Desky"
            setSingleLine(true)
            setText("Hello Lucky")
        }

        val btnDesky = Button(this).apply {
            text = "Send Desky Message"
            setOnClickListener {
                val msg = encodeParam(deskyMsgInput.text.toString())
                sendToEsp("/desky?state=TALKING&msg=$msg")
            }
        }

        val btnFind = Button(this).apply {
            text = "Ring Keychain (Find)"
            setOnClickListener { sendToEsp("/find") }
        }

        val btnStopRing = Button(this).apply {
            text = "Stop Phone Ring"
            setOnClickListener { stopRingtone() }
        }

        val btnTestTrack = Button(this).apply {
            text = "Send Test Track"
            setOnClickListener {
                val title = encodeParam("Blinding Lights")
                sendToEsp("/meta?title=$title&pos=45&dur=200")
            }
        }

        statusText = TextView(this).apply {
            text = "Status: Listener running on port $SERVER_PORT"
            setPadding(0, 30, 0, 0)
        }

        layout.addView(phoneIpView)
        layout.addView(espIpInput)
        layout.addView(btnMusicPerm)
        layout.addView(btnSyncClock)
        layout.addView(deskyMsgInput)
        layout.addView(btnDesky)
        layout.addView(btnFind)
        layout.addView(btnStopRing)
        layout.addView(btnTestTrack)
        layout.addView(statusText)

        setContentView(ScrollView(this).apply { addView(layout) })
        startPhoneListener()
    }

    override fun onResume() {
        super.onResume()
        phoneIpView.text = "Phone IP (put in ESP32): ${getLocalIpAddress()}:$SERVER_PORT"
    }

    private fun encodeParam(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    private fun normalizeHost(raw: String): String {
        return raw.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
    }

    private fun sendToEsp(path: String) {
        val ip = normalizeHost(espIpInput.text.toString())
        if (ip.isEmpty()) {
            updateStatus("Error: Please enter the ESP32 IP address")
            return
        }

        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_ESP_IP, ip)
            .apply()

        thread {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("http://$ip$path").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                stream?.use { it.readBytes() }
                updateStatus("Sent $path -> HTTP $code")
            } catch (e: Exception) {
                updateStatus("Error: ${e.message ?: "Request failed"}")
            } finally {
                conn?.disconnect()
            }
        }
    }

    private fun startPhoneListener() {
        thread {
            try {
                val socket = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(SERVER_PORT))
                }
                serverSocket = socket
                while (serverRunning) {
                    val client = try {
                        socket.accept()
                    } catch (e: Exception) {
                        if (!serverRunning) break
                        throw e
                    }
                    thread {
                        try {
                            client.soTimeout = 3000
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine() ?: ""
                            handleIncomingRequest(reqLine)
                            val response = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: text/plain\r\n" +
                                "Content-Length: 2\r\n" +
                                "Connection: close\r\n\r\nOK"
                            client.getOutputStream().apply {
                                write(response.toByteArray(Charsets.UTF_8))
                                flush()
                            }
                        } catch (_: Exception) {
                        } finally {
                            try {
                                client.close()
                            } catch (_: Exception) {}
                        }
                    }
                }
            } catch (e: Exception) {
                if (serverRunning) {
                    updateStatus("Server error: ${e.message ?: "Unknown error"}")
                }
            }
        }
    }

    private fun handleIncomingRequest(reqLine: String) {
        val target = reqLine.split(" ").getOrNull(1) ?: return
        when {
            target.startsWith("/media?cmd=play") -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                updateStatus("Keychain -> Play/Pause")
            }
            target.startsWith("/media?cmd=next") -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                updateStatus("Keychain -> Next Track")
            }
            target.startsWith("/media?cmd=prev") -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                updateStatus("Keychain -> Prev Track")
            }
            target.startsWith("/find") -> {
                ringPhone()
                updateStatus("Keychain -> FIND MY PHONE!")
            }
            target.startsWith("/desky_listen") -> {
                updateStatus("Keychain -> Desky Listen triggered")
            }
        }
    }

    private fun sendMediaKey(keyCode: Int) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    private fun ringPhone() {
        runOnUiThread {
            try {
                activeRingtone?.stop()
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: return@runOnUiThread
                val ringtone = RingtoneManager.getRingtone(applicationContext, uri) ?: return@runOnUiThread
                activeRingtone = ringtone
                ringtone.play()
            } catch (_: Exception) {}
        }
    }

    private fun stopRingtone() {
        runOnUiThread {
            try {
                activeRingtone?.stop()
                activeRingtone = null
                updateStatus("Ringtone stopped")
            } catch (_: Exception) {}
        }
    }

    private fun updateStatus(msg: String) {
        runOnUiThread {
            if (!isDestroyed) {
                statusText.text = "Status: $msg"
            }
        }
    }

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList() ?: return "Unknown"
            val candidates = mutableListOf<Pair<Int, String>>()
            for (intf in interfaces) {
                if (!intf.isUp || intf.isLoopback || intf.isVirtual) continue
                val name = intf.name.lowercase()
                for (addr in intf.inetAddresses) {
                    if (addr.isLoopbackAddress || addr !is Inet4Address) continue
                    val host = addr.hostAddress ?: continue
                    val priority = when {
                        name.startsWith("wlan") || name.startsWith("ap") -> 0
                        addr.isSiteLocalAddress -> 1
                        else -> 2
                    }
                    candidates.add(priority to host)
                }
            }
            return candidates.minByOrNull { it.first }?.second ?: "Unknown"
        } catch (_: Exception) {}
        return "Unknown"
    }

    override fun onDestroy() {
        serverRunning = false
        try {
            activeRingtone?.stop()
            activeRingtone = null
        } catch (_: Exception) {}
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        super.onDestroy()
    }
}
