package com.chesslens.overlay.vision

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.ChessMove
import com.chesslens.overlay.chess.Piece
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import com.chesslens.overlay.chess.Square
import kotlin.math.abs
import kotlin.math.max

sealed class TrackerEvent {
    data class GameStarted(val game: ChessGame, val isFlipped: Boolean) : TrackerEvent()
    data class MoveDetected(val game: ChessGame, val lastMove: ChessMove?, val isFlipped: Boolean) : TrackerEvent()
    object BoardChanging : TrackerEvent()
    object NoChange : TrackerEvent()
    object WaitingForStart : TrackerEvent()
}

/**
 * Drift-free board state tracker powered by [DirectBoardReader]:
 * - Directly recognizes all 64 squares (Empty + White/Black P, N, B, R, Q, K) on every clean frame.
 * - Rejects corrupted frames (Game-Over / Promotion popups, browser menus) via strict chess legality checks.
 * - Deduces turn from red King-in-check glow, legal 1-ply transitions, multi-ply board diffs, and yellow highlights.
 */
class BoardStateTracker(
    val directReader: DirectBoardReader = DirectBoardReader()
) {
    var game: ChessGame? = null
        private set
    var isFlipped: Boolean = false
        private set

    private var forcedFlipped: Boolean? = null
    private var orientationLocked: Boolean = false

    private var committedLogical: Array<Piece?>? = null
    private var committedVisualOccupancy: BooleanArray? = null
    private var lastObservedVisual: Array<Piece?>? = null
    private var stableCount: Int = 0

    fun reset() {
        game = null
        committedLogical = null
        committedVisualOccupancy = null
        lastObservedVisual = null
        stableCount = 0
        orientationLocked = false
    }

    fun setForcedOrientation(flipped: Boolean?) {
        val changed = forcedFlipped != flipped
        forcedFlipped = flipped
        if (flipped != null && isFlipped != flipped) {
            isFlipped = flipped
            if (changed) {
                committedLogical = null
                committedVisualOccupancy = null
                game = null
            }
        }
    }

    fun setOrientation(flipped: Boolean) {
        setForcedOrientation(flipped)
    }

    /**
     * Fast check used while arrows are visible on screen (`SHOWING_ARROWS`):
     * Returns true ONLY if a real piece actually vacated or occupied an unmasked square
     * (ignoring Tap-#1 yellow highlights and centered legal-move dots!).
     */
    fun hasRealPieceMovedWhileArrowsShown(
        frame: RgbFrame,
        bounds: BoardBounds,
        overlaySquareMask: BooleanArray
    ): Boolean {
        val baseOcc = committedVisualOccupancy ?: return true
        val currOcc = directReader.extractOccupancyMask(frame, bounds, overlaySquareMask)
        var changedSquares = 0
        for (i in 0 until 64) {
            if (overlaySquareMask[i]) continue
            if (currOcc[i] != baseOcc[i]) {
                changedSquares++
            }
        }
        return changedSquares >= 1
    }

    fun processFrame(
        frame: RgbFrame,
        bounds: BoardBounds,
        preferredPlayerSide: PieceColor? = null
    ): TrackerEvent {
        val read = directReader.readVisualBoard(frame, bounds)
        val visual = read.visualPieces

        val resolvedFlip = resolveOrientation(visual, read.pieceCount)
        val logical = mapVisualToLogical(visual, resolvedFlip)

        // Strict chess position validation (rejects Game-Over modals, promotion dialogs, & half-loaded screens)
        if (!isValidLogicalChessPosition(logical)) {
            return if (game == null) TrackerEvent.WaitingForStart else TrackerEvent.NoChange
        }

        // Frame-to-frame piece stability check to debounce piece slide animations
        val prevObs = lastObservedVisual
        if (prevObs != null && boardsEqual(prevObs, visual)) {
            stableCount++
        } else {
            lastObservedVisual = visual.copyOf()
            stableCount = 1
        }

        // Immediate start on clean 32-piece standard opening position
        if (isStandardStartBoard(logical)) {
            val active = game
            val alreadyAtStart = active != null &&
                committedLogical != null &&
                boardsEqual(committedLogical!!, logical) &&
                active.sideToMove == PieceColor.WHITE &&
                isFlipped == resolvedFlip
            if (!alreadyAtStart) {
                isFlipped = resolvedFlip
                orientationLocked = true
                val startGame = ChessGame.standardStart()
                game = startGame
                committedLogical = logical
                committedVisualOccupancy = BooleanArray(64) { visual[it] != null }
                return TrackerEvent.GameStarted(startGame, isFlipped)
            }
            return TrackerEvent.NoChange
        }

        val prevLogical = committedLogical
        if (prevLogical != null && boardsEqual(prevLogical, logical)) {
            return TrackerEvent.NoChange
        }

        if (stableCount < 2) {
            return TrackerEvent.BoardChanging
        }

        isFlipped = resolvedFlip
        orientationLocked = true

        val prevGame = game
        val (nextGame, matchedMove, isFreshStart) = buildSyncedGame(
            logical = logical,
            visualRead = read,
            flipped = isFlipped,
            prevGame = prevGame,
            prevLogical = prevLogical,
            preferredPlayerSide = preferredPlayerSide
        ) ?: return TrackerEvent.NoChange

        game = nextGame
        committedLogical = logical
        committedVisualOccupancy = BooleanArray(64) { visual[it] != null }

        return if (isFreshStart) {
            TrackerEvent.GameStarted(nextGame, isFlipped)
        } else {
            TrackerEvent.MoveDetected(nextGame, matchedMove, isFlipped)
        }
    }

    /**
     * Validates that [logical] satisfies fundamental laws of chess:
     * - Exactly 1 White King and 1 Black King, not on adjacent squares
     * - <= 16 White pieces, <= 16 Black pieces
     * - <= 8 White Pawns, <= 8 Black Pawns, 0 Pawns on Rank 1 or Rank 8
     * - Both Kings cannot simultaneously be in check.
     */
    internal fun isValidLogicalChessPosition(logical: Array<Piece?>): Boolean {
        var whitePieces = 0
        var blackPieces = 0
        var whitePawns = 0
        var blackPawns = 0
        var whiteKingSq: Square? = null
        var blackKingSq: Square? = null

        for (r in 0..7) {
            for (c in 0..7) {
                val p = logical[r * 8 + c] ?: continue
                if (p.color == PieceColor.WHITE) {
                    whitePieces++
                    if (p.type == PieceType.PAWN) {
                        if (r == 0 || r == 7) return false
                        whitePawns++
                    } else if (p.type == PieceType.KING) {
                        if (whiteKingSq != null) return false
                        whiteKingSq = Square(r, c)
                    }
                } else {
                    blackPieces++
                    if (p.type == PieceType.PAWN) {
                        if (r == 0 || r == 7) return false
                        blackPawns++
                    } else if (p.type == PieceType.KING) {
                        if (blackKingSq != null) return false
                        blackKingSq = Square(r, c)
                    }
                }
            }
        }

        val wk = whiteKingSq ?: return false
        val bk = blackKingSq ?: return false
        if (whitePieces > 16 || blackPieces > 16) return false
        if (whitePawns > 8 || blackPawns > 8) return false

        // Kings can never stand on adjacent squares
        if (max(abs(wk.row - bk.row), abs(wk.col - bk.col)) <= 1) return false

        // Both Kings can never be in check at the same time
        val probe = ChessGame(board = logical.copyOf(), sideToMove = PieceColor.WHITE)
        if (probe.isKingInCheck(PieceColor.WHITE) && probe.isKingInCheck(PieceColor.BLACK)) {
            return false
        }

        return true
    }

    private fun buildSyncedGame(
        logical: Array<Piece?>,
        visualRead: VisualBoardRead,
        flipped: Boolean,
        prevGame: ChessGame?,
        prevLogical: Array<Piece?>?,
        preferredPlayerSide: PieceColor?
    ): Triple<ChessGame, ChessMove?, Boolean>? {
        // 1. Single-ply legal move match from previous game state
        if (prevGame != null) {
            findMatchingLegalMove(prevGame, logical)?.let { (nextG, move) ->
                return Triple(ensureLegalCheckSide(nextG), move, false)
            }
            val flippedTurnPrev = prevGame.copy().also { it.sideToMove = prevGame.sideToMove.opposite() }
            findMatchingLegalMove(flippedTurnPrev, logical)?.let { (nextG, move) ->
                return Triple(ensureLegalCheckSide(nextG), move, false)
            }
        }

        // 2. Direct full-board reconstruction
        val checkGlowTurn = detectTurnFromCheckGlow(visualRead)
        val diffTurn = if (prevLogical != null) detectTurnFromBoardDiff(prevLogical, logical) else null
        val highlightTurn = detectTurnFromHighlights(visualRead, flipped)

        val defaultSide = preferredPlayerSide ?: if (flipped) PieceColor.BLACK else PieceColor.WHITE
        val deducedSide = checkGlowTurn
            ?: diffTurn
            ?: highlightTurn
            ?: prevGame?.sideToMove
            ?: defaultSide

        val wKingHome = logical[7 * 8 + 4] == Piece(PieceColor.WHITE, PieceType.KING)
        val bKingHome = logical[0 * 8 + 4] == Piece(PieceColor.BLACK, PieceType.KING)

        val wck = wKingHome && logical[7 * 8 + 7] == Piece(PieceColor.WHITE, PieceType.ROOK) &&
            (prevGame?.whiteCastleKing ?: true)
        val wcq = wKingHome && logical[7 * 8 + 0] == Piece(PieceColor.WHITE, PieceType.ROOK) &&
            (prevGame?.whiteCastleQueen ?: true)
        val bck = bKingHome && logical[0 * 8 + 7] == Piece(PieceColor.BLACK, PieceType.ROOK) &&
            (prevGame?.blackCastleKing ?: true)
        val bcq = bKingHome && logical[0 * 8 + 0] == Piece(PieceColor.BLACK, PieceType.ROOK) &&
            (prevGame?.blackCastleQueen ?: true)

        val synced = ensureLegalCheckSide(
            ChessGame(
                board = logical.copyOf(),
                sideToMove = deducedSide,
                whiteCastleKing = wck,
                whiteCastleQueen = wcq,
                blackCastleKing = bck,
                blackCastleQueen = bcq,
                enPassantTarget = null,
                halfMoveClock = 0,
                fullMoveNumber = (prevGame?.fullMoveNumber ?: 1) + 1
            )
        )

        // Final sanity: ensure Stockfish will never receive an illegal FEN
        if (synced.isKingInCheck(synced.sideToMove.opposite())) {
            return null
        }

        return Triple(synced, null, prevGame == null)
    }

    private fun detectTurnFromCheckGlow(read: VisualBoardRead): PieceColor? {
        for (idx in 0 until 64) {
            if (read.checkGlowSquares[idx]) {
                val p = read.visualPieces[idx]
                if (p?.type == PieceType.KING) {
                    return p.color
                }
            }
        }
        return null
    }

    private fun findMatchingLegalMove(baseGame: ChessGame, targetLogical: Array<Piece?>): Pair<ChessGame, ChessMove>? {
        val legalMoves = baseGame.generateLegalMoves()
        for (move in legalMoves) {
            val candidate = baseGame.applyMove(move)
            if (matchesLogicalBoard(candidate, targetLogical, exactTypes = true)) {
                return candidate to move
            }
        }
        for (move in legalMoves) {
            if (move.promotion != null && move.promotion != PieceType.QUEEN) continue
            val candidate = baseGame.applyMove(move)
            if (matchesLogicalBoard(candidate, targetLogical, exactTypes = false)) {
                return candidate to move
            }
        }
        return null
    }

    private fun matchesLogicalBoard(game: ChessGame, logical: Array<Piece?>, exactTypes: Boolean): Boolean {
        var typeMismatches = 0
        for (r in 0..7) {
            for (c in 0..7) {
                val gp = game.getPiece(r, c)
                val lp = logical[r * 8 + c]
                if (gp == null && lp == null) continue
                if (gp == null || lp == null) return false
                if (gp.color != lp.color) return false
                if (gp.type != lp.type) {
                    if (exactTypes) return false
                    typeMismatches++
                    if (typeMismatches > 1) return false
                }
            }
        }
        return true
    }

    private fun ensureLegalCheckSide(g: ChessGame): ChessGame {
        val nonMover = g.sideToMove.opposite()
        if (g.isKingInCheck(nonMover) && !g.isKingInCheck(g.sideToMove)) {
            g.sideToMove = nonMover
        }
        return g
    }

    private fun detectTurnFromBoardDiff(prev: Array<Piece?>, curr: Array<Piece?>): PieceColor? {
        var whiteLeft = 0
        var whiteEntered = 0
        var blackLeft = 0
        var blackEntered = 0

        for (i in 0 until 64) {
            val p = prev[i]
            val c = curr[i]
            if (p == c) continue
            if (p?.color == PieceColor.WHITE && c?.color != PieceColor.WHITE) whiteLeft++
            if (c?.color == PieceColor.WHITE && p?.color != PieceColor.WHITE) whiteEntered++
            if (p?.color == PieceColor.BLACK && c?.color != PieceColor.BLACK) blackLeft++
            if (c?.color == PieceColor.BLACK && p?.color != PieceColor.BLACK) blackEntered++
        }

        return when {
            whiteLeft >= 1 && whiteEntered >= 1 && blackEntered == 0 -> PieceColor.BLACK
            blackLeft >= 1 && blackEntered >= 1 && whiteEntered == 0 -> PieceColor.WHITE
            else -> null
        }
    }

    internal fun detectTurnFromHighlights(read: VisualBoardRead, flipped: Boolean): PieceColor? {
        val evenR = IntArray(32); val evenG = IntArray(32); val evenB = IntArray(32)
        val oddR = IntArray(32); val oddG = IntArray(32); val oddB = IntArray(32)
        var ei = 0; var oi = 0

        for (vr in 0..7) {
            for (vc in 0..7) {
                val bg = read.bgColors[vr * 8 + vc]
                if ((vr + vc) % 2 == 0) {
                    evenR[ei] = bg[0]; evenG[ei] = bg[1]; evenB[ei] = bg[2]; ei++
                } else {
                    oddR[oi] = bg[0]; oddG[oi] = bg[1]; oddB[oi] = bg[2]; oi++
                }
            }
        }
        evenR.sort(); evenG.sort(); evenB.sort()
        oddR.sort(); oddG.sort(); oddB.sort()
        val medEven = intArrayOf(evenR[16], evenG[16], evenB[16])
        val medOdd = intArrayOf(oddR[16], oddG[16], oddB[16])

        val emptyHighlighted = ArrayList<Square>()
        val occupiedHighlighted = ArrayList<Pair<Square, Piece>>()

        for (vr in 0..7) {
            for (vc in 0..7) {
                val idx = vr * 8 + vc
                val bg = read.bgColors[idx]
                val ref = if ((vr + vc) % 2 == 0) medEven else medOdd
                val diff = DirectBoardReader.maxChannelDiff(bg, ref)
                if (diff > 28) {
                    val lr = if (flipped) 7 - vr else vr
                    val lc = if (flipped) 7 - vc else vc
                    val sq = Square(lr, lc)
                    val piece = read.visualPieces[idx]
                    if (piece == null) {
                        emptyHighlighted.add(sq)
                    } else {
                        occupiedHighlighted.add(sq to piece)
                    }
                }
            }
        }

        if (emptyHighlighted.isEmpty() || occupiedHighlighted.isEmpty()) return null

        val matchingColors = HashSet<PieceColor>()
        for (fromSq in emptyHighlighted) {
            for ((toSq, piece) in occupiedHighlighted) {
                if (canPieceReachGeometrically(piece, fromSq, toSq)) {
                    matchingColors.add(piece.color)
                }
            }
        }
        if (matchingColors.size == 1) {
            return matchingColors.first().opposite()
        }

        val allOccColors = occupiedHighlighted.map { it.second.color }.toSet()
        if (allOccColors.size == 1) {
            return allOccColors.first().opposite()
        }
        return null
    }

    private fun canPieceReachGeometrically(piece: Piece, from: Square, to: Square): Boolean {
        val dr = to.row - from.row
        val dc = to.col - from.col
        val adr = abs(dr)
        val adc = abs(dc)
        if (adr == 0 && adc == 0) return false

        return when (piece.type) {
            PieceType.KNIGHT -> (adr == 2 && adc == 1) || (adr == 1 && adc == 2)
            PieceType.BISHOP -> adr == adc
            PieceType.ROOK -> adr == 0 || adc == 0
            PieceType.QUEEN -> adr == adc || adr == 0 || adc == 0
            PieceType.KING -> (adr <= 1 && adc <= 1) || (adr == 0 && adc == 2)
            PieceType.PAWN -> {
                val forward = if (piece.color == PieceColor.WHITE) -1 else 1
                (dc == 0 && (dr == forward || dr == 2 * forward)) || (adc == 1 && dr == forward)
            }
        }
    }

    private fun resolveOrientation(visual: Array<Piece?>, pieceCount: Int): Boolean {
        forcedFlipped?.let { return it }
        if (orientationLocked && pieceCount < 32) return isFlipped

        var whiteRowSum = 0f
        var whiteWeight = 0f
        var blackRowSum = 0f
        var blackWeight = 0f

        for (vr in 0..7) {
            for (vc in 0..7) {
                val p = visual[vr * 8 + vc] ?: continue
                val weight = when (p.type) {
                    PieceType.KING, PieceType.PAWN -> 2.0f
                    else -> 1.0f
                }
                if (p.color == PieceColor.WHITE) {
                    whiteRowSum += vr * weight
                    whiteWeight += weight
                } else {
                    blackRowSum += vr * weight
                    blackWeight += weight
                }
            }
        }
        if (whiteWeight == 0f || blackWeight == 0f) return isFlipped
        return (whiteRowSum / whiteWeight) < (blackRowSum / blackWeight)
    }

    private fun mapVisualToLogical(visual: Array<Piece?>, flipped: Boolean): Array<Piece?> {
        val logical = arrayOfNulls<Piece>(64)
        for (vr in 0..7) {
            for (vc in 0..7) {
                val lr = if (flipped) 7 - vr else vr
                val lc = if (flipped) 7 - vc else vc
                logical[lr * 8 + lc] = visual[vr * 8 + vc]
            }
        }
        return logical
    }

    private fun isStandardStartBoard(logical: Array<Piece?>): Boolean {
        val start = ChessGame.standardStart()
        for (r in 0..7) {
            for (c in 0..7) {
                if (logical[r * 8 + c] != start.getPiece(r, c)) return false
            }
        }
        return true
    }

    private fun boardsEqual(a: Array<Piece?>, b: Array<Piece?>): Boolean {
        for (i in 0 until 64) {
            if (a[i] != b[i]) return false
        }
        return true
    }

    fun renderVisualBoardPreview(): String {
        val g = game ?: return "Belum ada papan terbaca"
        val sb = StringBuilder()
        for (vr in 0..7) {
            val lr = if (isFlipped) 7 - vr else vr
            val rankNum = 8 - lr
            sb.append(rankNum).append(' ')
            for (vc in 0..7) {
                val lc = if (isFlipped) 7 - vc else vc
                val p = g.getPiece(lr, lc)
                val sym = when (p) {
                    null -> "·"
                    Piece(PieceColor.WHITE, PieceType.KING) -> "♔"
                    Piece(PieceColor.WHITE, PieceType.QUEEN) -> "♕"
                    Piece(PieceColor.WHITE, PieceType.ROOK) -> "♖"
                    Piece(PieceColor.WHITE, PieceType.BISHOP) -> "♗"
                    Piece(PieceColor.WHITE, PieceType.KNIGHT) -> "♘"
                    Piece(PieceColor.WHITE, PieceType.PAWN) -> "♙"
                    Piece(PieceColor.BLACK, PieceType.KING) -> "♚"
                    Piece(PieceColor.BLACK, PieceType.QUEEN) -> "♛"
                    Piece(PieceColor.BLACK, PieceType.ROOK) -> "♜"
                    Piece(PieceColor.BLACK, PieceType.BISHOP) -> "♝"
                    Piece(PieceColor.BLACK, PieceType.KNIGHT) -> "♞"
                    Piece(PieceColor.BLACK, PieceType.PAWN) -> "♟"
                    else -> "?"
                }
                sb.append(sym)
                if (vc < 7) sb.append(' ')
            }
            if (vr < 7) sb.append('\n')
        }
        return sb.toString()
    }
}
