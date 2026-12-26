package com.keychain.app

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.KeyEvent
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private companion object {
        const val SERVER_PORT = 8080
        val DESKY_JOKES = listOf(
            "Why 6 scared 7? 789!",
            "ESP32? More like BEST!",
            "I byte, never bark!",
            "No bugs, just feats!"
        )
    }

    private lateinit var phoneIpView: TextView
    private lateinit var syncStatusView: TextView
    private lateinit var espIpInput: EditText
    private lateinit var deskyMsgInput: EditText
    private lateinit var statusText: TextView

    private var serverSocket: ServerSocket? = null
    @Volatile
    private var serverRunning = true
    private var activeRingtone: Ringtone? = null
    private var jokeIndex = 0

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                handleDeskyPrompt(spoken)
            } else {
                sendDeskyState("IDLE", "No speech heard")
            }
        } else {
            sendDeskyState("IDLE", "Hi! Ask me")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val savedIp = KeychainHttp.getSavedEspIp(this)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }

        phoneIpView = TextView(this).apply {
            text = "Phone IP (put in ESP32): ${getLocalIpAddress()}:$SERVER_PORT"
            textSize = 15f
        }

        syncStatusView = TextView(this).apply {
            textSize = 14f
            setPadding(0, 8, 0, 12)
        }

        espIpInput = EditText(this).apply {
            hint = "ESP32 IP (e.g. ${KeychainHttp.DEFAULT_ESP_IP})"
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
            setOnClickListener { syncClockToEsp() }
        }

        deskyMsgInput = EditText(this).apply {
            hint = "Message for Desky"
            setSingleLine(true)
            setText("Hello Lucky")
        }

        val btnDesky = Button(this).apply {
            text = "Send Desky Message"
            setOnClickListener {
                val raw = deskyMsgInput.text.toString().trim()
                val msg = if (raw.isEmpty()) "Hello Lucky" else raw
                sendDeskyState("TALKING", msg)
            }
        }

        val btnDeskyVoice = Button(this).apply {
            text = "Ask Desky (Voice)"
            setOnClickListener { launchDeskyVoice() }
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
                val title = KeychainHttp.encodeParam("Blinding Lights")
                sendToEsp("/meta?title=$title&pos=45&dur=200")
            }
        }

        statusText = TextView(this).apply {
            text = "Status: Listener running on port $SERVER_PORT"
            setPadding(0, 30, 0, 0)
        }

        layout.addView(phoneIpView)
        layout.addView(syncStatusView)
        layout.addView(espIpInput)
        layout.addView(btnMusicPerm)
        layout.addView(btnSyncClock)
        layout.addView(deskyMsgInput)
        layout.addView(btnDesky)
        layout.addView(btnDeskyVoice)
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
        val enabled = isMusicSyncEnabled()
        syncStatusView.text = if (enabled) {
            "Auto Music Sync: ON (${MediaSyncService.currentTrackTitle})"
        } else {
            "Auto Music Sync: OFF (tap button below)"
        }
    }

    override fun onPause() {
        KeychainHttp.saveEspIp(this, espIpInput.text.toString())
        super.onPause()
    }

    private fun isMusicSyncEnabled(): Boolean {
        val enabledListeners = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val serviceName = ComponentName(this, MediaSyncService::class.java).flattenToString()
        return enabledListeners.contains(serviceName)
    }

    private fun syncClockToEsp() {
        val cal = Calendar.getInstance()
        val h = cal.get(Calendar.HOUR_OF_DAY)
        val m = cal.get(Calendar.MINUTE)
        val s = cal.get(Calendar.SECOND)
        val d = cal.get(Calendar.DAY_OF_MONTH)
        val mo = cal.get(Calendar.MONTH) + 1
        val y = cal.get(Calendar.YEAR)
        sendToEsp("/clock?h=$h&m=$m&s=$s&d=$d&mo=$mo&y=$y")
    }

    private fun sendDeskyState(state: String, msg: String) {
        val clean = msg.replace(Regex("\\s+"), " ").trim().take(21)
        val encoded = KeychainHttp.encodeParam(clean)
        sendToEsp("/desky?state=$state&msg=$encoded")
    }

    private fun launchDeskyVoice() {
        sendDeskyState("LISTENING", "Listening...")
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            try {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                    )
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Talk to Desky")
                }
                speechLauncher.launch(intent)
            } catch (_: Exception) {
                sendDeskyState("TALKING", "Mic unavailable")
                updateStatus("Voice recognizer unavailable on this device")
            }
        }
    }

    private fun handleDeskyPrompt(spoken: String) {
        val lower = spoken.lowercase(Locale.US)
        val ip = KeychainHttp.saveEspIp(this, espIpInput.text.toString())
        val reply = when {
            "time" in lower -> SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Calendar.getInstance().time)
            "date" in lower || "day" in lower -> SimpleDateFormat("EEE dd MMM", Locale.getDefault()).format(Calendar.getInstance().time)
            "sync" in lower || "clock" in lower -> {
                syncClockToEsp()
                "Clock synced!"
            }
            "next" in lower || "skip" in lower -> {
                triggerMediaCommand("next")
                "Next track!"
            }
            "prev" in lower || "previous" in lower || "back" in lower -> {
                triggerMediaCommand("prev")
                "Previous track!"
            }
            "play" in lower || "pause" in lower || "stop music" in lower -> {
                triggerMediaCommand("play")
                "Toggled music!"
            }
            "song" in lower || "track" in lower || "playing" in lower -> {
                MediaSyncService.currentTrackTitle.take(21)
            }
            "find" in lower || "ring" in lower -> {
                sendToEsp("/find")
                "Ringing keychain!"
            }
            "joke" in lower -> {
                val joke = DESKY_JOKES[jokeIndex % DESKY_JOKES.size]
                jokeIndex++
                joke
            }
            "hello" in lower || "hi" in lower || "hey" in lower -> "Hi Lucky!"
            "who are you" in lower || "name" in lower -> "I am Desky!"
            else -> spoken.take(21)
        }

        updateStatus("Desky heard \"$spoken\" -> \"$reply\"")
        if (ip.isEmpty()) {
            updateStatus("Error: Please enter the ESP32 IP address")
            return
        }

        thread {
            try {
                KeychainHttp.sendGet(ip, "/desky?state=THINKING&msg=${KeychainHttp.encodeParam("Thinking...")}")
                Thread.sleep(250)
            } catch (_: Exception) {}
            try {
                val cleanReply = reply.replace(Regex("\\s+"), " ").trim().take(21)
                KeychainHttp.sendGet(ip, "/desky?state=TALKING&msg=${KeychainHttp.encodeParam(cleanReply)}")
            } catch (e: Exception) {
                updateStatus("Error: ${e.message ?: "Desky send failed"}")
            }
        }
    }

    private fun triggerMediaCommand(cmd: String) {
        if (MediaSyncService.dispatchMediaAction(cmd)) return
        val keyCode = when (cmd) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "prev" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return
        }
        sendMediaKey(keyCode)
    }

    private fun sendToEsp(path: String) {
        val ip = KeychainHttp.saveEspIp(this, espIpInput.text.toString())
        if (ip.isEmpty()) {
            updateStatus("Error: Please enter the ESP32 IP address")
            return
        }

        thread {
            try {
                val code = KeychainHttp.sendGet(ip, path)
                updateStatus("Sent $path -> HTTP $code")
            } catch (e: Exception) {
                updateStatus("Error: ${e.message ?: "Request failed"}")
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
                triggerMediaCommand("play")
                updateStatus("Keychain -> Play/Pause")
            }
            target.startsWith("/media?cmd=next") -> {
                triggerMediaCommand("next")
                updateStatus("Keychain -> Next Track")
            }
            target.startsWith("/media?cmd=prev") -> {
                triggerMediaCommand("prev")
                updateStatus("Keychain -> Prev Track")
            }
            target.startsWith("/find") -> {
                ringPhone()
                updateStatus("Keychain -> FIND MY PHONE!")
            }
            target.startsWith("/desky_listen") -> {
                updateStatus("Keychain -> Desky Listen triggered")
                launchDeskyVoice()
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
                val name = intf.name.lowercase(Locale.US)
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
