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

    /** Старый CSS из прошлой версии Blink — чтобы корректно заменить его. */
    private const val OLD_STYLE_CSS = """
#fab {
    border-radius: 28px;
}
"""

    /** CSS в стиле Telegram: поиск-«таблетка», скруглённая кнопка. */
    private const val STYLE_CSS = """
#my_search_bar {
    border-radius: 24px;
}
#fab {
    border-radius: 28px;
}
"""

    /** Вкладки WhatsApp, которые прячем: Сообщества (600) и Инструменты (700). */
    private val HIDDEN_TABS = setOf("600", "700")

    /** Ключи, которые трогает пресет — их же сбрасываем при выключении. */
    private val booleanKeys = listOf(
        "changecolor", "bubble_color",
        "hideread", "ghostmode_t", "ghostmode_r",
        "google_translate", "separategroups",
        "floating_bottom_bar", "shownamehome", "metaai", "tg_folders", "floating_bottom_bar_compact", "tg_chat_style", "filterseen",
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
            // Папки сверху (фильтры чатов) вместо отдельной вкладки «Группы»
            .remove("separategroups")
            // Убрать Meta AI: кнопку над «+» и подсказку в поиске
            .putBoolean("metaai", true)
            // Папки сверху в виде «капсулы», как в Telegram
            .putBoolean("tg_folders", true)
            // Показать ряд фильтров/папок над чатами (по умолчанию модуль его прячет)
            .putBoolean("filterseen", true)
            // Экран чата: шапка и поле ввода «стеклянными» капсулами
            .putBoolean("tg_chat_style", true)
            // Нижняя панель как в Telegram: плавающая, только иконки, без лишних вкладок
            .putBoolean("floating_bottom_bar", true)
            .putInt("floating_bottom_bar_radius", 30)
            .putBoolean("floating_bottom_bar_compact", true)
            .putString("bottom_bar_mode", "2")
            .putStringSet("hidetabs", HIDDEN_TABS)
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

        val e = prefs.edit()
        if (theme == Theme.AMOLED_STYLE) {
            // Своё имя вместо «WhatsApp» в заголовке
            e.putBoolean("shownamehome", true)
        }
        // Свой CSS пользователя не трогаем
        val css = prefs.getString("custom_css", "")
        if (css.isNullOrBlank() || css == OLD_STYLE_CSS || css == STYLE_CSS) {
            e.putString("custom_css", STYLE_CSS)
        }
        e.apply()
    }

    fun reset(prefs: SharedPreferences) {
        val e = prefs.edit()
        (booleanKeys + stringKeys + intKeys).forEach { e.remove(it) }
        val css = prefs.getString("custom_css", "")
        if (css == STYLE_CSS || css == OLD_STYLE_CSS) e.remove("custom_css")
        e.remove("hidetabs")
        e.remove("tg_mode_theme").apply()
    }
}
