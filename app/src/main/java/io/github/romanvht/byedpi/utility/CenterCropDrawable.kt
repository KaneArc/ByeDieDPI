package io.github.romanvht.byedpi.utility

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

/** Draws a bitmap scaled to cover the whole area, cropping the overflow, for any screen size and rotation. */
class CenterCropDrawable(private val bitmap: Bitmap) : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    override fun draw(canvas: Canvas) {
        val area = bounds
        if (area.isEmpty) return
        val scale = maxOf(area.width() / bitmap.width.toFloat(), area.height() / bitmap.height.toFloat())
        canvas.save()
        canvas.clipRect(area)
        canvas.translate(
            area.left + (area.width() - bitmap.width * scale) / 2f,
            area.top + (area.height() - bitmap.height * scale) / 2f,
        )
        canvas.scale(scale, scale)
        canvas.drawBitmap(bitmap, 0f, 0f, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
