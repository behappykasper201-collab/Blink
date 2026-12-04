package com.wmods.wppenhacer.xposed.features.customization

import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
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
        container.background = GradientDrawable().apply {
            cornerRadius = Utils.dipToPixels(22f).toFloat()
            setColor(containerColor)
        }
        val pad = Utils.dipToPixels(4f)
        container.setPadding(pad, pad, pad, pad)
        container.clipToPadding = false
        (container.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            val side = Utils.dipToPixels(12f)
            lp.leftMargin = side
            lp.rightMargin = side
            lp.topMargin = Utils.dipToPixels(6f)
            lp.bottomMargin = Utils.dipToPixels(6f)
            container.layoutParams = lp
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
        val selected = isChipSelected(chip)
        val key = if (selected) 1 else 0
        if (chip.getTag(TAG_STATE) == key) return
        chip.setTag(TAG_STATE, key)

        val bg: android.graphics.drawable.Drawable = if (selected) {
            GradientDrawable().apply {
                cornerRadius = Utils.dipToPixels(18f).toFloat()
                setColor(selectedColor)
            }
        } else ColorDrawable(Color.TRANSPARENT)

        // У Material Chip свой фон: если его нельзя заменить — красим хотя бы текст
        try {
            chip.background = bg
        } catch (_: Throwable) {
        }
        if (chip.background !== bg) {
            setChipColorsReflective(chip, if (selected) selectedColor else Color.TRANSPARENT)
        }
        applyTextColor(chip, if (selected) selectedText else normalText)
    }

    /** Попытка через методы Chip (если их имена не обфусцированы). */
    private fun setChipColorsReflective(chip: View, color: Int) {
        val csl = android.content.res.ColorStateList.valueOf(color)
        var c: Class<*>? = chip.javaClass
        while (c != null && c != View::class.java) {
            c.declaredMethods.firstOrNull { it.name == "setChipBackgroundColor" }?.let {
                runCatching { it.isAccessible = true; it.invoke(chip, csl) }
            }
            c.declaredMethods.firstOrNull {
                it.name == "setChipStrokeWidth" && it.parameterTypes.contentEquals(arrayOf(Float::class.javaPrimitiveType))
            }?.let { runCatching { it.isAccessible = true; it.invoke(chip, 0f) } }
            c = c.superclass
        }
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
