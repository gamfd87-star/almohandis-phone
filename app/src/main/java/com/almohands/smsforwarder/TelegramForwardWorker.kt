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
        val license = try { LicenseApi.check(applicationContext) } catch (_: Exception) { return Result.retry() }
        if (license.status != "trial" && license.status != "licensed") {
            prefs.edit().putBoolean("enabled", false).apply()
            return Result.failure()
        }
        val accounts = prefs.getString("telegram_accounts", "").orEmpty().lineSequence()
            .map { it.trim() }.filter { it.isNotEmpty() && it.contains("|") }
            .mapNotNull { line ->
                val parts = line.split("|", limit = 2)
                val token = parts[0].trim(); val chatId = parts[1].trim()
                if (token.isNotBlank() && chatId.isNotBlank()) token to chatId else null
            }.toList()
        if (accounts.isEmpty()) return Result.failure()

        val sender = inputData.getString("sender").orEmpty()
        val body = inputData.getString("body").orEmpty()
        val sim = inputData.getString("sim_label").orEmpty()
        val timestamp = inputData.getLong("timestamp", 0L)
        val subscriptionId = inputData.getInt("subscription_id", -1)
        val simSlot = inputData.getInt("sim_slot", -1)
        if (body.isBlank()) return Result.failure()

        val store = SmsReplyStore(applicationContext)
        val replyEnabled = prefs.getBoolean("reply_enabled", false)
        var anyFailed = false
        for ((token, chatId) in accounts) {
            try {
                val replyNumber = if (replyEnabled) store.nextNumber(token, chatId) else null
                val message = buildString {
                    append("📩 رسالة SMS جديدة\n")
                    append("📱 الشريحة: ").append(sim).append("\n")
                    append("👤 المرسل: ").append(sender).append("\n")
                    val readableTime = SimpleDateFormat("yyyy-MM-dd  hh:mm a", Locale.getDefault()).format(Date(timestamp))
                    append("🕒 الوقت: ").append(readableTime).append("\n")
                    if (replyNumber != null) append("🔢 رقم الرسالة للرد: ").append(replyNumber).append("\n")
                    append("\n").append(body)
                }
                val messageId = sendMessage(token, chatId, message)
                if (messageId == null) anyFailed = true
                else if (replyNumber != null) {
                    store.saveNumber(token, chatId, replyNumber, sender, subscriptionId, simSlot, timestamp)
                    store.save(token, chatId, messageId, sender, subscriptionId, simSlot, timestamp)
                }
            } catch (_: Exception) { anyFailed = true }
        }
        return if (anyFailed) Result.retry() else Result.success()
    }

    private fun sendMessage(token: String, chatId: String, message: String): Long? {
        val connection = URL("https://api.telegram.org/bot$token/sendMessage").openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = "POST"; connection.connectTimeout = 15000; connection.readTimeout = 15000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            val payload = "chat_id=${enc(chatId)}&text=${enc(message)}"
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: return null
            val json = JSONObject(response)
            if (!json.optBoolean("ok", false)) null else json.optJSONObject("result")?.optLong("message_id")?.takeIf { it > 0L }
        } finally { connection.disconnect() }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}