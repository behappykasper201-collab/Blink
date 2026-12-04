package com.wmods.wppenhacer.xposed.features.customization

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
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
        if (toolbar.getTag(TAG_STYLED) == true) {
            toolbar.invalidate()
            return
        }
        toolbar.setTag(TAG_STYLED, true)

        (toolbar.parent as? View)?.let { parent ->
            if (parent.background != null) parent.setBackgroundColor(Color.TRANSPARENT)
        }
        // Капсулы рисуются фоном самого Toolbar — по реальным позициям кнопок
        toolbar.background = HeaderGlassDrawable(toolbar, contact)
        toolbar.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> v.invalidate() }

        // Шапка поверх переписки: обои чата видны за капсулами, как в Telegram
        toolbar.post { overlayHeader(toolbar) }
    }

    /**
     * Ищем блок шапки (Toolbar или его контейнер) и блок под ним,
     * затягиваем нижний блок наверх отрицательным отступом,
     * а шапку поднимаем по Z, чтобы она рисовалась поверх.
     */
    private fun overlayHeader(toolbar: ViewGroup) {
        var header: View = toolbar
        var depth = 0
        while (depth < 5) {
            val parent = header.parent as? ViewGroup ?: return
            if (header !== toolbar && header.background is android.graphics.drawable.ColorDrawable) {
                header.setBackgroundColor(Color.TRANSPARENT)
            }
            val index = parent.indexOfChild(header)
            val below = (index + 1 until parent.childCount)
                .map { parent.getChildAt(it) }
                .firstOrNull { it.visibility == View.VISIBLE && it.top >= header.bottom - 2 && it.height > header.height }
            if (below != null) {
                val lp = below.layoutParams as? ViewGroup.MarginLayoutParams ?: return
                header.translationZ = Utils.dipToPixels(8f).toFloat()
                header.elevation = 0f
                fun apply() {
                    val h = header.height
                    if (h > 0 && lp.topMargin != -h) {
                        lp.topMargin = -h
                        below.layoutParams = lp
                    }
                }
                apply()
                header.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> header.post { apply() } }
                return
            }
            header = parent
            depth++
        }
    }

    private inner class HeaderGlassDrawable(
        private val toolbar: ViewGroup,
        private val contact: View,
    ) : android.graphics.drawable.Drawable() {

        private val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isLight) 0xE6FFFFFF.toInt() else 0xE62C2C2E.toInt()
        }
        private val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = Utils.dipToPixels(1f).toFloat()
            color = if (isLight) 0x1A000000 else 0x26FFFFFF
        }
        private val tmp = IntArray(2)
        private val base = IntArray(2)

        private fun rectOf(v: View): android.graphics.RectF {
            toolbar.getLocationInWindow(base)
            v.getLocationInWindow(tmp)
            val l = (tmp[0] - base[0]).toFloat()
            val t = (tmp[1] - base[1]).toFloat()
            return android.graphics.RectF(l, t, l + v.width, t + v.height)
        }

        private fun collect(v: View, out: MutableList<View>, depth: Int) {
            if (v !== toolbar) out.add(v)
            if (v is ViewGroup && depth < 6 && v !== contact) {
                for (i in 0 until v.childCount) collect(v.getChildAt(i), out, depth + 1)
            }
        }

        private fun pill(c: android.graphics.Canvas, l: Float, r: Float) {
            val h = Utils.dipToPixels(40f).toFloat()
            val cy = bounds.height() / 2f
            val rect = android.graphics.RectF(l, cy - h / 2, r, cy + h / 2)
            c.drawRoundRect(rect, h / 2, h / 2, fill)
            c.drawRoundRect(rect, h / 2, h / 2, stroke)
        }

        override fun draw(canvas: android.graphics.Canvas) {
            if (!contact.isShown || contact.width == 0) return
            val pad = Utils.dipToPixels(6f).toFloat()
            val contactRect = rectOf(contact)
            val views = ArrayList<View>()
            collect(toolbar, views, 0)

            val minAv = Utils.dipToPixels(24f)
            val maxAv = Utils.dipToPixels(64f)
            // Аватар: квадратная картинка слева от имени
            val avatar = views.filter {
                it is android.widget.ImageView && it.isShown &&
                        it.width in minAv..maxAv && kotlin.math.abs(it.width - it.height) < Utils.dipToPixels(4f)
            }.map { it to rectOf(it) }
                .filter { it.second.right <= contactRect.left + pad && it.second.centerY() in contactRect.top..contactRect.bottom }
                .maxByOrNull { it.second.left }

            // Стрелка «назад»: самая левая картинка левее аватара
            val limit = avatar?.second?.left ?: contactRect.left
            val arrow = views.filter { it is android.widget.ImageView && it.isShown && it !== avatar?.first }
                .map { rectOf(it) }
                .filter { it.right <= limit + pad && it.width() > 0 }
                .minByOrNull { it.left }

            val gap = Utils.dipToPixels(6f).toFloat()
            val edge = Utils.dipToPixels(8f).toFloat()
            val w = bounds.width().toFloat()

            // Капсула кнопок справа — считаем первой, чтобы имя в неё не залезало
            var menuLeft = w
            views.firstOrNull { it is ViewGroup && it.javaClass.name.contains("ActionMenuView") && it.isShown && it.width > 0 }
                ?.let {
                    val r = rectOf(it)
                    val l = r.left + Utils.dipToPixels(2f)
                    pill(canvas, l, minOf(r.right - Utils.dipToPixels(2f), w - edge))
                    menuLeft = l
                }

            // Кружок «назад», не вылезая за край экрана
            var circleRight = 0f
            arrow?.let {
                val r = Utils.dipToPixels(20f).toFloat()
                val cx = maxOf(it.centerX(), edge + r)
                val cy = bounds.height() / 2f
                canvas.drawCircle(cx, cy, r, fill)
                canvas.drawCircle(cx, cy, r, stroke)
                circleRight = cx + r
            }

            // Капсула: аватар + имя, по ширине текста
            val left = maxOf((avatar?.second?.left ?: contactRect.left) - Utils.dipToPixels(4f), circleRight + gap)
            var textRight = 0f
            val texts = ArrayList<View>()
            collectAll(contact, texts)
            texts.filterIsInstance<android.widget.TextView>().filter { it.isShown && it.width > 0 }.forEach { tv ->
                val layout = tv.layout ?: return@forEach
                var lw = 0f
                for (i in 0 until layout.lineCount) lw = maxOf(lw, layout.getLineWidth(i))
                val r = rectOf(tv)
                textRight = maxOf(textRight, r.left + tv.compoundPaddingLeft + lw)
            }
            val right = if (textRight > 0f) textRight + Utils.dipToPixels(16f) else contactRect.right
            pill(canvas, left, minOf(right, menuLeft - gap))
        }

        private fun collectAll(v: View, out: MutableList<View>) {
            out.add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) collectAll(v.getChildAt(i), out)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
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

    companion object {
        private const val TAG_STYLED = 0x7B11AC02
    }
}
