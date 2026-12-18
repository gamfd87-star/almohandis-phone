package com.almohands.smsforwarder

import android.content.Context
import android.provider.Settings
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

object LicenseApi {
    data class Status(
        val status: String,
        val expiresAt: String? = null,
        val remainingMs: Long = 0L
    )

    private fun deviceId(context: Context): String {
        // ANDROID_ID survives ordinary app uninstall/reinstall on the same Android
        // user and signing identity. It is converted to a UUID so the API never
        // receives the raw Android identifier.
        val androidId = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ANDROID_ID
        )
        if (!androidId.isNullOrBlank() && androidId != "9774d56d682e549c") {
            return UUID.nameUUIDFromBytes(
                "com.almohands.smsforwarder:trial-v1:$androidId".toByteArray(Charsets.UTF_8)
            ).toString()
        }

        // Fallback for unusual devices that do not expose ANDROID_ID.
        val prefs = context.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        val saved = prefs.getString("license_device_id", null)
        if (!saved.isNullOrBlank()) return saved
        val generated = UUID.randomUUID().toString()
        prefs.edit().putString("license_device_id", generated).apply()
        return generated
    }

    fun check(context: Context): Status = post(context, "/api/v1/license/check", null)

    fun startTrial(context: Context): Status = post(context, "/api/v1/license/trial/start", null)

    fun activate(context: Context, code: String): Status =
        post(context, "/api/v1/license/activate", code.trim())

    private fun post(context: Context, path: String, code: String?): Status {
        val base = BuildConfig.LICENSE_API_BASE_URL.trim().trimEnd('/')
        if (base.isBlank()) throw IOException("لم يتم إعداد خادم التراخيص بعد.")
        val payload = JSONObject().put("deviceId", deviceId(context))
        if (code != null) payload.put("code", code)

        val connection = URL(base + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 12000
            connection.readTimeout = 12000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }

            val statusCode = connection.responseCode
            val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val response = try { JSONObject(responseText) } catch (_: Exception) {
                throw IOException("استجابة خادم التراخيص غير مفهومة.")
            }
            if (statusCode !in 200..299 || !response.optBoolean("ok", false)) {
                throw IOException(response.optString("message").ifBlank { "تعذر التحقق من الترخيص." })
            }
            return Status(
                status = response.optString("status", "unknown"),
                expiresAt = response.optString("expiresAt").takeIf { it.isNotBlank() },
                remainingMs = response.optLong("remainingMs", 0L)
            )
        } finally {
            connection.disconnect()
        }
    }
}
