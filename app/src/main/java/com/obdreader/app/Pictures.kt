package com.obdreader.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL

/**
 * Car pictures and makers' logos as drawables, from the copies [PictureDownloads] keeps on the phone. A picture shown
 * small (a tile, a list row) is decoded at the largest halving that still covers [drawable]'s widthPx, so a row of
 * tiles doesn't hold full-size bitmaps. A picture not downloaded yet comes as a placeholder of the same size that
 * fills itself in.
 */
object Pictures {
    private val bitmaps = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun drawable(ctx: Context, name: String, widthPx: Int? = null): Drawable {
        var sample = 1
        if (widthPx != null) while (PictureDownloads.width(name) / (sample * 2) >= widthPx) sample *= 2
        val app = ctx.applicationContext
        load(app, name, sample)?.let { return BitmapDrawable(ctx.resources, it) }
        return PendingPicture(app, name, sample, ctx.getColor(R.color.stroke))
    }

    /** [name] decoded at 1/[sample] of its size, or null while it isn't on the phone. */
    fun load(ctx: Context, name: String, sample: Int): Bitmap? {
        val key = "$name/$sample"
        bitmaps[key]?.let { return it }
        val file = PictureDownloads.file(ctx, name).takeIf { it.exists() } ?: return null
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        bitmap.density = Bitmap.DENSITY_NONE  // drawn at its pixel size, like a drawable-nodpi picture
        bitmaps.put(key, bitmap)
        return bitmap
    }
}

/**
 * A picture still downloading: a soft car-shaped block of the picture's size until it arrives (nothing for a logo,
 * whose tile shows the make's first letter meanwhile: see [onArrived]).
 */
internal class PendingPicture(private val ctx: Context, private val name: String, private val sample: Int, private val ghost: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shape = RectF()
    private var picture: Bitmap? = null
    private var opacity = 255
    /** Called once the picture is in, for a view that shows something else meanwhile. */
    var onArrived: (() -> Unit)? = null

    init { PictureDownloads.whenReady(ctx, name, this) }

    fun arrived() {
        picture = Pictures.load(ctx, name, sample) ?: return
        invalidateSelf()
        onArrived?.invoke()
        onArrived = null
    }

    override fun getIntrinsicWidth() = PictureDownloads.width(name) / sample
    override fun getIntrinsicHeight() = PictureDownloads.height(name) / sample

    override fun draw(canvas: Canvas) {
        val b = bounds
        paint.alpha = opacity
        picture?.let { canvas.drawBitmap(it, null, b, paint); return }
        if (PictureDownloads.isLogo(name)) return
        paint.color = ghost
        paint.alpha = opacity * android.graphics.Color.alpha(ghost) / 255 / 2
        // where the car sits in every picture of its kind: side views stand on y 578 of 672, top views are centred
        if (PictureDownloads.isTop(name)) shape.set(b.left + b.width() * 0.24f, b.top + b.height() * 0.06f, b.right - b.width() * 0.24f, b.bottom - b.height() * 0.06f)
        else shape.set(b.left + b.width() * 0.06f, b.top + b.height() * 0.34f, b.right - b.width() * 0.06f, b.top + b.height() * 0.86f)
        val r = minOf(shape.width(), shape.height()) * 0.3f
        canvas.drawRoundRect(shape, r, r, paint)
    }

    override fun setAlpha(alpha: Int) { opacity = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * The car pictures and makers' logos aren't in the app: they're downloaded from [BASE] when the app opens and kept
 * on the phone (outside backups), so the app stays small. One at a time, the ones on screen first; a failed download
 * (no internet) stops the run until the app opens again or a missing picture is shown 20 s later.
 * Each published folder (cars/v1, logos/v1) never changes: new or fixed pictures go in a new folder ([CARS], [LOGOS]).
 */
object PictureDownloads {
    private const val BASE = "https://langf00rd.github.io/obd-reader-assets/"
    private const val CARS = "cars/v1"
    private const val LOGOS = "logos/v1"
    private const val RETRY_MS = 20_000L

    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<String>()
    private var running = false
    private var failedAt = 0L
    /** Placeholders on screen, by picture (main thread only). */
    private val waiting = HashMap<String, MutableList<WeakReference<PendingPicture>>>()

    fun isLogo(name: String) = name.startsWith("logo_")
    fun isTop(name: String) = name.startsWith("vehicle_top_")
    fun width(name: String) = when { isLogo(name) -> 128; isTop(name) -> 600; else -> 1008 }
    fun height(name: String) = when { isLogo(name) -> 128; isTop(name) -> 1200; else -> 672 }
    private fun folder(name: String) = if (isLogo(name)) LOGOS else CARS
    fun file(ctx: Context, name: String) = File(File(ctx.noBackupFilesDir, folder(name).replace('/', '-')), "$name.webp")

    /** Every picture: the makers' logos (small, and the make picker is early in setup), then each body type from
     *  the side and from above, in each colour. */
    private val all: List<String> = MakerLogos.all + VehicleType.values().flatMap { t ->
        CarColour.values().flatMap { c -> listOf(t.side[c], t.top.pictures[c]) }
    }

    /** Starts downloading the pictures not on the phone yet, [first] ahead of the rest; called when the app opens. */
    fun fetch(ctx: Context, first: List<String> = emptyList()) {
        val app = ctx.applicationContext
        synchronized(this) {
            if (running) {
                first.asReversed().forEach { if (queue.remove(it)) queue.addFirst(it) }
                return
            }
            queue.clear()
            (first + all).distinct().filterTo(queue) { !file(app, it).exists() }
            if (queue.isEmpty()) return
            running = true
        }
        Thread({ run(app) }, "picture-downloads").apply { isDaemon = true }.start()
    }

    /** Fills [picture] in when [name] arrives, and asks for it now unless a download failed in the last 20 s. */
    internal fun whenReady(ctx: Context, name: String, picture: PendingPicture) {
        waiting.getOrPut(name) { mutableListOf() }.apply { removeAll { it.get() == null }; add(WeakReference(picture)) }
        // it may have landed between the caller's look and now
        if (file(ctx, name).exists()) { main.post { waiting.remove(name)?.forEach { it.get()?.arrived() } }; return }
        val retry = synchronized(this) { running || SystemClock.elapsedRealtime() - failedAt > RETRY_MS || failedAt == 0L }
        if (retry) fetch(ctx, listOf(name))
    }

    private fun run(ctx: Context) {
        var got = 0
        while (true) {
            val name = synchronized(this) { queue.removeFirstOrNull() } ?: break
            if (!download(name, file(ctx, name))) {
                synchronized(this) { failedAt = SystemClock.elapsedRealtime(); queue.clear() }
                break
            }
            got++
            main.post { waiting.remove(name)?.forEach { it.get()?.arrived() } }
        }
        synchronized(this) { running = false }
        // the home screen widget shows the car too, and has no placeholder to fill in
        if (got > 0) main.post { CarWidget.update(ctx) }
    }

    /** Saves [name] to [to] if it arrives whole and is the picture it should be (a WebP of the right size). */
    private fun download(name: String, to: File): Boolean {
        val conn = try { URL("$BASE${folder(name)}/$name.webp").openConnection() as HttpURLConnection } catch (e: IOException) { return false }
        try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Accept-Encoding", "identity")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return false
            val bytes = conn.inputStream.use { it.readBytes() }
            if (conn.contentLength >= 0 && bytes.size != conn.contentLength) return false
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth != width(name) || bounds.outHeight != height(name)) return false
            to.parentFile?.mkdirs()
            val part = File(to.path + ".part")
            part.writeBytes(bytes)
            return part.renameTo(to)
        } catch (e: IOException) {
            return false
        } finally {
            conn.disconnect()
        }
    }
}
