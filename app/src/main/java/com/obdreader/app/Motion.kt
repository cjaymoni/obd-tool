package com.obdreader.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.StateListAnimator
import android.animation.ValueAnimator
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.TextView

/**
 * The app's motion, in one place (UI-owned). Short, quiet movements that explain what happened:
 * screens slide in the direction you're going, sections settle in one after another, numbers
 * count up, gauges fill, and problem spots on the car drawing pulse.
 *
 * Everything is skipped when the phone's "Remove animations" setting is on
 * ([ValueAnimator.areAnimatorsEnabled]), and nothing here runs on data refreshes, only when a
 * screen is opened.
 */
object Motion {
    /** How a screen arrives. */
    enum class Enter { NONE, PUSH, POP, TAB }

    /** Material "emphasized decelerate": fast start, long gentle landing. */
    private val settle = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    val enabled: Boolean get() = ValueAnimator.areAnimatorsEnabled()

    /** Slide + fade a whole screen in: forward from the right, back from the left, tabs just fade up. */
    fun screenIn(v: View, how: Enter) {
        if (!enabled || how == Enter.NONE) return
        val d = v.resources.displayMetrics.density
        v.alpha = 0f
        when (how) {
            Enter.PUSH -> v.translationX = 32 * d
            Enter.POP -> v.translationX = -32 * d
            else -> v.translationY = 10 * d
        }
        v.animate().alpha(1f).translationX(0f).translationY(0f)
            .setDuration(if (how == Enter.TAB) 200 else 260).setInterpolator(settle).start()
    }

    /** Children of [group] rise and fade in one after another (sections of a page). */
    fun stagger(group: ViewGroup, startDelay: Long = 40, step: Long = 45, max: Int = 8) {
        if (!enabled) return
        val d = group.resources.displayMetrics.density
        var shown = 0
        for (i in 0 until group.childCount) {
            val c = group.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            if (shown >= max) break
            c.alpha = 0f
            c.translationY = 14 * d
            c.animate().alpha(1f).translationY(0f).setStartDelay(startDelay + shown * step)
                .setDuration(320).setInterpolator(settle).start()
            shown++
        }
    }

    /** Counts a whole number up from 0 (the Home issue count). Leaves non-numbers alone. */
    fun countUp(tv: TextView, delay: Long = 120) {
        val target = tv.text.toString().toIntOrNull() ?: return
        if (!enabled || target == 0) return
        tv.text = "0"
        ValueAnimator.ofInt(0, target).apply {
            duration = (300L + target * 60L).coerceAtMost(700L)
            startDelay = delay
            interpolator = DecelerateInterpolator()
            addUpdateListener { tv.text = (it.animatedValue as Int).toString() }
            start()
        }
    }

    /** Slides in from the right as it fades in (Home's car when there are no issues). */
    fun slideIn(v: View, delay: Long = 60) {
        if (!enabled) return
        v.alpha = 0f
        v.translationX = 20 * v.resources.displayMetrics.density
        v.animate().alpha(1f).translationX(0f).setStartDelay(delay).setDuration(600).setInterpolator(settle).start()
    }

    /** Grows a bar from its left edge (status segments). */
    fun growIn(v: View, delay: Long) {
        if (!enabled) return
        v.pivotX = 0f
        v.scaleX = 0f
        v.animate().scaleX(1f).setStartDelay(delay).setDuration(380).setInterpolator(settle).start()
    }

    /**
     * A soft ring that keeps expanding and fading from a problem spot. Runs only while [v] is on
     * screen, so it never keeps working in the background.
     */
    fun pulse(v: View) {
        if (!enabled) return
        val set = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(v, View.SCALE_X, 0.6f, 1.9f).apply { repeatCount = ValueAnimator.INFINITE },
                ObjectAnimator.ofFloat(v, View.SCALE_Y, 0.6f, 1.9f).apply { repeatCount = ValueAnimator.INFINITE },
                ObjectAnimator.ofFloat(v, View.ALPHA, 0.9f, 0f).apply { repeatCount = ValueAnimator.INFINITE },
            )
            duration = 1600
            interpolator = DecelerateInterpolator()
        }
        // in step with the clock, so a screen redraw doesn't restart the ring mid-pulse
        val start = { if (!set.isStarted) { set.start(); set.currentPlayTime = SystemClock.uptimeMillis() % set.duration } }
        v.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = start()
            override fun onViewDetachedFromWindow(view: View) = set.cancel()
        })
        if (v.isAttachedToWindow) start()
    }

    /** Tactile press: the control dips slightly while your finger is on it. */
    fun pressable(v: View) {
        if (!enabled) return
        val down = ObjectAnimator.ofFloat(v, View.SCALE_X, 0.97f).apply { duration = 90 }
        val downY = ObjectAnimator.ofFloat(v, View.SCALE_Y, 0.97f).apply { duration = 90 }
        val up = ObjectAnimator.ofFloat(v, View.SCALE_X, 1f).apply { duration = 160 }
        val upY = ObjectAnimator.ofFloat(v, View.SCALE_Y, 1f).apply { duration = 160 }
        v.stateListAnimator = StateListAnimator().apply {
            addState(intArrayOf(android.R.attr.state_pressed), AnimatorSet().apply { playTogether(down, downY) })
            addState(intArrayOf(), AnimatorSet().apply { playTogether(up, upY) })
        }
    }

    /**
     * Swaps what a view shows by driving it across the screen: the old content leaves off one edge and
     * the new one arrives from the other ([dir] 1 = arrives from the right, -1 = from the left).
     */
    fun slideSwap(v: View, dir: Int, swap: () -> Unit) {
        v.animate().cancel()
        if (!enabled || dir == 0) { v.translationX = 0f; swap(); return }
        unclip(v)
        val d = v.rootView.width.toFloat() * dir
        v.animate().translationX(-d).setDuration(220).setInterpolator(PathInterpolator(0.3f, 0f, 0.8f, 0.15f))
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    v.animate().setListener(null)
                    swap()
                    v.translationX = d
                    v.animate().translationX(0f).setDuration(380).setInterpolator(settle).start()
                }
            }).start()
    }

    /** Lets a view be drawn past its parents' bounds, out to the screen edge. */
    fun unclip(v: View) {
        var p = v.parent
        while (p is ViewGroup) { p.clipChildren = false; p.clipToPadding = false; p = p.parent }
    }

    /** Fades a view in after a short wait (used for things that appear, like the nav pill label). */
    fun fadeIn(v: View, delay: Long = 0, duration: Long = 180) {
        if (!enabled) return
        v.alpha = 0f
        v.animate().alpha(1f).setStartDelay(delay).setDuration(duration).setListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) { v.alpha = 1f }
        }).start()
    }
}
