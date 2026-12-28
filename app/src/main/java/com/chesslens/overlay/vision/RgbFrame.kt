package com.chesslens.overlay.vision

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Lightweight RGB pixel buffer decoupled from Android Bitmap so vision algorithms
 * run fast without extra allocations and can be unit-tested directly on JVM.
 */
class RgbFrame(
    val width: Int,
    val height: Int,
    val pixels: IntArray
) {
    fun r(x: Int, y: Int): Int = (pixels[y * width + x] ushr 16) and 0xFF
    fun g(x: Int, y: Int): Int = (pixels[y * width + x] ushr 8) and 0xFF
    fun b(x: Int, y: Int): Int = pixels[y * width + x] and 0xFF

    fun luma(x: Int, y: Int): Int {
        val px = pixels[y * width + x]
        val r = (px ushr 16) and 0xFF
        val g = (px ushr 8) and 0xFF
        val b = px and 0xFF
        return (r * 77 + g * 150 + b * 29) ushr 8
    }

    fun downscaleToWidth(targetWidth: Int): RgbFrame {
        if (width <= targetWidth) return this
        val scale = width.toFloat() / targetWidth.toFloat()
        val targetHeight = (height / scale).toInt().coerceAtLeast(1)
        val out = IntArray(targetWidth * targetHeight)
        for (ty in 0 until targetHeight) {
            val sy = (ty * scale).toInt().coerceIn(0, height - 1)
            val srcRow = sy * width
            val dstRow = ty * targetWidth
            for (tx in 0 until targetWidth) {
                val sx = (tx * scale).toInt().coerceIn(0, width - 1)
                out[dstRow + tx] = pixels[srcRow + sx]
            }
        }
        return RgbFrame(targetWidth, targetHeight, out)
    }

    companion object {
        fun fromBitmap(bitmap: Bitmap): RgbFrame {
            val w = bitmap.width
            val h = bitmap.height
            val px = IntArray(w * h)
            bitmap.getPixels(px, 0, w, 0, 0, w, h)
            return RgbFrame(w, h, px)
        }

        fun colorDist(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
            return (abs(r1 - r2) + abs(g1 - g2) + abs(b1 - b2)) / 3f
        }
    }
}

data class BoardBounds(
    val left: Float,
    val top: Float,
    val size: Float,
    val confidence: Float
) {
    val right: Float get() = left + size
    val bottom: Float get() = top + size
    val cellSize: Float get() = size / 8f
}
