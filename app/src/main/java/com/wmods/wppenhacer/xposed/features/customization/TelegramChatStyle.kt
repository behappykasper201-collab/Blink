package com.wmods.wppenhacer.xposed.features.customization

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.ViewHookDispatcher
import com.wmods.wppenhacer.xposed.utils.Utils

/**
 * Blink: экран чата в стиле Telegram — шапка из «стеклянных» капсул
 * (кнопка назад кружком, имя в капсуле, кнопки справа в капсуле)
 * и поле ввода капсулой.
 */
class TelegramChatStyle(classLoader: ClassLoader, preferences: SharedPreferences) :
    Feature(classLoader, preferences) {

    private val isLight get() = xprefs.getString("tg_mode_theme", "") == "LIGHT"

    override fun doHook() {
        if (!xprefs.getBoolean("tg_chat_style", false)) return

        val contactId = Utils.getID("conversation_contact", "id")
        val toolbarId = Utils.getID("toolbar", "id")
        val entryId = Utils.getID("entry", "id")
        if (contactId <= 0 && entryId <= 0) return

        ViewHookDispatcher.onAttachedToWindow(this) { view ->
            try {
                when {
                    contactId > 0 && view.id == contactId -> view.post { styleHeader(view, toolbarId) }
                    entryId > 0 && view.id == entryId && view is EditText -> view.post { styleInput(view) }
                }
            } catch (t: Throwable) {
                log(t)
            }
        }
    }

    private fun glass(radiusDp: Float): GradientDrawable = GradientDrawable().apply {
        cornerRadius = Utils.dipToPixels(radiusDp).toFloat()
        if (isLight) {
            setColor(0xE6FFFFFF.toInt())
            setStroke(Utils.dipToPixels(1f), 0x1A000000)
        } else {
            setColor(0xD91C1C1E.toInt())
            setStroke(Utils.dipToPixels(1f), 0x26FFFFFF)
        }
    }

    private fun circle(): GradientDrawable = glass(0f).apply { shape = GradientDrawable.OVAL }

    private fun styleHeader(contact: View, toolbarId: Int) {
        // Ищем сам Toolbar среди предков
        var toolbar: ViewGroup? = null
        var p = contact.parent
        var depth = 0
        while (p is ViewGroup && depth < 6) {
            if ((toolbarId > 0 && p.id == toolbarId) || p.javaClass.name.contains("Toolbar")) {
                toolbar = p
                break
            }
            p = p.parent
            depth++
        }
        toolbar ?: return

        // Прозрачная шапка: видно фон чата
        toolbar.setBackgroundColor(Color.TRANSPARENT)
        (toolbar.parent as? View)?.let { parent ->
            if (parent.background != null) parent.setBackgroundColor(Color.TRANSPARENT)
        }

        val m = Utils.dipToPixels(4f)

        // Имя и аватар — в капсуле
        contact.background = glass(26f)
        contact.setPadding(
            Utils.dipToPixels(4f), contact.paddingTop,
            Utils.dipToPixels(14f), contact.paddingBottom
        )
        (contact.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.setMargins(m, m, m, m)
            contact.layoutParams = it
        }

        for (i in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(i)
            when {
                // Кнопка «назад» — кружок
                child is ImageButton -> {
                    child.background = circle()
                    (child.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                        it.setMargins(m * 2, m, 0, m)
                        child.layoutParams = it
                    }
                }
                // Кнопки справа (видео, звонок, меню) — одна капсула
                child is ViewGroup && child.javaClass.name.contains("ActionMenuView") -> {
                    child.background = glass(26f)
                    child.setPadding(m, 0, m, 0)
                    (child.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
                        it.setMargins(0, m, m * 2, m)
                        child.layoutParams = it
                    }
                }
            }
        }
    }

    private fun styleInput(entry: EditText) {
        val rootWidth = entry.rootView.width
        // Контейнер поля ввода: первый предок с фоном и не на всю ширину
        var target: View? = null
        var p: View? = entry.parent as? View
        var depth = 0
        while (p != null && depth < 4) {
            if (p.background != null && p.width in 1 until rootWidth) {
                target = p
                break
            }
            p = p.parent as? View
            depth++
        }
        (target ?: return).background = glass(26f)
    }

    override fun getPluginName(): String = "Telegram Chat Style"
}
