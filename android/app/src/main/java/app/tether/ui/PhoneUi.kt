package app.tether.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import app.tether.R

/** Shared spacing, controls and list rows for the phone tabs. */
internal class PhoneUi(private val context: Context) {
    fun dp(value: Int) = (resources.displayMetrics.density * value + 0.5f).toInt()
    fun color(id: Int) = context.getColor(id)
    private val resources get() = context.resources

    fun shape(color: Int, radius: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(color(color))
        cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), color(it)) }
    }

    fun press(background: Drawable? = null, radius: Int = 12) = RippleDrawable(
        ColorStateList.valueOf(color(R.color.phone_ripple)), background, shape(R.color.phone_mask, radius)
    )

    fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    fun horizontal() = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }

    fun label(value: CharSequence, size: Float, color: Int = R.color.text, medium: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color(color))
        includeFontPadding = false
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun heading(title: Int) = label(context.getString(title), 38f, medium = true).apply {
        setPaddingRelative(dp(20), dp(20), dp(20), dp(16))
        if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
    }

    fun header(title: TextView, menu: ImageButton) = horizontal().apply {
        addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        addView(menu, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) })
    }

    fun overflow(action: Int, select: () -> Unit) = iconButton(R.drawable.ic_ui_more_vert, R.string.phone_more_options) {}.apply {
        setOnClickListener { anchor ->
            PopupMenu(context, anchor, Gravity.END).apply {
                menu.add(action)
                setOnMenuItemClickListener { select(); true }
                show()
            }
        }
    }

    fun icon(resource: Int, color: Int) = ImageView(context).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color(color))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun iconButton(resource: Int, description: Int, color: Int = R.color.muted,
                   fill: Int? = null, radius: Int = 12, action: () -> Unit) = ImageButton(context).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color(color))
        scaleType = ImageView.ScaleType.CENTER
        background = press(fill?.let { shape(it, radius) }, radius)
        contentDescription = context.getString(description)
        setOnClickListener { action() }
    }

    fun button(on: View, action: () -> Unit) {
        on.isFocusable = true
        on.accessibilityDelegate = ButtonRole
        on.setOnClickListener { action() }
    }

    fun emptyState(title: Int, icon: Int, detail: Int? = null, action: Pair<Int, () -> Unit>? = null) = column().apply {
        gravity = Gravity.CENTER_HORIZONTAL
        setPaddingRelative(dp(24), dp(22), dp(24), dp(20))
        addView(icon(icon, R.color.accent).apply {
            background = shape(R.color.phone_selected, 16)
            setPadding(dp(11), dp(11), dp(11), dp(11))
        }, LinearLayout.LayoutParams(dp(46), dp(46)))
        addView(label(context.getString(title), 17f, medium = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        if (detail != null) addView(label(context.getString(detail), 14f, R.color.muted).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
        if (action != null) addView(label(context.getString(action.first), 14f, R.color.accent, medium = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
            background = press(shape(R.color.phone_selected, 14), 14)
            button(this, action.second)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(14) })
    }

    fun list() = ListView(context).apply {
        divider = null
        itemsCanFocus = true
        clipToPadding = false
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
    }

    fun row(name: String, subtitle: String? = null, meta: CharSequence? = null, highlighted: Boolean = false,
            leadingIcon: Int? = null, end: View? = null, action: (() -> Unit)? = null): View = column().apply {
        val line = horizontal().apply { minimumHeight = dp(66) }
        val main = horizontal().apply {
            minimumHeight = dp(66)
            setPaddingRelative(0, dp(8), dp(4), dp(8))
            if (action != null) {
                background = press()
                button(this, action)
            }
        }
        val avatar = if (leadingIcon != null) icon(leadingIcon, R.color.accent).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
        } else label(initial(name), 17f, R.color.accent, medium = true).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        avatar.background = shape(R.color.phone_avatar, 15)
        main.addView(avatar, LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(13) })
        val words = column().apply {
            addView(label(name, 17f, if (highlighted) R.color.bad else R.color.text, medium = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                textDirection = View.TEXT_DIRECTION_FIRST_STRONG
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            })
            if (subtitle != null) addView(label(subtitle, 13f, R.color.muted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        main.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        if (meta != null) main.addView(label(meta, 12f, R.color.muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(96)
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        line.addView(main, LinearLayout.LayoutParams(0, -2, 1f))
        if (end != null) line.addView(end, LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(line)
        addView(View(context).apply { setBackgroundColor(color(R.color.phone_line)) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { marginStart = dp(57) })
    }

    private fun initial(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        return trimmed.substring(0, trimmed.offsetByCodePoints(0, 1)).uppercase(resources.configuration.locales[0])
    }

    private object ButtonRole : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    }
}

internal class PhoneRows<T>(private val build: (T) -> View) : BaseAdapter() {
    var items: List<T> = emptyList()
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    override fun getCount() = items.size
    override fun getItem(position: Int) = items[position]
    override fun getItemId(position: Int) = position.toLong()
    override fun getView(position: Int, convertView: View?, parent: ViewGroup) = build(getItem(position))
}
