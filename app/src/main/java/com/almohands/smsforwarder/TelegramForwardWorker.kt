package com.almohands.smsforwarder

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TelegramForwardWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false)) return Result.failure()
        val accounts = prefs.getString("telegram_accounts", "").orEmpty().lineSequence()
            .map { it.trim() }.filter { it.isNotEmpty() && it.contains("|") }
            .mapNotNull { line ->
                val parts = line.split("|", limit = 2)
                val token = parts[0].trim()
                val chatId = parts[1].trim()
                if (token.isNotBlank() && chatId.isNotBlank()) token to chatId else null
            }.distinct().toList()
        if (accounts.isEmpty()) {
            prefs.edit().putString("last_forward_error", "لم تُحفظ أي وجهة Telegram صحيحة").apply()
            return Result.failure()
        }

        val sender = inputData.getString("sender").orEmpty()
        val body = inputData.getString("body").orEmpty()
        val sim = inputData.getString("sim_label").orEmpty()
        val timestamp = inputData.getLong("timestamp", 0L)
        if (body.isBlank()) {
            prefs.edit().putString("last_forward_error", "وصل إشعار SMS لكن محتوى الرسالة فارغ").apply()
            return Result.failure()
        }

        // sender-pattern|BOT_TOKEN|CHAT_ID|service-name; first matching rule wins.
        val routes = prefs.getString("telegram_routes", "").orEmpty().lineSequence()
            .map { it.trim() }.filter { it.isNotEmpty() && it.contains("|") }
            .mapNotNull { line ->
                val p = line.split("|", limit = 4)
                if (p.size < 3) null else {
                    val patterns = p[0].split(",", ";").map { it.trim() }.filter { it.isNotEmpty() }
                    val token = p[1].trim()
                    val chatId = p[2].trim()
                    val label = p.getOrNull(3)?.trim().orEmpty()
                    if (patterns.isEmpty() || token.isBlank() || chatId.isBlank()) null
                    else Route(patterns, token, chatId, label)
                }
            }.toList()
        val matched = routes.firstOrNull { route -> route.patterns.any { sender.contains(it, ignoreCase = true) } }
        val selected = if (matched != null) listOf(matched.token to matched.chatId) else listOf(accounts.first())
        val selectedLabel = matched?.label.orEmpty()

        for ((token, chatId) in selected) {
            try {
                val message = buildString {
                    append("📩 رسالة SMS جديدة\n")
                    append("📱 الشريحة: ").append(sim).append("\n")
                    if (selectedLabel.isNotBlank()) append("🏷️ الخدمة: ").append(selectedLabel).append("\n")
                    append("👤 المرسل: ").append(sender).append("\n")
                    val readableTime = SimpleDateFormat("yyyy-MM-dd  hh:mm a", Locale.getDefault()).format(Date(timestamp))
                    append("🕒 الوقت: ").append(readableTime).append("\n\n")
                    append(body)
                }
                sendMessage(token, chatId, message)
                prefs.edit()
                    .remove("last_forward_error")
                    .putLong("last_forward_success_at", System.currentTimeMillis())
                    .putString("last_forward_success_sender", sender)
                    .apply()
            } catch (error: Exception) {
                val detail = error.message ?: error.javaClass.simpleName
                prefs.edit().putString("last_forward_error", detail).apply()
                return Result.retry()
            }
        }
        return Result.success()
    }

    private data class Route(val patterns: List<String>, val token: String, val chatId: String, val label: String)

    private fun sendMessage(token: String, chatId: String, message: String) {
        val connection = URL("https://api.telegram.org/bot$token/sendMessage").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            val payload = "chat_id=${enc(chatId)}&text=${enc(message)}"
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("Telegram HTTP $code: empty response")
            val json = JSONObject(response)
            if (!json.optBoolean("ok", false)) {
                throw IllegalStateException("Telegram HTTP $code: ${json.optString("description", "Unknown Telegram API error")}")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
