package com.obdreader.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

// Drawn pieces of the Live view and the driving dashboard (UI-owned). They only draw what they're given:
// the screens in ScreensDrive.kt read the data and format it through Units.

/** A warning light on the dashboard: [color] is its lit colour, null = off (drawn dim). */
class DashLight(val name: String, val iconRes: Int, val color: Int?)

/** A message under the warning lights (overheating, connection lost…). Colours are resolved ints. */
class DashBanner(val iconRes: Int, val dot: Int, val fg: Int, val bg: Int, val text: String)

/**
 * Everything the dashboard shows, already formatted. Fractions are 0..1 along a dial or bar,
 * null = no reading (the dial stays empty and the text says "—").
 */
class DashModel(
    val speedText: String, val speedUnit: String, val speedFrac: Float?, val speedScale: List<String>,
    /** Engine speed and its dial: high revs (amber) from [rpmAmber], too high (red) from [rpmRed]. */
    val rpm: Float?, val rpmMax: Float, val rpmAmber: Float, val rpmRed: Float,
    val tempText: String, val tempFrac: Float?, val tempHot: Boolean,
    /** Fuel: null text = the car doesn't report its fuel level. */
    val fuelText: String?, val fuelFrac: Float?, val fuelLow: Boolean,
    /** How far the fuel left goes, e.g. "412 km"; null = unknown (no tank size, too little driving yet…). */
    val rangeText: String?,
    val battery: String, val trip: String, val average: String, val outside: String,
    val lights: List<DashLight>, val banner: DashBanner?, val spot: Int?,
) {
    /** Which part of the rev dial [rpm] falls in (the current engine speed by default). */
    fun revZone(rpm: Float? = this.rpm) = when {
        rpm == null -> RevZone.NORMAL
        rpm >= rpmRed -> RevZone.RED
        rpm >= rpmAmber -> RevZone.HIGH
        else -> RevZone.NORMAL
    }
}

enum class RevZone { NORMAL, HIGH, RED }

/**
 * The rev dial's colours by zone: [zone] for the band behind the needle, [fill] for the needle's arc,
 * [text] for numbers and scale labels (tints that read on the dashboard's background).
 */
private class RevInk(context: Context) {
    private val amber = context.getColor(R.color.amber)
    private val red = context.getColor(R.color.red)
    private val amberText = context.getColor(R.color.dash_amber_text)
    private val redText = context.getColor(R.color.dash_red_text)
    val amberZone = context.getColor(R.color.dash_amber_zone)
    val redZone = context.getColor(R.color.dash_red_zone)
    fun fill(z: RevZone, normal: Int) = when (z) { RevZone.RED -> red; RevZone.HIGH -> amber; RevZone.NORMAL -> normal }
    fun text(z: RevZone, normal: Int) = when (z) { RevZone.RED -> redText; RevZone.HIGH -> amberText; RevZone.NORMAL -> normal }
}

/** Shared drawing bits: fonts, a text paint, and "sweep a fraction of the time" for needles. */
private class Ink(context: Context) {
    val regular: Typeface = context.resources.getFont(R.font.manrope_medium)
    val semibold: Typeface = context.resources.getFont(R.font.manrope_semibold)
    fun text(color: Int, size: Float, bold: Boolean = false, align: Paint.Align = Paint.Align.CENTER) =
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; textSize = size; textAlign = align
            typeface = if (bold) semibold else regular
            fontFeatureSettings = "tnum"
        }
}

private fun stroke(width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE; strokeWidth = width; strokeCap = Paint.Cap.ROUND
}

/** Baseline that centres one line of [p] on [centerY]. */
private fun baseline(p: Paint, centerY: Float) = centerY - (p.ascent() + p.descent()) / 2

/** Glides a 0..1 value to a new reading in [READING_ANIM_MS], so a needle never trails the engine. */
private class Glide(private val view: View) {
    var shown = 0f; private set
    private var anim: ValueAnimator? = null
    fun to(target: Float, first: Boolean) {
        anim?.cancel()
        if (first || !Motion.enabled) { shown = target; view.invalidate(); return }
        anim = ValueAnimator.ofFloat(shown, target).apply {
            duration = READING_ANIM_MS; interpolator = LinearInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; view.invalidate() }
            start()
        }
    }
}

// Live view graph ---------------------------------------------------------------------------------

/** The Live view's 15-minute line: faint grid, soft fill, line and a dot on the latest reading. */
class LiveGraphView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val ink = context.getColor(R.color.ink)
    private val line = stroke(2 * d).apply { color = ink; strokeJoin = Paint.Join.ROUND }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = (ink and 0x00FFFFFF) or 0x0F000000 }
    private val grid = Paint().apply { color = context.getColor(R.color.stroke); strokeWidth = d }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink }
    private val empty = Ink(context).text(context.getColor(R.color.muted), 13 * resources.displayMetrics.scaledDensity)
    private var values: List<Double> = emptyList()
    private var lo = 0.0; private var hi = 1.0
    private val path = Path(); private val fill = Path()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun set(values: List<Double>, lo: Double, hi: Double) {
        this.values = values; this.lo = lo; this.hi = maxOf(hi, lo + 0.001); invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (120 * d).toInt())

    private fun y(v: Double) = (height - 10 * d - ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) * (height - 20 * d)).toFloat()

    override fun onDraw(canvas: Canvas) {
        for (i in 1..3) canvas.drawLine(0f, height * i / 4f, width.toFloat(), height * i / 4f, grid)
        if (values.size < 2) {
            canvas.drawText("Collecting readings…", width / 2f, baseline(empty, height / 2f), empty)
            return
        }
        val right = width - 4 * d   // leave room for the end dot
        path.reset()
        values.forEachIndexed { i, v ->
            val x = right * i / (values.size - 1f)
            if (i == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
        }
        fill.set(path); fill.lineTo(right, height.toFloat()); fill.lineTo(0f, height.toFloat()); fill.close()
        canvas.drawPath(fill, area)
        canvas.drawPath(path, line)
        canvas.drawCircle(right, y(values.last()), 4 * d, dot)
    }
}

// Upright dashboard -------------------------------------------------------------------------------

/**
 * The upright dashboard's rev ring: a 240° ring for engine speed (amber then red zone near the top), the
 * speed in big numbers inside, and the engine speed under it. Drawn on a 300 × 280 grid that
 * scales to the width it gets, like a real instrument.
 */
class RevRingView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val ink = Ink(context)
    private val white = context.getColor(R.color.dash_text)
    private val muted = context.getColor(R.color.dash_muted)
    private val faint = context.getColor(R.color.dash_faint)
    private val track = context.getColor(R.color.dash_track)
    private val rev = RevInk(context)
    private val ring = stroke(10f)
    private val notch = stroke(12f).apply { strokeCap = Paint.Cap.BUTT; color = context.getColor(R.color.dash_bg) }
    private val big = ink.text(white, 96f).apply { letterSpacing = -0.05f }
    private val unitP = ink.text(muted, 15f)
    private val label = ink.text(faint, 12f)
    private val rpmBold = ink.text(white, 15f, bold = true, align = Paint.Align.LEFT)
    private val rpmUnit = ink.text(muted, 15f, align = Paint.Align.LEFT)
    private val oval = RectF(14f, 14f, 286f, 286f)   // centre 150,150, radius 136
    private val glide = Glide(this)

    private var model: DashModel? = null

    fun set(m: DashModel) {
        val first = model?.rpm == null
        model = m
        glide.to(m.rpm?.let { (it / m.rpmMax).coerceIn(0f, 1f) } ?: 0f, first)
        contentDescription = if (m.rpm == null && m.speedFrac == null) "Speed and engine speed: no reading"
            else "Speed ${m.speedText} ${m.speedUnit}, engine speed ${m.rpm?.roundToInt() ?: "unknown"} rpm"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = min(MeasureSpec.getSize(widthMeasureSpec), (300 * d).toInt())
        setMeasuredDimension(w, w * 280 / 300)
    }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        canvas.save()
        canvas.scale(width / 300f, width / 300f)
        val start = 150f; val sweep = 240f
        val amberFrac = m.rpmAmber / m.rpmMax
        val redFrac = m.rpmRed / m.rpmMax
        ring.color = track; canvas.drawArc(oval, start, sweep, false, ring)
        ring.color = rev.amberZone; canvas.drawArc(oval, start + sweep * amberFrac, sweep * (redFrac - amberFrac), false, ring)
        ring.color = rev.redZone; canvas.drawArc(oval, start + sweep * redFrac, sweep * (1 - redFrac), false, ring)
        val zone = m.revZone()
        if (m.rpm != null && glide.shown > 0.003f) {
            ring.color = rev.fill(zone, white)
            canvas.drawArc(oval, start, sweep * glide.shown, false, ring)
            // in a zone the arc and the band share a colour: a notch past the arc's round end shows where it stops
            if (glide.shown >= amberFrac && glide.shown < 0.98f) canvas.drawArc(oval, start + sweep * glide.shown + 2.4f, 2.4f, false, notch)
        }
        // 0 to 8 (×1000) inside the ring
        val steps = (m.rpmMax / 1000).toInt()
        for (n in 0..steps) {
            val a = Math.toRadians((start + sweep * n * 1000 / m.rpmMax).toDouble())
            label.color = rev.text(m.revZone(n * 1000f), faint)
            canvas.drawText("$n", 150 + 110 * cos(a).toFloat(), baseline(label, 150 + 110 * sin(a).toFloat()), label)
        }
        big.color = if (m.speedFrac == null) faint else white
        canvas.drawText(m.speedText, 150f, baseline(big, 126f), big)
        canvas.drawText(m.speedUnit, 150f, baseline(unitP, 190f), unitP)
        // "2140 rpm" under the ring, the number bold
        val num = m.rpm?.let { Units.number(it.toDouble()) } ?: Units.NO_VALUE
        rpmBold.color = rev.text(zone, white)
        val w1 = rpmBold.measureText(num); val w2 = rpmUnit.measureText(" rpm")
        val x = 150 - (w1 + w2) / 2
        val y = baseline(rpmBold, 270f)
        canvas.drawText(num, x, y, rpmBold)
        canvas.drawText(" rpm", x + w1, y, rpmUnit)
        canvas.restore()
    }
}

/**
 * A small half dial (engine temperature, fuel): 180° arc with a warning zone, end labels
 * ("C"/"H", "E"/"F") and the reading in the middle. Drawn on a 140 × 76 grid, scaled to fit.
 */
class HalfDialView(context: Context, private val lo: String, private val hi: String,
                   private val zoneFrom: Float, private val zoneTo: Float, private val zoneColor: Int) : View(context) {
    private val d = resources.displayMetrics.density
    private val ink = Ink(context)
    private val track = context.getColor(R.color.dash_track)
    private val arc = stroke(8f)
    private val notch = stroke(10f).apply { strokeCap = Paint.Cap.BUTT; color = context.getColor(R.color.dash_card) }
    private val ends = ink.text(context.getColor(R.color.dash_muted), 12f)
    private val num = ink.text(context.getColor(R.color.dash_text), 20f).apply { letterSpacing = -0.02f }
    private val unitP = ink.text(context.getColor(R.color.dash_muted), 12f, align = Paint.Align.LEFT)
    private val oval = RectF(12f, 12f, 128f, 128f)  // centre 70,70, radius 58
    private val glide = Glide(this)
    private var has = false
    private var number = Units.NO_VALUE
    private var unit = ""
    private var valueColor = 0
    private var numColor = 0

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /** [fraction] null = no reading. [number] and [unit] are already in the user's units. */
    fun set(fraction: Float?, number: String, unit: String, valueColor: Int, numColor: Int) {
        val first = !has
        has = fraction != null
        this.number = number; this.unit = unit; this.valueColor = valueColor; this.numColor = numColor
        glide.to(fraction?.coerceIn(0f, 1f) ?: 0f, first)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = min(MeasureSpec.getSize(widthMeasureSpec), (140 * d).toInt())
        setMeasuredDimension(w, w * 76 / 140)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.scale(width / 140f, width / 140f)
        arc.color = track; canvas.drawArc(oval, 180f, 180f, false, arc)
        arc.color = zoneColor; canvas.drawArc(oval, 180f + 180f * zoneFrom, 180f * (zoneTo - zoneFrom), false, arc)
        if (has && glide.shown > 0.005f) {
            arc.color = valueColor; canvas.drawArc(oval, 180f, 180f * glide.shown, false, arc)
            // as on the rev ring: in the zone, a notch past the arc's round end shows where it stops
            if (glide.shown >= zoneFrom && glide.shown < zoneTo && glide.shown < 0.96f)
                canvas.drawArc(oval, 180f + 180f * glide.shown + 4.3f, 3.6f, false, notch)
        }
        canvas.drawText(lo, 27f, 74f, ends)    // just inside the arc's ends, clear of its round caps
        canvas.drawText(hi, 113f, 74f, ends)
        num.color = numColor
        val shownUnit = if (has && unit.isNotEmpty()) " $unit" else ""
        val w1 = num.measureText(number); val w2 = unitP.measureText(shownUnit)
        num.textAlign = Paint.Align.LEFT
        val x = 70 - (w1 + w2) / 2
        canvas.drawText(number, x, 64f, num)
        canvas.drawText(shownUnit, x + w1, 64f, unitP)
        canvas.restore()
    }
}

// Sideways dashboard ------------------------------------------------------------------------------

/**
 * The sideways dashboard, drawn like a capsule-shaped instrument cluster: speed fills the left
 * end, engine speed the right, warning lights and the clock along the top, the car in the middle,
 * and fuel and engine temperature strips at the bottom. Laid out on an 844 × 390 grid and scaled
 * to fit the screen, so it looks the same on every phone. The two buttons are separate views
 * placed over it by the screen.
 */
class CapsuleView(context: Context) : View(context) {
    private val ink = Ink(context)
    private fun c(res: Int) = context.getColor(res)
    private val white = c(R.color.dash_text)
    private val muted = c(R.color.dash_muted)
    private val faint = c(R.color.dash_faint)
    private val off = c(R.color.dash_off)
    private val red = c(R.color.red)
    private val amber = c(R.color.amber)
    private val redText = c(R.color.dash_red_text)
    private val amberText = c(R.color.dash_amber_text)
    private val rev = RevInk(context)
    private val bg = c(R.color.dash_bg)
    private val onStatus = c(R.color.on_status)
    private val onAmber = c(R.color.on_amber)
    private val card = c(R.color.dash_card)
    private val track = c(R.color.dash_track)

    private val guide = stroke(2f).apply { color = track }
    private val band = stroke(14f)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scaleP = ink.text(faint, 12f)
    private val bigP = ink.text(white, 88f).apply { letterSpacing = -0.05f }
    private val unitP = ink.text(muted, 15f)
    private val smallP = ink.text(muted, 12f, align = Paint.Align.LEFT)
    private val clockP = ink.text(white, 12f, bold = true)
    private val barText = ink.text(white, 15f, align = Paint.Align.LEFT)
    private val tickLabel = ink.text(faint, 12f)
    private val cellLabel = ink.text(faint, 12f)
    private val cellValue = ink.text(white, 15f)
    private val alertP = ink.text(white, 12f, bold = true, align = Paint.Align.LEFT)
    private val rect = RectF()
    private val tmp = Path()

    private val top = Vehicles.current(context).top
    private val car: Drawable = Pictures.drawable(context, top.pictures[Vehicles.currentColour(context)])
    init { car.callback = this }  // so a picture still downloading redraws the cluster when it arrives
    override fun verifyDrawable(who: Drawable) = who === car || super.verifyDrawable(who)
    // the picture (1:2, with room for its shadow) centred on x 42 with the vehicle about 156 long from y 0
    private val carRect = android.graphics.Rect(-2, -12, 86, 164)
    private val beam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = LinearGradient(0f, 14f, 0f, -46f, (white and 0x00FFFFFF) or 0x24000000, white and 0x00FFFFFF, Shader.TileMode.CLAMP)
    }
    private val icons = HashMap<Int, Drawable>()
    private fun icon(res: Int) = icons.getOrPut(res) { context.getDrawable(res)!!.mutate() }

    private val speedGlide = Glide(this)
    private val rpmGlide = Glide(this)
    private var model: DashModel? = null
    private var clock = ""
    /** The alert text laid out once per change, not on every frame of the pulse. */
    private var alertLayout: StaticLayout? = null
    private val glows = HashMap<Int, RadialGradient>()
    private val timeFormat = android.text.format.DateFormat.getTimeFormat(context)

    /** Problem spot on the car: a ring that keeps spreading out, only while on screen. */
    private var pulse = 0f
    private val pulser = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1600; repeatCount = ValueAnimator.INFINITE
        addUpdateListener { pulse = it.animatedValue as Float; invalidate() }
    }

    fun set(m: DashModel) {
        val first = model == null
        model = m
        speedGlide.to(m.speedFrac ?: 0f, first)
        rpmGlide.to(m.rpm?.let { (it / m.rpmMax).coerceIn(0f, 1f) } ?: 0f, first)
        clock = timeFormat.format(java.util.Date())
        alertLayout = m.banner?.let { b ->
            alertP.color = b.fg
            StaticLayout.Builder.obtain(b.text, 0, b.text.length, alertP, 284)
                .setMaxLines(2).setEllipsize(android.text.TextUtils.TruncateAt.END)
                .setLineSpacing(0f, 1.15f).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        }
        val lit = m.lights.filter { it.color != null }.map { it.name }
        contentDescription = listOfNotNull(
            if (m.speedFrac == null) "Speed: no reading" else "Speed ${m.speedText} ${m.speedUnit}",
            m.rpm?.let { "engine speed ${it.roundToInt()} rpm" } ?: "engine speed: no reading",
            "engine temperature ${m.tempText}", m.fuelText?.let { "fuel $it" }, m.rangeText?.let { "about $it left" },
            if (lit.isEmpty()) "no warning lights on" else "warning lights on: ${lit.joinToString(", ")}",
            m.banner?.text,
        ).joinToString(". ")
        if (m.spot != null && Motion.enabled && isAttachedToWindow && !pulser.isStarted) pulser.start()
        if (m.spot == null) pulser.cancel()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (model?.spot != null && Motion.enabled) pulser.start()
    }

    override fun onDetachedFromWindow() { pulser.cancel(); super.onDetachedFromWindow() }

    override fun onDraw(canvas: Canvas) {
        val m = model ?: return
        val s = min(width / 844f, height / 390f)
        canvas.save()
        canvas.translate((width - 844 * s) / 2, (height - 390 * s) / 2)
        canvas.scale(s, s)
        drawEnds(canvas, m)
        drawTop(canvas, m)
        drawCar(canvas, m)
        drawReadouts(canvas, m)
        drawStrip(canvas, 132f, R.drawable.ic_tt_fuel, listOfNotNull(m.fuelText ?: Units.NO_VALUE, m.rangeText?.let { "$it left" }).joinToString(" · "),
            if (m.fuelLow) amberText else white,
            m.fuelFrac, if (m.fuelLow) amber else white, { it < 0.15f }, c(R.color.dash_amber_zone), "E", "½", "F")
        drawStrip(canvas, 536f, R.drawable.ic_tt_coolant, m.tempText, if (m.tempHot) redText else white,
            m.tempFrac, if (m.tempHot) red else white, { it >= TEMP_HOT_FRAC }, c(R.color.dash_red_zone), "C", "", "H")
        drawCells(canvas, m)
        canvas.restore()
    }

    /** The two round ends: speed from the bottom left upward, engine speed mirrored on the right. */
    private fun drawEnds(canvas: Canvas, m: DashModel) {
        // left end, centre 195,195
        rect.set(195 - 166f, 195 - 166f, 195 + 166f, 195 + 166f); canvas.drawArc(rect, 112f, 136f, false, guide)
        rect.set(195 - 150f, 45f, 195 + 150f, 345f)
        band.color = card; canvas.drawArc(rect, 130f, 100f, false, band)
        if (m.speedFrac != null && speedGlide.shown > 0.005f) { band.color = white; canvas.drawArc(rect, 130f, 100f * speedGlide.shown, false, band) }
        m.speedScale.forEachIndexed { i, t -> label(canvas, 195f, 130f + 100f * i / (m.speedScale.size - 1), t, faint) }
        // right end, centre 649,195
        rect.set(649 - 166f, 195 - 166f, 649 + 166f, 195 + 166f); canvas.drawArc(rect, -68f, 136f, false, guide)
        rect.set(649 - 150f, 45f, 649 + 150f, 345f)
        band.color = card; canvas.drawArc(rect, -50f, 100f, false, band)
        // engine speed climbs from the bottom (50°) to the top (-50°)
        val amberFrac = m.rpmAmber / m.rpmMax
        val redFrac = m.rpmRed / m.rpmMax
        band.color = rev.amberZone; canvas.drawArc(rect, 50f - 100f * redFrac, 100f * (redFrac - amberFrac), false, band)
        band.color = rev.redZone; canvas.drawArc(rect, -50f, 100f * (1 - redFrac), false, band)
        if (m.rpm != null && rpmGlide.shown > 0.005f) {
            band.color = rev.fill(m.revZone(), white)
            canvas.drawArc(rect, 50f - 100f * rpmGlide.shown, 100f * rpmGlide.shown, false, band)
        }
        val steps = (m.rpmMax / 1000).toInt()
        for (n in 0..steps step 2) label(canvas, 649f, 50f - 100f * n * 1000 / m.rpmMax, "$n", rev.text(m.revZone(n * 1000f), faint))
    }

    private fun label(canvas: Canvas, cx: Float, deg: Float, t: String, color: Int) {
        val a = Math.toRadians(deg.toDouble())
        scaleP.color = color
        canvas.drawText(t, cx + 124 * cos(a).toFloat(), baseline(scaleP, 195 + 124 * sin(a).toFloat()), scaleP)
    }

    /** Warning lights either side of the clock, then any alert under them. */
    private fun drawTop(canvas: Canvas, m: DashModel) {
        val left = m.lights.take(2); val right = m.lights.drop(2)
        val pillW = clockP.measureText(clock) + 28
        val total = (left.size + right.size) * 22f + (left.size + right.size) * 16f + pillW
        var x = 422 - total / 2
        val cy = 38f
        left.forEach { light(canvas, it, x, cy); x += 38 }
        rect.set(x, cy - 14, x + pillW, cy + 14)
        fill.shader = null; fill.color = card
        canvas.drawRoundRect(rect, 14f, 14f, fill)
        canvas.drawText(clock, x + pillW / 2, baseline(clockP, cy), clockP)
        x += pillW + 16
        right.forEach { light(canvas, it, x, cy); x += 38 }

        val b = m.banner ?: return
        val layout = alertLayout ?: return
        val textW = (0 until layout.lineCount).maxOf { layout.getLineWidth(it) }
        val groupW = 28 + 8 + textW
        val gx = 422 - groupW / 2
        val top = 64f; val mid = top + maxOf(28f, layout.height.toFloat()) / 2
        fill.color = b.dot
        canvas.drawCircle(gx + 14, mid, 14f, fill)
        icon(b.iconRes).apply { setTint(if (b.dot == red) onStatus else onAmber); setBounds((gx + 5).toInt(), (mid - 9).toInt(), (gx + 23).toInt(), (mid + 9).toInt()); draw(canvas) }
        canvas.save(); canvas.translate(gx + 36, mid - layout.height / 2f); layout.draw(canvas); canvas.restore()
    }

    private fun light(canvas: Canvas, l: DashLight, x: Float, cy: Float) {
        val color = l.color
        if (color != null) {
            fill.shader = glows.getOrPut(color) {
                RadialGradient(0f, 0f, 18f, (color and 0x00FFFFFF) or 0x66000000, color and 0x00FFFFFF, Shader.TileMode.CLAMP)
            }
            canvas.save(); canvas.translate(x + 11, cy); canvas.drawCircle(0f, 0f, 18f, fill); canvas.restore()
            fill.shader = null
        }
        icon(l.iconRes).apply { setTint(color ?: off); setBounds(x.toInt(), (cy - 11).toInt(), (x + 22).toInt(), (cy + 11).toInt()); draw(canvas) }
    }

    /** The car from above (its body type's picture) in the middle, headlights on, with a pulsing spot on the engine when something's wrong. */
    private fun drawCar(canvas: Canvas, m: DashModel) {
        canvas.save()
        canvas.translate(380f, 150f)
        tmp.reset(); tmp.moveTo(24f, 14f); tmp.lineTo(-6f, -46f); tmp.lineTo(90f, -46f); tmp.lineTo(60f, 14f); tmp.close()
        canvas.drawPath(tmp, beam)
        car.bounds = carRect
        car.draw(canvas)
        m.spot?.let { spot ->
            val x = carRect.left + top.engine.x * carRect.width()
            val y = carRect.top + top.engine.y * carRect.height()
            val k = if (Motion.enabled) pulse else 0.5f
            fill.color = (spot and 0x00FFFFFF) or (((0.55f - 0.4f * k) * 255).toInt().coerceIn(0, 255) shl 24)
            canvas.drawCircle(x, y, 12f * (1 + 0.5f * k), fill)
            fill.color = spot; canvas.drawCircle(x, y, 5f, fill)
        }
        canvas.restore()
    }

    /** Big speed and engine speed numbers, each with one more reading under it. */
    private fun drawReadouts(canvas: Canvas, m: DashModel) {
        bigP.color = if (m.speedFrac == null) faint else white
        canvas.drawText(m.speedText, 225f, baseline(bigP, 152f), bigP)
        canvas.drawText(m.speedUnit, 225f, baseline(unitP, 210f), unitP)
        iconLine(canvas, 225f, 234f, R.drawable.ic_tt_road, "Trip ${m.trip}")

        bigP.color = if (m.rpm == null) faint else rev.text(m.revZone(), white)
        canvas.drawText(m.rpm?.let { "%.1f".format(it / 1000) } ?: Units.NO_VALUE, 619f, baseline(bigP, 152f), bigP)
        canvas.drawText("rpm × 1000", 619f, baseline(unitP, 210f), unitP)
        iconLine(canvas, 619f, 234f, R.drawable.ic_tt_battery, "12V battery ${m.battery}")
    }

    private fun iconLine(canvas: Canvas, cx: Float, cy: Float, iconRes: Int, text: String) {
        val w = 14 + 6 + smallP.measureText(text)
        val x = cx - w / 2
        icon(iconRes).apply { setTint(muted); setBounds(x.toInt(), (cy - 7).toInt(), (x + 14).toInt(), (cy + 7).toInt()); draw(canvas) }
        canvas.drawText(text, x + 20, baseline(smallP, cy), smallP)
    }

    /** A strip of 28 ticks with its reading above and the scale below (fuel, engine temperature). */
    private fun drawStrip(canvas: Canvas, left: Float, iconRes: Int, text: String, textColor: Int,
                          frac: Float?, fillColor: Int, inZone: (Float) -> Boolean, zoneColor: Int,
                          lo: String, mid: String, hi: String) {
        barText.color = textColor
        barText.textSize = 15f
        if (16 + 6 + barText.measureText(text) > 176f) barText.textSize = 15f * (176f - 22) / barText.measureText(text)  // "62 % · 1040 mi left" shrinks to the strip
        val w = 16 + 6 + barText.measureText(text)
        val x = left + 88 - w / 2
        icon(iconRes).apply { setTint(textColor); setBounds(x.toInt(), 292, (x + 16).toInt(), 308); draw(canvas) }
        canvas.drawText(text, x + 22, baseline(barText, 300f), barText)

        rect.set(left, 316f, left + 176, 336f)
        fill.color = bg; canvas.drawRoundRect(rect, 10f, 10f, fill)
        guide.strokeWidth = 1f; canvas.drawRoundRect(rect, 10f, 10f, guide); guide.strokeWidth = 2f
        val count = 28; val gap = 2f
        val tw = (160 - gap * (count - 1)) / count
        val filled = if (frac == null) 0 else (frac.coerceIn(0f, 1f) * count).roundToInt()
        for (i in 0 until count) {
            fill.color = when {
                i < filled -> fillColor
                inZone((i + 0.5f) / count) -> zoneColor
                else -> track
            }
            val tx = left + 8 + i * (tw + gap)
            rect.set(tx, 320f, tx + tw, 332f)
            canvas.drawRoundRect(rect, 1f, 1f, fill)
        }
        tickLabel.textAlign = Paint.Align.LEFT; canvas.drawText(lo, left + 6, baseline(tickLabel, 350f), tickLabel)
        tickLabel.textAlign = Paint.Align.CENTER; canvas.drawText(mid, left + 88, baseline(tickLabel, 350f), tickLabel)
        tickLabel.textAlign = Paint.Align.RIGHT; canvas.drawText(hi, left + 170, baseline(tickLabel, 350f), tickLabel)
    }

    /** Outside temperature and fuel use, under the car. */
    private fun drawCells(canvas: Canvas, m: DashModel) {
        guide.strokeWidth = 1f; canvas.drawLine(422f, 314f, 422f, 350f, guide); guide.strokeWidth = 2f
        listOf(381f to ("Outside" to m.outside), 463f to ("Fuel use" to m.average)).forEach { (cx, lv) ->
            canvas.drawText(lv.first, cx, baseline(cellLabel, 320f), cellLabel)
            cellValue.textSize = 15f
            val w = cellValue.measureText(lv.second)
            if (w > 78f) cellValue.textSize = 15f * 78f / w   // "24.5 mpg" fits, "6.8 L/100 km" shrinks a little
            canvas.drawText(lv.second, cx, baseline(cellValue, 340f), cellValue)
        }
    }

    companion object {
        /** Where the hot zone starts on the temperature strip: 110 °C on a 40–130 °C scale. */
        const val TEMP_HOT_FRAC = (110f - 40f) / (130f - 40f)
    }
}
