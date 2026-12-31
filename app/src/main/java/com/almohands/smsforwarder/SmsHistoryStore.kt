package com.almohands.smsforwarder

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class SmsHistoryItem(val id: String, val sender: String, val body: String, val simLabel: String, val timestamp: Long, val status: String)

object SmsHistoryStore {
    private const val PREFS = "forwarder"
    private const val KEY = "sms_local_history"
    private const val LIMIT = 200

    @Synchronized fun add(context: Context, sender: String, body: String, simLabel: String, timestamp: Long, status: String): String {
        val id = UUID.randomUUID().toString()
        val old = read(context)
        val next = JSONArray().put(JSONObject().put("id", id).put("sender", sender).put("body", body)
            .put("simLabel", simLabel).put("timestamp", timestamp).put("status", status))
        for (i in 0 until minOf(old.length(), LIMIT - 1)) next.put(old.getJSONObject(i))
        save(context, next)
        return id
    }

    @Synchronized fun update(context: Context, id: String, status: String) {
        if (id.isBlank()) return
        val items = read(context)
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (item.optString("id") == id) { item.put("status", status); break }
        }
        save(context, items)
    }

    @Synchronized fun all(context: Context): List<SmsHistoryItem> {
        val items = read(context)
        return (0 until items.length()).mapNotNull { i ->
            val o = items.optJSONObject(i) ?: return@mapNotNull null
            SmsHistoryItem(o.optString("id"), o.optString("sender"), o.optString("body"), o.optString("simLabel"), o.optLong("timestamp"), o.optString("status", "received"))
        }
    }

    @Synchronized fun clear(context: Context) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply() }
    private fun read(context: Context): JSONArray = try { JSONArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]") } catch (_: Exception) { JSONArray() }
    private fun save(context: Context, items: JSONArray) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, items.toString()).apply() }
}