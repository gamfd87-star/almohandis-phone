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
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val prefs = context.getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("enabled", false)) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isEmpty()) return
        val sender = messages.first().originatingAddress.orEmpty()
        val body = messages.joinToString("") { it.messageBody.orEmpty() }
        val timestamp = messages.first().timestampMillis
        prefs.edit()
            .putLong("last_sms_received_at", System.currentTimeMillis())
            .putString("last_sms_sender", sender)
            .apply()
        val subId = intent.getIntExtra("subscription", -1)
            .takeIf { it >= 0 }
            ?: intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1)
        val slot = resolveSlot(context, subId)
        val simLabel = when (slot) {
            0 -> "SIM 1"
            1 -> "SIM 2"
            else -> "شريحة غير محددة"
        }

        when (prefs.getInt("sim_filter", 0)) {
            1 -> if (slot != 0) return
            2 -> if (slot != 1) return
        }

        if (prefs.getBoolean("sender_filter_enabled", false)) {
            val allowed = prefs.getString("allowed_senders", "781335553,778928872,الكريمي,AlKuraimi,جيب,Jeeb").orEmpty()
                .split(',', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }
            val normalizedSender = sender.trim()
            if (allowed.isNotEmpty() && allowed.none { normalizedSender.contains(it, ignoreCase = true) }) return
        }

        val keywords = prefs.getString("keywords", "").orEmpty()
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (keywords.isNotEmpty() && keywords.none { body.contains(it, ignoreCase = true) }) return

        val data = Data.Builder()
            .putString("sender", sender)
            .putString("body", body)
            .putString("sim_label", simLabel)
            .putLong("timestamp", timestamp)
            .putInt("subscription_id", subId)
            .putInt("sim_slot", slot)
            .build()
        val request = OneTimeWorkRequestBuilder<TelegramForwardWorker>()
            .setInputData(data)
            // Expedite delivery so Doze/battery idle does not defer SMS forwarding for long periods.
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build()
        WorkManager.getInstance(context).enqueue(request)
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