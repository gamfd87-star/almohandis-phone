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
        val historyId = inputData.getString("history_id").orEmpty()
        return try {
            forwardSms()
        } catch (error: Exception) {
            val context = applicationContext
            val detail = error.message ?: error.javaClass.simpleName
            SmsHistoryStore.update(context, historyId, "failed")
            context.getSharedPreferences("forwarder", Context.MODE_PRIVATE).edit()
                .putString("last_forward_error", "استثناء أثناء تحويل SMS: $detail")
                .apply()
            Result.retry()
        }
    }

    private fun forwardSms(): Result {
        val context = applicationContext
        val prefs = context.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        val historyId = inputData.getString("history_id").orEmpty()
        if (!prefs.getBoolean("enabled", false)) { SmsHistoryStore.update(context, historyId, "disabled"); return Result.failure() }

        val sender = inputData.getString("sender").orEmpty()
        val body = inputData.getString("body").orEmpty()
        val sim = inputData.getString("sim_label").orEmpty()
        val timestamp = inputData.getLong("timestamp", 0L)
        if (body.isBlank()) {
            prefs.edit().putString("last_forward_error", "وصل إشعار SMS لكن محتوى الرسالة فارغ").apply()
            SmsHistoryStore.update(context, historyId, "failed")
            return Result.failure()
        }

        val bots = TelegramConfigStore.bots(context).associateBy { it.id }
        val groups = TelegramConfigStore.groups(context).filter { it.enabled }
        val targets = if (groups.isNotEmpty()) {
            // Route by the SMS sender identity only. Do not inspect message body,
            // and never fan one SMS out to multiple service groups.
            fun normalizeIdentity(value: String): String =
                value.trim().lowercase(Locale.ROOT).filterNot { it.isWhitespace() }

            val normalizedSender = normalizeIdentity(sender)
            val matchedGroup = groups.firstOrNull { group ->
                !group.isMain && group.patterns.split(",", ";", "\n")
                    .map { normalizeIdentity(it) }
                    .filter { it.isNotEmpty() }
                    .any { it == normalizedSender }
            }
            // The general group is a fallback only when no service group matched.
            val selectedGroup = matchedGroup ?: groups.firstOrNull { it.isMain }
            listOfNotNull(selectedGroup).mapNotNull { group ->
                val bot = bots[group.botId] ?: return@mapNotNull null
                if (bot.token.isBlank() || group.chatId.isBlank()) null
                else Target(bot.token, group.chatId, group.name, group.service)
            }
        } else {
            // Backward compatibility for installations still using the old line-based settings.
            prefs.getString("telegram_accounts", "").orEmpty().lineSequence()
                .map { it.trim() }.filter { it.isNotEmpty() && it.contains("|") }
                .mapNotNull { line ->
                    val p = line.split("|", limit = 2)
                    if (p.size != 2 || p[0].isBlank() || p[1].isBlank()) null
                    else Target(p[0].trim(), p[1].trim(), "Telegram", "")
                }.distinctBy { it.token + "|" + it.chatId }.toList()
        }

        if (targets.isEmpty()) {
            prefs.edit().putString("last_forward_error", "لا توجد مجموعات مفعّلة مرتبطة ببوت صحيح").apply()
            SmsHistoryStore.update(context, historyId, "failed")
            return Result.failure()
        }

        val readableTime = SimpleDateFormat("yyyy-MM-dd  hh:mm a", Locale.getDefault()).format(Date(timestamp))
        val message = buildString {
            append("📩 رسالة SMS جديدة\n")
            append("📱 الشريحة: ").append(sim).append("\n")
            append("👤 المرسل: ").append(sender).append("\n")
            append("🕒 الوقت: ").append(readableTime).append("\n\n")
            append(body)
        }

        val errors = mutableListOf<String>()
        var sent = 0
        for (target in targets) {
            try {
                val text = if (target.service.isNotBlank()) "🏷️ الخدمة: ${target.service}\n$message" else message
                sendMessage(target.token, target.chatId, text)
                sent++
            } catch (error: Exception) {
                errors += "${target.groupName}: ${error.message ?: error.javaClass.simpleName}"
            }
        }

        if (sent > 0) {
            SmsHistoryStore.update(context, historyId, "sent")
            prefs.edit().putLong("last_forward_success_at", System.currentTimeMillis())
                .putString("last_forward_success_sender", sender)
                .putInt("last_forward_success_targets", sent)
                .apply()
        }
        if (errors.isNotEmpty()) {
            if (sent == 0) SmsHistoryStore.update(context, historyId, "failed")
            prefs.edit().putString("last_forward_error", errors.joinToString("\n")).apply()
            return if (sent == 0) Result.retry() else Result.success()
        }
        SmsHistoryStore.update(context, historyId, "sent")
        prefs.edit().remove("last_forward_error").apply()
        return Result.success()
    }

    private data class Target(val token: String, val chatId: String, val groupName: String, val service: String)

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
        } finally { connection.disconnect() }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
