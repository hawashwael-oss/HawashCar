package org.schabi.newpipe.player.mediasession

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import java.util.concurrent.Executors
import org.schabi.newpipe.R

/**
 * Hawash Car: setzt das Vorschaubild für die Medienkarte (Android Auto, Benachrichtigung)
 * neu zusammen – quadratisch zugeschnitten, 1024 px, mit dem Hawash-Logo rund oben rechts
 * (6 % Abstand rechts, 16 % Abstand oben – frei vom Drei-Punkte-Menü von Android Auto).
 *
 * Die Bitmaps werden im Hintergrund erzeugt und im Speicher zwischengespeichert. Solange ein
 * Bild noch nicht fertig ist, liefert [get] `null` und ruft später [onReady] im Haupt-Thread auf.
 */
object HawashArtwork {
    private const val TAG = "HawashArtwork"
    private const val SIZE = 1024
    private const val BADGE_FRACTION = 0.26f
    private const val MARGIN_RIGHT_FRACTION = 0.06f
    private const val MARGIN_TOP_FRACTION = 0.16f
    private const val FALLBACK_COLOR = 0xFF14306E.toInt()
    private const val FALLBACK_KEY = -1

    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<Int, Bitmap>(4)
    private val pending = HashSet<Int>()

    @Volatile
    private var badge: Bitmap? = null

    /** Fertiges Bild aus dem Cache oder `null`; im zweiten Fall wird es im Hintergrund erzeugt. */
    @JvmStatic
    fun get(context: Context, thumbnail: Bitmap?, onReady: Runnable): Bitmap? {
        val key = thumbnail?.let { System.identityHashCode(it) } ?: FALLBACK_KEY
        synchronized(this) {
            cache.get(key)?.let { return it }
            if (!pending.add(key)) return null
        }
        val appContext = context.applicationContext
        executor.execute {
            val result = try {
                compose(appContext, thumbnail)
            } catch (e: Throwable) {
                Log.w(TAG, "Artwork konnte nicht erzeugt werden", e)
                null
            }
            synchronized(this) {
                pending.remove(key)
                if (result != null) cache.put(key, result)
            }
            if (result != null) main.post(onReady)
        }
        return null
    }

    private fun loadBadge(context: Context): Bitmap? {
        badge?.let { return it }
        return BitmapFactory.decodeResource(context.resources, R.drawable.hawash_badge)
            .also { badge = it }
    }

    private fun compose(context: Context, original: Bitmap?): Bitmap {
        // Hardware-Bitmaps lassen sich nicht auf eine Software-Canvas zeichnen → kopieren
        val thumbnail = if (original != null && !original.isRecycled &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            original.config == Bitmap.Config.HARDWARE
        ) {
            original.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            original
        }
        val size: Int
        val out: Bitmap
        if (thumbnail != null && !thumbnail.isRecycled && thumbnail.width > 0 && thumbnail.height > 0) {
            // quadratisch aus der Mitte zuschneiden
            val side = minOf(thumbnail.width, thumbnail.height)
            size = SIZE
            out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val src = Rect(
                (thumbnail.width - side) / 2,
                (thumbnail.height - side) / 2,
                (thumbnail.width - side) / 2 + side,
                (thumbnail.height - side) / 2 + side
            )
            Canvas(out).drawBitmap(
                thumbnail, src, Rect(0, 0, size, size),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
            )
        } else {
            size = SIZE
            out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            Canvas(out).drawColor(FALLBACK_COLOR)
        }

        val logo = loadBadge(context) ?: return out
        val canvas = Canvas(out)

        if (thumbnail == null) {
            // ohne Vorschaubild: Logo groß in der Mitte
            val d = size * 0.6f
            val l = (size - d) / 2f
            drawRoundBadge(canvas, logo, RectF(l, l, l + d, l + d), size)
            return out
        }

        val d = size * BADGE_FRACTION
        val right = size * MARGIN_RIGHT_FRACTION
        val top = size * MARGIN_TOP_FRACTION
        drawRoundBadge(canvas, logo, RectF(size - right - d, top, size - right, top + d), size)
        return out
    }

    /**
     * Verkleinert in Halbierungsschritten (jeweils mit Filter), damit beim starken Verkleinern
     * von 1024 px auf ~266 px keine Treppen entstehen und die Schrift scharf bleibt.
     */
    private fun scaleSmooth(src: Bitmap, target: Int): Bitmap {
        if (target <= 0 || src.width <= target) return src
        var bmp = src
        while (bmp.width / 2 >= target) {
            bmp = Bitmap.createScaledBitmap(bmp, bmp.width / 2, bmp.height / 2, true)
        }
        return Bitmap.createScaledBitmap(bmp, target, target, true)
    }

    private fun drawRoundBadge(canvas: Canvas, logo: Bitmap, dst: RectF, size: Int) {
        // leichter dunkler Schatten unter dem Logo
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 0, 0, 0)
            maskFilter = BlurMaskFilter(size * 0.02f, BlurMaskFilter.Blur.NORMAL)
        }
        val off = size * 0.012f
        canvas.drawOval(RectF(dst.left, dst.top + off, dst.right, dst.bottom + off), shadow)

        // Logo rund zuschneiden
        canvas.save()
        val clip = Path().apply { addOval(dst, Path.Direction.CW) }
        canvas.clipPath(clip)
        // gefiltert und geglättet skalieren, damit die Schrift "HAWASH" scharf bleibt
        val paint = Paint().apply {
            isFilterBitmap = true
            isAntiAlias = true
            isDither = true
        }
        canvas.drawBitmap(scaleSmooth(logo, dst.width().toInt()), null, dst, paint)
        canvas.restore()
    }
}
