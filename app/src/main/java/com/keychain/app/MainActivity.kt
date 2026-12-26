package com.keychain.app

import android.content.Context
import android.media.AudioManager
import android.media.RingtoneManager
import android.os.Bundle
import android.view.KeyEvent
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var espIpInput: EditText
    private lateinit var deskyMsgInput: EditText
    private lateinit var statusText: TextView
    private var serverSocket: ServerSocket? = null
    private var serverRunning = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }

        val phoneIpView = TextView(this).apply {
            text = "Phone IP (put in ESP32): ${getLocalIpAddress()}:8080"
            textSize = 15f
        }

        espIpInput = EditText(this).apply {
            hint = "ESP32 IP (e.g. 192.168.29.35)"
            setText("192.168.29.35")
        }

        val btnSyncClock = Button(this).apply {
            text = "Sync Clock to Keychain"
            setOnClickListener {
                val cal = Calendar.getInstance()
                val h = cal.get(Calendar.HOUR_OF_DAY)
                val m = cal.get(Calendar.MINUTE)
                val s = cal.get(Calendar.SECOND)
                sendToEsp("/clock?h=$h&m=$m&s=$s")
            }
        }

        deskyMsgInput = EditText(this).apply {
            hint = "Message for Desky"
            setText("Hello Lucky")
        }

        val btnDesky = Button(this).apply {
            text = "Send Desky Message"
            setOnClickListener {
                val msg = URLEncoder.encode(deskyMsgInput.text.toString(), "UTF-8")
                sendToEsp("/desky?state=TALKING&msg=$msg")
            }
        }

        val btnFind = Button(this).apply {
            text = "Ring Keychain (Find)"
            setOnClickListener { sendToEsp("/find") }
        }

        val btnTestTrack = Button(this).apply {
            text = "Send Test Track"
            setOnClickListener {
                val title = URLEncoder.encode("Blinding Lights", "UTF-8")
                sendToEsp("/meta?title=$title&pos=45&dur=200")
            }
        }

        statusText = TextView(this).apply {
            text = "Status: Listener running on port 8080"
            setPadding(0, 30, 0, 0)
        }

        layout.addView(phoneIpView)
        layout.addView(espIpInput)
        layout.addView(btnSyncClock)
        layout.addView(deskyMsgInput)
        layout.addView(btnDesky)
        layout.addView(btnFind)
        layout.addView(btnTestTrack)
        layout.addView(statusText)

        setContentView(layout)
        startPhoneListener()
    }

    private fun sendToEsp(path: String) {
        val ip = espIpInput.text.toString().trim()
        thread {
            try {
                val conn = URL("http://$ip$path").openConnection() as HttpURLConnection
                conn.connectTimeout = 2500
                conn.readTimeout = 2500
                val code = conn.responseCode
                conn.disconnect()
                updateStatus("Sent $path -> HTTP $code")
            } catch (e: Exception) {
                updateStatus("Error: ${e.message}")
            }
        }
    }

    private fun startPhoneListener() {
        thread {
            try {
                serverSocket = ServerSocket(8080)
                while (serverRunning) {
                    val client = serverSocket?.accept() ?: break
                    thread {
                        try {
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine() ?: ""
                            handleIncomingRequest(reqLine)
                            client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\nOK".toByteArray())
                        } catch (_: Exception) {
                        } finally {
                            client.close()
                        }
                    }
                }
            } catch (e: Exception) {
                updateStatus("Server error: ${e.message}")
            }
        }
    }

    private fun handleIncomingRequest(reqLine: String) {
        when {
            reqLine.contains("/media?cmd=play") -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                updateStatus("Keychain -> Play/Pause")
            }
            reqLine.contains("/media?cmd=next") -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT)
                updateStatus("Keychain -> Next Track")
            }
            reqLine.contains("/media?cmd=prev") -> {
                sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                updateStatus("Keychain -> Prev Track")
            }
            reqLine.contains("/find") -> {
                ringPhone()
                updateStatus("Keychain -> FIND MY PHONE!")
            }
            reqLine.contains("/desky_listen") -> {
                updateStatus("Keychain -> Desky Listen triggered")
            }
        }
    }

    private fun sendMediaKey(keyCode: Int) {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun ringPhone() {
        runOnUiThread {
            try {
                val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                val ringtone = RingtoneManager.getRingtone(applicationContext, uri)
                ringtone.play()
            } catch (_: Exception) {}
        }
    }

    private fun updateStatus(msg: String) {
        runOnUiThread { statusText.text = "Status: $msg" }
    }

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            for (intf in interfaces) {
                for (addr in intf.inetAddresses) {
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress ?: "Unknown"
                    }
                }
            }
        } catch (_: Exception) {}
        return "Unknown"
    }

    override fun onDestroy() {
        serverRunning = false
        serverSocket?.close()
        super.onDestroy()
    }
}
