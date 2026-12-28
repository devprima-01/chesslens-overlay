package com.chesslens.overlay.engine

import android.content.Context
import android.util.Log
import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import com.chesslens.overlay.chess.Square
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.math.exp
import kotlin.math.roundToInt

data class MoveSuggestion(
    val rank: Int, // 1 = best, 2 = second, 3 = third
    val uciMove: String,
    val from: Square,
    val to: Square,
    val winPercent: Int, // 0..100 for side to move
    val evalLabel: String, // e.g. "+1.4", "M3"
    val depth: Int
)

/**
 * Pure-Kotlin parser for Stockfish UCI MultiPV info lines.
 * Kept standalone so it can be unit-tested cleanly on JVM.
 */
object UciParser {
    private val depthRegex = Regex("\\bdepth\\s+(\\d+)")
    private val multiPvRegex = Regex("\\bmultipv\\s+(\\d+)")
    private val scoreRegex = Regex("\\bscore\\s+(cp|mate)\\s+(-?\\d+)")
    private val pvRegex = Regex("\\bpv\\s+([a-h][1-8][a-h][1-8][qrbn]?)")

    fun parseInfoLine(line: String): MoveSuggestion? {
        if (!line.startsWith("info ") || !line.contains(" pv ")) return null
        val depth = depthRegex.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        val rank = multiPvRegex.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 1
        val scoreMatch = scoreRegex.find(line) ?: return null
        val scoreType = scoreMatch.groupValues[1]
        val scoreVal = scoreMatch.groupValues[2].toIntOrNull() ?: return null
        val uci = pvRegex.find(line)?.groupValues?.get(1) ?: return null

        val from = Square.fromAlgebraic(uci.substring(0, 2)) ?: return null
        val to = Square.fromAlgebraic(uci.substring(2, 4)) ?: return null

        val (winPct, evalText) = if (scoreType == "mate") {
            val pct = if (scoreVal > 0) 99 else 1
            val label = if (scoreVal > 0) "M$scoreVal" else "-M${-scoreVal}"
            pct to label
        } else {
            val pct = centipawnsToWinPercent(scoreVal)
            val pawns = scoreVal / 100.0
            val label = if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns)
            pct to label
        }

        return MoveSuggestion(
            rank = rank,
            uciMove = uci,
            from = from,
            to = to,
            winPercent = winPct,
            evalLabel = evalText,
            depth = depth
        )
    }

    /**
     * Standard Lichess/Stockfish logistic win-probability curve from centipawns.
     */
    fun centipawnsToWinPercent(cp: Int): Int {
        val clamped = cp.coerceIn(-2000, 2000)
        val raw = 50.0 + 50.0 * (2.0 / (1.0 + exp(-0.00368208 * clamped)) - 1.0)
        return raw.roundToInt().coerceIn(1, 99)
    }
}

/**
 * Manages the bundled native Stockfish 19 ARM64 UCI process (jniLibs/arm64-v8a/libstockfish.so),
 * with automatic fallback to a built-in pure-Kotlin tactical engine if running on an unsupported ABI.
 */
class StockfishEngine(private val context: Context) {
    private val mutex = Mutex()
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var usingNativeStockfish = false

    val engineName: String
        get() = if (usingNativeStockfish) "Stockfish 19 NNUE" else "Built-in Fallback Engine"

    suspend fun start(): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (process != null && process!!.isAlive) return@withContext true

            val binaryFile = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
            if (!binaryFile.exists() || !binaryFile.canExecute()) {
                Log.w(TAG, "Native Stockfish not found/executable at ${binaryFile.absolutePath}; using Kotlin fallback.")
                usingNativeStockfish = false
                return@withContext true
            }

            return@withContext try {
                val pb = ProcessBuilder(binaryFile.absolutePath)
                pb.redirectErrorStream(true)
                val proc = pb.start()
                val w = BufferedWriter(OutputStreamWriter(proc.outputStream))
                val r = BufferedReader(InputStreamReader(proc.inputStream))

                process = proc
                writer = w
                reader = r

                sendLocked("uci")
                waitForTokenLocked("uciok", 4000)

                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 2)
                sendLocked("setoption name Threads value $threads")
                sendLocked("setoption name Hash value 32")
                sendLocked("setoption name MultiPV value 3")
                sendLocked("isready")
                val ready = waitForTokenLocked("readyok", 4000)
                usingNativeStockfish = ready
                if (!ready) {
                    stopLocked()
                }
                true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to launch Stockfish binary, falling back to Kotlin engine", e)
                stopLocked()
                usingNativeStockfish = false
                true
            }
        }
    }

    suspend fun analyze(
        fen: String,
        moveTimeMs: Int = 700,
        onProgress: ((List<MoveSuggestion>) -> Unit)? = null
    ): List<MoveSuggestion> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!usingNativeStockfish || process == null || !process!!.isAlive) {
                val fallback = FallbackChessEngine.analyze(fen)
                onProgress?.invoke(fallback)
                return@withContext fallback
            }

            try {
                val bestByRank = HashMap<Int, MoveSuggestion>()
                sendLocked("stop")
                sendLocked("position fen $fen")
                sendLocked("go movetime $moveTimeMs")

                val deadline = System.currentTimeMillis() + moveTimeMs + 3000L
                val r = reader ?: return@withContext emptyList()
                var lastEmitDepth = 0

                while (System.currentTimeMillis() < deadline) {
                    val line = r.readLine() ?: break
                    if (line.startsWith("bestmove")) {
                        break
                    }
                    val parsed = UciParser.parseInfoLine(line)
                    if (parsed != null && parsed.rank in 1..3) {
                        bestByRank[parsed.rank] = parsed
                        if (parsed.depth > lastEmitDepth && parsed.depth >= 6 && bestByRank.isNotEmpty()) {
                            lastEmitDepth = parsed.depth
                            onProgress?.invoke(bestByRank.values.sortedBy { it.rank })
                        }
                    }
                }
                val finalMoves = bestByRank.values.sortedBy { it.rank }
                onProgress?.invoke(finalMoves)
                finalMoves
            } catch (e: Exception) {
                Log.e(TAG, "Stockfish analyze failed", e)
                FallbackChessEngine.analyze(fen)
            }
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        mutex.withLock {
            stopLocked()
        }
    }

    private fun sendLocked(cmd: String) {
        writer?.apply {
            write(cmd)
            newLine()
            flush()
        }
    }

    private fun waitForTokenLocked(token: String, timeoutMs: Long): Boolean {
        val r = reader ?: return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val line = r.readLine() ?: return false
            if (line.trim() == token) return true
        }
        return false
    }

    private fun stopLocked() {
        try {
            writer?.write("quit\n")
            writer?.flush()
        } catch (_: Exception) {
        }
        try {
            process?.destroy()
        } catch (_: Exception) {
        }
        process = null
        writer = null
        reader = null
        usingNativeStockfish = false
    }

    companion object {
        private const val TAG = "StockfishEngine"
    }
}

/**
 * Lightweight 2-ply alpha-beta fallback engine used only on non-ARM64 emulators.
 */
object FallbackChessEngine {
    private val pieceValues = mapOf(
        PieceType.PAWN to 100,
        PieceType.KNIGHT to 320,
        PieceType.BISHOP to 330,
        PieceType.ROOK to 500,
        PieceType.QUEEN to 900,
        PieceType.KING to 20000
    )

    fun analyze(fen: String): List<MoveSuggestion> {
        val game = ChessGame.fromFen(fen)
        val moves = game.generateLegalMoves()
        if (moves.isEmpty()) return emptyList()

        val scored = moves.map { move ->
            val next = game.applyMove(move)
            val score = -negamax(next, 2, -999999, 999999)
            move to score
        }.sortedByDescending { it.second }.take(3)

        return scored.mapIndexed { idx, (move, cp) ->
            val winPct = UciParser.centipawnsToWinPercent(cp)
            val pawns = cp / 100.0
            MoveSuggestion(
                rank = idx + 1,
                uciMove = move.toUci(),
                from = move.from,
                to = move.to,
                winPercent = winPct,
                evalLabel = if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns),
                depth = 3
            )
        }
    }

    private fun negamax(game: ChessGame, depth: Int, alpha: Int, beta: Int): Int {
        if (depth == 0) return evaluate(game)
        val moves = game.generateLegalMoves()
        if (moves.isEmpty()) {
            return if (game.isKingInCheck(game.sideToMove)) -100000 - depth else 0
        }
        var a = alpha
        var best = -999999
        for (m in moves) {
            val score = -negamax(game.applyMove(m), depth - 1, -beta, -a)
            if (score > best) best = score
            if (best > a) a = best
            if (a >= beta) break
        }
        return best
    }

    private fun evaluate(game: ChessGame): Int {
        var total = 0
        for (r in 0..7) {
            for (c in 0..7) {
                val p = game.getPiece(r, c) ?: continue
                val base = pieceValues[p.type] ?: 0
                val centerBonus = if (r in 2..5 && c in 2..5) 12 else 0
                val signed = if (p.color == PieceColor.WHITE) (base + centerBonus) else -(base + centerBonus)
                total += signed
            }
        }
        return if (game.sideToMove == PieceColor.WHITE) total else -total
    }
}
