package com.wmods.wppenhacer.xposed.features.others

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.WppCore
import com.wmods.wppenhacer.xposed.core.components.FMessageWpp
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.Utils
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Blink: мост WhatsApp → Telegram.
 * Входящие из WhatsApp приходят от твоего Telegram-бота.
 * Ответ (Reply) на такое сообщение в Telegram уходит этому человеку/группе в WhatsApp.
 *
 * Настройка: создать бота у @BotFather, вписать токен в Blink,
 * написать боту /start — он запомнит твой чат.
 */
class TelegramBridge(loader: ClassLoader, preferences: SharedPreferences) :
    Feature(loader, preferences) {

    private val sender = Executors.newSingleThreadExecutor()
    private val seen = LinkedHashSet<String>()
    private lateinit var store: SharedPreferences
    private lateinit var token: String

    override fun getPluginName(): String = "Telegram Bridge"

    @Throws(Throwable::class)
    override fun doHook() {
        if (!xprefs.getBoolean("tg_bridge", false)) return
        token = xprefs.getString("tg_bot_token", "")?.trim().orEmpty()
        if (token.isEmpty()) return

        store = Utils.application.getSharedPreferences("blink_tg_bridge", Context.MODE_PRIVATE)
        // Токен сменили — забываем старую привязку
        if (store.getString("token_hash", "") != token.hashCode().toString()) {
            store.edit().clear().putString("token_hash", token.hashCode().toString()).apply()
        }

        hookIncoming()
        startPolling()
    }

    // ---------- WhatsApp → Telegram ----------

    private fun hookIncoming() {
        val method = Unobfuscator.loadReceiptMethod(classLoader)
        method.hook {
            before {
                try {
                    if (args[4] == "sender" || args[1] == null || args[3] == null) return@before
                    val key = FMessageWpp.Key(args[3])
                    if (key.isFromMe) return@before
                    val fMsg = key.fMessage ?: return@before
                    val chat = fMsg.key.remoteJid
                    if (chat.isStatus) return@before
                    val id = fMsg.key.messageID
                    synchronized(seen) {
                        if (!seen.add(id)) return@before
                        if (seen.size > 500) seen.remove(seen.first())
                    }
                    val chatRaw = chat.phoneRawString ?: chat.userRawString ?: return@before
                    val text = fMsg.messageStr
                    val body = when {
                        !TextUtils.isEmpty(text) -> text!!
                        fMsg.isMediaFile -> "📎 медиа"
                        else -> return@before
                    }
                    val isGroup = chat.isGroup
                    val author = if (isGroup) fMsg.userJid else chat
                    Utils.databaseExecutor.execute {
                        val name = runCatching { WppCore.getContactName(author) }.getOrDefault("?")
                        val groupName =
                            if (isGroup) runCatching { WppCore.getContactName(chat) }.getOrNull() else null
                        forward(chatRaw, name, groupName, body)
                    }
                } catch (t: Throwable) {
                    log(t)
                }
            }
        }
    }

    private fun forward(chatRaw: String, name: String, group: String?, body: String) {
        val chatId = store.getLong("chat_id", 0L)
        if (chatId == 0L) return
        sender.execute {
            val header = if (group != null) "👥 <b>${esc(group)}</b> · ${esc(name)}" else "💬 <b>${esc(name)}</b>"
            val res = api(
                "sendMessage", mapOf(
                    "chat_id" to chatId.toString(),
                    "text" to "$header\n${esc(body)}",
                    "parse_mode" to "HTML",
                )
            ) ?: return@execute
            val msgId = res.optJSONObject("result")?.optInt("message_id") ?: return@execute
            remember(msgId, chatRaw)
        }
    }

    /** Связь «сообщение бота → чат WhatsApp», чтобы ответы находили адресата. */
    private fun remember(msgId: Int, chatRaw: String) {
        val map = JSONObject(store.getString("map", "{}") ?: "{}")
        map.put(msgId.toString(), chatRaw)
        // Держим последние 1000
        if (map.length() > 1000) {
            val keys = map.keys().asSequence().map { it.toInt() }.sorted().toList()
            keys.take(map.length() - 1000).forEach { map.remove(it.toString()) }
        }
        store.edit().putString("map", map.toString()).apply()
    }

    // ---------- Telegram → WhatsApp ----------

    private fun startPolling() {
        Thread({
            var offset = store.getLong("offset", 0L)
            while (true) {
                try {
                    val res = api(
                        "getUpdates", mapOf(
                            "offset" to offset.toString(),
                            "timeout" to "50",
                            "allowed_updates" to "[\"message\"]",
                        ), readTimeout = 60_000
                    )
                    val updates = res?.optJSONArray("result") ?: JSONArray()
                    for (i in 0 until updates.length()) {
                        val u = updates.getJSONObject(i)
                        offset = u.getLong("update_id") + 1
                        u.optJSONObject("message")?.let { handleTgMessage(it) }
                    }
                    store.edit().putLong("offset", offset).apply()
                    if (res == null) Thread.sleep(10_000)
                } catch (t: Throwable) {
                    log(t)
                    runCatching { Thread.sleep(10_000) }
                }
            }
        }, "Blink-TgBridge").apply { isDaemon = true }.start()
    }

    private fun handleTgMessage(m: JSONObject) {
        val chat = m.optJSONObject("chat") ?: return
        if (chat.optString("type") != "private") return
        val fromChat = chat.getLong("id")
        val text = m.optString("text", "")
        var bound = store.getLong("chat_id", 0L)

        // Привязка: первый, кто напишет /start, становится владельцем
        if (bound == 0L && text.startsWith("/start")) {
            store.edit().putLong("chat_id", fromChat).apply()
            bound = fromChat
            reply(fromChat, "✅ Blink привязан. Сообщения из WhatsApp будут приходить сюда.\nЧтобы ответить — сделай Reply на сообщение.")
            return
        }
        if (fromChat != bound) return // чужим не отвечаем
        if (text.isEmpty() || text.startsWith("/start")) return

        val replyTo = m.optJSONObject("reply_to_message")?.optInt("message_id")
        val map = JSONObject(store.getString("map", "{}") ?: "{}")
        val target = replyTo?.let { map.optString(it.toString(), "") }.orEmpty()
        if (target.isEmpty()) {
            reply(fromChat, "↩️ Сделай Reply на сообщение из WhatsApp, чтобы ответить.")
            return
        }
        Handler(Looper.getMainLooper()).post {
            val ok = WppCore.sendMessageToJid(target, text)
            sender.execute {
                if (ok) {
                    api(
                        "setMessageReaction", mapOf(
                            "chat_id" to fromChat.toString(),
                            "message_id" to m.getInt("message_id").toString(),
                            "reaction" to "[{\"type\":\"emoji\",\"emoji\":\"👍\"}]",
                        )
                    )
                } else {
                    api("sendMessage", mapOf("chat_id" to fromChat.toString(), "text" to "❌ Не получилось отправить в WhatsApp"))
                }
            }
        }
    }

    private fun reply(chatId: Long, text: String) {
        sender.execute { api("sendMessage", mapOf("chat_id" to chatId.toString(), "text" to text)) }
    }

    // ---------- HTTP ----------

    private fun api(method: String, params: Map<String, String>, readTimeout: Int = 20_000): JSONObject? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = readTimeout
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            val body = params.entries.joinToString("&") {
                URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
            }
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val json = JSONObject(stream.bufferedReader().use { it.readText() })
            if (json.optBoolean("ok")) json else null
        } catch (t: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
