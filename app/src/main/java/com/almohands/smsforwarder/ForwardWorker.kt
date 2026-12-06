package com.almohands.smsforwarder

import android.content.Context
import android.telephony.SmsManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ForwardWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        val sender = inputData.getString("sender").orEmpty()
        val body = inputData.getString("body").orEmpty()
        if (body.isBlank()) return Result.success()

        try {
            val phone = prefs.getString("phone", "").orEmpty()
            if (phone.isNotBlank()) {
                @Suppress("DEPRECATION")
                SmsManager.getDefault().sendTextMessage(phone, null, "من: $sender\n$body", null, null)
            }

            val token = prefs.getString("telegram_token", "").orEmpty()
            val chat = prefs.getString("telegram_chat", "").orEmpty()
            if (token.isNotBlank() && chat.isNotBlank()) {
                postForm("https://api.telegram.org/bot$token/sendMessage",
                    mapOf("chat_id" to chat, "text" to "من: $sender\n$body"))
            }

            val api = prefs.getString("api_url", "").orEmpty()
            if (api.isNotBlank()) {
                if (!api.startsWith("https://")) return Result.failure()
                postForm(api, mapOf("sender" to sender, "message" to body,
                    "received_at" to inputData.getLong("timestamp", 0L).toString()))
            }
            return Result.success()
        } catch (_: Exception) {
            return Result.retry()
        }
    }

    private fun postForm(endpoint: String, fields: Map<String, String>) {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection)
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            val payload = fields.entries.joinToString("&") {
                URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
            }
            conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
        } finally {
            conn.disconnect()
        }
    }
}
