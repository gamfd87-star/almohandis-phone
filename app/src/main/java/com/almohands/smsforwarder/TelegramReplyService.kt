package com.almohands.smsforwarder

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.WorkManager
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class TelegramReplyService : Service() {
    private val running = AtomicBoolean(false)
    private val botThreads = ConcurrentHashMap<String, Thread>()
    private lateinit var prefs: android.content.SharedPreferences

    override fun onCreate() {
        super.onCreate()
        prefs = getSharedPreferences("forwarder", Context.MODE_PRIVATE)
        createNotificationChannel()
        WorkManager.getInstance(this).cancelUniqueWork("telegram-reply-polling")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMonitoring()
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(NOTIFICATION_ID, buildNotification())
        if (!prefs.getBoolean("reply_enabled", false) ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        running.set(true)
        startConfiguredBotLoops()
        return START_STICKY
    }

    private fun startConfiguredBotLoops() {
        val destinationTokens = prefs.getString("telegram_accounts", "").orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.trim().split("|", limit = 2)
            parts.firstOrNull()?.takeIf { parts.size == 2 && it.isNotBlank() && parts[1].isNotBlank() }
        }
        val routeTokens = prefs.getString("telegram_routes", "").orEmpty().lineSequence().mapNotNull { line ->
            val parts = line.trim().split("|", limit = 4)
            parts.getOrNull(1)?.takeIf { parts.size >= 3 && it.isNotBlank() && parts[2].isNotBlank() }
        }
        val tokens = (destinationTokens + routeTokens).distinct().toList()
        if (tokens.isEmpty()) {
            prefs.edit().putString("reply_last_error", "أضف وجهة Telegram أولاً").apply()
            stopSelf()
            return
        }
        for (token in tokens) {
            val key = token.hashCode().toString()
            if (botThreads[key]?.isAlive == true) continue
            val thread = Thread({ botLoop(token) }, "telegram-reply-${key}").apply { isDaemon = true }
            botThreads[key] = thread
            thread.start()
        }
    }

    private fun botLoop(token: String) {
        val store = SmsReplyStore(this)
        while (running.get() && prefs.getBoolean("reply_enabled", false)) {
            try {
                if (!pollBot(token, store)) {
                    Thread.sleep(5000)
                } else {
                    prefs.edit().remove("reply_last_error").apply()
                }
            } catch (_: InterruptedException) {
                break
            } catch (error: Exception) {
                prefs.edit().putString("reply_last_error", error.message ?: "تعذر الاتصال بـ Telegram").apply()
                try { Thread.sleep(5000) } catch (_: InterruptedException) { break }
            }
        }
        botThreads.remove(token.hashCode().toString())
        if (botThreads.isEmpty() && !running.get()) stopSelf()
    }

    private fun pollBot(token: String, store: SmsReplyStore): Boolean {
        val connection = URL("https://api.telegram.org/bot$token/getUpdates").openConnection() as HttpURLConnection
        val responseText = try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15000
            connection.readTimeout = 35000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            val payload = "offset=${enc(store.getOffset(token).toString())}&timeout=25&allowed_updates=%5B%22message%22%5D"
            connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: return false
        } finally {
            connection.disconnect()
        }

        val root = JSONObject(responseText)
        if (!root.optBoolean("ok", false)) {
            prefs.edit().putString("reply_last_error", root.optString("description", "Telegram API error")).apply()
            return false
        }
        val updates = root.optJSONArray("result") ?: return true
        for (i in 0 until updates.length()) {
            if (!running.get()) break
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
                        if (target == null) {
                            notifyChat(token, chatId, "⚠️ رقم الرسالة غير صحيح أو انتهت مدة الاحتفاظ بها. تحقق من الرقم وحاول مجدداً.")
                        } else {
                            val replyText = command.groupValues.getOrNull(2).orEmpty().trim()
                            if (replyText.isBlank()) {
                                if (store.replyStatus(token, chatId, "n:$number") == 2) {
                                    notifyChat(token, chatId, "⛔ تم الرد على هذه الرسالة مسبقاً، لا يمكن إرسال رد آخر عليها.")
                                } else {
                                    store.setPending(token, chatId, number!!)
                                    notifyChat(token, chatId, "✍️ أرسل نص الرد الآن للرسالة رقم $number.")
                                }
                            } else {
                                sendReply(token, chatId, store, "n:$number", number.toString(), target, replyText)
                                store.clearPending(token, chatId)
                            }
                        }
                    } else {
                        val pending = store.getPending(token, chatId)
                        if (pending != null) {
                            val target = store.findByNumber(token, chatId, pending)
                            if (target == null) {
                                notifyChat(token, chatId, "⚠️ رقم الرسالة غير صحيح أو لم تعد متاحة للرد.")
                            } else {
                                sendReply(token, chatId, store, "n:$pending", pending.toString(), target, text)
                            }
                            store.clearPending(token, chatId)
                        } else {
                            val replied = message.optJSONObject("reply_to_message")
                            if (replied != null) {
                                val originalId = replied.optLong("message_id", -1L)
                                val legacyTarget = store.find(token, chatId, originalId)
                                if (legacyTarget != null) {
                                    sendReply(token, chatId, store, "m:$originalId", originalId.toString(), legacyTarget, text)
                                } else {
                                    notifyChat(token, chatId, "⚠️ لم أتعرف على الرسالة التي اخترتها. استخدم رقم الرسالة الظاهر في رسالة SMS المحوّلة.")
                                }
                            } else {
                                notifyChat(token, chatId, "⚠️ صيغة الرد غير صحيحة. أرسل رقم الرسالة ثم نص الرد، مثل: 12 تم استلام طلبك.")
                            }
                        }
                    }
                }
            }
            if (updateId >= 0L) store.saveOffset(token, updateId + 1L)
        }
        return true
    }

    private fun sendReply(
        token: String, chatId: String, store: SmsReplyStore, itemKey: String,
        displayId: String, target: SmsReplyTarget, replyText: String
    ) {
        val status = store.replyStatus(token, chatId, itemKey)
        if (status == 2) {
            notifyChat(token, chatId, "⛔ تم الرد على هذه الرسالة مسبقاً، لا يمكن إرسال رد آخر عليها.")
            return
        }
        if (status == 1 || !store.claimReply(token, chatId, itemKey)) {
            notifyChat(token, chatId, "⏳ يجري إرسال رد لهذه الرسالة بالفعل. انتظر قليلاً.")
            return
        }
        if (sendSms(target.subscriptionId, target.sender, replyText)) {
            store.completeReply(token, chatId, itemKey)
            notifyChat(token, chatId, "✅ قبل الهاتف إرسال ردك للعميل.\n📱 الرقم: ${target.sender}\n🔢 رقم الرسالة: $displayId\n💬 الرد: $replyText\n\nملاحظة: هذا تأكيد قبول الإرسال من الهاتف، وليس تقرير تسليم من شركة الاتصالات.")
        } else {
            store.releaseReply(token, chatId, itemKey)
            val reason = prefs.getString("reply_last_error", null) ?: "تعذر إرسال الرسالة من الشريحة الأصلية"
            notifyChat(token, chatId, "❌ فشل إرسال الرد للعميل.\n📱 الرقم: ${target.sender}\n🔢 رقم الرسالة: $displayId\nالسبب: $reason\nيمكنك المحاولة مجدداً بعد معالجة السبب.")
        }
    }

    private fun notifyChat(token: String, chatId: String, message: String) {
        try {
            val connection = URL("https://api.telegram.org/bot$token/sendMessage").openConnection() as HttpURLConnection
            try {
                connection.requestMethod = "POST"
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                val payload = "chat_id=${enc(chatId)}&text=${enc(message)}"
                connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                stream?.close()
            } finally { connection.disconnect() }
        } catch (_: Exception) {
            prefs.edit().putString("reply_last_error", "تعذر إرسال إشعار الحالة إلى Telegram").apply()
        }
    }

    private fun sendSms(subscriptionId: Int, destination: String, text: String): Boolean {
        if (subscriptionId < 0 || destination.isBlank()) return false
        val manager = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        val active = try { manager.activeSubscriptionInfoList?.any { it.subscriptionId == subscriptionId } == true }
            catch (_: Exception) { false }
        if (!active) {
            prefs.edit().putString("reply_last_error", "الشريحة الأصلية غير نشطة؛ لم يتم استخدام شريحة بديلة").apply()
            return false
        }
        return try {
            @Suppress("DEPRECATION")
            val smsManager = SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            val parts = smsManager.divideMessage(text)
            if (parts.size > 1) smsManager.sendMultipartTextMessage(destination, null, parts, null, null)
            else smsManager.sendTextMessage(destination, null, text, null, null)
            true
        } catch (error: Exception) {
            prefs.edit().putString("reply_last_error", error.message ?: "تعذر إرسال SMS").apply()
            false
        }
    }

    private fun stopMonitoring() {
        running.set(false)
        botThreads.values.forEach { it.interrupt() }
        botThreads.clear()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // The foreground service is intentionally kept alive when the app is swiped away.
    }

    override fun onDestroy() {
        stopMonitoring()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "مراقبة ردود Telegram", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_brand)
            .setContentTitle("المهندس فون – الرد العكسي")
            .setContentText("يستمع إلى ردود Telegram ويعمل في الخلفية")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val ACTION_STOP = "com.almohands.smsforwarder.STOP_REPLY_SERVICE"
        private const val CHANNEL_ID = "telegram_reply_service"
        private const val NOTIFICATION_ID = 4107
    }
}
