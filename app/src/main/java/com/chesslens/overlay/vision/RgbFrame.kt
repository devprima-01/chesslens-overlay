package com.chesslens.overlay.vision

import android.graphics.Bitmap
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * High-speed RGB pixel buffer supporting zero-Bitmap direct RGBA_8888 ByteBuffer extraction
 * from MediaProjection ImageReader frames (eliminating GC pauses and Bitmap copy overhead).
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

        /**
         * Reads RGBA_8888 pixels directly from an Image.Plane ByteBuffer into [reuseBuffer]
         * without creating intermediate Android Bitmaps (~5x faster, zero GC churn).
         */
        fun fromRgbaBuffer(
            buffer: ByteBuffer,
            width: Int,
            height: Int,
            rowStride: Int,
            pixelStride: Int,
            reuseBuffer: IntArray? = null
        ): RgbFrame {
            val out = if (reuseBuffer != null && reuseBuffer.size == width * height) {
                reuseBuffer
            } else {
                IntArray(width * height)
            }
            buffer.rewind()
            val rowBytes = ByteArray(rowStride)
            val maxCap = buffer.remaining()
            var dstIdx = 0

            for (y in 0 until height) {
                val rowStart = y * rowStride
                if (rowStart >= maxCap) break
                val toRead = minOf(rowStride, maxCap - rowStart)
                buffer.position(rowStart)
                buffer.get(rowBytes, 0, toRead)

                var byteOff = 0
                for (x in 0 until width) {
                    if (byteOff + 2 < toRead) {
                        val r = rowBytes[byteOff].toInt() and 0xFF
                        val g = rowBytes[byteOff + 1].toInt() and 0xFF
                        val b = rowBytes[byteOff + 2].toInt() and 0xFF
                        out[dstIdx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    } else {
                        out[dstIdx++] = -0x1000000
                    }
                    byteOff += pixelStride
                }
            }
            return RgbFrame(width, height, out)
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
