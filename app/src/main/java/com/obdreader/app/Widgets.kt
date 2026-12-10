package com.obdreader.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 270° instrument dial for the dark Live card: ticks, red zone, value arc with a glowing tip. */
class DialView(context: Context) : View(context) {
    var maxValue = 8000f
    var redFrom: Float? = null
    var unit = ""
    var maxLabel = "8k"
    /** The reading. The number shows it at once; the arc glides to it in [READING_ANIM_MS]. */
    var value: Float? = null
        set(v) {
            val first = field == null
            field = v
            contentDescription = "${v?.let { format(it) } ?: "no reading"} $unit"
            animator?.cancel()
            if (v == null || first) { shown = v ?: 0f; invalidate(); return }
            animator = android.animation.ValueAnimator.ofFloat(shown, v).apply {
                duration = READING_ANIM_MS
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    private var shown = 0f
    private var animator: android.animation.ValueAnimator? = null

    private val d = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity
    private val text = context.getColor(R.color.hero_text)
    private val muted = context.getColor(R.color.hero_muted)
    private val red = context.getColor(R.color.hero_red)
    private val track = context.getColor(R.color.hero_track)

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = text; textAlign = Paint.Align.CENTER; textSize = 30 * sp
        typeface = context.resources.getFont(R.font.manrope_semibold)
        fontFeatureSettings = "tnum"; letterSpacing = -0.03f
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = muted; textAlign = Paint.Align.CENTER; textSize = 12 * sp }
    private val oval = RectF()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension((152 * d).toInt(), (136 * d).toInt())

    private fun format(v: Float) = if (maxValue >= 1000) "%,d".format(v.toInt()) else v.toInt().toString()

    /**
     * The dial is a fixed size but the number follows the phone's text size, so with large text
     * "4,182" would run into the ticks. Shrink it to fit inside them, sized for the widest reading
     * (digits are equal width) so it doesn't change size as the value changes.
     */
    private fun fitNumber() {
        big.textSize = 30 * sp
        val widest = big.measureText(format(maxValue))
        val room = 76 * d                       // inside the long ticks (42 dp radius), with a little air
        if (widest > room) big.textSize *= room / widest
        small.textSize = minOf(12 * sp, 15 * d)   // unit and end labels: stop growing past 1.25× text
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = 72 * d; val r = 60 * d
        val start = 135f; val sweep = 270f
        oval.set(cx - r, cy - r, cx + r, cy + r)

        stroke.strokeWidth = 5 * d
        stroke.color = track
        canvas.drawArc(oval, start, sweep, false, stroke)
        redFrom?.let { rf ->
            stroke.color = (red and 0x00FFFFFF) or 0x73000000
            canvas.drawArc(oval, start + sweep * rf / maxValue, sweep * (1 - rf / maxValue), false, stroke)
        }
        // ticks: 41 positions, a long one every 5th
        for (i in 0..40) {
            val deg = Math.toRadians((start + sweep * i / 40).toDouble())
            val major = i % 5 == 0
            val inRed = redFrom?.let { i >= kotlin.math.ceil(it / maxValue * 40) } ?: false
            val inner = (if (major) 42 else 47) * d
            val outer = 51 * d
            stroke.strokeWidth = (if (major) 1.8f else 1.2f) * d
            stroke.color = when {
                inRed -> red
                major -> (text and 0x00FFFFFF) or 0xB3000000.toInt()
                else -> (text and 0x00FFFFFF) or 0x47000000
            }
            canvas.drawLine(cx + inner * cos(deg).toFloat(), cy + inner * sin(deg).toFloat(),
                cx + outer * cos(deg).toFloat(), cy + outer * sin(deg).toFloat(), stroke)
        }
        val v = value
        if (v != null) {
            val f = (shown / maxValue).coerceIn(0f, 1f)
            stroke.strokeWidth = 5 * d
            stroke.color = text
            if (f > 0.002f) canvas.drawArc(oval, start, sweep * f, false, stroke)
            val tip = Math.toRadians((start + sweep * f).toDouble())
            val tx = cx + r * cos(tip).toFloat(); val ty = cy + r * sin(tip).toFloat()
            fill.color = (text and 0x00FFFFFF) or 0x2E000000
            canvas.drawCircle(tx, ty, 9 * d, fill)
            fill.color = text
            canvas.drawCircle(tx, ty, 4.5f * d, fill)
        }
        fitNumber()
        canvas.drawText(v?.let { format(it) } ?: "—", cx, cy + 6 * d, big)
        canvas.drawText(unit, cx, cy + 12 * d - small.ascent(), small)   // just under the number, whatever the text size
        val a0 = Math.toRadians(start.toDouble()); val a1 = Math.toRadians((start + sweep).toDouble())
        canvas.drawText("0", cx + r * cos(a0).toFloat(), 132 * d, small)
        canvas.drawText(maxLabel, cx + r * cos(a1).toFloat(), 132 * d, small)
    }
}

/** A row of rounded segments, filled up to [fraction] (the "tick gauge" on cards). */
class TickBar(context: Context, private val count: Int = 16, heightDp: Int = 16) : View(context) {
    private val d = resources.displayMetrics.density
    private val h = (heightDp * d).toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val off = context.getColor(R.color.tick_off)
    private val rect = RectF()
    var fraction = 0f; private set
    var onColor = context.getColor(R.color.green); private set
    /** Optional band (start/end fraction) drawn taller, e.g. the healthy voltage range. */
    var band: ClosedFloatingPointRange<Float>? = null
    var bandOffColor = off
    /** Draw the band the same height as the other ticks (only its colours set it apart). */
    var flatBand = false
    /** Filled ticks outside the band are drawn faded, so the healthy part of the reading stands out. */
    var dimOutsideBand = false

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private var fill: android.animation.ValueAnimator? = null

    fun set(fraction: Float, color: Int) {
        fill?.cancel() // a live reading wins over the opening animation
        this.fraction = fraction.coerceIn(0f, 1f); onColor = color; invalidate()
    }

    /** Fills the ticks from empty up to the current value, once, when the screen opens. */
    fun fillIn(delay: Long) {
        val target = fraction
        if (!Motion.enabled || target <= 0f) return
        fraction = 0f
        fill = android.animation.ValueAnimator.ofFloat(0f, target).apply {
            duration = 520; startDelay = delay
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { fraction = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)

    override fun onDraw(canvas: Canvas) {
        val gap = 3 * d
        val w = (width - gap * (count - 1)) / count
        val filled = (fraction * count).let { if (fraction > 0f && it < 1f) 1 else it.toInt() }
        for (i in 0 until count) {
            val mid = (i + 0.5f) / count
            val inBand = band?.contains(mid) == true
            val top = if (band == null || inBand || flatBand) 0f else height * 0.28f
            paint.color = when {
                i < filled && dimOutsideBand && band != null && !inBand -> (onColor and 0x00FFFFFF) or 0x73000000
                i < filled -> onColor
                inBand -> bandOffColor
                else -> off
            }
            val x = i * (w + gap)
            rect.set(x, top, x + w, height.toFloat())
            canvas.drawRoundRect(rect, 2 * d, 2 * d, paint)
        }
    }
}

/** Line graph of recent values, with a soft fill underneath. */
class SparkView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND
    }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bandPaint = Paint()
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = d; pathEffect = android.graphics.DashPathEffect(floatArrayOf(3 * d, 3 * d), 0f)
    }
    /** Dashed lines along the band's top and bottom; 0 = none. */
    var bandEdgeColor: Int = 0
        set(v) { field = v; edgePaint.color = v; invalidate() }
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.muted); textAlign = Paint.Align.CENTER; textSize = 13 * resources.displayMetrics.scaledDensity
    }
    private var values: List<Double> = emptyList()
    private var lo = 0.0; private var hi = 1.0
    private var band: ClosedFloatingPointRange<Double>? = null

    fun set(values: List<Double>, lo: Double, hi: Double, color: Int, band: ClosedFloatingPointRange<Double>? = null, bandColor: Int = 0) {
        this.values = values; this.lo = lo; this.hi = max(hi, lo + 0.001); this.band = band
        line.color = color
        area.color = (color and 0x00FFFFFF) or 0x1A000000
        bandPaint.color = bandColor
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (96 * d).toInt())

    private fun y(v: Double) = (height - 4 * d - ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) * (height - 8 * d)).toFloat()

    override fun onDraw(canvas: Canvas) {
        band?.let {
            canvas.drawRect(0f, y(it.endInclusive), width.toFloat(), y(it.start), bandPaint)
            if (bandEdgeColor != 0) for (edge in listOf(it.start, it.endInclusive)) canvas.drawLine(0f, y(edge), width.toFloat(), y(edge), edgePaint)
        }
        if (values.size < 2) {
            canvas.drawText("Collecting readings…", width / 2f, height / 2f, empty)
            return
        }
        val p = Path()
        values.forEachIndexed { i, v ->
            val x = width * i / (values.size - 1f)
            if (i == 0) p.moveTo(x, y(v)) else p.lineTo(x, y(v))
        }
        val fillPath = Path(p).apply { lineTo(width.toFloat(), height.toFloat()); lineTo(0f, height.toFloat()); close() }
        canvas.drawPath(fillPath, area)
        canvas.drawPath(p, line)
    }
}

/** Range bar for a test result: track, allowed zone, and a dot for the measured value. */
class RangeBar(context: Context, private val value: Double, private val min: Double, private val max: Double) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lo = min(value, min) - (max - min) * 0.3
    private val hi = max(value, max) + (max - min) * 0.3
    private val rect = RectF()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (16 * d).toInt())

    private fun x(v: Double) = (((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) * (width - 14 * d) + 7 * d).toFloat()

    override fun onDraw(canvas: Canvas) {
        val cy = height / 2f
        paint.color = context.getColor(R.color.tick_off)
        rect.set(0f, cy - 4 * d, width.toFloat(), cy + 4 * d); canvas.drawRoundRect(rect, 4 * d, 4 * d, paint)
        paint.color = context.getColor(R.color.green_bg)
        rect.set(x(min), cy - 4 * d, x(max), cy + 4 * d); canvas.drawRoundRect(rect, 4 * d, 4 * d, paint)
        val ok = value in min..max
        paint.color = context.getColor(R.color.surface)
        canvas.drawCircle(x(value), cy, 7 * d, paint)
        paint.color = context.getColor(if (ok) R.color.green else R.color.red)
        canvas.drawCircle(x(value), cy, 5 * d, paint)
    }
}

/** Faint square grid, the "blueprint" backdrop behind the car drawings. */
class GridDrawable(private val color: Int, private val step: Float, private val radius: Float, private val fill: Int) : Drawable() {
    private val p = Paint().apply { this.color = this@GridDrawable.color; strokeWidth = 1f }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = fill }
    private val clip = Path()

    override fun draw(canvas: Canvas) {
        val b = bounds
        clip.reset(); clip.addRoundRect(RectF(b), radius, radius, Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip)
        canvas.drawRect(b, bg)
        var x = b.exactCenterX() % step
        while (x < b.right) { canvas.drawLine(x, b.top.toFloat(), x, b.bottom.toFloat(), p); x += step }
        var y = b.exactCenterY() % step
        while (y < b.bottom) { canvas.drawLine(b.left.toFloat(), y, b.right.toFloat(), y, p); y += step }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A vehicle picture with status dots placed at fractions of its size. */
class CarView(context: Context, picture: Drawable, private val wDp: Int, private val hDp: Int) : FrameLayout(context) {
    private val d = resources.displayMetrics.density

    init {
        addView(ImageView(context).apply {
            setImageDrawable(picture)
            scaleType = ImageView.ScaleType.FIT_XY
        }, LayoutParams((wDp * d).toInt(), (hDp * d).toInt()))
    }

    /** Adds a dot with a soft halo centred at ([fx], [fy]) of the drawing. */
    fun addDot(fx: Float, fy: Float, color: Int, sizeDp: Int = 20) {
        val s = (sizeDp * d).toInt()
        val halo = View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor((color and 0x00FFFFFF) or 0x3A000000)
            }
        }
        val at = { size: Int -> LayoutParams(size, size).apply {
            leftMargin = (fx * wDp * d - size / 2).toInt(); topMargin = (fy * hDp * d - size / 2).toInt()
        } }
        addView(halo, at(s))
        // a ring that keeps spreading out from the spot, so a problem reads at a glance
        if (Motion.enabled) addView(View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setStroke((1.5f * d).toInt(), color); setColor((color and 0x00FFFFFF) or 0x40000000)
            }
            Motion.pulse(this)
        }, at(s))
        val core = View(context).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(color)
            }
        }
        val cs = (s * 0.42f).toInt()
        addView(core, at(cs))
    }
}

/** The thin line from a tag to its spot on a car picture, in the spot's colour (Home and Health draw the same one). */
private fun leaderPaint(density: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE; strokeWidth = 1.5f * density; strokeCap = Paint.Cap.ROUND
    this.color = (color and 0x00FFFFFF) or 0xCC000000.toInt()
}

/**
 * A frame whose tags each point at their spot with a thin straight line (Health's car from above, where each tag
 * sits level with its spot at the left or right edge). [link] takes the spot's centre in this frame's coordinates,
 * read at draw time so it follows layout, and the radius of its halo, where the line stops.
 */
class LeaderFrame(context: Context) : FrameLayout(context) {
    private class Leader(val tag: View, val paint: Paint, val haloPx: Float, val at: () -> android.graphics.PointF)
    private val leaders = mutableListOf<Leader>()
    private val d = resources.displayMetrics.density

    fun link(tag: View, color: Int, haloDp: Int, at: () -> android.graphics.PointF) {
        leaders += Leader(tag, leaderPaint(d, color), haloDp * d, at)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val r = 10 * d
        leaders.forEach { l ->
            val p = l.at()
            val fromRight = l.tag.left > p.x
            val x0 = if (fromRight) l.tag.left.toFloat() else l.tag.right.toFloat()
            val x1 = if (fromRight) p.x + l.haloPx else p.x - l.haloPx
            if (if (fromRight) x1 >= x0 else x1 <= x0) return@forEach
            val y = p.y.coerceIn(l.tag.top + r, l.tag.bottom - r)
            canvas.drawLine(x0, y, x1, y, l.paint)
        }
    }
}

/**
 * The car's picture with its problem spots (Home): a dot with a soft halo on the part, a tag at the
 * left or right edge above the car, and a thin leader line from the tag down (and across) into the dot.
 * The picture (3:2) is centred, [widthFraction] of the view's width so it's the screen's centrepiece on any
 * phone, and (when there are tags) [picTopDp] down from the top so they sit above the roof. Spot positions are
 * fractions of the picture.
 */
class HotspotCarView(
    context: Context, private val pic: Drawable?,
    private val widthFraction: Float = 0.9f, private val picTopDp: Int = 40,
) : FrameLayout(context) {
    private class Spot(val fx: Float, val fy: Float, val paint: Paint, val tag: View, val left: Boolean, val dot: View)

    private val d = resources.displayMetrics.density
    private val spots = mutableListOf<Spot>()
    private val path = Path()
    private var picW = 0f
    private var picH = 0f
    // room for the tags above the roof, only when there are any
    private val picTop get() = if (spots.isEmpty()) 0f else picTopDp * d

    init {
        setWillNotDraw(false)
        clipChildren = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        picW = MeasureSpec.getSize(widthMeasureSpec) * widthFraction
        picH = picW * 2 / 3
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec((picTop + picH).toInt(), MeasureSpec.EXACTLY))
    }

    /** Adds a spot at [at] on the picture, in [color], labelled by [tag] at the left or right edge. */
    fun addSpot(at: PicturePoint, color: Int, tag: View, left: Boolean) {
        val s = (24 * d).toInt()
        val dot = FrameLayout(context).apply {
            clipChildren = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            val oval = { fill: Int -> android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(fill) } }
            // a ring that keeps spreading out from the spot, so a problem reads at a glance
            if (Motion.enabled) addView(View(context).apply {
                background = oval((color and 0x00FFFFFF) or 0x33000000)
                Motion.pulse(this)
            }, LayoutParams(s, s))
            addView(View(context).apply { background = oval((color and 0x00FFFFFF) or 0x3A000000) }, LayoutParams(s, s))
            val core = (8 * d).toInt()
            addView(View(context).apply { background = oval(color) }, LayoutParams(core, core, android.view.Gravity.CENTER))
        }
        addView(dot, LayoutParams(s, s))
        addView(tag, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            android.view.Gravity.TOP or if (left) android.view.Gravity.START else android.view.Gravity.END))
        spots += Spot(at.x, at.y, leaderPaint(d, color), tag, left, dot)
    }

    private val picLeft get() = (width - picW) / 2f
    private fun dotX(s: Spot) = picLeft + s.fx * picW
    private fun dotY(s: Spot) = picTop + s.fy * picH

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        spots.forEach { s ->
            val half = s.dot.measuredWidth / 2
            val x = dotX(s).toInt(); val y = dotY(s).toInt()
            s.dot.layout(x - half, y - half, x + half, y + half)
        }
    }

    override fun onDraw(canvas: Canvas) {
        pic?.let {
            val l = picLeft.toInt(); val t = picTop.toInt()
            it.setBounds(l, t, l + picW.toInt(), t + picH.toInt())
            it.draw(canvas)
        }
        // leader: from the tag's bottom edge (40 dp in from its outer side) straight down, then a rounded turn into the
        // dot's halo; a dot nearer the edge than that sits under its tag, so the line just drops straight into it
        val r = 8 * d
        val halo = 12 * d
        spots.forEach { s ->
            val ax = if (s.left) 40 * d else width - 40 * d
            val x = dotX(s); val y = dotY(s)
            path.reset()
            if (if (s.left) x <= ax else x >= ax) {
                path.moveTo(x, s.tag.bottom.toFloat())
                path.lineTo(x, y - halo)
            } else {
                val dir = if (x > ax) 1 else -1
                path.moveTo(ax, s.tag.bottom.toFloat())
                path.lineTo(ax, y - r)
                path.quadTo(ax, y, ax + dir * r, y)
                path.lineTo(x - dir * halo, y)
            }
            canvas.drawPath(path, s.paint)
        }
    }
}

/**
 * Home's car map: the car from above with a dot on each part and that part's card at the side, joined by a line
 * that bends at right angles. Laid out in the design's frame: the car 179 × 358 dp, centred, 8 dp from the top, in
 * a map [MAP_H] tall; cards 12 dp in from the edges. On a narrower phone the car stays centred and the cards keep
 * to the edges, so they overlap the car's sides a little more.
 */
class CarMapView(context: Context, private val picture: Drawable) : FrameLayout(context) {
    init { picture.callback = this }  // so a picture still downloading redraws the map when it arrives
    override fun verifyDrawable(who: Drawable) = who === picture || super.verifyDrawable(who)

    /** How a part's line runs to its card: straight across, up to a card at the top, or down to a card at the bottom. */
    enum class Route { ACROSS, UP, DOWN }

    /** One part: its spot as fractions of the picture, which side its card is on, and the line's route and colour. */
    class Spot(val fx: Float, val fy: Float, val right: Boolean, val route: Route, val color: Int, val halo: Int, val card: View)

    private val d = resources.displayMetrics.density
    private val spots = mutableListOf<Spot>()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * d; strokeCap = Paint.Cap.ROUND
        pathEffect = android.graphics.CornerPathEffect(8 * d)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = context.getColor(R.color.surface)
    private val path = android.graphics.Path()

    init { setWillNotDraw(false) }

    fun add(spot: Spot) { spots += spot; addView(spot.card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)) }

    private val carW get() = CAR_W * d
    private val carLeft get() = (width - carW) / 2f
    private fun spotX(s: Spot) = carLeft + s.fx * carW
    private fun spotY(s: Spot) = (CAR_TOP + s.fy * CAR_H) * d

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val cardSpec = MeasureSpec.makeMeasureSpec((w * 0.42f).toInt(), MeasureSpec.AT_MOST)
        spots.forEach { it.card.measure(cardSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)) }
        setMeasuredDimension(w, (MAP_H * d).toInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val edge = (EDGE * d).toInt()
        spots.forEach { s ->
            val c = s.card
            val top = when (s.route) {
                Route.ACROSS -> (spotY(s) - c.measuredHeight / 2f).toInt()
                Route.UP -> 0
                Route.DOWN -> height - c.measuredHeight - (6 * d).toInt()
            }.coerceIn(0, (height - c.measuredHeight).coerceAtLeast(0))
            val left = if (s.right) width - edge - c.measuredWidth else edge
            c.layout(left, top, left + c.measuredWidth, top + c.measuredHeight)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val top = CAR_TOP * d
        picture.setBounds(carLeft.toInt(), top.toInt(), (carLeft + carW).toInt(), (top + CAR_H * d).toInt())
        picture.draw(canvas)
        val halo = HALO / 2f * d
        spots.forEach { s ->
            val x = spotX(s); val y = spotY(s)
            val c = s.card
            // each line starts under its card (hidden by it) and stops at the halo's edge
            val under = if (s.right) c.left + 46 * d else c.right - 46 * d
            path.reset()
            when (s.route) {
                Route.ACROSS -> { path.moveTo(under, y); path.lineTo(if (s.right) x + halo else x - halo, y) }
                Route.UP -> { val cy = (c.top + c.bottom) / 2f; path.moveTo(under, cy); path.lineTo(x, cy); path.lineTo(x, y - halo) }
                Route.DOWN -> { val bend = if (s.right) c.left + 40 * d else c.left + 40 * d
                    path.moveTo(if (s.right) x + halo else x - halo, y); path.lineTo(bend, y); path.lineTo(bend, c.top + 8 * d) }
            }
            line.color = s.color
            canvas.drawPath(path, line)
        }
        // dots last, over the lines: the halo, then the dot with a ring in the card colour
        spots.forEach { s ->
            val x = spotX(s); val y = spotY(s)
            fill.color = s.halo; canvas.drawCircle(x, y, halo, fill)
            fill.color = ring; canvas.drawCircle(x, y, 7 * d, fill)
            fill.color = s.color; canvas.drawCircle(x, y, 5 * d, fill)
        }
    }

    companion object {
        const val CAR_W = 179f
        const val CAR_H = 358f
        const val CAR_TOP = 8f
        const val MAP_H = 384f
        const val EDGE = 12f
        const val HALO = 24f
    }
}
