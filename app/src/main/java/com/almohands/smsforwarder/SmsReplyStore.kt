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

class SmsReplyStore(context: Context) : SQLiteOpenHelper(context, "sms_reply_map.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        createBaseTables(db)
        createNumberTables(db)
        createReplyHistory(db)
    }

    private fun createBaseTables(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS replies (
                bot_key TEXT NOT NULL, chat_id TEXT NOT NULL, message_id INTEGER NOT NULL,
                sender TEXT NOT NULL, subscription_id INTEGER NOT NULL, sim_slot INTEGER NOT NULL,
                created_at INTEGER NOT NULL, PRIMARY KEY (bot_key, chat_id, message_id)
            )
        """.trimIndent())
        db.execSQL("CREATE TABLE IF NOT EXISTS offsets (bot_key TEXT PRIMARY KEY, update_id INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS replies_created_at ON replies(created_at)")
    }

    private fun createNumberTables(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS reply_numbers (
                bot_key TEXT NOT NULL, chat_id TEXT NOT NULL, reply_number INTEGER NOT NULL,
                sender TEXT NOT NULL, subscription_id INTEGER NOT NULL, sim_slot INTEGER NOT NULL,
                created_at INTEGER NOT NULL, PRIMARY KEY (bot_key, chat_id, reply_number)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS reply_counters (
                bot_key TEXT NOT NULL, chat_id TEXT NOT NULL, last_number INTEGER NOT NULL,
                PRIMARY KEY (bot_key, chat_id)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS pending_replies (
                bot_key TEXT NOT NULL, chat_id TEXT NOT NULL, reply_number INTEGER NOT NULL,
                PRIMARY KEY (bot_key, chat_id)
            )
        """.trimIndent())
    }

    private fun createReplyHistory(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS reply_history (
                bot_key TEXT NOT NULL, chat_id TEXT NOT NULL, item_key TEXT NOT NULL,
                status INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                PRIMARY KEY (bot_key, chat_id, item_key)
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createNumberTables(db)
        if (oldVersion < 3) createReplyHistory(db)
    }

    // 1 = sending, 2 = accepted by Android SMS API.
    fun claimReply(token: String, chatId: String, itemKey: String): Boolean {
        val values = android.content.ContentValues().apply {
            put("bot_key", botKey(token)); put("chat_id", chatId); put("item_key", itemKey)
            put("status", 1); put("updated_at", System.currentTimeMillis())
        }
        return writableDatabase.insertWithOnConflict(
            "reply_history", null, values, SQLiteDatabase.CONFLICT_IGNORE
        ) != -1L
    }

    fun completeReply(token: String, chatId: String, itemKey: String) {
        writableDatabase.execSQL(
            "UPDATE reply_history SET status=2, updated_at=? WHERE bot_key=? AND chat_id=? AND item_key=?",
            arrayOf(System.currentTimeMillis(), botKey(token), chatId, itemKey)
        )
    }

    fun releaseReply(token: String, chatId: String, itemKey: String) {
        writableDatabase.delete(
            "reply_history", "bot_key=? AND chat_id=? AND item_key=? AND status=1",
            arrayOf(botKey(token), chatId, itemKey)
        )
    }

    fun replyStatus(token: String, chatId: String, itemKey: String): Int =
        readableDatabase.rawQuery(
            "SELECT status FROM reply_history WHERE bot_key=? AND chat_id=? AND item_key=?",
            arrayOf(botKey(token), chatId, itemKey)
        ).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun nextNumber(token: String, chatId: String): Int {
        val key = botKey(token)
        val db = writableDatabase
        db.beginTransaction()
        try {
            val current = db.rawQuery(
                "SELECT last_number FROM reply_counters WHERE bot_key=? AND chat_id=?",
                arrayOf(key, chatId)
            ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
            val next = if (current >= 999999) 1 else current + 1
            val values = android.content.ContentValues().apply {
                put("bot_key", key); put("chat_id", chatId); put("last_number", next)
            }
            db.insertWithOnConflict("reply_counters", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
            return next
        } finally { db.endTransaction() }
    }

    fun saveNumber(token: String, chatId: String, number: Int, sender: String, subId: Int, slot: Int, timestamp: Long) {
        val values = android.content.ContentValues().apply {
            put("bot_key", botKey(token)); put("chat_id", chatId); put("reply_number", number)
            put("sender", sender); put("subscription_id", subId); put("sim_slot", slot); put("created_at", timestamp)
        }
        writableDatabase.insertWithOnConflict("reply_numbers", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL("DELETE FROM reply_numbers WHERE created_at < ?",
            arrayOf(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000))
    }

    fun findByNumber(token: String, chatId: String, number: Int): SmsReplyTarget? =
        readableDatabase.rawQuery(
            "SELECT sender, subscription_id, sim_slot FROM reply_numbers WHERE bot_key=? AND chat_id=? AND reply_number=?",
            arrayOf(botKey(token), chatId, number.toString())
        ).use { c -> if (c.moveToFirst()) SmsReplyTarget(c.getString(0), c.getInt(1), c.getInt(2)) else null }

    fun setPending(token: String, chatId: String, number: Int) {
        val v = android.content.ContentValues().apply {
            put("bot_key", botKey(token)); put("chat_id", chatId); put("reply_number", number)
        }
        writableDatabase.insertWithOnConflict("pending_replies", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getPending(token: String, chatId: String): Int? =
        readableDatabase.rawQuery("SELECT reply_number FROM pending_replies WHERE bot_key=? AND chat_id=?",
            arrayOf(botKey(token), chatId)).use { if (it.moveToFirst()) it.getInt(0) else null }

    fun clearPending(token: String, chatId: String) {
        writableDatabase.delete("pending_replies", "bot_key=? AND chat_id=?", arrayOf(botKey(token), chatId))
    }

    // Kept for compatibility with the original Reply-to-message workflow.
    fun save(token: String, chatId: String, messageId: Long, sender: String, subId: Int, slot: Int, timestamp: Long) {
        val values = android.content.ContentValues().apply {
            put("bot_key", botKey(token)); put("chat_id", chatId); put("message_id", messageId)
            put("sender", sender); put("subscription_id", subId); put("sim_slot", slot); put("created_at", timestamp)
        }
        writableDatabase.insertWithOnConflict("replies", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun find(token: String, chatId: String, messageId: Long): SmsReplyTarget? =
        readableDatabase.rawQuery(
            "SELECT sender, subscription_id, sim_slot FROM replies WHERE bot_key=? AND chat_id=? AND message_id=?",
            arrayOf(botKey(token), chatId, messageId.toString())
        ).use { c -> if (c.moveToFirst()) SmsReplyTarget(c.getString(0), c.getInt(1), c.getInt(2)) else null }

    fun getOffset(token: String): Long =
        readableDatabase.rawQuery("SELECT update_id FROM offsets WHERE bot_key=?", arrayOf(botKey(token))).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }

    fun saveOffset(token: String, offset: Long) {
        val values = android.content.ContentValues().apply { put("bot_key", botKey(token)); put("update_id", offset) }
        writableDatabase.insertWithOnConflict("offsets", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun botKey(token: String): String =
        MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}