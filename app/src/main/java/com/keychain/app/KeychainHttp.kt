package com.keychain.app

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

internal object KeychainHttp {
    const val PREFS_NAME = "keychain_prefs"
    const val KEY_ESP_IP = "esp_ip"
    const val DEFAULT_ESP_IP = "192.168.29.35"

    fun normalizeHost(raw: String): String {
        return raw.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .trimEnd('/')
    }

    fun encodeParam(value: String): String {
        return URLEncoder.encode(value, "UTF-8").replace("+", "%20")
    }

    fun getSavedEspIp(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_ESP_IP, DEFAULT_ESP_IP) ?: DEFAULT_ESP_IP
        return normalizeHost(raw)
    }

    fun saveEspIp(context: Context, rawIp: String): String {
        val normalized = normalizeHost(rawIp)
        if (normalized.isNotEmpty()) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_ESP_IP, normalized)
                .apply()
        }
        return normalized
    }

    fun sendGet(host: String, path: String, timeoutMs: Int = 2500): Int {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL("http://$host$path").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            stream?.use { it.readBytes() }
            code
        } finally {
            conn?.disconnect()
        }
    }
}
