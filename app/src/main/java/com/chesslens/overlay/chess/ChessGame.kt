package com.chesslens.overlay.chess

import kotlin.math.abs

enum class PieceColor {
    WHITE, BLACK;

    fun opposite(): PieceColor = if (this == WHITE) BLACK else WHITE
}

enum class PieceType(val fenChar: Char) {
    PAWN('p'),
    KNIGHT('n'),
    BISHOP('b'),
    ROOK('r'),
    QUEEN('q'),
    KING('k')
}

data class Piece(val color: PieceColor, val type: PieceType) {
    fun toFenChar(): Char = if (color == PieceColor.WHITE) type.fenChar.uppercaseChar() else type.fenChar

    companion object {
        fun fromFenChar(c: Char): Piece? {
            val color = if (c.isUpperCase()) PieceColor.WHITE else PieceColor.BLACK
            val type = when (c.lowercaseChar()) {
                'p' -> PieceType.PAWN
                'n' -> PieceType.KNIGHT
                'b' -> PieceType.BISHOP
                'r' -> PieceType.ROOK
                'q' -> PieceType.QUEEN
                'k' -> PieceType.KING
                else -> return null
            }
            return Piece(color, type)
        }
    }
}

/**
 * Square index: row 0 = rank 8 (top when White is at bottom), row 7 = rank 1.
 * col 0 = file 'a', col 7 = file 'h'.
 */
data class Square(val row: Int, val col: Int) {
    val index: Int get() = row * 8 + col

    fun toAlgebraic(): String {
        val file = ('a'.code + col).toChar()
        val rank = (8 - row).toString()
        return "$file$rank"
    }

    companion object {
        fun fromIndex(idx: Int): Square = Square(idx / 8, idx % 8)

        fun fromAlgebraic(s: String): Square? {
            if (s.length < 2) return null
            val col = s[0] - 'a'
            val row = 8 - (s[1] - '0')
            if (row !in 0..7 || col !in 0..7) return null
            return Square(row, col)
        }
    }
}

data class ChessMove(
    val from: Square,
    val to: Square,
    val promotion: PieceType? = null,
    val isCastling: Boolean = false,
    val isEnPassant: Boolean = false
) {
    fun toUci(): String {
        val promo = promotion?.fenChar?.toString() ?: ""
        return "${from.toAlgebraic()}${to.toAlgebraic()}$promo"
    }
}

/**
 * Complete legal chess rules engine supporting FEN generation, legal move generation,
 * castling, en passant, promotions, and move diffs for visual board tracking.
 */
class ChessGame(
    private val board: Array<Piece?> = arrayOfNulls(64),
    var sideToMove: PieceColor = PieceColor.WHITE,
    var whiteCastleKing: Boolean = true,
    var whiteCastleQueen: Boolean = true,
    var blackCastleKing: Boolean = true,
    var blackCastleQueen: Boolean = true,
    var enPassantTarget: Square? = null,
    var halfMoveClock: Int = 0,
    var fullMoveNumber: Int = 1
) {
    companion object {
        const val START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

        fun standardStart(): ChessGame = fromFen(START_FEN)

        fun fromFen(fen: String): ChessGame {
            val parts = fen.trim().split(Regex("\\s+"))
            val board = arrayOfNulls<Piece?>(64)
            val ranks = parts[0].split("/")
            for (r in 0 until minOf(8, ranks.size)) {
                var c = 0
                for (ch in ranks[r]) {
                    if (ch.isDigit()) {
                        c += ch - '0'
                    } else if (c < 8) {
                        board[r * 8 + c] = Piece.fromFenChar(ch)
                        c++
                    }
                }
            }
            val side = if (parts.getOrNull(1) == "b") PieceColor.BLACK else PieceColor.WHITE
            val castling = parts.getOrNull(2) ?: "-"
            val ep = parts.getOrNull(3)?.takeIf { it != "-" }?.let { Square.fromAlgebraic(it) }
            val half = parts.getOrNull(4)?.toIntOrNull() ?: 0
            val full = parts.getOrNull(5)?.toIntOrNull() ?: 1
            return ChessGame(
                board = board,
                sideToMove = side,
                whiteCastleKing = 'K' in castling,
                whiteCastleQueen = 'Q' in castling,
                blackCastleKing = 'k' in castling,
                blackCastleQueen = 'q' in castling,
                enPassantTarget = ep,
                halfMoveClock = half,
                fullMoveNumber = full
            )
        }
    }

    fun getPiece(row: Int, col: Int): Piece? {
        if (row !in 0..7 || col !in 0..7) return null
        return board[row * 8 + col]
    }

    fun getPiece(sq: Square): Piece? = getPiece(sq.row, sq.col)

    fun copy(): ChessGame = ChessGame(
        board = board.copyOf(),
        sideToMove = sideToMove,
        whiteCastleKing = whiteCastleKing,
        whiteCastleQueen = whiteCastleQueen,
        blackCastleKing = blackCastleKing,
        blackCastleQueen = blackCastleQueen,
        enPassantTarget = enPassantTarget,
        halfMoveClock = halfMoveClock,
        fullMoveNumber = fullMoveNumber
    )

    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 0..7) {
            var empty = 0
            for (c in 0..7) {
                val p = board[r * 8 + c]
                if (p == null) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(p.toFenChar())
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        sb.append(if (sideToMove == PieceColor.WHITE) " w " else " b ")
        val castling = buildString {
            if (whiteCastleKing) append('K')
            if (whiteCastleQueen) append('Q')
            if (blackCastleKing) append('k')
            if (blackCastleQueen) append('q')
        }.ifEmpty { "-" }
        sb.append(castling)
        sb.append(' ')
        sb.append(enPassantTarget?.toAlgebraic() ?: "-")
        sb.append(" $halfMoveClock $fullMoveNumber")
        return sb.toString()
    }

    fun applyMove(move: ChessMove): ChessGame {
        val next = copy()
        next.applyMoveInPlace(move)
        return next
    }

    fun applyUciMove(uci: String): ChessGame? {
        val legal = generateLegalMoves()
        val match = legal.firstOrNull { it.toUci() == uci }
            ?: legal.firstOrNull { it.toUci().startsWith(uci) && it.promotion == PieceType.QUEEN }
            ?: return null
        return applyMove(match)
    }

    private fun applyMoveInPlace(move: ChessMove) {
        val moving = board[move.from.index] ?: return
        val captured = board[move.to.index]

        board[move.from.index] = null
        val placedPiece = if (move.promotion != null) Piece(moving.color, move.promotion) else moving
        board[move.to.index] = placedPiece

        // En passant capture removes the pawn behind the target square
        if (move.isEnPassant) {
            val capturedRow = if (moving.color == PieceColor.WHITE) move.to.row + 1 else move.to.row - 1
            board[capturedRow * 8 + move.to.col] = null
        }

        // Castling moves the rook
        if (move.isCastling) {
            val row = move.from.row
            if (move.to.col == 6) {
                board[row * 8 + 5] = board[row * 8 + 7]
                board[row * 8 + 7] = null
            } else if (move.to.col == 2) {
                board[row * 8 + 3] = board[row * 8 + 0]
                board[row * 8 + 0] = null
            }
        }

        // Update castling rights
        if (moving.type == PieceType.KING) {
            if (moving.color == PieceColor.WHITE) {
                whiteCastleKing = false
                whiteCastleQueen = false
            } else {
                blackCastleKing = false
                blackCastleQueen = false
            }
        }
        if (move.from == Square(7, 7) || move.to == Square(7, 7)) whiteCastleKing = false
        if (move.from == Square(7, 0) || move.to == Square(7, 0)) whiteCastleQueen = false
        if (move.from == Square(0, 7) || move.to == Square(0, 7)) blackCastleKing = false
        if (move.from == Square(0, 0) || move.to == Square(0, 0)) blackCastleQueen = false

        // Update en passant square
        enPassantTarget = if (moving.type == PieceType.PAWN && abs(move.to.row - move.from.row) == 2) {
            Square((move.from.row + move.to.row) / 2, move.from.col)
        } else {
            null
        }

        // Update clocks
        halfMoveClock = if (moving.type == PieceType.PAWN || captured != null || move.isEnPassant) 0 else halfMoveClock + 1
        if (sideToMove == PieceColor.BLACK) fullMoveNumber++
        sideToMove = sideToMove.opposite()
    }

    /**
     * Returns all squares whose occupancy/piece changes when [move] is played.
     * Used by the visual board tracker to match screen diffs against legal moves.
     */
    fun affectedSquares(move: ChessMove): List<Square> {
        val list = mutableListOf(move.from, move.to)
        if (move.isCastling) {
            val row = move.from.row
            if (move.to.col == 6) {
                list.add(Square(row, 7))
                list.add(Square(row, 5))
            } else if (move.to.col == 2) {
                list.add(Square(row, 0))
                list.add(Square(row, 3))
            }
        } else if (move.isEnPassant) {
            val capRow = if (sideToMove == PieceColor.WHITE) move.to.row + 1 else move.to.row - 1
            list.add(Square(capRow, move.to.col))
        }
        return list
    }

    fun generateLegalMoves(): List<ChessMove> {
        val pseudo = generatePseudoLegalMoves(sideToMove)
        val legal = ArrayList<ChessMove>(pseudo.size)
        for (move in pseudo) {
            val next = applyMove(move)
            if (!next.isKingInCheck(sideToMove)) {
                legal.add(move)
            }
        }
        return legal
    }

    fun isKingInCheck(color: PieceColor): Boolean {
        val kingSq = findKing(color) ?: return false
        return isSquareAttacked(kingSq.row, kingSq.col, color.opposite())
    }

    private fun findKing(color: PieceColor): Square? {
        for (i in 0 until 64) {
            val p = board[i]
            if (p != null && p.color == color && p.type == PieceType.KING) {
                return Square.fromIndex(i)
            }
        }
        return null
    }

    fun isSquareAttacked(row: Int, col: Int, byColor: PieceColor): Boolean {
        // Pawn attacks
        val pawnRow = if (byColor == PieceColor.WHITE) row + 1 else row - 1
        if (pawnRow in 0..7) {
            for (dc in intArrayOf(-1, 1)) {
                val pc = col + dc
                if (pc in 0..7) {
                    val p = board[pawnRow * 8 + pc]
                    if (p != null && p.color == byColor && p.type == PieceType.PAWN) return true
                }
            }
        }

        // Knight attacks
        val knightOffsets = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
        )
        for (off in knightOffsets) {
            val nr = row + off[0]
            val nc = col + off[1]
            if (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != null && p.color == byColor && p.type == PieceType.KNIGHT) return true
            }
        }

        // King attacks
        for (dr in -1..1) {
            for (dc in -1..1) {
                if (dr == 0 && dc == 0) continue
                val nr = row + dr
                val nc = col + dc
                if (nr in 0..7 && nc in 0..7) {
                    val p = board[nr * 8 + nc]
                    if (p != null && p.color == byColor && p.type == PieceType.KING) return true
                }
            }
        }

        // Rook / Queen orthogonal rays
        val orthoDirs = arrayOf(intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1))
        for (d in orthoDirs) {
            var nr = row + d[0]
            var nc = col + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != null) {
                    if (p.color == byColor && (p.type == PieceType.ROOK || p.type == PieceType.QUEEN)) return true
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }

        // Bishop / Queen diagonal rays
        val diagDirs = arrayOf(intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1))
        for (d in diagDirs) {
            var nr = row + d[0]
            var nc = col + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val p = board[nr * 8 + nc]
                if (p != null) {
                    if (p.color == byColor && (p.type == PieceType.BISHOP || p.type == PieceType.QUEEN)) return true
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }

        return false
    }

    private fun generatePseudoLegalMoves(color: PieceColor): List<ChessMove> {
        val moves = ArrayList<ChessMove>(40)
        for (r in 0..7) {
            for (c in 0..7) {
                val piece = board[r * 8 + c] ?: continue
                if (piece.color != color) continue
                val from = Square(r, c)
                when (piece.type) {
                    PieceType.PAWN -> genPawnMoves(from, color, moves)
                    PieceType.KNIGHT -> genKnightMoves(from, color, moves)
                    PieceType.BISHOP -> genSliderMoves(from, color, arrayOf(intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1)), moves)
                    PieceType.ROOK -> genSliderMoves(from, color, arrayOf(intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1)), moves)
                    PieceType.QUEEN -> genSliderMoves(
                        from, color,
                        arrayOf(
                            intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1),
                            intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1)
                        ),
                        moves
                    )
                    PieceType.KING -> genKingMoves(from, color, moves)
                }
            }
        }
        return moves
    }

    private fun genPawnMoves(from: Square, color: PieceColor, out: MutableList<ChessMove>) {
        val dir = if (color == PieceColor.WHITE) -1 else 1
        val startRow = if (color == PieceColor.WHITE) 6 else 1
        val promoRow = if (color == PieceColor.WHITE) 0 else 7

        val oneStep = from.row + dir
        if (oneStep in 0..7 && board[oneStep * 8 + from.col] == null) {
            addPawnMoveWithPromos(from, Square(oneStep, from.col), promoRow, out)
            val twoStep = from.row + 2 * dir
            if (from.row == startRow && board[twoStep * 8 + from.col] == null) {
                out.add(ChessMove(from, Square(twoStep, from.col)))
            }
        }

        for (dc in intArrayOf(-1, 1)) {
            val nc = from.col + dc
            if (oneStep in 0..7 && nc in 0..7) {
                val target = board[oneStep * 8 + nc]
                if (target != null && target.color != color) {
                    addPawnMoveWithPromos(from, Square(oneStep, nc), promoRow, out)
                } else if (enPassantTarget == Square(oneStep, nc)) {
                    out.add(ChessMove(from, Square(oneStep, nc), isEnPassant = true))
                }
            }
        }
    }

    private fun addPawnMoveWithPromos(from: Square, to: Square, promoRow: Int, out: MutableList<ChessMove>) {
        if (to.row == promoRow) {
            out.add(ChessMove(from, to, promotion = PieceType.QUEEN))
            out.add(ChessMove(from, to, promotion = PieceType.ROOK))
            out.add(ChessMove(from, to, promotion = PieceType.BISHOP))
            out.add(ChessMove(from, to, promotion = PieceType.KNIGHT))
        } else {
            out.add(ChessMove(from, to))
        }
    }

    private fun genKnightMoves(from: Square, color: PieceColor, out: MutableList<ChessMove>) {
        val offsets = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
        )
        for (off in offsets) {
            val nr = from.row + off[0]
            val nc = from.col + off[1]
            if (nr in 0..7 && nc in 0..7) {
                val target = board[nr * 8 + nc]
                if (target == null || target.color != color) {
                    out.add(ChessMove(from, Square(nr, nc)))
                }
            }
        }
    }

    private fun genSliderMoves(from: Square, color: PieceColor, dirs: Array<IntArray>, out: MutableList<ChessMove>) {
        for (d in dirs) {
            var nr = from.row + d[0]
            var nc = from.col + d[1]
            while (nr in 0..7 && nc in 0..7) {
                val target = board[nr * 8 + nc]
                if (target == null) {
                    out.add(ChessMove(from, Square(nr, nc)))
                } else {
                    if (target.color != color) {
                        out.add(ChessMove(from, Square(nr, nc)))
                    }
                    break
                }
                nr += d[0]
                nc += d[1]
            }
        }
    }

    private fun genKingMoves(from: Square, color: PieceColor, out: MutableList<ChessMove>) {
        for (dr in -1..1) {
            for (dc in -1..1) {
                if (dr == 0 && dc == 0) continue
                val nr = from.row + dr
                val nc = from.col + dc
                if (nr in 0..7 && nc in 0..7) {
                    val target = board[nr * 8 + nc]
                    if (target == null || target.color != color) {
                        out.add(ChessMove(from, Square(nr, nc)))
                    }
                }
            }
        }

        // Castling
        val homeRow = if (color == PieceColor.WHITE) 7 else 0
        if (from.row == homeRow && from.col == 4 && !isSquareAttacked(homeRow, 4, color.opposite())) {
            val canKingSide = if (color == PieceColor.WHITE) whiteCastleKing else blackCastleKing
            if (canKingSide &&
                board[homeRow * 8 + 5] == null &&
                board[homeRow * 8 + 6] == null &&
                !isSquareAttacked(homeRow, 5, color.opposite()) &&
                !isSquareAttacked(homeRow, 6, color.opposite())
            ) {
                out.add(ChessMove(from, Square(homeRow, 6), isCastling = true))
            }

            val canQueenSide = if (color == PieceColor.WHITE) whiteCastleQueen else blackCastleQueen
            if (canQueenSide &&
                board[homeRow * 8 + 3] == null &&
                board[homeRow * 8 + 2] == null &&
                board[homeRow * 8 + 1] == null &&
                !isSquareAttacked(homeRow, 3, color.opposite()) &&
                !isSquareAttacked(homeRow, 2, color.opposite())
            ) {
                out.add(ChessMove(from, Square(homeRow, 2), isCastling = true))
            }
        }
    }
}
