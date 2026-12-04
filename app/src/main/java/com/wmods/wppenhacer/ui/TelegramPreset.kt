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

    enum class Theme { DARK, LIGHT, BLACK, AMOLED_STYLE }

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
        // Чёрный минимализм: серые акценты, без цветных пятен
        Theme.AMOLED_STYLE -> Palette(
            primary = Color.parseColor("#FFE0E0E0"),
            background = Color.parseColor("#FF000000"),
            text = Color.parseColor("#FFFFFFFF"),
            bubbleIn = Color.parseColor("#FF1C1C1E"),
            bubbleOut = Color.parseColor("#FF2C2C2E"),
        )
    }

    /** CSS для стиля AMOLED: скруглённая кнопка нового чата. */
    private const val STYLE_CSS = """
#fab {
    border-radius: 28px;
}
"""

    /** Ключи, которые трогает пресет — их же сбрасываем при выключении. */
    private val booleanKeys = listOf(
        "changecolor", "bubble_color",
        "hideread", "ghostmode_t", "ghostmode_r",
        "google_translate", "separategroups",
        "floating_bottom_bar", "shownamehome",
    )
    private val stringKeys = listOf(
        "changecolor_mode", "antirevoke", "antirevokestatus", "bottom_bar_mode",
    )
    private val intKeys = listOf(
        "primary_color", "background_color", "text_color",
        "bubble_left", "bubble_right", "floating_bottom_bar_radius",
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

        if (theme == Theme.AMOLED_STYLE) {
            val e = prefs.edit()
                // Плавающая нижняя панель-«таблетка» только с иконками
                .putBoolean("floating_bottom_bar", true)
                .putInt("floating_bottom_bar_radius", 32)
                .putString("bottom_bar_mode", "2")
                // Своё имя вместо «WhatsApp» в заголовке
                .putBoolean("shownamehome", true)
            // Свой CSS не трогаем, если он уже есть
            if (prefs.getString("custom_css", "").isNullOrBlank()) {
                e.putString("custom_css", STYLE_CSS)
            }
            e.apply()
        }
    }

    fun reset(prefs: SharedPreferences) {
        val e = prefs.edit()
        (booleanKeys + stringKeys + intKeys).forEach { e.remove(it) }
        if (prefs.getString("custom_css", "") == STYLE_CSS) e.remove("custom_css")
        e.remove("tg_mode_theme").apply()
    }
}
