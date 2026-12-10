package com.obdreader.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import java.util.Calendar

/**
 * Home screen widget (UI-owned): the last saved check of the current car, its state, up to two
 * issues in plain words, and when it was made. Tapping it opens the app. A 4 × 3 layout and a
 * small 2 × 2 one; the launcher picks by size.
 *
 * It only reads the check history ([CheckHistory], read-only), so it works when the app isn't
 * running. The app calls [update] when the history or the cars change.
 */
class CarWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) =
        ids.forEach { render(context, manager, it) }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        render(context, manager, id)

    companion object {
        /** Redraws every widget on the home screen. Cheap: reads one small file. */
        fun update(context: Context) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            manager.getAppWidgetIds(ComponentName(context, CarWidget::class.java)).forEach { render(context, manager, it) }
        }

        private const val STALE_DAYS = 14

        private fun render(ctx: Context, manager: AppWidgetManager, id: Int) {
            val s = Summary.read(ctx)
            val large = fill(ctx, RemoteViews(ctx.packageName, R.layout.widget_check), s, large = true)
            val small = fill(ctx, RemoteViews(ctx.packageName, R.layout.widget_check_small), s, large = false)
            val views = if (Build.VERSION.SDK_INT >= 31) RemoteViews(mapOf(SizeF(110f, 110f) to small, SizeF(250f, 180f) to large))
            else {
                val o = manager.getAppWidgetOptions(id)
                val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH); val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT)
                if (w == 0 || (w >= 250 && h >= 180)) large else small
            }
            manager.updateAppWidget(id, views)
        }

        /** Colours for a check's state; they keep the app's meanings (red serious, amber soon, green fine, blue info). */
        private enum class Look(val dot: Int, val pill: Int, val fg: Int) {
            RED(R.drawable.widget_dot_red, R.drawable.widget_pill_red, R.color.red_text),
            AMBER(R.drawable.widget_dot_amber, R.drawable.widget_pill_amber, R.color.amber_text),
            BLUE(R.drawable.widget_dot_blue, R.drawable.widget_pill_blue, R.color.blue_text),
            GREEN(R.drawable.widget_dot_green, R.drawable.widget_pill_green, R.color.green_text),
        }

        private class Issue(val title: String, val sub: String, val dot: Int, val subColor: Int)

        /** What the widget says, worked out once for both sizes. [look] null = no check yet. */
        private class Summary(
            val name: String, val picture: String, val look: Look?, val headline: String,
            val whenLong: String, val whenShort: String, val stale: Boolean,
            val issues: List<Issue>, val calm: String?, val nudge: String,
        ) {
            companion object {
                fun read(ctx: Context): Summary {
                    val checks = runCatching { CheckHistory.all(ctx) }.getOrDefault(emptyList())
                    val savedCars = runCatching { CheckHistory.cars(ctx) }.getOrDefault(emptyList())
                    val car = ObdController.currentCar ?: savedCars.firstOrNull()
                    val real = checks.filter { !it.demo }
                    // the current car's last check; with no saved car, the last check of any car, then the demo's
                    val r = if (car != null) real.firstOrNull { it.carId == car.id } else real.firstOrNull() ?: checks.firstOrNull()
                    val name = car?.name ?: if (r?.demo == true) "Demo car" else "Your car"
                    val picture = if (r?.demo == true) VehicleType.DEFAULT.side[Vehicles.colour(ctx, null)]
                        else Vehicles.of(ctx, car?.id).side[if (car == null) CarColour.DEFAULT else Vehicles.colour(ctx, car.id)]
                    if (r == null) return Summary(name, picture, null, "No checks yet", "Not checked yet", "Not checked yet",
                        false, emptyList(), "No checks saved yet.", "Plug in the adapter and check your car.")

                    val look = when (checkTone(r)) {
                        CheckTone.FAULT -> Look.RED
                        CheckTone.WARNING -> Look.AMBER
                        CheckTone.INFO -> Look.BLUE
                        CheckTone.OK -> Look.GREEN
                    }
                    val codes = r.dtcs.filter { it.kind != Dtc.Kind.PERMANENT }.distinctBy { it.code }.sortedBy { it.kind != Dtc.Kind.STORED }
                    val codeCar = CodeCar.of(r, savedCars.associateBy { it.id }) // the check's own car, for its code meanings
                    val diff = runCatching { CheckHistory.diff(ctx, r) }.getOrNull()
                    val cameBack = runCatching { CheckHistory.comebacks(ctx, r.demo, r.carId) }.getOrDefault(emptyList()).map { it.code }.toSet()
                    val issues = codes.take(2).map { d ->
                        val (sub, subColor) = when {
                            d.code in cameBack -> "Came back after clearing" to R.color.amber_text
                            diff == null -> "Found at your last check" to R.color.muted
                            d.code in diff.newCodes -> "New at your last check" to R.color.muted
                            d.kind == Dtc.Kind.PENDING -> "Seen once so far" to R.color.muted
                            else -> "Still there" to R.color.muted
                        }
                        Issue(codeCar.describe(d.code), sub,
                            if (d.kind == Dtc.Kind.STORED) R.drawable.widget_dot_red else R.drawable.widget_dot_amber, subColor)
                    }
                    val days = daysAgo(r.timeMs)
                    val stale = days >= STALE_DAYS
                    val time = checkTime(r.timeMs)
                    val whenLong = if (stale) "Last check $days days ago" else "Last check " + time.replaceFirstChar { it.lowercase() }
                    val whenShort = when (days) { 0 -> "Checked today"; 1 -> "Checked yesterday"; else -> "Checked $days days ago" }
                    val headline = when {
                        look == Look.GREEN -> "All good"
                        codes.isNotEmpty() -> "${codes.size} to fix"
                        else -> checkHeadline(r)
                    }
                    val calm = when {
                        issues.isNotEmpty() -> null
                        look == Look.GREEN -> "Nothing to fix since your last check."
                        else -> "${checkHeadline(r)}."
                    }
                    val nudge = when {
                        stale && look != Look.GREEN -> "Plug in to see if they're still there."
                        stale -> "Time for a new check."
                        look == Look.RED -> "Don't leave this one."
                        look == Look.AMBER -> "Fix these before they get worse."
                        else -> "Check again every few weeks."
                    }
                    return Summary(name, picture, look, headline, whenLong, whenShort, stale, issues, calm, nudge)
                }

                /** Whole calendar days between then and today (0 = today). */
                private fun daysAgo(ms: Long): Int {
                    fun day(c: Calendar) = c.apply { set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0) }.timeInMillis
                    val then = day(Calendar.getInstance().apply { timeInMillis = ms })
                    val now = day(Calendar.getInstance())
                    return ((now - then) / 86_400_000L).toInt().coerceAtLeast(0)
                }
            }
        }

        private fun fill(ctx: Context, v: RemoteViews, s: Summary, large: Boolean): RemoteViews {
            // a quarter-size copy is plenty at 60 × 40 dp; until it's downloaded the spot stays empty
            val picture = CarPictures.load(ctx, s.picture, 4)
            if (picture == null) CarPictureDownloads.fetch(ctx, listOf(s.picture))
            v.setImageViewBitmap(R.id.w_picture, picture)
            v.setTextViewText(R.id.w_headline, s.headline)
            v.setTextViewText(R.id.w_when, if (large) s.whenLong else s.whenShort)
            v.textColor(ctx, R.id.w_when, if (s.stale) R.color.amber_text else R.color.muted)
            s.look?.let { v.setImageViewResource(R.id.w_dot, it.dot) }
            v.setViewVisibility(R.id.w_dot, if (s.look == null) View.GONE else View.VISIBLE)
            v.setContentDescription(R.id.w_root, "${s.name}. ${s.headline}. ${s.whenLong}. Opens the app.")
            v.setOnClickPendingIntent(R.id.w_root, openApp(ctx))
            if (!large) {
                v.textColor(ctx, R.id.w_headline, if (s.look == Look.RED) R.color.red_text else R.color.text)
                return v
            }
            v.setTextViewText(R.id.w_name, s.name)
            v.setViewVisibility(R.id.w_pill, if (s.look == null) View.GONE else View.VISIBLE)
            s.look?.let { v.setInt(R.id.w_pill, "setBackgroundResource", it.pill); v.textColor(ctx, R.id.w_headline, it.fg) }
            v.setViewVisibility(R.id.w_issues, if (s.issues.isEmpty()) View.GONE else View.VISIBLE)
            listOf(Triple(R.id.w_issue1, R.id.w_issue1_dot, R.id.w_issue1_title to R.id.w_issue1_sub),
                Triple(R.id.w_issue2, R.id.w_issue2_dot, R.id.w_issue2_title to R.id.w_issue2_sub)).forEachIndexed { i, (row, dot, texts) ->
                val issue = s.issues.getOrNull(i)
                v.setViewVisibility(row, if (issue == null) View.GONE else View.VISIBLE)
                if (issue != null) {
                    v.setImageViewResource(dot, issue.dot)
                    v.setTextViewText(texts.first, issue.title)
                    v.setTextViewText(texts.second, issue.sub)
                    v.textColor(ctx, texts.second, issue.subColor)
                }
            }
            v.setViewVisibility(R.id.w_issue_divider, if (s.issues.size > 1) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.w_calm, if (s.calm == null) View.GONE else View.VISIBLE)
            v.setTextViewText(R.id.w_calm, s.calm.orEmpty())
            v.setTextViewText(R.id.w_nudge, s.nudge)
            v.setOnClickPendingIntent(R.id.w_check, openApp(ctx))
            return v
        }

        /**
         * A colour token for a text. On Android 12+ the launcher resolves it, so it follows the phone's
         * light or dark mode by itself; older phones get today's value until the next update.
         */
        private fun RemoteViews.textColor(ctx: Context, id: Int, colorRes: Int) {
            if (Build.VERSION.SDK_INT >= 31) setColorStateList(id, "setTextColor", colorRes)
            else setTextColor(id, ctx.getColor(colorRes))
        }

        /** Opens the app as the launcher would (brings it to the front if it's already running). */
        private fun openApp(ctx: Context): PendingIntent {
            val intent = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)
                ?: android.content.Intent(ctx, MainActivity::class.java)
            return PendingIntent.getActivity(ctx, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }
    }
}
