package com.chesslens.overlay.vision

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Automatically locates an 8x8 chessboard anywhere on screen (Chrome, Brave, or native apps)
 * using periodic edge-line detection combined with checkerboard corner-color verification.
 */
class BoardDetector {

    fun detect(fullFrame: RgbFrame): BoardBounds? {
        val targetW = 240
        val small = fullFrame.downscaleToWidth(targetW)
        val scale = fullFrame.width.toFloat() / small.width.toFloat()

        val w = small.width
        val h = small.height
        if (w < 64 || h < 64) return null

        val candidates = mutableListOf<Triple<Int, Int, Int>>() // (left, top, size)

        // 1. Edge-projection periodic peak finder (handles arbitrary positions & browser zoom)
        val xGrad = FloatArray(w)
        val yGrad = FloatArray(h)
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val dx = abs(small.luma(x + 1, y) - small.luma(x - 1, y)).toFloat()
                val dy = abs(small.luma(x, y + 1) - small.luma(x, y - 1)).toFloat()
                xGrad[x] += dx
                yGrad[y] += dy
            }
        }

        val xPeaks = findPeriodicSpans(xGrad, minSize = (min(w, h) * 0.42f).toInt(), maxSize = min(w, h))
        val yPeaks = findPeriodicSpans(yGrad, minSize = (min(w, h) * 0.42f).toInt(), maxSize = min(w, h))

        for ((xStart, xSize) in xPeaks) {
            for ((yStart, ySize) in yPeaks) {
                if (abs(xSize - ySize) <= max(6, (xSize * 0.08f).toInt())) {
                    val sz = (xSize + ySize) / 2
                    if (xStart + sz <= w && yStart + sz <= h) {
                        candidates.add(Triple(xStart, yStart, sz))
                    }
                }
            }
        }

        // 2. Fast portrait/browser-width sweep fallback (Chess.com / Lichess in Chrome & Brave
        // typically span 88%-100% of screen width centered horizontally)
        val minDim = min(w, h)
        val widthFractions = floatArrayOf(1.0f, 0.96f, 0.92f, 0.88f, 0.82f, 0.75f)
        for (frac in widthFractions) {
            val sz = (minDim * frac).roundToInt()
            if (sz < 64) continue
            val left = (w - sz) / 2
            val stepY = max(4, sz / 24)
            var top = (h * 0.06f).toInt()
            val maxTop = h - sz - (h * 0.04f).toInt()
            while (top <= maxTop) {
                candidates.add(Triple(left, top, sz))
                top += stepY
            }
        }

        // Evaluate all candidates using checkerboard alternating-color score
        var bestLeft = 0
        var bestTop = 0
        var bestSize = 0
        var bestScore = 0f

        for ((left, top, size) in candidates) {
            val score = scoreCheckerboard(small, left, top, size)
            if (score > bestScore) {
                bestScore = score
                bestLeft = left
                bestTop = top
                bestSize = size
            }
        }

        if (bestScore < 0.68f) return null

        // Local refinement around the best candidate (+/- 4 px in downscaled coords)
        var rLeft = bestLeft
        var rTop = bestTop
        var rSize = bestSize
        var rScore = bestScore
        for (dl in -4..4 step 2) {
            for (dt in -4..4 step 2) {
                for (ds in -4..4 step 2) {
                    val nl = bestLeft + dl
                    val nt = bestTop + dt
                    val ns = bestSize + ds
                    if (nl >= 0 && nt >= 0 && ns >= 64 && nl + ns <= w && nt + ns <= h) {
                        val s = scoreCheckerboard(small, nl, nt, ns)
                        if (s > rScore) {
                            rScore = s
                            rLeft = nl
                            rTop = nt
                            rSize = ns
                        }
                    }
                }
            }
        }

        if (rScore < 0.70f) return null

        return BoardBounds(
            left = rLeft * scale,
            top = rTop * scale,
            size = rSize * scale,
            confidence = rScore
        )
    }

    /**
     * Fast <0.2ms verification that a previously locked board is still at the same screen coordinates.
     */
    fun isStillValid(fullFrame: RgbFrame, bounds: BoardBounds): Boolean {
        val targetW = 240
        val small = fullFrame.downscaleToWidth(targetW)
        val scale = fullFrame.width.toFloat() / small.width.toFloat()
        val l = (bounds.left / scale).roundToInt()
        val t = (bounds.top / scale).roundToInt()
        val sz = (bounds.size / scale).roundToInt()
        return scoreCheckerboard(small, l, t, sz) >= 0.62f
    }

    /**
     * Finds intervals [start, start + size] whose 9 equally spaced grid lines have strong gradient peaks.
     */
    private fun findPeriodicSpans(profile: FloatArray, minSize: Int, maxSize: Int): List<Pair<Int, Int>> {
        val n = profile.size
        val results = mutableListOf<Triple<Int, Int, Float>>()
        val stepSize = max(2, (maxSize - minSize) / 28)

        var size = minSize
        while (size <= maxSize) {
            val cell = size / 8f
            val stepStart = max(2, (cell / 4f).toInt())
            var start = 0
            while (start + size < n) {
                var sum = 0f
                // Internal 7 grid lines are strongest (even on borderless boards)
                for (i in 1..7) {
                    val idx = (start + i * cell).roundToInt().coerceIn(1, n - 2)
                    val localMax = max(profile[idx], max(profile[idx - 1], profile[idx + 1]))
                    sum += localMax
                }
                // Penalize non-grid midpoints so uniform noisy areas don't score high
                var midSum = 0f
                for (i in 0..7) {
                    val mid = (start + (i + 0.5f) * cell).roundToInt().coerceIn(0, n - 1)
                    midSum += profile[mid]
                }
                val contrast = (sum / 7f) - (midSum / 8f)
                if (contrast > 0f) {
                    results.add(Triple(start, size, contrast))
                }
                start += stepStart
            }
            size += stepSize
        }

        return results.sortedByDescending { it.third }
            .take(12)
            .map { it.first to it.second }
    }

    /**
     * Verifies whether [left, top, size] is a real 8x8 alternating checkerboard.
     * Samples the upper-left corner margin of each cell (unobstructed by chess pieces).
     */
    internal fun scoreCheckerboard(frame: RgbFrame, left: Int, top: Int, size: Int): Float {
        if (left < 0 || top < 0 || left + size > frame.width || top + size > frame.height || size < 32) {
            return 0f
        }
        val cell = size / 8f
        val evenR = FloatArray(32)
        val evenG = FloatArray(32)
        val evenB = FloatArray(32)
        val oddR = FloatArray(32)
        val oddG = FloatArray(32)
        val oddB = FloatArray(32)
        var ei = 0
        var oi = 0

        for (r in 0..7) {
            for (c in 0..7) {
                // Sample a 2x2 patch near top-left corner of cell (12%-20% inset) to avoid pieces & borders
                val sx = (left + c * cell + cell * 0.14f).toInt().coerceIn(0, frame.width - 2)
                val sy = (top + r * cell + cell * 0.14f).toInt().coerceIn(0, frame.height - 2)
                val avgR = (frame.r(sx, sy) + frame.r(sx + 1, sy) + frame.r(sx, sy + 1) + frame.r(sx + 1, sy + 1)) / 4f
                val avgG = (frame.g(sx, sy) + frame.g(sx + 1, sy) + frame.g(sx, sy + 1) + frame.g(sx + 1, sy + 1)) / 4f
                val avgB = (frame.b(sx, sy) + frame.b(sx + 1, sy) + frame.b(sx, sy + 1) + frame.b(sx + 1, sy + 1)) / 4f

                if ((r + c) % 2 == 0) {
                    evenR[ei] = avgR; evenG[ei] = avgG; evenB[ei] = avgB; ei++
                } else {
                    oddR[oi] = avgR; oddG[oi] = avgG; oddB[oi] = avgB; oi++
                }
            }
        }

        // Use medians (robust against 2-4 highlighted last-move squares or coordinate labels)
        val mEvenR = median(evenR); val mEvenG = median(evenG); val mEvenB = median(evenB)
        val mOddR = median(oddR); val mOddG = median(oddG); val mOddB = median(oddB)

        val separation = RgbFrame.colorDist(mEvenR, mEvenG, mEvenB, mOddR, mOddG, mOddB)
        if (separation < 15f) return 0f

        var consistent = 0
        val tolerance = max(12f, separation * 0.42f)
        for (i in 0 until 32) {
            val dEven = RgbFrame.colorDist(evenR[i], evenG[i], evenB[i], mEvenR, mEvenG, mEvenB)
            val dEvenWrong = RgbFrame.colorDist(evenR[i], evenG[i], evenB[i], mOddR, mOddG, mOddB)
            if (dEven < tolerance && dEven < dEvenWrong) consistent++

            val dOdd = RgbFrame.colorDist(oddR[i], oddG[i], oddB[i], mOddR, mOddG, mOddB)
            val dOddWrong = RgbFrame.colorDist(oddR[i], oddG[i], oddB[i], mEvenR, mEvenG, mEvenB)
            if (dOdd < tolerance && dOdd < dOddWrong) consistent++
        }

        val consistencyRatio = consistent / 64f
        val sepBonus = (separation / 45f).coerceIn(0f, 1f)
        return (consistencyRatio * 0.85f + sepBonus * 0.15f).coerceIn(0f, 1f)
    }

    private fun median(arr: FloatArray): Float {
        val sorted = arr.copyOf()
        sorted.sort()
        return sorted[sorted.size / 2]
    }
}
