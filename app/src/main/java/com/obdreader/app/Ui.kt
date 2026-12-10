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

    // Manrope, bundled in res/font (licence: assets/licenses/Manrope-OFL.txt). Android caches loaded fonts.
    // The design uses two weights: Regular for numbers and body, SemiBold for titles and labels.
    val regular: Typeface = c.resources.getFont(R.font.manrope_medium)
    val medium: Typeface = c.resources.getFont(R.font.manrope_semibold)
    val mono: Typeface = Typeface.create("monospace", Typeface.NORMAL)

    enum class Weight { REGULAR, MEDIUM }

    companion object {
        /**
         * Line spacing for paragraphs. It multiplies Manrope's own line height (about 1.37× its size),
         * so 1.05 gives the design's 1.4–1.5× lines.
         */
        const val PARAGRAPH = 1.05f
        /** Corner radius of every card and list (dp). */
        const val CARD_RADIUS = 12f
    }
    /** GHOST: no background, for a lesser action under a main one. */
    enum class Btn { PRIMARY, BRAND, SECONDARY, ON_DARK, DANGER, DANGER_TEXT, QUIET, GHOST }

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
                // the filler fills the height too: a row with any child not filling it takes the others' height as zero
                if (pair.size == 1) add(View(c), weight = 1f, height = ViewGroup.LayoutParams.MATCH_PARENT)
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
        maxLines: Int = Int.MAX_VALUE, center: Boolean = false, colorInt: Int? = null, spacing: Float = 1f,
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

    // The design's four text sizes: 12, 15, 20 and 32 (big numbers go larger).
    fun title(s: String, size: Float = 32f) = text(s, size, weight = Weight.MEDIUM).apply { letterSpacing = -0.02f }
    fun label(s: String, colorRes: Int = R.color.muted) = text(s, 12f, colorRes)
    fun body(s: String, colorRes: Int = R.color.text) = text(s, 15f, colorRes, spacing = PARAGRAPH)
    fun note(s: String, colorRes: Int = R.color.muted) = text(s, 12f, colorRes, spacing = 1.1f)

    /** Big number with a small unit after it. */
    fun bigValue(value: String, unit: String, size: Float = 32f, colorRes: Int = R.color.text, unitColorRes: Int = R.color.muted) =
        hbox(4, center = false) {
            gravity = Gravity.BOTTOM
            add(text(value, size, colorRes).apply { letterSpacing = -0.03f })
            if (unit.isNotEmpty()) add(text(unit, if (size >= 32f) 15f else 12f, unitColorRes).apply { setPadding(0, 0, 0, dp(size * 0.08f)) })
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
        setPadding(dp(12), dp(6), dp(12), dp(6))
        if (iconRes != null) add(icon(iconRes, fgRes, 14))
        add(text(s, 12f, fgRes, Weight.MEDIUM))
    }

    /** Chip on a dark card: tinted text and dot on a faint background. */
    fun heroChip(s: String, colorInt: Int): View = hbox(7) {
        background = shape(alpha(colorInt, 0.14f), 999f)
        setPadding(dp(11), dp(6), dp(11), dp(6))
        add(dot(colorInt))
        add(text(s, 12f, weight = Weight.MEDIUM, colorInt = colorInt))
    }

    /** Flat rounded card, no border or shadow (the grey page sets it apart). */
    fun card(pad: Int = 20, gap: Int = 12, dark: Boolean = false, block: LinearLayout.() -> Unit = {}): LinearLayout =
        vbox(gap, block).apply {
            background = shape(color(if (dark) R.color.hero_bg else R.color.surface), CARD_RADIUS)
            setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        }

    fun button(s: String, kind: Btn = Btn.PRIMARY, iconRes: Int? = null, height: Int = 56, onClick: () -> Unit): View {
        val (bg, fg) = when (kind) {
            Btn.PRIMARY -> R.color.ink to R.color.on_ink
            Btn.BRAND -> R.color.brand to R.color.on_brand
            Btn.SECONDARY -> R.color.fill to R.color.text
            Btn.ON_DARK -> R.color.hero_text to R.color.hero_bg
            Btn.DANGER -> R.color.danger to R.color.surface
            Btn.DANGER_TEXT -> R.color.surface to R.color.red_text
            Btn.QUIET -> R.color.surface2 to R.color.text
            Btn.GHOST -> null to R.color.text
        }
        return hbox(8) {
            gravity = Gravity.CENTER
            minimumHeight = dp(height)
            setPadding(dp(16), 0, dp(16), 0)
            val fgRes = if (kind == Btn.DANGER) R.color.hero_text else fg
            background = pressable(shape(bg?.let(::color) ?: Color.TRANSPARENT, height / 2f), onDark = kind == Btn.PRIMARY || kind == Btn.DANGER)
            if (iconRes != null) add(icon(iconRes, fgRes, 18))
            add(text(s, 15f, fgRes, Weight.MEDIUM, maxLines = 1))
            isClickable = true; isFocusable = true
            contentDescription = s
            setOnClickListener { onClick() }
            Motion.pressable(this)
        }
    }

    /** Small text link / pill. */
    fun pill(s: String, iconRes: Int? = null, onClick: () -> Unit): View = hbox(6) {
        gravity = Gravity.CENTER
        minimumHeight = dp(44)
        setPadding(dp(16), 0, dp(16), 0)
        background = pressable(shape(color(R.color.surface), 22f))
        if (iconRes != null) add(icon(iconRes, R.color.text, 16))
        add(text(s, 12f, weight = Weight.MEDIUM))
        isClickable = true; contentDescription = s
        setOnClickListener { onClick() }
        Motion.pressable(this)
    }

    fun link(s: String, colorRes: Int = R.color.blue_text, onClick: () -> Unit): TextView =
        text(s, 15f, colorRes, Weight.MEDIUM).apply {
            minHeight = dp(44); gravity = Gravity.CENTER_VERTICAL
            isClickable = true; setOnClickListener { onClick() }
        }

    /** Round icon button (back, refresh…). */
    fun roundButton(res: Int, description: String, onDark: Boolean = false, onClick: () -> Unit): View = FrameLayout(c).apply {
        background = pressable(shape(color(if (onDark) R.color.hero_soft else R.color.surface), 24f), onDark)
        addView(icon(res, if (onDark) R.color.hero_text else R.color.text, 18), FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
        contentDescription = description
        isClickable = true; setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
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
            if (sub != null) add(text(sub, 12f, R.color.muted))
            if (trailing != null && stackTrailing) add(text(trailing, 12f, trailingColorRes))
        }, weight = 1f)
        if (trailing != null && !stackTrailing) add(text(trailing, 12f, trailingColorRes, maxLines = 1).apply {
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
        background = shape(color(R.color.surface), CARD_RADIUS)
        setPadding(dp(20), dp(4), dp(20), dp(4))
        rows.forEachIndexed { i, r ->
            if (i > 0) add(divider(R.color.stroke))
            add(r)
        }
    }

    /** Label on the left, value on the right. */
    fun kv(label: String, value: String, valueColorRes: Int = R.color.text): View = hbox(16, center = false) {
        setPadding(0, dp(10), 0, dp(10))
        add(text(label, 15f, R.color.muted), weight = 1f)
        add(text(value, 15f, valueColorRes).apply { gravity = Gravity.END; setTextIsSelectable(true) }, weight = 1.3f)
    }

    /** Back button + centred title header used by detail screens. */
    fun header(titleText: String, onBack: () -> Unit, right: View? = null, sub: String? = null): View = hbox(8) {
        setPadding(dp(24), dp(16), dp(24), 0)
        add(roundButton(R.drawable.ic_back, "Back", onClick = onBack))
        add(vbox(2) {
            gravity = Gravity.CENTER_HORIZONTAL
            add(text(titleText, 15f, weight = Weight.MEDIUM, center = true, maxLines = 1))
            if (sub != null) add(text(sub, 12f, R.color.muted, center = true, maxLines = 1))
        }, weight = 1f)
        add(right ?: View(c), width = if (right == null) 48 else null, height = if (right == null) 48 else null)
    }

    /** Soft coloured notice box. */
    fun notice(s: CharSequence, fgRes: Int, bgRes: Int, iconRes: Int? = null): View = hbox(10, center = false) {
        background = shape(color(bgRes), CARD_RADIUS)
        setPadding(dp(16), dp(14), dp(16), dp(14))
        if (iconRes != null) add(icon(iconRes, fgRes, 18))
        add(text(s, 15f, fgRes, spacing = PARAGRAPH), weight = 1f)
    }
}

/** Sets a span of text in another of the app's fonts (TypefaceSpan takes a font only from Android 9). */
class FontSpan(private val font: Typeface) : android.text.style.MetricAffectingSpan() {
    override fun updateDrawState(tp: android.text.TextPaint) { tp.typeface = font }
    override fun updateMeasureState(tp: android.text.TextPaint) { tp.typeface = font }
}
