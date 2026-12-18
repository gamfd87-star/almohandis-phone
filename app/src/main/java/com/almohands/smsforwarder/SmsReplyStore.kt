package com.almohands.smsforwarder

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.security.MessageDigest

data class SmsReplyTarget(
    val sender: String,
    val subscriptionId: Int,
    val simSlot: Int
)

class SmsReplyStore(context: Context) : SQLiteOpenHelper(context, "sms_reply_map.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE replies (
                bot_key TEXT NOT NULL,
                chat_id TEXT NOT NULL,
                message_id INTEGER NOT NULL,
                sender TEXT NOT NULL,
                subscription_id INTEGER NOT NULL,
                sim_slot INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                PRIMARY KEY (bot_key, chat_id, message_id)
            )
        """.trimIndent())
        db.execSQL("CREATE TABLE offsets (bot_key TEXT PRIMARY KEY, update_id INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX replies_created_at ON replies(created_at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun save(token: String, chatId: String, messageId: Long, sender: String, subId: Int, slot: Int, timestamp: Long) {
        val values = android.content.ContentValues().apply {
            put("bot_key", botKey(token))
            put("chat_id", chatId)
            put("message_id", messageId)
            put("sender", sender)
            put("subscription_id", subId)
            put("sim_slot", slot)
            put("created_at", timestamp)
        }
        writableDatabase.insertWithOnConflict("replies", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL("DELETE FROM replies WHERE created_at < ?", arrayOf(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000))
    }

    fun find(token: String, chatId: String, messageId: Long): SmsReplyTarget? {
        readableDatabase.rawQuery(
            "SELECT sender, subscription_id, sim_slot FROM replies WHERE bot_key=? AND chat_id=? AND message_id=?",
            arrayOf(botKey(token), chatId, messageId.toString())
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            return SmsReplyTarget(cursor.getString(0), cursor.getInt(1), cursor.getInt(2))
        }
    }

    fun getOffset(token: String): Long =
        readableDatabase.rawQuery("SELECT update_id FROM offsets WHERE bot_key=?", arrayOf(botKey(token))).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }

    fun saveOffset(token: String, offset: Long) {
        val values = android.content.ContentValues().apply {
            put("bot_key", botKey(token))
            put("update_id", offset)
        }
        writableDatabase.insertWithOnConflict("offsets", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun botKey(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}