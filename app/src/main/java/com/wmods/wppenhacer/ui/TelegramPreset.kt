package com.wmods.wppenhacer.ui

import android.content.SharedPreferences
import android.graphics.Color

/**
 * "Режим Telegram": одной кнопкой включает уже существующие функции модуля
 * с настройками как в Telegram (цвета, пузыри, приватность, перевод).
 * Новых хуков в WhatsApp не добавляет — только пишет настройки модуля,
 * поэтому не ломается после обновлений WhatsApp.
 */
object TelegramPreset {

    enum class Theme { DARK, LIGHT, BLACK }

    private data class Palette(
        val primary: Int,
        val background: Int,
        val text: Int,
        val bubbleIn: Int,
        val bubbleOut: Int,
    )

    private fun palette(theme: Theme) = when (theme) {
        // Telegram "Night" (Tinted)
        Theme.DARK -> Palette(
            primary = Color.parseColor("#FF5288C1"),
            background = Color.parseColor("#FF17212B"),
            text = Color.parseColor("#FFFFFFFF"),
            bubbleIn = Color.parseColor("#FF182533"),
            bubbleOut = Color.parseColor("#FF2B5278"),
        )
        // Telegram "Day"
        Theme.LIGHT -> Palette(
            primary = Color.parseColor("#FF3390EC"),
            background = Color.parseColor("#FFFFFFFF"),
            text = Color.parseColor("#FF000000"),
            bubbleIn = Color.parseColor("#FFFFFFFF"),
            bubbleOut = Color.parseColor("#FFEFFDDE"),
        )
        // Telegram "Night" (AMOLED black)
        Theme.BLACK -> Palette(
            primary = Color.parseColor("#FF8774E1"),
            background = Color.parseColor("#FF000000"),
            text = Color.parseColor("#FFFFFFFF"),
            bubbleIn = Color.parseColor("#FF1E1E1E"),
            bubbleOut = Color.parseColor("#FF3E3375"),
        )
    }

    /** Ключи, которые трогает пресет — их же сбрасываем при выключении. */
    private val booleanKeys = listOf(
        "changecolor", "bubble_color",
        "hideread", "ghostmode_t", "ghostmode_r",
        "google_translate", "separategroups",
    )
    private val stringKeys = listOf("changecolor_mode", "antirevoke", "antirevokestatus")
    private val intKeys = listOf(
        "primary_color", "background_color", "text_color",
        "bubble_left", "bubble_right",
    )

    fun apply(prefs: SharedPreferences, theme: Theme) {
        val p = palette(theme)
        prefs.edit()
            // Внешний вид
            .putBoolean("changecolor", true)
            .putString("changecolor_mode", "manual")
            .putInt("primary_color", p.primary)
            .putInt("background_color", p.background)
            .putInt("text_color", p.text)
            .putBoolean("bubble_color", true)
            .putInt("bubble_left", p.bubbleIn)
            .putInt("bubble_right", p.bubbleOut)
            // Папки: отдельная вкладка для групп, как папки в Telegram
            .putBoolean("separategroups", true)
            // Приватность как у Premium/Extragram
            .putBoolean("hideread", true)       // не отправлять синие галочки
            .putBoolean("ghostmode_t", true)    // скрыть «печатает...»
            .putBoolean("ghostmode_r", true)    // скрыть «записывает аудио...»
            .putString("antirevoke", "1")       // видеть удалённые сообщения
            .putString("antirevokestatus", "1") // и удалённые статусы
            // Перевод сообщений (в Telegram это Premium)
            .putBoolean("google_translate", true)
            .putString("tg_mode_theme", theme.name)
            .apply()
    }

    fun reset(prefs: SharedPreferences) {
        val e = prefs.edit()
        (booleanKeys + stringKeys + intKeys).forEach { e.remove(it) }
        e.remove("tg_mode_theme").apply()
    }
}
