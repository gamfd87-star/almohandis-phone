package com.almohands.smsforwarder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class TelegramReplyWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("reply_enabled", false)) return Result.success()
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED)
            return Result.failure()
        val license = try { LicenseApi.check(applicationContext) } catch (_: Exception) { return Result.retry() }
        if (license.status != "trial" && license.status != "licensed") return Result.failure()

        val tokens = prefs.getString("telegram_accounts", "").orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.trim().split("|", limit = 2)
            parts.firstOrNull()?.takeIf { parts.size == 2 && it.isNotBlank() && parts[1].isNotBlank() }
        }.distinct().toList()
        if (tokens.isEmpty()) return Result.success()
        val store = SmsReplyStore(applicationContext)
        for (token in tokens) {
            try { if (!pollBot(token, store)) return Result.retry() }
            catch (_: Exception) { return Result.retry() }
        }
        return Result.success()
    }

    private fun pollBot(token: String, store: SmsReplyStore): Boolean {
        val connection = URL("https://api.telegram.org/bot$token/getUpdates").openConnection() as HttpURLConnection
        val responseText = try {
            connection.requestMethod = "POST"; connection.connectTimeout = 15000; connection.readTimeout = 20000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            val payload = "offset=${enc(store.getOffset(token).toString())}&timeout=0&allowed_updates=%5B%22message%22%5D"
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: return false
        } finally { connection.disconnect() }

        val root = JSONObject(responseText)
        if (!root.optBoolean("ok", false)) return false
        val updates = root.optJSONArray("result") ?: return true
        for (i in 0 until updates.length()) {
            val update = updates.optJSONObject(i) ?: continue
            val updateId = update.optLong("update_id", -1L)
            val message = update.optJSONObject("message")
            if (message != null) {
                val from = message.optJSONObject("from")
                val chatId = message.optJSONObject("chat")?.opt("id")?.toString().orEmpty()
                val text = message.optString("text", "").trim()
                if (from?.optBoolean("is_bot", false) != true && chatId.isNotBlank() && text.isNotBlank()) {
                    val command = Regex("^(\\d+)(?:[\\s:：、,]+(.*))?$", RegexOption.DOT_MATCHES_ALL).matchEntire(text)
                    if (command != null) {
                        val number = command.groupValues[1].toIntOrNull()
                        val target = number?.let { store.findByNumber(token, chatId, it) }
                        if (target != null) {
                            val replyText = command.groupValues.getOrNull(2).orEmpty().trim()
                            if (replyText.isBlank()) store.setPending(token, chatId, number!!)
                            else {
                                if (!sendSms(target.subscriptionId, target.sender, replyText)) return false
                                store.clearPending(token, chatId)
                            }
                        }
                    } else {
                        val pending = store.getPending(token, chatId)
                        if (pending != null) {
                            val target = store.findByNumber(token, chatId, pending)
                            if (target != null && !sendSms(target.subscriptionId, target.sender, text)) return false
                            store.clearPending(token, chatId)
                        } else {
                            // Backward compatibility: Telegram's native Reply button still works.
                            val replied = message.optJSONObject("reply_to_message")
                            if (replied != null) {
                                val originalId = replied.optLong("message_id", -1L)
                                val legacyTarget = store.find(token, chatId, originalId)
                                if (legacyTarget != null && !sendSms(legacyTarget.subscriptionId, legacyTarget.sender, text)) return false
                            }
                        }
                    }
                }
            }
            if (updateId >= 0L) store.saveOffset(token, updateId + 1L)
        }
        return true
    }

    private fun sendSms(subscriptionId: Int, destination: String, text: String): Boolean {
        if (subscriptionId < 0 || destination.isBlank()) return false
        val manager = applicationContext.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        val active = try { manager.activeSubscriptionInfoList?.any { it.subscriptionId == subscriptionId } == true }
            catch (_: Exception) { false }
        if (!active) return false
        return try {
            @Suppress("DEPRECATION")
            val smsManager = SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            val parts = smsManager.divideMessage(text)
            if (parts.size > 1) smsManager.sendMultipartTextMessage(destination, null, parts, null, null)
            else smsManager.sendTextMessage(destination, null, text, null, null)
            true
        } catch (_: Exception) { false }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}