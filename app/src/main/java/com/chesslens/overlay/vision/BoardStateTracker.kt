package com.chesslens.overlay.vision

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.ChessMove
import com.chesslens.overlay.chess.Piece
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import com.chesslens.overlay.chess.Square
import kotlin.math.abs

sealed class TrackerEvent {
    data class GameStarted(val game: ChessGame, val isFlipped: Boolean) : TrackerEvent()
    data class MoveDetected(val game: ChessGame, val lastMove: ChessMove?, val isFlipped: Boolean) : TrackerEvent()
    object BoardChanging : TrackerEvent()
    object NoChange : TrackerEvent()
    object WaitingForStart : TrackerEvent()
}

/**
 * Drift-free board state tracker powered by [DirectBoardReader]:
 * - Directly recognizes all 64 squares (Empty + White/Black P, N, B, R, Q, K) on every stable frame.
 * - Works from Move 1 AND Mid-Game without ever drifting out of sync.
 * - Reconciles with legal chess moves when 1 ply occurs (preserving castling rights & en-passant),
 *   and self-heals directly to the real screen position if multiple moves occurred or mid-game started.
 * - Deduces whose turn it is from piece transitions + Chess.com/Lichess last-move highlights + check legality.
 */
class BoardStateTracker(
    private val directReader: DirectBoardReader = DirectBoardReader()
) {
    var game: ChessGame? = null
        private set
    var isFlipped: Boolean = false
        private set

    private var forcedFlipped: Boolean? = null
    private var orientationLocked: Boolean = false

    private var committedLogical: Array<Piece?>? = null
    private var lastObservedVisual: Array<Piece?>? = null
    private var stableCount: Int = 0

    fun reset() {
        game = null
        committedLogical = null
        lastObservedVisual = null
        stableCount = 0
        orientationLocked = false
    }

    fun setForcedOrientation(flipped: Boolean?) {
        val changed = forcedFlipped != flipped
        forcedFlipped = flipped
        if (flipped != null && isFlipped != flipped) {
            isFlipped = flipped
            // Force immediate re-mapping on next frame if orientation changed
            if (changed) {
                committedLogical = null
                game = null
            }
        }
    }

    fun setOrientation(flipped: Boolean) {
        setForcedOrientation(flipped)
    }

    fun processFrame(
        frame: RgbFrame,
        bounds: BoardBounds,
        preferredPlayerSide: PieceColor? = null
    ): TrackerEvent {
        val read = directReader.readVisualBoard(frame, bounds)
        val visual = read.visualPieces

        // Must have a plausible board (both Kings visible and reasonable piece count)
        if (!hasBothKings(visual) || read.pieceCount !in 2..32) {
            return if (game == null) TrackerEvent.WaitingForStart else TrackerEvent.NoChange
        }

        // Check frame-to-frame piece stability to debounce drag/slide animations
        val prevObs = lastObservedVisual
        if (prevObs != null && boardsEqual(prevObs, visual)) {
            stableCount++
        } else {
            lastObservedVisual = visual.copyOf()
            stableCount = 1
        }

        // Resolve board orientation (White at bottom -> false, Black at bottom -> true)
        val resolvedFlip = resolveOrientation(visual, read.pieceCount)
        val logical = mapVisualToLogical(visual, resolvedFlip)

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
                return TrackerEvent.GameStarted(startGame, isFlipped)
            }
            return TrackerEvent.NoChange
        }

        // Compare against currently committed logical board
        val prevLogical = committedLogical
        if (prevLogical != null && boardsEqual(prevLogical, logical)) {
            return TrackerEvent.NoChange
        }

        // Board differs from committed state! Wait for 2 identical stable frames (~150ms) before committing
        // while notifying caller on frame 1 so stale arrows can be cleared immediately for a clean frame 2.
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
        )

        game = nextGame
        committedLogical = logical

        return if (isFreshStart) {
            TrackerEvent.GameStarted(nextGame, isFlipped)
        } else {
            TrackerEvent.MoveDetected(nextGame, matchedMove, isFlipped)
        }
    }

    private fun buildSyncedGame(
        logical: Array<Piece?>,
        visualRead: VisualBoardRead,
        flipped: Boolean,
        prevGame: ChessGame?,
        prevLogical: Array<Piece?>?,
        preferredPlayerSide: PieceColor?
    ): Triple<ChessGame, ChessMove?, Boolean> {
        // 1. If we had a previous game state, check if a single legal move reaches this exact board
        if (prevGame != null) {
            findMatchingLegalMove(prevGame, logical)?.let { (nextG, move) ->
                return Triple(ensureLegalCheckSide(nextG), move, false)
            }
            // Also check if previous sideToMove estimate was inverted (e.g. after mid-game attach)
            val flippedTurnPrev = prevGame.copy().also { it.sideToMove = prevGame.sideToMove.opposite() }
            findMatchingLegalMove(flippedTurnPrev, logical)?.let { (nextG, move) ->
                return Triple(ensureLegalCheckSide(nextG), move, false)
            }
        }

        // 2. Direct full-board reconstruction (handles mid-game start, fast 2-ply premoves, or self-healing!)
        val highlightTurn = detectTurnFromHighlights(visualRead, flipped)
        val diffTurn = if (prevLogical != null) detectTurnFromBoardDiff(prevLogical, logical) else null

        val defaultSide = preferredPlayerSide ?: if (flipped) PieceColor.BLACK else PieceColor.WHITE
        val deducedSide = diffTurn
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

        val synced = ChessGame(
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

        return Triple(ensureLegalCheckSide(synced), null, prevGame == null)
    }

    private fun findMatchingLegalMove(baseGame: ChessGame, targetLogical: Array<Piece?>): Pair<ChessGame, ChessMove>? {
        val legalMoves = baseGame.generateLegalMoves()
        // First look for an exact 64/64 piece match (including exact promotion type)
        for (move in legalMoves) {
            val candidate = baseGame.applyMove(move)
            if (matchesLogicalBoard(candidate, targetLogical, exactTypes = true)) {
                return candidate to move
            }
        }
        // Fallback: allow 64/64 color+occupancy match in case one piece silhouette had minor ambiguity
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

    /**
     * Prevents illegal FENs where the side NOT to move is currently in check (which would mean
     * that side actually HAS to move right now to escape check!).
     */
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

    /**
     * Detects which side just moved on Chess.com / Lichess by finding highlighted squares
     * (empty origin square -> occupied destination square matching that piece's move geometry).
     */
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

        // Match exact geometric piece vector from emptyHighlighted -> occupiedHighlighted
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

        // Fallback if all occupied highlighted squares belong to the same color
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
        var whiteCount = 0
        var blackRowSum = 0f
        var blackCount = 0

        for (vr in 0..7) {
            for (vc in 0..7) {
                val p = visual[vr * 8 + vc] ?: continue
                // Weight Kings, Rooks, and Pawns more strongly for mid-game orientation inference
                val weight = when (p.type) {
                    PieceType.KING, PieceType.PAWN -> 2.0f
                    else -> 1.0f
                }
                if (p.color == PieceColor.WHITE) {
                    whiteRowSum += vr * weight
                    whiteCount += weight.toInt()
                } else {
                    blackRowSum += vr * weight
                    blackCount += weight.toInt()
                }
            }
        }
        if (whiteCount == 0 || blackCount == 0) return isFlipped
        val whiteAvg = whiteRowSum / whiteCount
        val blackAvg = blackRowSum / blackCount
        // If White pieces sit closer to top (smaller vr) than Black pieces -> Black is at bottom (flipped = true)
        return whiteAvg < blackAvg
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

    private fun hasBothKings(pieces: Array<Piece?>): Boolean {
        var hasW = false
        var hasB = false
        for (p in pieces) {
            if (p?.type == PieceType.KING) {
                if (p.color == PieceColor.WHITE) hasW = true else hasB = true
            }
        }
        return hasW && hasB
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

    /**
     * Renders a compact 8x8 ASCII/Unicode diagram from the player's visual perspective
     * for live verification inside the floating control panel.
     */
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
