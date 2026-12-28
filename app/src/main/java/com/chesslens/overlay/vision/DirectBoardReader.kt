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
    val checkGlowSquares: BooleanArray,  // length 64, true if red King-in-check glow detected on cell
    val pieceCount: Int
)

/**
 * Directly recognizes all 64 squares (Empty + White/Black P, N, B, R, Q, K) from a single
 * chessboard frame using:
 * - Board-wide parity background reference + perimeter medoid (immune to capture rings & coord labels)
 * - King-in-check red radial glow stripping + check-square detection
 * - Chroma-key overlay filtering
 * - Border-seeded flood-fill silhouette extraction
 * - Hybrid 20x20 cell-aligned + 16x16 bbox-normalized template matching + bilateral Knight matching
 * - Live theme auto-calibration whenever a 32-piece starting position is seen.
 */
class DirectBoardReader {

    private val activeTemplates20: MutableMap<PieceType, FloatArray> = mutableMapOf(
        PieceType.PAWN to decodeTemplate(TMPL_P),
        PieceType.ROOK to decodeTemplate(TMPL_R),
        PieceType.KNIGHT to decodeTemplate(TMPL_N),
        PieceType.BISHOP to decodeTemplate(TMPL_B),
        PieceType.QUEEN to decodeTemplate(TMPL_Q),
        PieceType.KING to decodeTemplate(TMPL_K)
    )

    private val activeTemplates16: MutableMap<PieceType, FloatArray> = mutableMapOf()

    private var calibratedFromLiveStart = false

    init {
        rebuildNormalized16Templates()
    }

    fun resetCalibration() {
        calibratedFromLiveStart = false
        activeTemplates20[PieceType.PAWN] = decodeTemplate(TMPL_P)
        activeTemplates20[PieceType.ROOK] = decodeTemplate(TMPL_R)
        activeTemplates20[PieceType.KNIGHT] = decodeTemplate(TMPL_N)
        activeTemplates20[PieceType.BISHOP] = decodeTemplate(TMPL_B)
        activeTemplates20[PieceType.QUEEN] = decodeTemplate(TMPL_Q)
        activeTemplates20[PieceType.KING] = decodeTemplate(TMPL_K)
        rebuildNormalized16Templates()
    }

    private fun rebuildNormalized16Templates() {
        for ((type, t20) in activeTemplates20) {
            activeTemplates16[type] = normalizeFloatTemplateTo16(t20)
        }
    }

    fun readVisualBoard(frame: RgbFrame, bounds: BoardBounds): VisualBoardRead {
        // Pass 1: Estimate perimeter medoid background for all 64 cells + global even/odd square colors
        val rawBgs = Array(64) { idx -> sampleCellMedoidBg(frame, bounds, idx / 8, idx % 8) }
        val (medEven, medOdd) = computeParityMedians(rawBgs)

        val masks20 = arrayOfNulls<BooleanArray>(64)
        val masks16 = arrayOfNulls<BooleanArray>(64)
        val colors = arrayOfNulls<PieceColor>(64)
        val checkGlows = BooleanArray(64)

        var occupiedCount = 0
        for (vr in 0..7) {
            for (vc in 0..7) {
                val idx = vr * 8 + vc
                val parityBg = if ((vr + vc) % 2 == 0) medEven else medOdd
                val cellExtract = extractCell(frame, bounds, vr, vc, rawBgs[idx], parityBg)
                checkGlows[idx] = cellExtract.hasRedCheckGlow
                if (cellExtract.color != null && cellExtract.mask20 != null && cellExtract.mask16 != null) {
                    colors[idx] = cellExtract.color
                    masks20[idx] = cellExtract.mask20
                    masks16[idx] = cellExtract.mask16
                    occupiedCount++
                }
            }
        }

        // Auto-calibrate templates if this frame is a clean 32-piece starting position
        if (!calibratedFromLiveStart && occupiedCount == 32 && isVisualStartOccupancy(colors)) {
            calibrateFromStartingMasks(masks20)
            calibratedFromLiveStart = true
        }

        // Score every occupied square against all 6 piece templates (72% cell-20x20 + 28% bbox-16x16)
        val allScores = arrayOfNulls<Map<PieceType, Float>>(64)
        val pieces = arrayOfNulls<Piece>(64)

        for (idx in 0 until 64) {
            val color = colors[idx] ?: continue
            val m20 = masks20[idx] ?: continue
            val m16 = masks16[idx] ?: continue
            val vr = idx / 8

            val scoreMap = HashMap<PieceType, Float>(6)
            var bestType = PieceType.PAWN
            var bestScore = Float.NEGATIVE_INFINITY

            for (type in PieceType.entries) {
                if (type == PieceType.PAWN && (vr == 0 || vr == 7)) {
                    scoreMap[type] = -1f
                    continue
                }
                val t20 = activeTemplates20[type]!!
                val t16 = activeTemplates16[type]!!

                val sim20 = if (type == PieceType.KNIGHT) {
                    max(cosineSimilarity(m20, t20), cosineSimilarityFlippedH(m20, GRID_N, t20))
                } else {
                    cosineSimilarity(m20, t20)
                }

                val sim16 = if (type == PieceType.KNIGHT) {
                    max(cosineSimilarity(m16, t16), cosineSimilarityFlippedH(m16, NORM_M, t16))
                } else {
                    cosineSimilarity(m16, t16)
                }

                // Slight bonus if red check glow is on this cell -> strongly favors KING
                val checkBonus = if (checkGlows[idx] && type == PieceType.KING) 0.08f else 0f
                val combined = sim20 * 0.74f + sim16 * 0.26f + checkBonus
                scoreMap[type] = combined
                if (combined > bestScore) {
                    bestScore = combined
                    bestType = type
                }
            }
            allScores[idx] = scoreMap
            pieces[idx] = Piece(color, bestType)
        }

        enforceUniqueKing(pieces, allScores, PieceColor.WHITE)
        enforceUniqueKing(pieces, allScores, PieceColor.BLACK)

        return VisualBoardRead(
            visualPieces = pieces,
            bgColors = rawBgs,
            checkGlowSquares = checkGlows,
            pieceCount = occupiedCount
        )
    }

    /**
     * Quick check used while arrows are displayed: counts how many squares currently contain
     * a real piece base (ignoring overlay pixels & small legal-move dots).
     */
    fun extractOccupancyMask(
        frame: RgbFrame,
        bounds: BoardBounds,
        overlaySquareMask: BooleanArray? = null
    ): BooleanArray {
        val rawBgs = Array(64) { idx -> sampleCellMedoidBg(frame, bounds, idx / 8, idx % 8) }
        val (medEven, medOdd) = computeParityMedians(rawBgs)
        val occupied = BooleanArray(64)
        for (vr in 0..7) {
            for (vc in 0..7) {
                val idx = vr * 8 + vc
                if (overlaySquareMask != null && overlaySquareMask[idx]) continue
                val parityBg = if ((vr + vc) % 2 == 0) medEven else medOdd
                val cellExtract = extractCell(frame, bounds, vr, vc, rawBgs[idx], parityBg)
                occupied[idx] = cellExtract.color != null
            }
        }
        return occupied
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
            val bestKingIdx = colorIndices.maxByOrNull { idx ->
                allScores[idx]?.get(PieceType.KING) ?: -1f
            } ?: return
            val kSc = allScores[bestKingIdx]?.get(PieceType.KING) ?: 0f
            if (kSc >= 0.68f) {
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
            val prior = activeTemplates20[type] ?: return
            val blended = FloatArray(GRID_N * GRID_N)
            for (i in blended.indices) {
                var sum = 0f
                for (m in valid) if (m[i]) sum += 1f
                val liveAvg = sum / valid.size
                blended[i] = liveAvg * 0.78f + prior[i] * 0.22f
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
            activeTemplates20[type] = blended
        }

        val pawnSquares = (8..15).toList() + (48..55).toList()
        blendInto(PieceType.PAWN, pawnSquares, symmetrize = true)
        blendInto(PieceType.ROOK, listOf(0, 7, 56, 63), symmetrize = true)
        blendInto(PieceType.KNIGHT, listOf(1, 6, 57, 62), symmetrize = false)
        blendInto(PieceType.BISHOP, listOf(2, 5, 58, 61), symmetrize = true)

        val col3Masks = listOfNotNull(masks[3], masks[59])
        val col4Masks = listOfNotNull(masks[4], masks[60])
        if (col3Masks.size == 2 && col4Masks.size == 2) {
            val qTmpl = activeTemplates20[PieceType.QUEEN]!!
            val kTmpl = activeTemplates20[PieceType.KING]!!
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
        rebuildNormalized16Templates()
    }

    private fun sampleCellMedoidBg(frame: RgbFrame, bounds: BoardBounds, vr: Int, vc: Int): IntArray {
        val cell = bounds.cellSize
        val x0 = bounds.left + vc * cell
        val y0 = bounds.top + vr * cell
        val w = frame.width
        val h = frame.height

        // Include outer corners (0.05) + inner margin (0.12) + edge midpoints so Chess.com capture rings never corrupt bg
        val sampleCoords = arrayOf(
            floatArrayOf(0.88f, 0.12f),
            floatArrayOf(0.12f, 0.88f),
            floatArrayOf(0.95f, 0.05f),
            floatArrayOf(0.05f, 0.95f),
            floatArrayOf(0.50f, 0.05f),
            floatArrayOf(0.05f, 0.50f),
            floatArrayOf(0.95f, 0.50f),
            floatArrayOf(0.12f, 0.12f),
            floatArrayOf(0.88f, 0.88f)
        )
        val samples = ArrayList<IntArray>(9)
        for (pt in sampleCoords) {
            val sx = (x0 + cell * pt[0]).toInt().coerceIn(0, w - 1)
            val sy = (y0 + cell * pt[1]).toInt().coerceIn(0, h - 1)
            val r = frame.r(sx, sy)
            val g = frame.g(sx, sy)
            val b = frame.b(sx, sy)
            if (!isOverlayChromaPixel(r, g, b) && !isCheckGlowPixel(r, g, b)) {
                samples.add(intArrayOf(r, g, b))
            }
        }
        if (samples.isEmpty()) {
            val sx = (x0 + cell * 0.88f).toInt().coerceIn(0, w - 1)
            val sy = (y0 + cell * 0.12f).toInt().coerceIn(0, h - 1)
            return intArrayOf(frame.r(sx, sy), frame.g(sx, sy), frame.b(sx, sy))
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
        return bg
    }

    private fun computeParityMedians(bgs: Array<IntArray>): Pair<IntArray, IntArray> {
        val eR = IntArray(32); val eG = IntArray(32); val eB = IntArray(32)
        val oR = IntArray(32); val oG = IntArray(32); val oB = IntArray(32)
        var ei = 0; var oi = 0
        for (vr in 0..7) {
            for (vc in 0..7) {
                val c = bgs[vr * 8 + vc]
                if ((vr + vc) % 2 == 0) {
                    eR[ei] = c[0]; eG[ei] = c[1]; eB[ei] = c[2]; ei++
                } else {
                    oR[oi] = c[0]; oG[oi] = c[1]; oB[oi] = c[2]; oi++
                }
            }
        }
        eR.sort(); eG.sort(); eB.sort()
        oR.sort(); oG.sort(); oB.sort()
        return intArrayOf(eR[16], eG[16], eB[16]) to intArrayOf(oR[16], oG[16], oB[16])
    }

    private data class CellExtract(
        val color: PieceColor?,
        val mask20: BooleanArray?,
        val mask16: BooleanArray?,
        val hasRedCheckGlow: Boolean
    )

    private fun extractCell(
        frame: RgbFrame,
        bounds: BoardBounds,
        vr: Int,
        vc: Int,
        cellBg: IntArray,
        parityBg: IntArray
    ): CellExtract {
        val cell = bounds.cellSize
        val x0 = bounds.left + vc * cell
        val y0 = bounds.top + vr * cell
        val w = frame.width
        val h = frame.height

        val total = GRID_N * GRID_N
        val fg = BooleanArray(total)
        val specialPx = BooleanArray(total)
        val lumas = FloatArray(total)
        var redGlowCount = 0

        for (gy in 0 until GRID_N) {
            val fy = (y0 + cell * (0.06f + gy * 0.88f / (GRID_N - 1))).toInt().coerceIn(0, h - 1)
            for (gx in 0 until GRID_N) {
                val fx = (x0 + cell * (0.06f + gx * 0.88f / (GRID_N - 1))).toInt().coerceIn(0, w - 1)
                val r = frame.r(fx, fy)
                val g = frame.g(fx, fy)
                val b = frame.b(fx, fy)
                val idx = gy * GRID_N + gx
                lumas[idx] = 0.299f * r + 0.587f * g + 0.114f * b

                if (isCheckGlowPixel(r, g, b)) {
                    redGlowCount++
                    specialPx[idx] = true
                } else if (isOverlayChromaPixel(r, g, b)) {
                    specialPx[idx] = true
                } else {
                    // Must differ from cell's own background AND (if cell had a capture ring) parity background
                    val diffCell = max(abs(r - cellBg[0]), max(abs(g - cellBg[1]), abs(b - cellBg[2])))
                    val diffParity = max(abs(r - parityBg[0]), max(abs(g - parityBg[1]), abs(b - parityBg[2])))
                    val isYellowHighlighted = maxChannelDiff(cellBg, parityBg) > 26
                    val effectiveDiff = if (isYellowHighlighted) diffCell else minOf(diffCell, max(diffCell, diffParity))
                    if (effectiveDiff > 22) {
                        fg[idx] = true
                    }
                }
            }
        }

        val hasCheckGlow = redGlowCount >= 18

        // Mask out top-left rank numbers and bottom-right file letters
        for (gy in 0 until 5) {
            for (gx in 0 until 4) fg[gy * GRID_N + gx] = false
        }
        for (gy in (GRID_N - 5) until GRID_N) {
            for (gx in (GRID_N - 4) until GRID_N) fg[gy * GRID_N + gx] = false
        }

        // Border-seeded BFS flood-fill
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
        val cleaned = keepMainCenterComponent(solid)

        var area = 0
        var baseArea = 0
        for (gy in 0 until GRID_N) {
            for (gx in 0 until GRID_N) {
                if (cleaned[gy * GRID_N + gx]) {
                    area++
                    if (gy >= 15 && gx in 3..(GRID_N - 4)) baseArea++
                }
            }
        }

        if (area < 45 || baseArea < 11) {
            return CellExtract(null, null, null, hasCheckGlow)
        }

        val interior = FloatArray(area)
        var intCount = 0
        for (gy in 1 until GRID_N - 1) {
            for (gx in 1 until GRID_N - 1) {
                val idx = gy * GRID_N + gx
                if (!specialPx[idx] &&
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
                if (cleaned[idx] && !specialPx[idx]) {
                    interior[intCount++] = lumas[idx]
                }
            }
        }
        if (intCount == 0) return CellExtract(null, null, null, hasCheckGlow)

        interior.sort(0, intCount)
        val p65 = interior[(intCount * 0.65f).toInt().coerceIn(0, intCount - 1)]
        val pieceColor = if (p65 > 155f) PieceColor.WHITE else PieceColor.BLACK
        val norm16 = normalizeMaskTo16(cleaned)

        return CellExtract(pieceColor, cleaned, norm16, hasCheckGlow)
    }

    private fun normalizeMaskTo16(mask20: BooleanArray): BooleanArray {
        var minX = GRID_N; var maxX = -1; var minY = GRID_N; var maxY = -1
        for (y in 0 until GRID_N) {
            for (x in 0 until GRID_N) {
                if (mask20[y * GRID_N + x]) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val out = BooleanArray(NORM_M * NORM_M)
        if (maxX < minX || maxY < minY) return out
        val bw = (maxX - minX).coerceAtLeast(1)
        val bh = (maxY - minY).coerceAtLeast(1)
        for (my in 0 until NORM_M) {
            val sy = minY + (my * bh) / (NORM_M - 1)
            for (mx in 0 until NORM_M) {
                val sx = minX + (mx * bw) / (NORM_M - 1)
                out[my * NORM_M + mx] = mask20[sy * GRID_N + sx]
            }
        }
        return out
    }

    private fun normalizeFloatTemplateTo16(t20: FloatArray): FloatArray {
        var minX = GRID_N; var maxX = -1; var minY = GRID_N; var maxY = -1
        for (y in 0 until GRID_N) {
            for (x in 0 until GRID_N) {
                if (t20[y * GRID_N + x] >= 0.35f) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        val out = FloatArray(NORM_M * NORM_M)
        if (maxX < minX || maxY < minY) return out
        val bw = (maxX - minX).coerceAtLeast(1)
        val bh = (maxY - minY).coerceAtLeast(1)
        for (my in 0 until NORM_M) {
            val sy = minY + (my * bh) / (NORM_M - 1)
            for (mx in 0 until NORM_M) {
                val sx = minX + (mx * bw) / (NORM_M - 1)
                out[my * NORM_M + mx] = t20[sy * GRID_N + sx]
            }
        }
        return out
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

    private fun cosineSimilarityFlippedH(mask: BooleanArray, side: Int, tmpl: FloatArray): Float {
        var dot = 0f
        var normM = 0f
        var normT = 0f
        for (y in 0 until side) {
            val rowOff = y * side
            for (x in 0 until side) {
                val t = tmpl[rowOff + x]
                normT += t * t
                if (mask[rowOff + (side - 1 - x)]) {
                    dot += t
                    normM += 1f
                }
            }
        }
        val denom = sqrt(normM * normT)
        return if (denom > 1e-5f) dot / denom else 0f
    }

    companion object {
        private const val GRID_N = 20
        private const val NORM_M = 16

        /**
         * Identifies bright crimson King-in-check radial glow pixels on Chess.com & Lichess.
         */
        fun isCheckGlowPixel(r: Int, g: Int, b: Int): Boolean {
            return r > 165 && (r - g) > 62 && (r - b) > 62
        }

        /**
         * Identifies high-chroma pixels drawn by ArrowOverlayView.
         */
        fun isOverlayChromaPixel(r: Int, g: Int, b: Int): Boolean {
            if (g - r >= 65 && g > 140) return true
            if (b - r >= 60 && b > 140) return true
            if (b - g >= 48 && b > 75) return true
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
