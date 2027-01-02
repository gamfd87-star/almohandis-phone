package com.almohands.smsforwarder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

object SupportApi {
    private fun clientKey(context: Context): String {
        val prefs = context.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        val saved = prefs.getString("support_client_key", null)
        if (!saved.isNullOrBlank()) return saved
        val generated = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        prefs.edit().putString("support_client_key", generated).apply()
        return generated
    }

    private fun call(context: Context, path: String, body: JSONObject? = null): JSONObject {
        val base = BuildConfig.LICENSE_API_BASE_URL.trim().trimEnd('/')
        if (base.isBlank()) throw IOException("لم يتم إعداد خادم الدعم.")
        val connection = URL(base + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = if (body == null) "GET" else "POST"
            connection.connectTimeout = 12000
            connection.readTimeout = 12000
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val result = try { JSONObject(raw) } catch (_: Exception) { throw IOException("استجابة خادم الدعم غير مفهومة.") }
            if (code !in 200..299 || !result.optBoolean("ok", false)) {
                throw IOException(result.optString("message", "تعذر الاتصال بالدعم"))
            }
            return result
        } finally {
            connection.disconnect()
        }
    }

    fun faq(context: Context): JSONArray =
        call(context, "/api/support/faq").optJSONArray("faq") ?: JSONArray()

    fun create(context: Context, subject: String, message: String): String {
        val body = JSONObject()
            .put("clientKey", clientKey(context))
            .put("subject", subject)
            .put("message", message)
            .put("deviceLabel", android.os.Build.MODEL)
        return call(context, "/api/support/tickets", body).optString("ticketId")
    }

    fun list(context: Context): JSONArray =
        call(context, "/api/support/tickets/list", JSONObject().put("clientKey", clientKey(context)))
            .optJSONArray("tickets") ?: JSONArray()
}
