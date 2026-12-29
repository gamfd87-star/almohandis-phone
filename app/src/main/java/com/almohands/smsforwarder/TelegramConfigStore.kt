package com.almohands.smsforwarder

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.util.Base64

data class TelegramBot(val id: String, val name: String, val token: String)
data class TelegramGroup(
    val id: String, val name: String, val link: String, val chatId: String,
    val botId: String, val service: String, val patterns: String,
    val enabled: Boolean, val isMain: Boolean
)

object TelegramConfigStore {
    private const val PREFS = "forwarder"
    private const val KEY = "telegram_config_v2"
    private const val ALIAS = "almohands_telegram_token_key"

    fun bots(context: Context): MutableList<TelegramBot> {
        val arr = read(context).optJSONArray("bots") ?: JSONArray()
        return MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            TelegramBot(o.optString("id"), o.optString("name"), decrypt(o.optString("token")))
        }
    }

    fun groups(context: Context): MutableList<TelegramGroup> {
        val arr = read(context).optJSONArray("groups") ?: JSONArray()
        return MutableList(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            TelegramGroup(o.optString("id"), o.optString("name"), o.optString("link"),
                o.optString("chatId"), o.optString("botId"), o.optString("service"),
                o.optString("patterns"), o.optBoolean("enabled", true), o.optBoolean("isMain", false))
        }
    }

    fun save(context: Context, bots: List<TelegramBot>, groups: List<TelegramGroup>) {
        val root = JSONObject()
        val ba = JSONArray()
        bots.forEach { b -> ba.put(JSONObject().put("id", b.id).put("name", b.name).put("token", encrypt(b.token))) }
        val ga = JSONArray()
        groups.forEach { g -> ga.put(JSONObject().put("id", g.id).put("name", g.name).put("link", g.link)
            .put("chatId", g.chatId).put("botId", g.botId).put("service", g.service)
            .put("patterns", g.patterns).put("enabled", g.enabled).put("isMain", g.isMain)) }
        root.put("bots", ba).put("groups", ga)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, root.toString()).apply()
    }

    fun hasConfiguredDestination(context: Context): Boolean =
        groups(context).any { it.enabled } || context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("telegram_accounts", "").orEmpty().lineSequence().any { it.contains("|") }

    private fun read(context: Context): JSONObject = try {
        JSONObject(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "{}") ?: "{}")
    } catch (_: Exception) { JSONObject() }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        if (value.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val bytes = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun decrypt(value: String): String = try {
        if (value.isEmpty()) "" else {
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
            String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
        }
    } catch (_: Exception) { "" }
}
