package com.xjb.kaoyancheckin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.xjb.kaoyancheckin.ui.theme.WebColors
import kotlin.math.min
import kotlin.math.roundToInt

/** Lightweight RemoteViews graphics keeping 2-branch Binder IPC payload far below 1 MiB. */
internal object WidgetArtwork {
    fun headerTint(c: WebColors): Int =
        c.accent.copy(alpha = if (c.dark) .14f else .09f).compositeOver(c.card).toArgb()

    fun pillTint(c: WebColors): Int {
        val header = c.accent.copy(alpha = if (c.dark) .14f else .09f).compositeOver(c.card)
        return c.accent.copy(alpha = if (c.dark) .16f else .12f).compositeOver(header).toArgb()
    }

    fun quickButtonTint(c: WebColors): Int =
        c.accent.copy(alpha = if (c.dark) .16f else .10f).compositeOver(c.card).toArgb()

    /** Tiny 200x2 progress bar (~1.6 KiB) instead of a full-width 1024x102 header bitmap. */
    fun progressStrip(c: WebColors, status: WidgetStatus, satisfied: Boolean): Bitmap {
        val w = 200
        val h = 2
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        paint.color = c.accent.copy(alpha = .18f).compositeOver(c.card).toArgb()
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        paint.color = (if (satisfied) c.greenTag else c.accent).toArgb()
        canvas.drawRect(0f, 0f, w * status.progress.coerceIn(0f, 1f), h.toFloat(), paint)
        return bitmap
    }

    fun check(density: Float, c: WebColors, done: Boolean): Bitmap {
        val capped = min(density, 2.5f)
        val size = (21 * capped).roundToInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (if (done) c.blue else c.accent).toArgb()
            style = if (done) Paint.Style.FILL else Paint.Style.STROKE
            strokeWidth = 1.7f * capped
        }
        val center = size / 2f
        canvas.drawCircle(center, center, size * .43f, paint)
        if (done) {
            paint.color = Color.White.toArgb()
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * capped
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeJoin = Paint.Join.ROUND
            val tick = Path().apply {
                moveTo(size * .25f, size * .51f)
                lineTo(size * .43f, size * .69f)
                lineTo(size * .77f, size * .32f)
            }
            canvas.drawPath(tick, paint)
        }
        return bitmap
    }
}
