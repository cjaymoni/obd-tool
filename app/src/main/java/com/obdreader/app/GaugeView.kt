package com.obdreader.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * How long a gauge or bar takes to move to a new reading. Live readings now arrive every
 * 250–400 ms on a real adapter, so this must finish well inside that gap or the needle
 * never catches up and trails the engine.
 */
const val READING_ANIM_MS = 120L

/**
 * Round dashboard dial: 240° arc, tick marks, red zone and an animated value.
 */
class GaugeView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var label = ""
    var unit = ""
    var minValue = 0f
    var maxValue = 100f
    var redline = Float.NaN
    var majorTicks = 8
    var arcColor = context.getColor(R.color.accent)

    private var shown = 0f
    private var hasValue = false
    private var animator: ValueAnimator? = null

    private val dp = resources.displayMetrics.density
    private val stroke = 9 * dp
    private val oval = RectF()

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
        color = context.getColor(R.color.gauge_track)
    }
    private val redPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.BUTT
        color = context.getColor(R.color.gauge_red)
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND
    }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = stroke * 2.2f; strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 1.5f * dp; strokeCap = Paint.Cap.ROUND; color = context.getColor(R.color.gauge_tick)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.text); textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.muted); textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.muted); textAlign = Paint.Align.CENTER; letterSpacing = 0.12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private val hot = context.getColor(R.color.red)

    /** Pass null to show "—" (no data). */
    fun setValue(v: Float?) {
        val target = if (v == null) minValue else v.coerceIn(minValue, maxValue)
        hasValue = v != null
        animator?.cancel()
        animator = ValueAnimator.ofFloat(shown, target).apply {
            duration = READING_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
        if (v != null) lastText = v
    }

    private var lastText = 0f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        val r = min(w / 2f, h / 1.75f) - stroke * 1.4f
        val cx = w / 2f
        val cy = h / 2f + r * 0.12f
        oval.set(cx - r, cy - r, cx + r, cy + r)

        val start = 150f; val sweepAll = 240f
        canvas.drawArc(oval, start, sweepAll, false, trackPaint)

        if (!redline.isNaN()) {
            val rs = start + sweepAll * frac(redline)
            canvas.drawArc(oval, rs, start + sweepAll - rs, false, redPaint)
        }

        // ticks inside the arc
        for (i in 0..majorTicks * 2) {
            val a = Math.toRadians((start + sweepAll * i / (majorTicks * 2)).toDouble())
            val major = i % 2 == 0
            val outer = r - stroke * 1.2f
            val inner = outer - (if (major) 7f else 3.5f) * dp
            canvas.drawLine(
                cx + (cos(a) * inner).toFloat(), cy + (sin(a) * inner).toFloat(),
                cx + (cos(a) * outer).toFloat(), cy + (sin(a) * outer).toFloat(), tickPaint
            )
        }

        val f = frac(shown)
        if (f > 0.002f) {
            val c = if (!redline.isNaN() && shown >= redline) hot else arcColor
            arcPaint.color = c
            glowPaint.color = Color.argb(40, Color.red(c), Color.green(c), Color.blue(c))
            canvas.drawArc(oval, start, sweepAll * f, false, glowPaint)
            canvas.drawArc(oval, start, sweepAll * f, false, arcPaint)
        }

        valuePaint.textSize = r * 0.52f
        unitPaint.textSize = r * 0.17f
        labelPaint.textSize = r * 0.15f
        val text = if (hasValue) "%.0f".format(lastText) else "—"
        canvas.drawText(text, cx, cy + valuePaint.textSize * 0.32f, valuePaint)
        canvas.drawText(unit, cx, cy + r * 0.42f, unitPaint)
        canvas.drawText(label.uppercase(), cx, cy + r * 0.92f, labelPaint)
    }

    private fun frac(v: Float) = ((v - minValue) / (maxValue - minValue)).coerceIn(0f, 1f)
}

/** Thin rounded level bar used on the sensor tiles. */
class BarView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    var color = context.getColor(R.color.accent)
    private var fraction = 0f
    private var animator: ValueAnimator? = null
    private val rect = RectF()
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.gauge_track) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setFraction(f: Float) {
        val target = f.coerceIn(0f, 1f)
        animator?.cancel()
        animator = ValueAnimator.ofFloat(fraction, target).apply {
            duration = READING_ANIM_MS
            addUpdateListener { fraction = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        rect.set(0f, 0f, width.toFloat(), h)
        canvas.drawRoundRect(rect, h / 2, h / 2, track)
        if (fraction > 0f) {
            rect.set(0f, 0f, width * fraction, h)
            fill.color = color
            canvas.drawRoundRect(rect, h / 2, h / 2, fill)
        }
    }
}
