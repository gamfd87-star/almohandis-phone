package com.almohands.smsforwarder

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.core.content.ContextCompat
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val prefs = context.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isEmpty()) return
        val sender = messages.first().originatingAddress.orEmpty()
        val body = messages.joinToString("") { it.messageBody.orEmpty() }
        val timestamp = messages.first().timestampMillis
        val subId = intent.getIntExtra("subscription", -1).takeIf { it >= 0 }
            ?: intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1)
        val slot = resolveSlot(context, subId)
        val simLabel = when (slot) { 0 -> "SIM 1"; 1 -> "SIM 2"; else -> "شريحة غير محددة" }
        val enabled = prefs.getBoolean("enabled", false)
        val historyId = SmsHistoryStore.add(context, sender, body, simLabel, timestamp, if (enabled) "received" else "disabled")
        if (!enabled) return
        prefs.edit().putLong("last_sms_received_at", System.currentTimeMillis()).putString("last_sms_sender", sender).apply()
        when (prefs.getInt("sim_filter", 0)) {
            1 -> if (slot != 0) { SmsHistoryStore.update(context, historyId, "filtered_sim"); return }
            2 -> if (slot != 1) { SmsHistoryStore.update(context, historyId, "filtered_sim"); return }
        }
        if (prefs.getBoolean("sender_filter_enabled", false)) {
            val allowed = prefs.getString("allowed_senders", "").orEmpty().split(',', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }
            if (allowed.isEmpty() || allowed.none { sender.trim().contains(it, ignoreCase = true) }) {
                SmsHistoryStore.update(context, historyId, "filtered_sender"); return
            }
        }
        val keywords = prefs.getString("keywords", "").orEmpty().split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }
        if (keywords.isNotEmpty() && keywords.none { body.contains(it, ignoreCase = true) }) {
            SmsHistoryStore.update(context, historyId, "filtered_keyword"); return
        }
        SmsHistoryStore.update(context, historyId, "sending")
        val data = Data.Builder().putString("sender", sender).putString("body", body)
            .putString("sim_label", simLabel).putLong("timestamp", timestamp)
            .putInt("subscription_id", subId).putInt("sim_slot", slot).putString("history_id", historyId).build()
        // Enqueue immediately. The worker itself handles network errors and retries;
        // a WorkManager CONNECTED constraint can otherwise leave SMS stuck as "sending".
        val request = OneTimeWorkRequestBuilder<TelegramForwardWorker>()
            .setInputData(data)
            .setBackoffCriteria(androidx.work.BackoffPolicy.LINEAR, 10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        prefs.edit().putLong("last_sms_enqueued_at", System.currentTimeMillis()).apply()
        try {
            WorkManager.getInstance(context).enqueue(request)
        } catch (error: Exception) {
            SmsHistoryStore.update(context, historyId, "failed")
            prefs.edit().putString("last_forward_error", "تعذر جدولة رسالة SMS: ${error.message ?: error.javaClass.simpleName}").apply()
        }
    }
    private fun resolveSlot(context: Context, subId: Int): Int {
        if (subId < 0 || ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE)
            != PackageManager.PERMISSION_GRANTED) return -1
        return try {
            val manager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
            manager.activeSubscriptionInfoList?.firstOrNull { it.subscriptionId == subId }?.simSlotIndex ?: -1
        } catch (_: Exception) { -1 }
    }
}