package com.wmods.wppenhacer.xposed.features.customization

import android.content.SharedPreferences
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.Checkable
import android.widget.TextView
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.core.devkit.Unobfuscator
import com.wmods.wppenhacer.xposed.utils.Utils
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.WeakHashMap

/**
 * Blink: фильтры чатов сверху выглядят как папки Telegram —
 * одна общая «капсула», внутри вкладки, выбранная подсвечена.
 */
class TelegramFolders(classLoader: ClassLoader, preferences: SharedPreferences) :
    Feature(classLoader, preferences) {

    private val styledContainers = WeakHashMap<ViewGroup, Boolean>()
    private val itemViewFieldCache = HashMap<Class<*>, Field?>()

    private val isLight get() = xprefs.getString("tg_mode_theme", "") == "LIGHT"
    private val containerColor get() = if (isLight) 0xFFF1F1F4.toInt() else 0xFF1C1C1E.toInt()
    private val selectedColor get() = if (isLight) 0xFFFFFFFF.toInt() else 0xFF2C2C2E.toInt()
    private val selectedText get() = if (isLight) Color.BLACK else Color.WHITE
    private val normalText get() = if (isLight) 0xFF707579.toInt() else 0xFF8E8E93.toInt()

    override fun doHook() {
        if (!xprefs.getBoolean("tg_folders", false)) return

        val adapterClass = Unobfuscator.loadFilterAdaperClass(classLoader)

        // onBindViewHolder(holder, position): (объект, int) -> void
        val bindMethods = adapterClass.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                    m.returnType == Void.TYPE &&
                    m.parameterTypes.size == 2 &&
                    !m.parameterTypes[0].isPrimitive &&
                    m.parameterTypes[1] == Int::class.javaPrimitiveType
        }
        if (bindMethods.isEmpty()) {
            log("bind method not found")
            return
        }

        bindMethods.forEach { method ->
            method.hook {
                after {
                    val holder = args[0] ?: return@after
                    val itemView = findItemView(holder) ?: return@after
                    itemView.post { onChipBound(itemView) }
                }
            }
        }
    }

    /** ViewHolder.itemView — публичное поле View в самом базовом классе. */
    private fun findItemView(holder: Any): View? {
        val cls = holder.javaClass
        val field = itemViewFieldCache.getOrPut(cls) {
            var c: Class<*>? = cls
            var found: Field? = null
            while (c != null && c != Any::class.java) {
                c.declaredFields.firstOrNull {
                    Modifier.isPublic(it.modifiers) && View::class.java.isAssignableFrom(it.type)
                }?.let { found = it }
                c = c.superclass
            }
            found?.apply { isAccessible = true }
        }
        return field?.get(holder) as? View
    }

    private fun onChipBound(chip: View) {
        val container = chip.parent as? ViewGroup ?: return
        if (styledContainers[container] != true) {
            styledContainers[container] = true
            styleContainer(container)
            container.viewTreeObserver.addOnPreDrawListener(object :
                ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (!container.isAttachedToWindow) {
                        container.viewTreeObserver.removeOnPreDrawListener(this)
                        styledContainers.remove(container)
                        return true
                    }
                    for (i in 0 until container.childCount) styleChip(container.getChildAt(i))
                    return true
                }
            })
        }
        styleChip(chip)
    }

    private fun styleContainer(container: ViewGroup) {
        // Капсула и подсветка выбранной папки рисуются фоном списка
        container.background = FoldersDrawable(container)
        val pad = Utils.dipToPixels(4f)
        container.setPadding(pad, container.paddingTop, pad, container.paddingBottom)
        container.clipToPadding = false
        (container.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            val side = Utils.dipToPixels(12f)
            if (lp.leftMargin != side || lp.rightMargin != side) {
                lp.leftMargin = side
                lp.rightMargin = side
                container.layoutParams = lp
            }
        }
    }

    private fun isChipSelected(view: View): Boolean {
        if (view.isSelected || view.isActivated) return true
        if (view is Checkable && view.isChecked) return true
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) if (isChipSelected(view.getChildAt(i))) return true
        }
        return false
    }

    private fun styleChip(chip: View) {
        // Свой фон чипа (рамку и заливку) прячем — его рисует FoldersDrawable
        hideOwnBackground(chip)
        val selected = isChipSelected(chip)
        val key = if (selected) 1 else 0
        if (chip.getTag(TAG_STATE) == key) return
        chip.setTag(TAG_STATE, key)
        applyTextColor(chip, if (selected) selectedText else normalText)
        (chip.parent as? View)?.invalidate()
    }

    private fun hideOwnBackground(view: View) {
        view.background?.let { if (it.alpha != 0) it.mutate().alpha = 0 }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) hideOwnBackground(view.getChildAt(i))
        }
    }

    private inner class FoldersDrawable(private val container: ViewGroup) :
        android.graphics.drawable.Drawable() {

        private val capsule = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        private val pill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: android.graphics.Canvas) {
            capsule.color = containerColor
            pill.color = selectedColor
            val inset = Utils.dipToPixels(2f).toFloat()
            val r = android.graphics.RectF(
                bounds.left + inset, bounds.top + inset,
                bounds.right - inset, bounds.bottom - inset
            )
            canvas.drawRoundRect(r, r.height() / 2, r.height() / 2, capsule)

            val ph = minOf(Utils.dipToPixels(36f).toFloat(), r.height() - inset * 2)
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child.visibility != View.VISIBLE || !isChipSelected(child)) continue
                val l = child.left + child.translationX + inset
                val rr = child.right + child.translationX - inset
                val cy = (child.top + child.bottom) / 2f + child.translationY
                canvas.drawRoundRect(
                    android.graphics.RectF(l, cy - ph / 2, rr, cy + ph / 2),
                    ph / 2, ph / 2, pill
                )
            }
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun applyTextColor(view: View, color: Int) {
        if (view is TextView) view.setTextColor(color)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) applyTextColor(view.getChildAt(i), color)
        }
    }

    override fun getPluginName(): String = "Telegram Folders"

    companion object {
        private const val TAG_STATE = 0x7B11AC01
    }
}
