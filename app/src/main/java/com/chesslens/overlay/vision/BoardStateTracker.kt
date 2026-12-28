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
    val bgLuma: Float,         // corner background luminance
    val occupancy: Float,      // top-4 contrast delta inside center patch
    val occupiedPixels: Int,   // how many of the 16 center samples strongly differ from bg
    val coreLuma: Float,       // inner 2x2 patch luminance (robust White vs Black piece indicator)
    val maxLuma: Float,        // brightest pixel in center patch
    val minLuma: Float,        // darkest pixel in center patch
    val patch: FloatArray      // 4x4 downsampled luminance grid of center region
) {
    /**
     * Visual difference robust against uniform background tint changes (yellow highlights).
     */
    fun diffFrom(other: SquareSignature): Float {
        val diffs = FloatArray(patch.size) { i -> abs(patch[i] - other.patch[i]) }
        diffs.sort()
        val top4Patch = (diffs[12] + diffs[13] + diffs[14] + diffs[15]) / 4f
        val occDiff = abs(occupancy - other.occupancy)
        val coreDiff = abs(coreLuma - other.coreLuma)
        return maxOf(top4Patch, occDiff, coreDiff * 0.9f)
    }

    /**
     * True when the square looks like a tiny Chess.com legal-move dot on an empty square
     * rather than a real chess piece.
     */
    fun isLikelyEmptyWithDot(): Boolean {
        val bgDelta = abs(coreLuma - bgLuma)
        return occupiedPixels <= 4 && occupancy < 42f && bgDelta < 45f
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
 * 1. Supports explicit player orientation (White/Black) or automatic White-vs-Black detection.
 * 2. Detects starting position accurately even on Chess.com light squares with outlined White pieces.
 * 3. Tracks legal moves including captures & castling while resisting yellow highlights and legal-move dots.
 */
class BoardStateTracker {
    var game: ChessGame? = null
        private set
    var isFlipped: Boolean = false
        private set

    /**
     * null = Auto-detect orientation; false = White at bottom; true = Black at bottom.
     */
    private var forcedFlipped: Boolean? = null
    private var baseline: Array<SquareSignature>? = null
    private var previousFrame: Array<SquareSignature>? = null
    private var stableCount = 0

    fun reset() {
        game = null
        baseline = null
        previousFrame = null
        stableCount = 0
    }

    fun setForcedOrientation(flipped: Boolean?) {
        forcedFlipped = flipped
        if (flipped != null && isFlipped != flipped) {
            isFlipped = flipped
            // If we are still on move 1 before any moves are made, stay aligned cleanly
        }
    }

    fun setOrientation(flipped: Boolean) {
        forcedFlipped = flipped
        isFlipped = flipped
    }

    fun processFrame(frame: RgbFrame, bounds: BoardBounds): TrackerEvent {
        val current = extractSignatures(frame, bounds)

        // Frame stability check (debounce drag/animation frames using max per-square motion)
        val prev = previousFrame
        previousFrame = current
        if (prev != null) {
            val frameMotion = maxSquareDiff(prev, current)
            if (frameMotion > 11f) {
                stableCount = 1
                return TrackerEvent.NoChange
            }
            stableCount++
        } else {
            stableCount = 1
        }

        // Check if board shows the standard starting position (initial activation + new game reset)
        val startCheck = detectStartingPosition(current)
        if (startCheck != null) {
            val resolvedFlip = forcedFlipped ?: startCheck
            val activeGame = game
            val alreadyAtStart = activeGame != null &&
                activeGame.fullMoveNumber == 1 &&
                activeGame.sideToMove == PieceColor.WHITE &&
                isFlipped == resolvedFlip
            if (!alreadyAtStart) {
                val newGame = ChessGame.standardStart()
                game = newGame
                isFlipped = resolvedFlip
                baseline = current
                return TrackerEvent.GameStarted(newGame, isFlipped)
            }
        }

        val currentGame = game ?: return TrackerEvent.WaitingForStart
        val base = baseline ?: return TrackerEvent.WaitingForStart

        // Require 2 consecutive stable frames before committing a move
        if (stableCount < 2) return TrackerEvent.NoChange

        // Keep orientation in sync if user explicitly forced White or Black
        forcedFlipped?.let { isFlipped = it }

        val deltas = FloatArray(64) { i -> current[i].diffFrom(base[i]) }
        val maxDelta = deltas.maxOrNull() ?: 0f
        if (maxDelta < MOVE_DELTA_THRESHOLD) {
            return TrackerEvent.NoChange
        }

        // 1-ply legal move match (includes normal moves, captures, castling, en passant)
        val best1Ply = findBestLegalMove(currentGame, base, current, deltas)
        if (best1Ply != null) {
            val nextGame = currentGame.applyMove(best1Ply)
            game = nextGame
            baseline = current
            return TrackerEvent.MoveDetected(nextGame, best1Ply, isFlipped)
        }

        // 2-ply catch-up (e.g. fast premove or rapid response between scans)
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
     * Uses core 2x2 luminance + max luminance so White pieces on light squares are NEVER misclassified
     * as dark due to their black outline.
     */
    internal fun detectStartingPosition(sigs: Array<SquareSignature>): Boolean? {
        val occThreshold = computeDynamicOccupancyThreshold(sigs)
        var filledMatch = 0
        var emptyMatch = 0
        var topScore = 0f
        var topCount = 0
        var bottomScore = 0f
        var bottomCount = 0

        for (r in 0..7) {
            for (c in 0..7) {
                val sig = sigs[r * 8 + c]
                val isOccupied = sig.occupancy >= occThreshold && !sig.isLikelyEmptyWithDot()
                if (r <= 1 || r >= 6) {
                    if (isOccupied) {
                        filledMatch++
                        // Blend core interior brightness & peak brightness to separate White vs Black pieces
                        val whiteness = sig.coreLuma * 0.65f + sig.maxLuma * 0.35f
                        if (r <= 1) {
                            topScore += whiteness
                            topCount++
                        } else {
                            bottomScore += whiteness
                            bottomCount++
                        }
                    }
                } else {
                    if (!isOccupied) emptyMatch++
                }
            }
        }

        if (filledMatch < 28 || emptyMatch < 28 || topCount == 0 || bottomCount == 0) {
            return null
        }

        forcedFlipped?.let { return it }

        val topAvg = topScore / topCount
        val bottomAvg = bottomScore / bottomCount
        // White pieces are significantly brighter than Black pieces.
        // If bottomAvg < topAvg -> Black is at the bottom -> flipped = true.
        return bottomAvg < topAvg
    }

    private fun findBestLegalMove(
        currentGame: ChessGame,
        baseSigs: Array<SquareSignature>,
        currentSigs: Array<SquareSignature>,
        deltas: FloatArray
    ): ChessMove? {
        val legalMoves = currentGame.generateLegalMoves()
        if (legalMoves.isEmpty()) return null

        val occThreshold = computeDynamicOccupancyThreshold(currentSigs)
        var bestMove: ChessMove? = null
        var bestScore = Float.NEGATIVE_INFINITY
        var secondBestScore = Float.NEGATIVE_INFINITY

        val filteredMoves = legalMoves.filter { it.promotion == null || it.promotion == PieceType.QUEEN }

        // Median delta across all 64 squares is immune to 2-4 yellow highlights or legal-move dots
        val sortedDeltas = deltas.copyOf().also { it.sort() }
        val medianNoise = sortedDeltas[32]

        for (move in filteredMoves) {
            val affected = currentGame.affectedSquares(move)
            val affectedVisualIdx = affected.map { logicalToVisualIndex(it) }

            var affectedDeltaSum = 0f
            for (vi in affectedVisualIdx) {
                affectedDeltaSum += deltas[vi]
            }
            val meanAffected = affectedDeltaSum / affectedVisualIdx.size

            val fromVi = logicalToVisualIndex(move.from)
            val toVi = logicalToVisualIndex(move.to)
            val fromSig = currentSigs[fromVi]
            val toSig = currentSigs[toVi]
            val baseToSig = baseSigs[toVi]

            val fromIsNowEmpty = fromSig.occupancy < occThreshold || fromSig.isLikelyEmptyWithDot()
            val toIsNowOccupied = toSig.occupancy >= occThreshold * 0.78f && !toSig.isLikelyEmptyWithDot()

            val isCapture = currentGame.getPiece(move.to) != null
            val captureBonus = if (isCapture) {
                val coreShift = abs(toSig.coreLuma - baseToSig.coreLuma)
                val maxShift = abs(toSig.maxLuma - baseToSig.maxLuma)
                val minShift = abs(toSig.minLuma - baseToSig.minLuma)
                val changedStrong = maxOf(coreShift, maxShift, minShift) > 22f || deltas[toVi] > 16f
                if (changedStrong) 18f else -10f
            } else {
                0f
            }

            // Quiet moves need the destination to newly become occupied; captures need color/shape change
            val fromScore = if (fromIsNowEmpty) 16f else -22f
            val toScore = if (toIsNowOccupied) {
                if (isCapture) 8f else 14f
            } else {
                -18f
            }

            // Small bonus when castling moves both king and rook cleanly
            val castlingBonus = if (move.isCastling && affectedVisualIdx.all { deltas[it] > 12f }) 12f else 0f

            // Require actual visual motion on BOTH source and destination
            val minEndpointDelta = minOf(deltas[fromVi], deltas[toVi])
            val motionBonus = if (minEndpointDelta > 10f) 6f else -16f

            val score = (meanAffected - medianNoise * 1.8f) + fromScore + toScore + captureBonus + castlingBonus + motionBonus
            if (score > bestScore) {
                secondBestScore = bestScore
                bestScore = score
                bestMove = move
            } else if (score > secondBestScore) {
                secondBestScore = score
            }
        }

        if (bestMove != null && bestScore > 22f && (bestScore - secondBestScore) > 2.0f) {
            return bestMove
        }
        return null
    }

    private fun findBestTwoPlySequence(
        currentGame: ChessGame,
        currentSigs: Array<SquareSignature>,
        deltas: FloatArray
    ): Pair<ChessMove, ChessMove>? {
        val changedCount = deltas.count { it > MOVE_DELTA_THRESHOLD * 0.85f }
        if (changedCount < 3 || changedCount > 9) return null

        val occThreshold = computeDynamicOccupancyThreshold(currentSigs)
        val firstMoves = currentGame.generateLegalMoves()
            .filter { it.promotion == null || it.promotion == PieceType.QUEEN }
            .filter { deltas[logicalToVisualIndex(it.from)] > MOVE_DELTA_THRESHOLD * 0.55f }

        var bestPair: Pair<ChessMove, ChessMove>? = null
        var bestScore = Float.NEGATIVE_INFINITY

        val sortedDeltas = deltas.copyOf().also { it.sort() }
        val medianNoise = sortedDeltas[32]

        for (m1 in firstMoves) {
            val g1 = currentGame.applyMove(m1)
            val secondMoves = g1.generateLegalMoves()
                .filter { it.promotion == null || it.promotion == PieceType.QUEEN }
                .filter { deltas[logicalToVisualIndex(it.from)] > MOVE_DELTA_THRESHOLD * 0.55f }

            val aff1 = currentGame.affectedSquares(m1)
            for (m2 in secondMoves) {
                val affAll = (aff1 + g1.affectedSquares(m2)).map { logicalToVisualIndex(it) }.toSet()
                var affSum = 0f
                for (vi in affAll) affSum += deltas[vi]
                val meanAff = affSum / affAll.size

                val g2 = g1.applyMove(m2)
                var occMatch = 0
                for (r in 0..7) {
                    for (c in 0..7) {
                        val expectedOcc = g2.getPiece(r, c) != null
                        val sig = currentSigs[logicalToVisualIndex(Square(r, c))]
                        val actualOcc = sig.occupancy >= occThreshold && !sig.isLikelyEmptyWithDot()
                        if (expectedOcc == actualOcc) occMatch++
                    }
                }
                val score = (meanAff - medianNoise * 1.8f) + (occMatch - 56) * 3.5f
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

            // Sample background color from top-left corner of cell (clear of pieces & center dots)
            val bx = (x0 + cell * 0.13f).toInt().coerceIn(0, frame.width - 1)
            val by = (y0 + cell * 0.13f).toInt().coerceIn(0, frame.height - 1)
            val bgR = frame.r(bx, by).toFloat()
            val bgG = frame.g(bx, by).toFloat()
            val bgB = frame.b(bx, by).toFloat()
            val bgLuma = bgR * 0.299f + bgG * 0.587f + bgB * 0.114f

            val patch = FloatArray(16)
            val dists = FloatArray(16)
            var occupiedPixels = 0
            var coreSum = 0f
            var maxLuma = 0f
            var minLuma = 255f

            for (py in 0..3) {
                val fy = (y0 + cell * (0.24f + py * 0.17f)).toInt().coerceIn(0, frame.height - 1)
                for (px in 0..3) {
                    val fx = (x0 + cell * (0.24f + px * 0.17f)).toInt().coerceIn(0, frame.width - 1)
                    val r = frame.r(fx, fy).toFloat()
                    val g = frame.g(fx, fy).toFloat()
                    val b = frame.b(fx, fy).toFloat()
                    val luma = r * 0.299f + g * 0.587f + b * 0.114f
                    val idx16 = py * 4 + px
                    patch[idx16] = luma

                    if (luma > maxLuma) maxLuma = luma
                    if (luma < minLuma) minLuma = luma
                    if (py in 1..2 && px in 1..2) {
                        coreSum += luma
                    }

                    val dist = RgbFrame.colorDist(r, g, b, bgR, bgG, bgB)
                    dists[idx16] = dist
                    if (dist > 18f) {
                        occupiedPixels++
                    }
                }
            }

            dists.sort()
            val occupancy = (dists[12] + dists[13] + dists[14] + dists[15]) / 4f
            val coreLuma = coreSum / 4f

            SquareSignature(
                bgR = bgR,
                bgG = bgG,
                bgB = bgB,
                bgLuma = bgLuma,
                occupancy = occupancy,
                occupiedPixels = occupiedPixels,
                coreLuma = coreLuma,
                maxLuma = maxLuma,
                minLuma = minLuma,
                patch = patch
            )
        }
    }

    private fun computeDynamicOccupancyThreshold(sigs: Array<SquareSignature>): Float {
        val sorted = sigs.map { it.occupancy }.sorted()
        val low = sorted[10]
        val high = sorted[48].coerceAtMost(45f)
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
        private const val MOVE_DELTA_THRESHOLD = 13f
    }
}
