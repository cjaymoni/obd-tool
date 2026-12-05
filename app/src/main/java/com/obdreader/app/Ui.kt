package com.obdreader.app

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Small view-building toolkit for the screens (UI-owned). Plain framework views only.
 * Colours always come from @color tokens so light and dark both work.
 */
class Ui(val c: Context) {
    private val density = c.resources.displayMetrics.density

    fun dp(v: Number): Int = (v.toFloat() * density).roundToInt()
    fun color(res: Int): Int = c.getColor(res)

    // Inter, bundled in res/font (licence: assets/licenses/Inter-OFL.txt). Android caches loaded fonts.
    val regular: Typeface = c.resources.getFont(R.font.inter_regular)
    val medium: Typeface = c.resources.getFont(R.font.inter_medium)
    val mono: Typeface = Typeface.create("monospace", Typeface.NORMAL)

    enum class Weight { REGULAR, MEDIUM }

    companion object {
        /**
         * Line spacing for paragraphs. It multiplies Inter's own line height (about 1.2× its size),
         * so 1.15 gives the design's 1.4× lines. 1.4 here made paragraphs a fifth taller than designed.
         */
        const val PARAGRAPH = 1.15f
    }
    enum class Btn { PRIMARY, SECONDARY, ON_DARK, DANGER, DANGER_TEXT, QUIET }

    // ------------------------------------------------------------------ layout

    /** Vertical box; [gap] dp between children (via a transparent divider, so GONE children don't leave holes). */
    fun vbox(gap: Int = 0, block: LinearLayout.() -> Unit = {}): LinearLayout = box(LinearLayout.VERTICAL, gap, null, block)

    /** Horizontal box, children centred vertically by default (the block may still override gravity). */
    fun hbox(gap: Int = 0, center: Boolean = true, block: LinearLayout.() -> Unit = {}): LinearLayout =
        box(LinearLayout.HORIZONTAL, gap, if (center) Gravity.CENTER_VERTICAL else null, block)

    private fun box(orientation: Int, gap: Int, gravity: Int? = null, block: LinearLayout.() -> Unit) = LinearLayout(c).apply {
        this.orientation = orientation
        if (gravity != null) this.gravity = gravity
        if (gap > 0) {
            dividerDrawable = GradientDrawable().apply { setSize(dp(gap), dp(gap)); setColor(Color.TRANSPARENT) }
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        }
        block()
    }

    /**
     * Adds [v]: full width in a vertical box, wrap in a horizontal one; [weight] > 0 stretches it.
     * A fixed size the view already has (icons, dots, tiles) is kept unless [width] / [height] override it.
     */
    fun LinearLayout.add(v: View, weight: Float = 0f, width: Int? = null, height: Int? = null): View {
        val vertical = orientation == LinearLayout.VERTICAL
        val preset = v.layoutParams
        val w = width?.let { if (it > 0) dp(it) else it }
            ?: preset?.width?.takeIf { it > 0 && weight == 0f }
            ?: if (weight > 0f && !vertical) 0 else if (vertical) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT
        val h = height?.let { if (it > 0) dp(it) else it }
            ?: preset?.height?.takeIf { it > 0 }
            ?: if (weight > 0f && vertical) 0 else if (v.javaClass == View::class.java) 1 else ViewGroup.LayoutParams.WRAP_CONTENT
        addView(v, LinearLayout.LayoutParams(w, h, weight))
        return v
    }

    /** Two equal columns per row. */
    fun grid2(items: List<View>, gap: Int = 10): LinearLayout = vbox(gap) {
        items.chunked(2).forEach { pair ->
            add(hbox(gap, center = false) {
                // same height side by side, even when one wraps to more lines (large text, an extra line)
                pair.forEach { add(it, weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT) }
                if (pair.size == 1) add(View(c), weight = 1f)
            })
        }
    }

    fun padded(v: View, h: Int = 16, top: Int = 0, bottom: Int = 0): View =
        v.apply { setPadding(dp(h), dp(top), dp(h), dp(bottom)) }

    fun space(h: Int): View = View(c).apply { minimumHeight = dp(h) }

    fun divider(colorRes: Int = R.color.stroke): View = View(c).apply {
        setBackgroundColor(color(colorRes)); minimumHeight = 1
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
    }

    // ------------------------------------------------------------------ drawables

    fun shape(fill: Int, radiusDp: Float, stroke: Int? = null, strokeDp: Float = 1f): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill); cornerRadius = radiusDp * density
            if (stroke != null) setStroke((strokeDp * density).roundToInt().coerceAtLeast(1), stroke)
        }

    /** A shape that ripples when tapped. */
    fun pressable(base: Drawable, onDark: Boolean = false): Drawable =
        RippleDrawable(ColorStateList.valueOf(alpha(color(if (onDark) R.color.hero_text else R.color.text), if (onDark) 0.2f else 0.12f)), base, null)

    /**
     * Soft lift: a faint, diffuse shadow instead of Android's default dark one. On Android 9+ the shadow
     * colour is tinted from the text token at low alpha; older phones get a hairline border instead.
     */
    fun View.lift(level: Int = 3) {
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            elevation = dp(level).toFloat()
            outlineSpotShadowColor = alpha(color(R.color.text), 0.16f)
            outlineAmbientShadowColor = alpha(color(R.color.text), 0.05f)
        } else {
            (background as? GradientDrawable)?.setStroke(1, color(R.color.stroke))
        }
    }

    fun alpha(color: Int, a: Float): Int = Color.argb((a * 255).roundToInt(), Color.red(color), Color.green(color), Color.blue(color))

    // ------------------------------------------------------------------ text

    fun text(
        s: CharSequence, size: Float = 15f, colorRes: Int = R.color.text, weight: Weight = Weight.REGULAR,
        maxLines: Int = Int.MAX_VALUE, center: Boolean = false, colorInt: Int? = null, spacing: Float = 1.25f,
    ): TextView = TextView(c).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(colorInt ?: color(colorRes))
        typeface = if (weight == Weight.MEDIUM) medium else regular
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        setLineSpacing(0f, spacing)
        if (maxLines != Int.MAX_VALUE) { this.maxLines = maxLines; ellipsize = TextUtils.TruncateAt.END }
        if (center) gravity = Gravity.CENTER
    }

    fun title(s: String, size: Float = 28f) = text(s, size, weight = Weight.MEDIUM).apply { letterSpacing = -0.02f }
    fun label(s: String, colorRes: Int = R.color.muted) = text(s, 13f, colorRes, Weight.MEDIUM)
    fun body(s: String, colorRes: Int = R.color.text) = text(s, 15f, colorRes, spacing = PARAGRAPH)
    fun note(s: String, colorRes: Int = R.color.muted) = text(s, 13f, colorRes, spacing = PARAGRAPH)

    /** Big number with a small unit after it. */
    fun bigValue(value: String, unit: String, size: Float = 32f, colorRes: Int = R.color.text, unitColorRes: Int = R.color.muted) =
        hbox(4, center = false) {
            gravity = Gravity.BOTTOM
            add(text(value, size, colorRes, Weight.MEDIUM).apply { letterSpacing = -0.03f })
            if (unit.isNotEmpty()) add(text(unit, size * 0.45f + 1, unitColorRes, Weight.MEDIUM).apply { setPadding(0, 0, 0, dp(size * 0.06f)) })
        }

    // ------------------------------------------------------------------ pieces

    fun icon(res: Int, colorRes: Int = R.color.text, sizeDp: Int = 20, colorInt: Int? = null): ImageView = ImageView(c).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(colorInt ?: color(colorRes))
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Fixed-size icon inside a rounded square/circle. */
    fun iconTile(res: Int, fgRes: Int, bgColor: Int, size: Int = 40, iconSize: Int = 20, radius: Float = 12f): FrameLayout =
        FrameLayout(c).apply {
            background = shape(bgColor, radius)
            addView(icon(res, fgRes, iconSize), FrameLayout.LayoutParams(dp(iconSize), dp(iconSize), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        }

    fun dot(colorInt: Int, sizeDp: Int = 8): View = View(c).apply {
        background = shape(colorInt, sizeDp / 2f)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
    }

    fun chip(s: String, fgRes: Int, bgRes: Int, iconRes: Int? = null): View = hbox(6) {
        background = shape(color(bgRes), 999f)
        setPadding(dp(10), dp(5), dp(10), dp(5))
        if (iconRes != null) add(icon(iconRes, fgRes, 14))
        add(text(s, 13f, fgRes, Weight.MEDIUM))
    }

    /** Chip on a dark card: tinted text and dot on a faint background. */
    fun heroChip(s: String, colorInt: Int): View = hbox(7) {
        background = shape(alpha(colorInt, 0.14f), 999f)
        setPadding(dp(11), dp(6), dp(11), dp(6))
        add(dot(colorInt))
        add(text(s, 13f, weight = Weight.MEDIUM, colorInt = colorInt))
    }

    fun card(pad: Int = 18, gap: Int = 12, dark: Boolean = false, block: LinearLayout.() -> Unit = {}): LinearLayout =
        vbox(gap, block).apply {
            background = shape(color(if (dark) R.color.hero_bg else R.color.surface), 24f)
            setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
            lift(if (dark) 8 else 3)
        }

    fun button(s: String, kind: Btn = Btn.PRIMARY, iconRes: Int? = null, height: Int = 56, onClick: () -> Unit): View {
        val (bg, fg) = when (kind) {
            Btn.PRIMARY -> R.color.ink to R.color.on_ink
            Btn.SECONDARY -> R.color.surface to R.color.text
            Btn.ON_DARK -> R.color.hero_text to R.color.hero_bg
            Btn.DANGER -> R.color.danger to R.color.surface
            Btn.DANGER_TEXT -> R.color.surface to R.color.red_text
            Btn.QUIET -> R.color.surface2 to R.color.text
        }
        return hbox(8) {
            gravity = Gravity.CENTER
            minimumHeight = dp(height)
            setPadding(dp(16), 0, dp(16), 0)
            val fgRes = if (kind == Btn.DANGER) R.color.hero_text else fg
            background = pressable(shape(color(bg), 16f), onDark = kind == Btn.PRIMARY || kind == Btn.DANGER)
            if (kind == Btn.SECONDARY || kind == Btn.DANGER_TEXT) lift()
            if (iconRes != null) add(icon(iconRes, fgRes, 18))
            add(text(s, 16f, fgRes, Weight.MEDIUM, maxLines = 1))
            isClickable = true; isFocusable = true
            contentDescription = s
            setOnClickListener { onClick() }
            Motion.pressable(this)
        }
    }

    /** Small text link / pill. */
    fun pill(s: String, iconRes: Int? = null, onClick: () -> Unit): View = hbox(6) {
        gravity = Gravity.CENTER
        minimumHeight = dp(40)
        setPadding(dp(14), 0, dp(14), 0)
        background = pressable(shape(color(R.color.surface), 20f))
        lift()
        if (iconRes != null) add(icon(iconRes, R.color.text, 16))
        add(text(s, 13.5f, weight = Weight.MEDIUM))
        isClickable = true; contentDescription = s
        setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    fun link(s: String, colorRes: Int = R.color.blue_text, onClick: () -> Unit): TextView =
        text(s, 14.5f, colorRes, Weight.MEDIUM).apply {
            minHeight = dp(44); gravity = Gravity.CENTER_VERTICAL
            isClickable = true; setOnClickListener { onClick() }
        }

    /** Round icon button (back, refresh…). */
    fun roundButton(res: Int, description: String, onDark: Boolean = false, onClick: () -> Unit): View = FrameLayout(c).apply {
        background = pressable(shape(color(if (onDark) R.color.hero_soft else R.color.surface), 22f), onDark)
        if (!onDark) lift()
        addView(icon(res, if (onDark) R.color.hero_text else R.color.text, 20), FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        contentDescription = description
        isClickable = true; setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        Motion.pressable(this)
    }

    /** One row of a list card: optional leading view, title + sub, trailing text, chevron. */
    fun row(
        title: String, sub: String? = null, trailing: String? = null, trailingColorRes: Int = R.color.muted,
        leading: View? = null, chevron: Boolean = true, titleWeight: Weight = Weight.MEDIUM, onClick: (() -> Unit)? = null,
    ): View = hbox(12) {
        minimumHeight = dp(if (sub == null) 56 else 64)
        setPadding(0, dp(8), 0, dp(8))
        // With very large text there's no room for both side by side: the title would break a letter per line.
        val stackTrailing = c.resources.configuration.fontScale >= 1.5f
        if (leading != null) add(leading)
        add(vbox(2) {
            add(text(title, 15f, weight = titleWeight))
            if (sub != null) add(text(sub, 13f, R.color.muted))
            if (trailing != null && stackTrailing) add(text(trailing, 13f, trailingColorRes, Weight.MEDIUM))
        }, weight = 1f)
        if (trailing != null && !stackTrailing) add(text(trailing, 13f, trailingColorRes, Weight.MEDIUM, maxLines = 1).apply {
            maxWidth = (c.resources.displayMetrics.widthPixels * 0.45f).toInt()   // never squeeze the title out
        })
        if (chevron && onClick != null) add(icon(R.drawable.ic_chevron, R.color.muted, 16))
        if (onClick != null) {
            background = pressable(shape(Color.TRANSPARENT, 12f))
            isClickable = true; setOnClickListener { onClick() }
        }
    }

    /** White card holding rows separated by thin dividers. */
    fun listCard(rows: List<View>): LinearLayout = vbox {
        background = shape(color(R.color.surface), 24f)
        lift()
        setPadding(dp(16), dp(2), dp(16), dp(2))
        rows.forEachIndexed { i, r ->
            if (i > 0) add(divider(R.color.bg))
            add(r)
        }
    }

    /** Label on the left, value on the right. */
    fun kv(label: String, value: String, valueColorRes: Int = R.color.text): View = hbox(16, center = false) {
        setPadding(0, dp(9), 0, dp(9))
        add(text(label, 13.5f, R.color.muted), weight = 1f)
        add(text(value, 13.5f, valueColorRes, Weight.MEDIUM).apply { gravity = Gravity.END; setTextIsSelectable(true) }, weight = 1.3f)
    }

    /** Back button + centred title header used by detail screens. */
    fun header(titleText: String, onBack: () -> Unit, right: View? = null): View = hbox {
        setPadding(dp(16), dp(12), dp(16), 0)
        add(roundButton(R.drawable.ic_back, "Back", onClick = onBack))
        add(text(titleText, 16f, weight = Weight.MEDIUM, center = true, maxLines = 1), weight = 1f)
        add(right ?: View(c), width = if (right == null) 44 else null, height = if (right == null) 44 else null)
    }

    /** Soft coloured notice box. */
    fun notice(s: CharSequence, fgRes: Int, bgRes: Int, iconRes: Int? = null): View = hbox(10, center = false) {
        background = shape(color(bgRes), 14f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        if (iconRes != null) add(icon(iconRes, fgRes, 18))
        add(text(s, 13.5f, fgRes, spacing = PARAGRAPH), weight = 1f)
    }
}
