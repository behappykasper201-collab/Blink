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
 * Каждый чат WhatsApp = своя тема (topic) в Telegram-группе с темами.
 * Пишешь в теме — сообщение уходит в этот чат WhatsApp.
 *
 * Настройка: бот из @BotFather → группа с включёнными «Темами» →
 * бот админом с правом «Управление темами» → /start в группе.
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

        // Сначала опрос Telegram — чтобы /start работал, даже если хук сообщений не встанет
        startPolling()
        runCatching { hookNotifications() }.onFailure { log(it) }
        try {
            hookIncoming()
        } catch (t: Throwable) {
            log(t)
            Utils.showToast("Blink: не удалось подключиться к сообщениям WhatsApp", android.widget.Toast.LENGTH_LONG)
        }
    }

    // ---------- WhatsApp → Telegram ----------

    private fun hookIncoming() {
        var hooked = 0
        // 1) Каждое входящее расшифрованное сообщение
        runCatching {
            Unobfuscator.loadSharedMessageProcessorHandlePlaintextMethod(classLoader).hook {
                after {
                    try {
                        val arg = args.firstOrNull() ?: return@after
                        findFMessage(arg)?.let { onIncoming(it) }
                    } catch (t: Throwable) {
                        log(t)
                    }
                }
            }
            hooked++
        }.onFailure { log(it) }

        // 2) Запасной путь — через квитанции о доставке
        runCatching {
            Unobfuscator.loadReceiptMethod(classLoader).hook {
                before {
                    try {
                        if (args[4] == "sender" || args[1] == null || args[3] == null) return@before
                        val key = FMessageWpp.Key(args[3])
                        if (key.isFromMe) return@before
                        key.fMessage?.let { onIncoming(it) }
                    } catch (t: Throwable) {
                        log(t)
                    }
                }
            }
            hooked++
        }.onFailure { log(it) }

        if (hooked == 0) throw RuntimeException("no incoming hooks")
    }

    private fun findFMessage(arg: Any): FMessageWpp? {
        if (FMessageWpp.TYPE.isInstance(arg)) return FMessageWpp(arg)
        var c: Class<*>? = arg.javaClass
        while (c != null && c != Any::class.java) {
            c.declaredFields.firstOrNull { FMessageWpp.TYPE.isAssignableFrom(it.type) }?.let { f ->
                f.isAccessible = true
                return f.get(arg)?.let { FMessageWpp(it) }
            }
            c = c.superclass
        }
        return null
    }

    private fun onIncoming(fMsg: FMessageWpp) {
        if (fMsg.key.isFromMe) return
        val chat = fMsg.key.remoteJid
        if (chat.isStatus) return
        val chatRaw = chat.phoneRawString ?: chat.userRawString ?: return
        val text = fMsg.messageStr
        val isMedia = fMsg.isMediaFile
        if (TextUtils.isEmpty(text) && !isMedia) return
        val body = text.orEmpty()
        val id = fMsg.key.messageID
        if (id.isEmpty()) return
        synchronized(seen) {
            if (!seen.add(id)) return
            if (seen.size > 500) seen.remove(seen.first())
        }
        val isGroup = chat.isGroup
        val author = if (isGroup) fMsg.userJid else chat
        Utils.databaseExecutor.execute {
            val name = runCatching { WppCore.getContactName(author) }.getOrDefault("?")
            val groupName = if (isGroup) runCatching { WppCore.getContactName(chat) }.getOrNull() else null
            if (isMedia) forwardMedia(fMsg, chatRaw, name, groupName, body)
            else forward(chatRaw, name, groupName, body)
        }
    }

    /** Ждём, пока WhatsApp скачает файл (до ~3 минут), и шлём его в тему. */
    private fun forwardMedia(fMsg: FMessageWpp, chatRaw: String, name: String, group: String?, caption: String) {
        val chatId = store.getLong("chat_id", 0L)
        if (chatId == 0L) return
        Thread {
            var file: java.io.File? = null
            for (i in 0 until 36) {
                val f = runCatching { fMsg.mediaFile }.getOrNull()
                if (f != null && f.exists() && f.length() > 0) {
                    // ждём, пока размер перестанет расти
                    val len = f.length()
                    Thread.sleep(1500)
                    if (f.length() == len) { file = f; break }
                } else Thread.sleep(5000)
            }
            sender.execute {
                val header = if (group != null) "<b>${esc(name)}</b>\n" else ""
                val cap = header + esc(caption)
                val thread = threadFor(chatId, chatRaw, group ?: name) ?: return@execute
                val f = file
                if (f == null) {
                    send(chatId, thread, header + "📎 медиа (не скачалось — включи автозагрузку в WhatsApp)" +
                            if (caption.isNotEmpty()) "\n" + esc(caption) else "")
                    return@execute
                }
                if (f.length() > 49L * 1024 * 1024) {
                    send(chatId, thread, header + "📎 файл больше 50 МБ — открой в WhatsApp")
                    return@execute
                }
                val ext = f.extension.lowercase()
                val (method, field) = when (ext) {
                    "jpg", "jpeg", "png" -> "sendPhoto" to "photo"
                    "webp" -> "sendSticker" to "sticker"
                    "mp4", "3gp", "mov" -> "sendVideo" to "video"
                    "opus", "ogg" -> "sendVoice" to "voice"
                    "m4a", "mp3", "aac", "amr" -> "sendAudio" to "audio"
                    else -> "sendDocument" to "document"
                }
                val params = mutableMapOf(
                    "chat_id" to chatId.toString(),
                    "message_thread_id" to thread.toString(),
                )
                if (method != "sendSticker" && cap.isNotEmpty()) {
                    params["caption"] = cap
                    params["parse_mode"] = "HTML"
                }
                val res = upload(method, params, field, f)
                if (res?.optBoolean("ok") != true) {
                    // Не вышло как фото/видео — шлём файлом
                    params.remove("caption"); params.remove("parse_mode")
                    if (cap.isNotEmpty()) { params["caption"] = cap; params["parse_mode"] = "HTML" }
                    upload("sendDocument", params, "document", f)
                } else if (method == "sendSticker" && group != null) {
                    send(chatId, thread, "<b>${esc(name)}</b> отправил(а) стикер ↑")
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun forward(chatRaw: String, name: String, group: String?, body: String) {
        val chatId = store.getLong("chat_id", 0L)
        if (chatId == 0L) return
        sender.execute {
            val header = if (group != null) "<b>${esc(name)}</b>\n" else ""
            val text = header + esc(body)
            var thread = threadFor(chatId, chatRaw, group ?: name) ?: return@execute
            val res = send(chatId, thread, text)
            // Тему удалили в Telegram — создаём заново
            if (res?.optBoolean("ok") != true &&
                res?.optString("description").orEmpty().contains("thread", ignoreCase = true)
            ) {
                forgetThread(chatRaw)
                thread = threadFor(chatId, chatRaw, group ?: name) ?: return@execute
                send(chatId, thread, text)
            }
        }
    }

    private fun send(chatId: Long, thread: Int, html: String) = api(
        "sendMessage", mapOf(
            "chat_id" to chatId.toString(),
            "message_thread_id" to thread.toString(),
            "text" to html,
            "parse_mode" to "HTML",
        )
    )

    /** Тема для чата WhatsApp: берём сохранённую или создаём новую. */
    private fun threadFor(chatId: Long, chatRaw: String, title: String): Int? {
        val byJid = JSONObject(store.getString("topics", "{}") ?: "{}")
        if (byJid.has(chatRaw)) return byJid.getInt(chatRaw)
        val res = api(
            "createForumTopic", mapOf(
                "chat_id" to chatId.toString(),
                "name" to title.take(120).ifBlank { chatRaw.substringBefore('@') },
            )
        )
        val thread = res?.takeIf { it.optBoolean("ok") }
            ?.optJSONObject("result")?.optInt("message_thread_id") ?: return null
        byJid.put(chatRaw, thread)
        val byThread = JSONObject(store.getString("threads", "{}") ?: "{}")
        byThread.put(thread.toString(), chatRaw)
        store.edit().putString("topics", byJid.toString()).putString("threads", byThread.toString()).apply()
        return thread
    }

    private fun forgetThread(chatRaw: String) {
        val byJid = JSONObject(store.getString("topics", "{}") ?: "{}")
        val old = byJid.optInt(chatRaw, -1)
        byJid.remove(chatRaw)
        val byThread = JSONObject(store.getString("threads", "{}") ?: "{}")
        if (old != -1) byThread.remove(old.toString())
        store.edit().putString("topics", byJid.toString()).putString("threads", byThread.toString()).apply()
    }

    // ---------- Telegram → WhatsApp ----------

    private fun startPolling() {
        Thread({
            val me = api("getMe", emptyMap())
            Handler(Looper.getMainLooper()).post {
                if (me?.optBoolean("ok") == true) {
                    val bot = me.optJSONObject("result")?.optString("username")
                    Utils.showToast("Blink: мост с @$bot запущен", android.widget.Toast.LENGTH_SHORT)
                } else {
                    Utils.showToast("Blink: неверный токен бота или нет интернета", android.widget.Toast.LENGTH_LONG)
                }
            }
            // На всякий случай снимаем вебхук — иначе getUpdates не работает
            api("deleteWebhook", emptyMap())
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
                    if (res?.optBoolean("ok") != true) Thread.sleep(10_000)
                } catch (t: Throwable) {
                    log(t)
                    runCatching { Thread.sleep(10_000) }
                }
            }
        }, "Blink-TgBridge").apply { isDaemon = true }.start()
    }

    private fun handleTgMessage(m: JSONObject) {
        val chat = m.optJSONObject("chat") ?: return
        val chatId = chat.getLong("id")
        val fromId = m.optJSONObject("from")?.optLong("id") ?: return
        val text = m.optString("text", "")
        val bound = store.getLong("chat_id", 0L)

        if (text.startsWith("/start")) {
            when {
                chat.optString("type") == "private" -> reply(
                    chatId, null,
                    "Создай группу, включи в ней «Темы», добавь меня админом с правом «Управление темами» и напиши /start в группе."
                )
                !chat.optBoolean("is_forum") -> reply(chatId, null, "❗ Включи в группе «Темы» (Topics) и напиши /start ещё раз.")
                bound == 0L || store.getLong("owner_id", 0L) == fromId -> {
                    store.edit().putLong("chat_id", chatId).putLong("owner_id", fromId).apply()
                    reply(
                        chatId, m.optInt("message_thread_id").takeIf { it > 0 },
                        "✅ Blink привязан. Каждый чат WhatsApp будет своей темой здесь. Пиши в тему — уйдёт в WhatsApp."
                    )
                }
            }
            return
        }

        if (chatId != bound || fromId != store.getLong("owner_id", 0L)) return
        if (text.isEmpty() || !m.optBoolean("is_topic_message")) return
        val thread = m.optInt("message_thread_id")
        val target = JSONObject(store.getString("threads", "{}") ?: "{}").optString(thread.toString(), "")
        if (target.isEmpty()) return

        Handler(Looper.getMainLooper()).post {
            var error = WppCore.sendMessageToJid(target, text)
            if (error != null) {
                val second = replyViaNotification(target, text)
                error = if (second == null) null else second
            }
            val ok = error == null
            sender.execute {
                if (ok) {
                    api(
                        "setMessageReaction", mapOf(
                            "chat_id" to chatId.toString(),
                            "message_id" to m.getInt("message_id").toString(),
                            "reaction" to "[{\"type\":\"emoji\",\"emoji\":\"👍\"}]",
                        )
                    )
                } else reply(chatId, thread, "❌ Не получилось отправить в WhatsApp\n$error")
            }
        }
    }

    private fun reply(chatId: Long, thread: Int?, text: String) {
        val p = mutableMapOf("chat_id" to chatId.toString(), "text" to text)
        if (thread != null) p["message_thread_id"] = thread.toString()
        sender.execute { api("sendMessage", p) }
    }

    // ---------- Ответ через механизм «Ответить» из уведомлений WhatsApp ----------

    private val replyActions = java.util.concurrent.ConcurrentHashMap<String, android.app.Notification.Action>()
    private val pendingIntents = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<android.app.PendingIntent, Pair<String, android.content.Intent>>()
    )

    private fun hookNotifications() {
        // Запоминаем, из какого Intent сделан каждый PendingIntent
        val pi = android.app.PendingIntent::class.java
        listOf("getService", "getBroadcast", "getForegroundService", "getActivity").forEach { name ->
            pi.declaredMethods.filter { it.name == name && it.parameterTypes.getOrNull(2) == android.content.Intent::class.java }
                .forEach { m ->
                    m.hook {
                        after {
                            val res = result as? android.app.PendingIntent ?: return@after
                            val intent = args[2] as? android.content.Intent ?: return@after
                            pendingIntents[res] = name to android.content.Intent(intent)
                        }
                    }
                }
        }

        val nm = android.app.NotificationManager::class.java
        val m = nm.getDeclaredMethod(
            "notify", String::class.java, Int::class.javaPrimitiveType, android.app.Notification::class.java
        )
        m.hook {
            before {
                try {
                    val n = args[2] as? android.app.Notification ?: return@before
                    val action = n.actions?.firstOrNull { !it.remoteInputs.isNullOrEmpty() } ?: return@before
                    val key = n.shortcutId?.replaceFirst(Regex(":\\d+@"), "@")
                    if (key != null) replyActions[key] = action
                    saveTemplate(action, key)
                } catch (t: Throwable) {
                    log(t)
                }
            }
        }
    }

    /** Сохраняем «шаблон ответа»: Intent кнопки «Ответить» с JID внутри — потом подставим любой чат. */
    private fun saveTemplate(action: android.app.Notification.Action, shortcutJid: String?) {
        val (type, intent) = pendingIntents[action.actionIntent] ?: return
        val strings = ArrayList<String>()
        intent.dataString?.let { strings.add(it) }
        intent.extras?.let { ex -> ex.keySet().forEach { k -> (ex.get(k) as? String)?.let { strings.add(it) } } }
        val jid = shortcutJid?.takeIf { j -> strings.any { it.contains(j) } }
            ?: strings.firstNotNullOfOrNull { Regex("[0-9]+@(s\\.whatsapp\\.net|lid|g\\.us)").find(it)?.value }
            ?: return
        val keys = JSONArray()
        action.remoteInputs?.forEach { keys.put(it.resultKey) }
        val t = JSONObject()
            .put("type", type)
            .put("uri", intent.toUri(android.content.Intent.URI_INTENT_SCHEME))
            .put("jid", jid)
            .put("keys", keys)
        store.edit().putString("reply_template", t.toString()).apply()
    }

    private fun replyViaNotification(rawJid: String, text: String): String? {
        // 1) Прямо через кнопку «Ответить» этого чата
        val action = replyActions[rawJid]
            ?: replyActions.entries.firstOrNull { it.key.substringBefore('@') == rawJid.substringBefore('@') }?.value
        if (action != null) {
            try {
                val inputs = action.remoteInputs
                val intent = android.content.Intent()
                val bundle = android.os.Bundle()
                inputs.forEach { bundle.putCharSequence(it.resultKey, text) }
                android.app.RemoteInput.addResultsToIntent(inputs, intent, bundle)
                action.actionIntent.send(Utils.application, 0, intent)
                return null
            } catch (t: Throwable) {
                log(t)
            }
        }
        // 2) Через сохранённый шаблон с подменой JID
        val tpl = store.getString("reply_template", null)
            ?: return "нет шаблона: дождись любого уведомления о сообщении в WhatsApp (не из замьюченного чата)"
        return try {
            val t = JSONObject(tpl)
            val old = t.getString("jid")
            var uri = t.getString("uri")
            uri = uri.replace(old, rawJid).replace(android.net.Uri.encode(old), android.net.Uri.encode(rawJid))
            val intent = android.content.Intent.parseUri(uri, android.content.Intent.URI_INTENT_SCHEME)
            val keys = t.getJSONArray("keys")
            val inputs = (0 until keys.length()).map { android.app.RemoteInput.Builder(keys.getString(it)).build() }.toTypedArray()
            val bundle = android.os.Bundle()
            inputs.forEach { bundle.putCharSequence(it.resultKey, text) }
            android.app.RemoteInput.addResultsToIntent(inputs, intent, bundle)
            val ctx = Utils.application
            when (t.getString("type")) {
                "getBroadcast" -> ctx.sendBroadcast(intent)
                "getActivity" -> ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                "getForegroundService" -> ctx.startForegroundService(intent)
                else -> ctx.startService(intent)
            }
            null
        } catch (t: Throwable) {
            log(t)
            "шаблон: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun upload(method: String, params: Map<String, String>, field: String, file: java.io.File): JSONObject? {
        val boundary = "----Blink" + System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("https://api.telegram.org/bot$token/$method").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15_000
            conn.readTimeout = 120_000
            conn.doOutput = true
            conn.setChunkedStreamingMode(64 * 1024)
            conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            conn.outputStream.use { out ->
                fun w(str: String) = out.write(str.toByteArray(Charsets.UTF_8))
                params.forEach { (k, v) ->
                    w("--$boundary\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
                }
                w("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"${file.name}\"\r\n")
                w("Content-Type: application/octet-stream\r\n\r\n")
                file.inputStream().use { it.copyTo(out) }
                w("\r\n--$boundary--\r\n")
            }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            JSONObject(stream.bufferedReader().use { it.readText() })
        } catch (t: Throwable) {
            log(t)
            null
        } finally {
            conn?.disconnect()
        }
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
            json
        } catch (t: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
