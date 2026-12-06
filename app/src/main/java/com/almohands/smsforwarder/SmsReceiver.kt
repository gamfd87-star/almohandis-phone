package com.almohands.smsforwarder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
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

        val data = Data.Builder()
            .putString("sender", sender)
            .putString("body", body)
            .putLong("timestamp", timestamp)
            .build()
        val request = OneTimeWorkRequestBuilder<ForwardWorker>().setInputData(data).build()
        WorkManager.getInstance(context).enqueue(request)
    }
}
