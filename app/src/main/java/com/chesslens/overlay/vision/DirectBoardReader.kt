package com.chesslens.overlay.vision

import com.chesslens.overlay.chess.Piece
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

data class VisualBoardRead(
    val visualPieces: Array<Piece?>,     // length 64, row-major visual coordinates (vr*8 + vc)
    val bgColors: Array<IntArray>,       // length 64, [r, g, b] background medoid per cell
    val pieceCount: Int
)

/**
 * Directly recognizes all 64 squares (Empty + White/Black P, N, B, R, Q, K) from a single
 * chessboard frame using perimeter-medoid background estimation, chroma-key overlay filtering,
 * border-seeded flood-fill silhouette extraction, and 20x20 soft template matching.
 *
 * Also auto-calibrates live templates whenever a 32-piece starting position is observed so custom
 * piece sets (Lichess, Chess.com themes) adapt automatically.
 */
class DirectBoardReader {

    private val activeTemplates: MutableMap<PieceType, FloatArray> = mutableMapOf(
        PieceType.PAWN to decodeTemplate(TMPL_P),
        PieceType.ROOK to decodeTemplate(TMPL_R),
        PieceType.KNIGHT to decodeTemplate(TMPL_N),
        PieceType.BISHOP to decodeTemplate(TMPL_B),
        PieceType.QUEEN to decodeTemplate(TMPL_Q),
        PieceType.KING to decodeTemplate(TMPL_K)
    )

    private var calibratedFromLiveStart = false

    fun resetCalibration() {
        calibratedFromLiveStart = false
        activeTemplates[PieceType.PAWN] = decodeTemplate(TMPL_P)
        activeTemplates[PieceType.ROOK] = decodeTemplate(TMPL_R)
        activeTemplates[PieceType.KNIGHT] = decodeTemplate(TMPL_N)
        activeTemplates[PieceType.BISHOP] = decodeTemplate(TMPL_B)
        activeTemplates[PieceType.QUEEN] = decodeTemplate(TMPL_Q)
        activeTemplates[PieceType.KING] = decodeTemplate(TMPL_K)
    }

    fun readVisualBoard(frame: RgbFrame, bounds: BoardBounds): VisualBoardRead {
        val masks = arrayOfNulls<BooleanArray>(64)
        val colors = arrayOfNulls<PieceColor>(64)
        val bgs = Array(64) { IntArray(3) }

        var occupiedCount = 0
        for (vr in 0..7) {
            for (vc in 0..7) {
                val idx = vr * 8 + vc
                val cellExtract = extractCell(frame, bounds, vr, vc)
                bgs[idx] = cellExtract.bg
                if (cellExtract.color != null && cellExtract.mask != null) {
                    colors[idx] = cellExtract.color
                    masks[idx] = cellExtract.mask
                    occupiedCount++
                }
            }
        }

        // Auto-calibrate templates if this frame is a clean 32-piece starting position
        if (!calibratedFromLiveStart && occupiedCount == 32 && isVisualStartOccupancy(colors)) {
            calibrateFromStartingMasks(masks)
            calibratedFromLiveStart = true
        }

        // Score every occupied square against all 6 piece templates
        val allScores = arrayOfNulls<Map<PieceType, Float>>(64)
        val pieces = arrayOfNulls<Piece>(64)

        for (idx in 0 until 64) {
            val color = colors[idx] ?: continue
            val mask = masks[idx] ?: continue
            val vr = idx / 8

            val scoreMap = HashMap<PieceType, Float>(6)
            var bestType = PieceType.PAWN
            var bestScore = Float.NEGATIVE_INFINITY

            for ((type, tmpl) in activeTemplates) {
                // Pawns can never stand on visual top/bottom back ranks (Rank 1 or Rank 8)
                if (type == PieceType.PAWN && (vr == 0 || vr == 7)) {
                    scoreMap[type] = -1f
                    continue
                }
                val sim = cosineSimilarity(mask, tmpl)
                scoreMap[type] = sim
                if (sim > bestScore) {
                    bestScore = sim
                    bestType = type
                }
            }
            allScores[idx] = scoreMap
            pieces[idx] = Piece(color, bestType)
        }

        // Enforce exact 1 King for White and 1 King for Black
        enforceUniqueKing(pieces, allScores, PieceColor.WHITE)
        enforceUniqueKing(pieces, allScores, PieceColor.BLACK)

        return VisualBoardRead(
            visualPieces = pieces,
            bgColors = bgs,
            pieceCount = occupiedCount
        )
    }

    private fun enforceUniqueKing(
        pieces: Array<Piece?>,
        allScores: Array<Map<PieceType, Float>?>,
        targetColor: PieceColor
    ) {
        val colorIndices = (0 until 64).filter { pieces[it]?.color == targetColor }
        if (colorIndices.isEmpty()) return

        val kingCandidates = colorIndices.filter { pieces[it]?.type == PieceType.KING }
        if (kingCandidates.size > 1) {
            val trueKingIdx = kingCandidates.maxByOrNull { idx ->
                val sc = allScores[idx]!!
                val kScore = sc[PieceType.KING] ?: 0f
                val qScore = sc[PieceType.QUEEN] ?: 0f
                kScore - qScore * 0.35f
            }!!
            for (idx in kingCandidates) {
                if (idx != trueKingIdx) {
                    val sc = allScores[idx]!!
                    val fallbackType = sc.entries
                        .filter { it.key != PieceType.KING && it.value >= 0f }
                        .maxByOrNull { it.value }?.key ?: PieceType.QUEEN
                    pieces[idx] = Piece(targetColor, fallbackType)
                }
            }
        } else if (kingCandidates.isEmpty()) {
            // Promote the strongest King candidate if every real chess board must have a King
            val bestKingIdx = colorIndices.maxByOrNull { idx ->
                allScores[idx]?.get(PieceType.KING) ?: -1f
            } ?: return
            val kSc = allScores[bestKingIdx]?.get(PieceType.KING) ?: 0f
            if (kSc >= 0.70f) {
                pieces[bestKingIdx] = Piece(targetColor, PieceType.KING)
            }
        }
    }

    private fun isVisualStartOccupancy(colors: Array<PieceColor?>): Boolean {
        for (vr in 0..7) {
            for (vc in 0..7) {
                val c = colors[vr * 8 + vc]
                if (vr <= 1 || vr >= 6) {
                    if (c == null) return false
                } else {
                    if (c != null) return false
                }
            }
        }
        val topColor = colors[0] ?: return false
        val botColor = colors[56] ?: return false
        if (topColor == botColor) return false
        for (vr in 0..1) for (vc in 0..7) if (colors[vr * 8 + vc] != topColor) return false
        for (vr in 6..7) for (vc in 0..7) if (colors[vr * 8 + vc] != botColor) return false
        return true
    }

    private fun calibrateFromStartingMasks(masks: Array<BooleanArray?>) {
        fun blendInto(type: PieceType, squares: List<Int>, symmetrize: Boolean) {
            val valid = squares.mapNotNull { masks[it] }
            if (valid.isEmpty()) return
            val prior = activeTemplates[type] ?: return
            val blended = FloatArray(GRID_N * GRID_N)
            for (i in blended.indices) {
                var sum = 0f
                for (m in valid) if (m[i]) sum += 1f
                val liveAvg = sum / valid.size
                // 75% live theme + 25% canonical prior
                blended[i] = liveAvg * 0.75f + prior[i] * 0.25f
            }
            if (symmetrize) {
                for (y in 0 until GRID_N) {
                    for (x in 0 until GRID_N / 2) {
                        val a = y * GRID_N + x
                        val b = y * GRID_N + (GRID_N - 1 - x)
                        val avg = (blended[a] + blended[b]) * 0.5f
                        blended[a] = avg
                        blended[b] = avg
                    }
                }
            }
            activeTemplates[type] = blended
        }

        val pawnSquares = (8..15).toList() + (48..55).toList()
        blendInto(PieceType.PAWN, pawnSquares, symmetrize = true)
        blendInto(PieceType.ROOK, listOf(0, 7, 56, 63), symmetrize = true)
        blendInto(PieceType.KNIGHT, listOf(1, 6, 57, 62), symmetrize = false)
        blendInto(PieceType.BISHOP, listOf(2, 5, 58, 61), symmetrize = true)

        // Distinguish col 3 vs col 4 for Queen vs King using canonical Q/K prior
        val col3Masks = listOfNotNull(masks[3], masks[59])
        val col4Masks = listOfNotNull(masks[4], masks[60])
        if (col3Masks.size == 2 && col4Masks.size == 2) {
            val qTmpl = activeTemplates[PieceType.QUEEN]!!
            val kTmpl = activeTemplates[PieceType.KING]!!
            val col3AsQ = col3Masks.sumOf { cosineSimilarity(it, qTmpl).toDouble() } +
                col4Masks.sumOf { cosineSimilarity(it, kTmpl).toDouble() }
            val col4AsQ = col4Masks.sumOf { cosineSimilarity(it, qTmpl).toDouble() } +
                col3Masks.sumOf { cosineSimilarity(it, kTmpl).toDouble() }
            if (col3AsQ >= col4AsQ) {
                blendInto(PieceType.QUEEN, listOf(3, 59), symmetrize = true)
                blendInto(PieceType.KING, listOf(4, 60), symmetrize = true)
            } else {
                blendInto(PieceType.QUEEN, listOf(4, 60), symmetrize = true)
                blendInto(PieceType.KING, listOf(3, 59), symmetrize = true)
            }
        }
    }

    private data class CellExtract(
        val color: PieceColor?,
        val mask: BooleanArray?,
        val bg: IntArray
    )

    private fun extractCell(frame: RgbFrame, bounds: BoardBounds, vr: Int, vc: Int): CellExtract {
        val cell = bounds.cellSize
        val x0 = bounds.left + vc * cell
        val y0 = bounds.top + vr * cell
        val w = frame.width
        val h = frame.height

        // 1. Sample 7 margin points around perimeter & pick medoid background RGB
        val sampleCoords = arrayOf(
            floatArrayOf(0.12f, 0.12f),
            floatArrayOf(0.88f, 0.12f),
            floatArrayOf(0.12f, 0.88f),
            floatArrayOf(0.88f, 0.88f),
            floatArrayOf(0.50f, 0.06f),
            floatArrayOf(0.06f, 0.50f),
            floatArrayOf(0.94f, 0.50f)
        )
        val samples = ArrayList<IntArray>(7)
        for (pt in sampleCoords) {
            val sx = (x0 + cell * pt[0]).toInt().coerceIn(0, w - 1)
            val sy = (y0 + cell * pt[1]).toInt().coerceIn(0, h - 1)
            val r = frame.r(sx, sy)
            val g = frame.g(sx, sy)
            val b = frame.b(sx, sy)
            if (!isOverlayChromaPixel(r, g, b)) {
                samples.add(intArrayOf(r, g, b))
            }
        }
        if (samples.isEmpty()) {
            val sx = (x0 + cell * 0.88f).toInt().coerceIn(0, w - 1)
            val sy = (y0 + cell * 0.12f).toInt().coerceIn(0, h - 1)
            samples.add(intArrayOf(frame.r(sx, sy), frame.g(sx, sy), frame.b(sx, sy)))
        }

        var bg = samples[0]
        var bestMedoidSum = Int.MAX_VALUE
        val kNeighbors = minOf(4, samples.size)
        for (s in samples) {
            val dists = IntArray(samples.size) { j -> maxChannelDiff(s, samples[j]) }
            dists.sort()
            var sum = 0
            for (k in 0 until kNeighbors) sum += dists[k]
            if (sum < bestMedoidSum) {
                bestMedoidSum = sum
                bg = s
            }
        }

        // 2. Sample 20x20 grid (6%..94% of cell)
        val total = GRID_N * GRID_N
        val fg = BooleanArray(total)
        val overlayPx = BooleanArray(total)
        val lumas = FloatArray(total)

        for (gy in 0 until GRID_N) {
            val fy = (y0 + cell * (0.06f + gy * 0.88f / (GRID_N - 1))).toInt().coerceIn(0, h - 1)
            for (gx in 0 until GRID_N) {
                val fx = (x0 + cell * (0.06f + gx * 0.88f / (GRID_N - 1))).toInt().coerceIn(0, w - 1)
                val r = frame.r(fx, fy)
                val g = frame.g(fx, fy)
                val b = frame.b(fx, fy)
                val idx = gy * GRID_N + gx
                lumas[idx] = 0.299f * r + 0.587f * g + 0.114f * b

                if (isOverlayChromaPixel(r, g, b)) {
                    overlayPx[idx] = true
                } else {
                    val maxDiff = max(abs(r - bg[0]), max(abs(g - bg[1]), abs(b - bg[2])))
                    if (maxDiff > 22) {
                        fg[idx] = true
                    }
                }
            }
        }

        // Mask out top-left rank numbers and bottom-right file letters
        for (gy in 0 until 5) {
            for (gx in 0 until 4) {
                fg[gy * GRID_N + gx] = false
            }
        }
        for (gy in (GRID_N - 5) until GRID_N) {
            for (gx in (GRID_N - 4) until GRID_N) {
                fg[gy * GRID_N + gx] = false
            }
        }

        // 3. Border-seeded BFS flood-fill so enclosed White piece interiors become solid True
        val outside = BooleanArray(total)
        val queue = IntArray(total)
        var qHead = 0
        var qTail = 0

        fun trySeed(gy: Int, gx: Int) {
            val idx = gy * GRID_N + gx
            if (!fg[idx] && !outside[idx]) {
                outside[idx] = true
                queue[qTail++] = idx
            }
        }

        for (i in 0 until GRID_N) {
            trySeed(0, i)
            trySeed(i, 0)
            trySeed(i, GRID_N - 1)
        }
        trySeed(GRID_N - 1, 0)
        trySeed(GRID_N - 1, 1)
        trySeed(GRID_N - 1, GRID_N - 2)
        trySeed(GRID_N - 1, GRID_N - 1)

        while (qHead < qTail) {
            val cur = queue[qHead++]
            val cy = cur / GRID_N
            val cx = cur % GRID_N
            if (cy > 0) {
                val n = cur - GRID_N
                if (!outside[n] && !fg[n]) { outside[n] = true; queue[qTail++] = n }
            }
            if (cy < GRID_N - 1) {
                val n = cur + GRID_N
                if (!outside[n] && !fg[n]) { outside[n] = true; queue[qTail++] = n }
            }
            if (cx > 0) {
                val n = cur - 1
                if (!outside[n] && !fg[n]) { outside[n] = true; queue[qTail++] = n }
            }
            if (cx < GRID_N - 1) {
                val n = cur + 1
                if (!outside[n] && !fg[n]) { outside[n] = true; queue[qTail++] = n }
            }
        }

        val solid = BooleanArray(total) { !outside[it] }

        // Keep main connected component touching the central body zone (drops stray edge/arrow artifacts)
        val cleaned = keepMainCenterComponent(solid)

        var area = 0
        var baseArea = 0
        for (gy in 0 until GRID_N) {
            for (gx in 0 until GRID_N) {
                if (cleaned[gy * GRID_N + gx]) {
                    area++
                    if (gy >= 15 && gx in 3..(GRID_N - 4)) {
                        baseArea++
                    }
                }
            }
        }

        // Reject empty squares and small centered legal-move dots (which have baseArea == 0)
        if (area < 45 || baseArea < 11) {
            return CellExtract(null, null, bg)
        }

        // 4. Determine White vs Black from eroded interior pixels
        val interior = FloatArray(area)
        var intCount = 0
        for (gy in 1 until GRID_N - 1) {
            for (gx in 1 until GRID_N - 1) {
                val idx = gy * GRID_N + gx
                if (!overlayPx[idx] &&
                    cleaned[idx] &&
                    cleaned[idx - GRID_N] &&
                    cleaned[idx + GRID_N] &&
                    cleaned[idx - 1] &&
                    cleaned[idx + 1]
                ) {
                    interior[intCount++] = lumas[idx]
                }
            }
        }
        if (intCount < 6) {
            intCount = 0
            for (idx in 0 until total) {
                if (cleaned[idx] && !overlayPx[idx]) {
                    interior[intCount++] = lumas[idx]
                }
            }
        }
        if (intCount == 0) return CellExtract(null, null, bg)

        interior.sort(0, intCount)
        val p65 = interior[(intCount * 0.65f).toInt().coerceIn(0, intCount - 1)]
        val pieceColor = if (p65 > 155f) PieceColor.WHITE else PieceColor.BLACK

        return CellExtract(pieceColor, cleaned, bg)
    }

    private fun keepMainCenterComponent(solid: BooleanArray): BooleanArray {
        val total = GRID_N * GRID_N
        val visited = BooleanArray(total)
        val compBuf = IntArray(total)
        var bestComp: IntArray? = null
        var bestSize = 0

        for (start in 0 until total) {
            if (!solid[start] || visited[start]) continue
            var head = 0
            var tail = 0
            visited[start] = true
            compBuf[tail++] = start
            var touchesCenter = false

            while (head < tail) {
                val cur = compBuf[head++]
                val cy = cur / GRID_N
                val cx = cur % GRID_N
                if (cy in 5..17 && cx in 5..14) touchesCenter = true

                if (cy > 0) {
                    val n = cur - GRID_N
                    if (solid[n] && !visited[n]) { visited[n] = true; compBuf[tail++] = n }
                }
                if (cy < GRID_N - 1) {
                    val n = cur + GRID_N
                    if (solid[n] && !visited[n]) { visited[n] = true; compBuf[tail++] = n }
                }
                if (cx > 0) {
                    val n = cur - 1
                    if (solid[n] && !visited[n]) { visited[n] = true; compBuf[tail++] = n }
                }
                if (cx < GRID_N - 1) {
                    val n = cur + 1
                    if (solid[n] && !visited[n]) { visited[n] = true; compBuf[tail++] = n }
                }
            }

            if (touchesCenter && tail > bestSize) {
                bestSize = tail
                bestComp = compBuf.copyOf(tail)
            }
        }

        val out = BooleanArray(total)
        if (bestComp != null) {
            for (idx in bestComp) out[idx] = true
        }
        return out
    }

    private fun cosineSimilarity(mask: BooleanArray, tmpl: FloatArray): Float {
        var dot = 0f
        var normM = 0f
        var normT = 0f
        for (i in tmpl.indices) {
            val t = tmpl[i]
            normT += t * t
            if (mask[i]) {
                dot += t
                normM += 1f
            }
        }
        val denom = sqrt(normM * normT)
        return if (denom > 1e-5f) dot / denom else 0f
    }

    companion object {
        private const val GRID_N = 20

        /**
         * Identifies high-chroma pixels drawn by ArrowOverlayView (emerald, cyan, violet,
         * royal-indigo badge/outline, ice-cyan badge text) so they never pollute piece recognition.
         */
        fun isOverlayChromaPixel(r: Int, g: Int, b: Int): Boolean {
            // Neon emerald green arrow (#00E87E)
            if (g - r >= 65 && g > 140) return true
            // Electric cyan-blue arrow (#00B0FF)
            if (b - r >= 60 && b > 140) return true
            // Deep royal-indigo badge/outline (#1C1076) or neon violet arrow (#D228FF)
            if (b - g >= 48 && b > 75) return true
            // Crisp ice-cyan badge text (#AFF8FF)
            if (b - r >= 48 && g - r >= 42 && b > 170) return true
            return false
        }

        internal fun maxChannelDiff(a: IntArray, b: IntArray): Int {
            return max(abs(a[0] - b[0]), max(abs(a[1] - b[1]), abs(a[2] - b[2])))
        }

        private fun decodeTemplate(s: String): FloatArray {
            return FloatArray(GRID_N * GRID_N) { i ->
                val ch = s.getOrElse(i) { '0' }
                (ch - '0').coerceIn(0, 9) / 9f
            }
        }

        // Symmetrized, calibrated 20x20 piece templates (0..9 quantized density)
        private const val TMPL_P =
            "00000000000000000000000000000000000000000000000000000000000000000000000000000000" +
            "00000002899820000000000000088998800000000000001999999100000000000009999990000000" +
            "00000009999990000000000000299999920000000000006899998600000000000029999992000000" +
            "00000004999940000000000000099999900000000000009999999900000000000999999999900000" +
            "00008999999999980000000099999999999900000000999999999999000000000000000000000000"

        private const val TMPL_R =
            "00000000000000000000000000000000000000000000000000000000000000004994988949940000" +
            "00006998999989960000000049999999999400000000089999999980000000000999999999900000" +
            "00000299999999200000000000999999990000000000008889988800000000111498899889411100" +
            "00000499999999400000000006999999996000000000089999999980000000009999999999990000" +
            "00029999999999992000000278889999888720000002999999999999200000000000000000000000"

        private const val TMPL_N =
            "00000000000000000000000000094000000000000000000992200000000000000099979940000000" +
            "00000999999999000000000007999999999000000000999999999975000000009999999999990000" +
            "00099999999999990000007999999999999950000099999999999999500000599955999999995000" +
            "00202229999999990000000000999999999900000000009999999999000000004999999999990000" +
            "00009999999999990000000099999999999900000000999999999999000000000000000000000000"

        private const val TMPL_B =
            "00000000011000000000000000006996000000000000000099990000000000000001699610000000" +
            "00000004699640000000000000489999840000000000029999999920000000000999999999900000" +
            "00001999999999910000000019999999999100000000299999999992000000002999999999920000" +
            "00000899999999800000000008999999998000000000049999999940000000019899999999891000" +
            "00048999999999984000000489999999999840000004999999999999400000000000000000000000"

        private const val TMPL_Q =
            "00000000000000000000000000496006940000000000029990099920000000000469966996400000" +
            "00000299966999200000009994996446994999000999999996699999999009999999999999999990" +
            "00999999999999999900000999999999999990000002999999999999200000009999999999990000" +
            "00009999999999990000000009999999999000000000099999999990000000009999999999990000" +
            "00029999999999992000000099999999999900000000999999999999000000000000000000000000"

        private const val TMPL_K =
            "00000000000000000000000000006996000000000000000999999000000000000009999990000000" +
            "00000009999990000000000099999999999900000069999999999999960001999999999999999910" +
            "06999999999999999960069999999999999999600499999999999999994000999999999999999900" +
            "00499999999999999400000199999999999910000000499999999994000000009999999999990000" +
            "00009999999999990000000299999999999920000000999999999999000000000000000000000000"
    }
}
