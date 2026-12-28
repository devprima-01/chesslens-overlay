package com.chesslens.overlay.vision

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.ChessMove
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import com.chesslens.overlay.chess.Square
import kotlin.math.abs

/**
 * Compact visual signature of one square on the 8x8 chessboard.
 */
data class SquareSignature(
    val bgR: Float,
    val bgG: Float,
    val bgB: Float,
    val occupancy: Float,      // 0..255 average diff between center patch and corner background
    val pieceLuma: Float,      // average luminance of foreground pixels (if occupied)
    val patch: FloatArray      // 4x4 downsampled luminance grid of the center region
) {
    fun diffFrom(other: SquareSignature): Float {
        val diffs = FloatArray(patch.size) { i -> abs(patch[i] - other.patch[i]) }
        diffs.sort()
        val top4Patch = (diffs[12] + diffs[13] + diffs[14] + diffs[15]) / 4f
        val occDiff = abs(occupancy - other.occupancy)
        return maxOf(top4Patch, occDiff)
    }
}

sealed class TrackerEvent {
    data class GameStarted(val game: ChessGame, val isFlipped: Boolean) : TrackerEvent()
    data class MoveDetected(val game: ChessGame, val lastMove: ChessMove, val isFlipped: Boolean) : TrackerEvent()
    object NoChange : TrackerEvent()
    object WaitingForStart : TrackerEvent()
}

/**
 * Tracks a live chessboard from screen frames:
 * 1. Auto-detects when a new game starts (2 filled rows - 4 empty rows - 2 filled rows).
 * 2. Auto-detects orientation (White vs Black at bottom) by comparing piece luminance.
 * 3. Continuously tracks legal moves via debounced visual diffs matched against legal chess rules.
 */
class BoardStateTracker {
    var game: ChessGame? = null
        private set
    var isFlipped: Boolean = false
        private set

    private var baseline: Array<SquareSignature>? = null
    private var previousFrame: Array<SquareSignature>? = null
    private var stableCount = 0

    fun reset() {
        game = null
        baseline = null
        previousFrame = null
        stableCount = 0
    }

    fun setOrientation(flipped: Boolean) {
        if (isFlipped != flipped) {
            isFlipped = flipped
        }
    }

    fun processFrame(frame: RgbFrame, bounds: BoardBounds): TrackerEvent {
        val current = extractSignatures(frame, bounds)

        // Frame stability check (debounce drag/animation frames using max per-square motion)
        val prev = previousFrame
        previousFrame = current
        if (prev != null) {
            val frameMotion = maxSquareDiff(prev, current)
            if (frameMotion > 10f) {
                stableCount = 1
                return TrackerEvent.NoChange
            }
            stableCount++
        } else {
            stableCount = 1
        }

        // Check if board shows the standard starting position (works both for initial activation and new game reset)
        val startCheck = detectStartingPosition(current)
        if (startCheck != null) {
            val activeGame = game
            val alreadyAtStart = activeGame != null &&
                activeGame.fullMoveNumber == 1 &&
                activeGame.sideToMove == PieceColor.WHITE &&
                isFlipped == startCheck
            if (!alreadyAtStart) {
                val newGame = ChessGame.standardStart()
                game = newGame
                isFlipped = startCheck
                baseline = current
                return TrackerEvent.GameStarted(newGame, isFlipped)
            }
        }

        val currentGame = game ?: return TrackerEvent.WaitingForStart
        val base = baseline ?: return TrackerEvent.WaitingForStart

        // Require at least 2 stable frames before committing a move
        if (stableCount < 2) return TrackerEvent.NoChange

        // Compute per-square change from baseline
        val deltas = FloatArray(64) { i -> current[i].diffFrom(base[i]) }
        val maxDelta = deltas.maxOrNull() ?: 0f
        if (maxDelta < MOVE_DELTA_THRESHOLD) {
            return TrackerEvent.NoChange
        }

        // Try 1-ply legal move match
        val best1Ply = findBestLegalMove(currentGame, current, deltas)
        if (best1Ply != null) {
            val nextGame = currentGame.applyMove(best1Ply)
            game = nextGame
            baseline = current
            return TrackerEvent.MoveDetected(nextGame, best1Ply, isFlipped)
        }

        // Try 2-ply catch-up (e.g. fast premove where both players moved between scans)
        val best2Ply = findBestTwoPlySequence(currentGame, current, deltas)
        if (best2Ply != null) {
            val afterFirst = currentGame.applyMove(best2Ply.first)
            val afterSecond = afterFirst.applyMove(best2Ply.second)
            game = afterSecond
            baseline = current
            return TrackerEvent.MoveDetected(afterSecond, best2Ply.second, isFlipped)
        }

        return TrackerEvent.NoChange
    }

    /**
     * Detects standard starting position: rows 0,1,6,7 occupied; rows 2,3,4,5 empty.
     * Returns `isFlipped` (true if Black is at bottom, false if White is at bottom), or null if not start position.
     */
    internal fun detectStartingPosition(sigs: Array<SquareSignature>): Boolean? {
        val occThreshold = computeDynamicOccupancyThreshold(sigs)
        var filledMatch = 0
        var emptyMatch = 0
        var topPieceLumaSum = 0f
        var topCount = 0
        var bottomPieceLumaSum = 0f
        var bottomCount = 0

        for (r in 0..7) {
            for (c in 0..7) {
                val sig = sigs[r * 8 + c]
                val isOccupied = sig.occupancy >= occThreshold
                if (r <= 1 || r >= 6) {
                    if (isOccupied) {
                        filledMatch++
                        if (r <= 1) {
                            topPieceLumaSum += sig.pieceLuma
                            topCount++
                        } else {
                            bottomPieceLumaSum += sig.pieceLuma
                            bottomCount++
                        }
                    }
                } else {
                    if (!isOccupied) emptyMatch++
                }
            }
        }

        if (filledMatch < 28 || emptyMatch < 29 || topCount == 0 || bottomCount == 0) {
            return null
        }

        val topAvgLuma = topPieceLumaSum / topCount
        val bottomAvgLuma = bottomPieceLumaSum / bottomCount
        // White pieces are brighter than Black pieces.
        // If bottomAvgLuma < topAvgLuma, Black pieces are at the bottom -> flipped = true.
        return bottomAvgLuma < topAvgLuma
    }

    private fun findBestLegalMove(
        currentGame: ChessGame,
        currentSigs: Array<SquareSignature>,
        deltas: FloatArray
    ): ChessMove? {
        val legalMoves = currentGame.generateLegalMoves()
        if (legalMoves.isEmpty()) return null

        val occThreshold = computeDynamicOccupancyThreshold(currentSigs)
        var bestMove: ChessMove? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var secondBestScore = Float.NEGATIVE_INFINITY

        // Deduplicate promotion variants visually (default to Queen)
        val filteredMoves = legalMoves.filter { it.promotion == null || it.promotion == PieceType.QUEEN }

        for (move in filteredMoves) {
            val affected = currentGame.affectedSquares(move)
            val affectedVisualIdx = affected.map { logicalToVisualIndex(it) }.toSet()

            var affectedDeltaSum = 0f
            var unaffectedDeltaSum = 0f
            for (vi in 0 until 64) {
                if (vi in affectedVisualIdx) {
                    affectedDeltaSum += deltas[vi]
                } else {
                    unaffectedDeltaSum += deltas[vi]
                }
            }
            val meanAffected = affectedDeltaSum / affectedVisualIdx.size
            val meanUnaffected = unaffectedDeltaSum / (64 - affectedVisualIdx.size)

            // Visual sanity: source square should now be empty, destination square should be occupied
            val fromSig = currentSigs[logicalToVisualIndex(move.from)]
            val toSig = currentSigs[logicalToVisualIndex(move.to)]
            val fromEmptyBonus = if (fromSig.occupancy < occThreshold) 12f else -18f
            val toOccBonus = if (toSig.occupancy >= occThreshold * 0.85f) 10f else -14f

            val score = (meanAffected - meanUnaffected * 2.2f) + fromEmptyBonus + toOccBonus
            if (score > bestScore) {
                secondBestScore = bestScore
                bestScore = score
                bestMove = move
            } else if (score > secondBestScore) {
                secondBestScore = score
            }
        }

        // Require clear margin over noise and runner-up
        if (bestMove != null && bestScore > 16f && (bestScore - secondBestScore) > 2.5f) {
            return bestMove
        }
        return null
    }

    private fun findBestTwoPlySequence(
        currentGame: ChessGame,
        currentSigs: Array<SquareSignature>,
        deltas: FloatArray
    ): Pair<ChessMove, ChessMove>? {
        // Only run 2-ply search if 3+ squares show strong change
        val changedCount = deltas.count { it > MOVE_DELTA_THRESHOLD * 0.85f }
        if (changedCount < 3 || changedCount > 7) return null

        val occThreshold = computeDynamicOccupancyThreshold(currentSigs)
        val firstMoves = currentGame.generateLegalMoves()
            .filter { it.promotion == null || it.promotion == PieceType.QUEEN }
            // Prune first moves whose source square didn't change at all
            .filter { deltas[logicalToVisualIndex(it.from)] > MOVE_DELTA_THRESHOLD * 0.6f }

        var bestPair: Pair<ChessMove, ChessMove>? = null
        var bestScore = Float.NEGATIVE_INFINITY

        for (m1 in firstMoves) {
            val g1 = currentGame.applyMove(m1)
            val secondMoves = g1.generateLegalMoves()
                .filter { it.promotion == null || it.promotion == PieceType.QUEEN }
                .filter { deltas[logicalToVisualIndex(it.from)] > MOVE_DELTA_THRESHOLD * 0.6f }

            val aff1 = currentGame.affectedSquares(m1)
            for (m2 in secondMoves) {
                val affAll = (aff1 + g1.affectedSquares(m2)).map { logicalToVisualIndex(it) }.toSet()
                var affSum = 0f
                var unaffSum = 0f
                for (vi in 0 until 64) {
                    if (vi in affAll) affSum += deltas[vi] else unaffSum += deltas[vi]
                }
                val meanAff = affSum / affAll.size
                val meanUnaff = unaffSum / (64 - affAll.size)

                val g2 = g1.applyMove(m2)
                var occMatch = 0
                for (r in 0..7) {
                    for (c in 0..7) {
                        val expectedOcc = g2.getPiece(r, c) != null
                        val actualOcc = currentSigs[logicalToVisualIndex(Square(r, c))].occupancy >= occThreshold
                        if (expectedOcc == actualOcc) occMatch++
                    }
                }
                val score = (meanAff - meanUnaff * 2.5f) + (occMatch - 58) * 3f
                if (score > bestScore) {
                    bestScore = score
                    bestPair = m1 to m2
                }
            }
        }

        return if (bestPair != null && bestScore > 26f) bestPair else null
    }

    private fun logicalToVisualIndex(sq: Square): Int {
        val vr = if (isFlipped) 7 - sq.row else sq.row
        val vc = if (isFlipped) 7 - sq.col else sq.col
        return vr * 8 + vc
    }

    internal fun extractSignatures(frame: RgbFrame, bounds: BoardBounds): Array<SquareSignature> {
        val cell = bounds.cellSize
        return Array(64) { idx ->
            val vr = idx / 8
            val vc = idx % 8
            val x0 = bounds.left + vc * cell
            val y0 = bounds.top + vr * cell

            // Sample background color from top-left corner of cell
            val bx = (x0 + cell * 0.14f).toInt().coerceIn(0, frame.width - 1)
            val by = (y0 + cell * 0.14f).toInt().coerceIn(0, frame.height - 1)
            val bgR = frame.r(bx, by).toFloat()
            val bgG = frame.g(bx, by).toFloat()
            val bgB = frame.b(bx, by).toFloat()

            // Sample 4x4 grid inside center 52% of cell (from 24% to 76%)
            val patch = FloatArray(16)
            val dists = FloatArray(16)
            var fgLumaSum = 0f
            var fgCount = 0

            for (py in 0..3) {
                val fy = (y0 + cell * (0.24f + py * 0.17f)).toInt().coerceIn(0, frame.height - 1)
                for (px in 0..3) {
                    val fx = (x0 + cell * (0.24f + px * 0.17f)).toInt().coerceIn(0, frame.width - 1)
                    val r = frame.r(fx, fy).toFloat()
                    val g = frame.g(fx, fy).toFloat()
                    val b = frame.b(fx, fy).toFloat()
                    val luma = (r * 0.299f + g * 0.587f + b * 0.114f)
                    val idx16 = py * 4 + px
                    patch[idx16] = luma

                    val dist = RgbFrame.colorDist(r, g, b, bgR, bgG, bgB)
                    dists[idx16] = dist
                    if (dist > 14f) {
                        fgLumaSum += luma
                        fgCount++
                    }
                }
            }

            // Average of the top 4 most-contrasting center pixels cleanly detects even low-contrast
            // pieces (e.g. white piece on light square) while empty squares stay near 0.
            dists.sort()
            val occupancy = (dists[12] + dists[13] + dists[14] + dists[15]) / 4f
            val pieceLuma = if (fgCount > 0) fgLumaSum / fgCount else 128f
            SquareSignature(bgR, bgG, bgB, occupancy, pieceLuma, patch)
        }
    }

    private fun computeDynamicOccupancyThreshold(sigs: Array<SquareSignature>): Float {
        val sorted = sigs.map { it.occupancy }.sorted()
        val low = sorted[10]   // typical empty square
        val high = sorted[48].coerceAtMost(45f) // typical occupied square (capped so high-contrast pieces don't skew threshold)
        return ((low + high) * 0.35f).coerceIn(7f, 18f)
    }

    private fun maxSquareDiff(a: Array<SquareSignature>, b: Array<SquareSignature>): Float {
        var maxDiff = 0f
        for (i in 0 until 64) {
            val d = a[i].diffFrom(b[i])
            if (d > maxDiff) maxDiff = d
        }
        return maxDiff
    }

    companion object {
        private const val MOVE_DELTA_THRESHOLD = 14f
    }
}
