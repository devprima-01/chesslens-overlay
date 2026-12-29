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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random

data class MoveSuggestion(
    val rank: Int, // 1 = best (or active Gambit book / Tal move), 2 = second, 3 = third
    val uciMove: String,
    val from: Square,
    val to: Square,
    val winPercent: Int, // 0..100 for side to move
    val evalLabel: String, // e.g. "+1.4", "M3", "GAMBIT"
    val depth: Int,
    val scoreCp: Int = 0,
    val isGambitBook: Boolean = false,
    val gambitName: String? = null,
    val isTalMove: Boolean = false
)

/**
 * Pure-Kotlin Elo configuration and calibrated move selection for the full 100..3300 range.
 * Stockfish's native UCI_Elo only supports ~1320..3190, so Elo < 1320 uses MultiPV candidate
 * sampling with a calibrated centipawn-loss softmax, while 3200..3300 runs full strength.
 */
object EloProfile {
    const val MIN_ELO = 100
    const val MAX_ELO = 3300
    const val DEFAULT_ELO = 1800

    enum class Mode {
        LOW_ELO_MULTI_PV,   // 100..1319 (or fallback when engine lacks UCI_Elo)
        NATIVE_UCI_ELO,     // 1320..3190 on Stockfish 12+
        FULL_STRENGTH       // 3200..3300
    }

    data class Config(
        val clampedElo: Int,
        val mode: Mode,
        val skillLevel: Int,
        val multiPv: Int,
        val maxDepth: Int?,
        val recommendedMoveTimeMs: Int
    )

    fun clamp(elo: Int): Int = elo.coerceIn(MIN_ELO, MAX_ELO)

    fun tierLabel(elo: Int): String = when (clamp(elo)) {
        in 100..599 -> "Pemula"
        in 600..1099 -> "Casual"
        in 1100..1499 -> "Menengah"
        in 1500..1999 -> "Klub"
        in 2000..2399 -> "Master"
        in 2400..2799 -> "Grandmaster"
        in 2800..3190 -> "Super GM"
        else -> "Stockfish Penuh"
    }

    fun buildConfig(
        rawElo: Int,
        baseMoveTimeMs: Int,
        supportsUciElo: Boolean,
        nativeMinElo: Int = 1320,
        nativeMaxElo: Int = 3190,
        talMode: Boolean = false
    ): Config {
        val elo = clamp(rawElo)
        val minPv = if (talMode) 6 else 3
        return when {
            elo >= 3200 -> Config(
                clampedElo = elo,
                mode = Mode.FULL_STRENGTH,
                skillLevel = 20,
                multiPv = minPv,
                maxDepth = null,
                recommendedMoveTimeMs = baseMoveTimeMs.coerceAtLeast(350)
            )
            supportsUciElo && elo in nativeMinElo..nativeMaxElo -> Config(
                clampedElo = elo,
                mode = Mode.NATIVE_UCI_ELO,
                skillLevel = 20,
                multiPv = minPv,
                maxDepth = null,
                recommendedMoveTimeMs = baseMoveTimeMs.coerceIn(220, 1200)
            )
            else -> {
                // Smoothly scale depth and MultiPV pool for Elo 100..1319 (or Stockfish 11 Lite)
                val normalized = ((elo - MIN_ELO).toFloat() / (3190 - MIN_ELO)).coerceIn(0f, 1f)
                val skill = (normalized * 20f).roundToInt().coerceIn(0, 20)
                val multiPv = maxOf(
                    minPv,
                    when {
                        elo < 500 -> 10
                        elo < 1000 -> 8
                        elo < 1400 -> 6
                        else -> 3
                    }
                )
                val maxDepth = when {
                    elo < 400 -> 2
                    elo < 800 -> 3
                    elo < 1200 -> 4
                    elo < 1600 -> 6
                    elo < 2200 -> 9
                    else -> null
                }
                val timeMs = when {
                    elo < 800 -> 220
                    elo < 1400 -> 320
                    else -> baseMoveTimeMs.coerceIn(250, 1200)
                }
                Config(
                    clampedElo = elo,
                    mode = Mode.LOW_ELO_MULTI_PV,
                    skillLevel = skill,
                    multiPv = multiPv,
                    maxDepth = maxDepth,
                    recommendedMoveTimeMs = timeMs
                )
            }
        }
    }

    /**
     * Selects 3 human-appropriate candidate moves from a MultiPV pool for the target Elo.
     * Seeded deterministically by FEN + Elo so arrows don't jitter wildly between identical scans.
     */
    fun selectMovesForElo(
        candidates: List<MoveSuggestion>,
        targetElo: Int,
        fenSeed: String
    ): List<MoveSuggestion> {
        if (candidates.size <= 3 || targetElo >= 1600) {
            return candidates.sortedBy { it.rank }.take(3).mapIndexed { idx, m ->
                m.copy(rank = idx + 1)
            }
        }

        val sorted = candidates.distinctBy { it.uciMove }.sortedByDescending { it.scoreCp }
        val bestScore = sorted.first().scoreCp

        // Target expected centipawn loss per Elo tier
        val temperatureCp = when {
            targetElo < 300 -> 320.0
            targetElo < 600 -> 210.0
            targetElo < 900 -> 130.0
            targetElo < 1200 -> 75.0
            targetElo < 1400 -> 42.0
            else -> 22.0
        }

        // At very low Elo, occasionally drop the #1 move so recommendations feel realistic
        val targetBestDrop = when {
            targetElo < 300 -> 160
            targetElo < 600 -> 90
            targetElo < 900 -> 45
            else -> 0
        }

        val rng = Random((fenSeed + "#" + (targetElo / 50)).hashCode())
        val remaining = sorted.toMutableList()
        val picked = ArrayList<MoveSuggestion>(3)

        repeat(minOf(3, remaining.size)) { pickIdx ->
            val weights = DoubleArray(remaining.size) { i ->
                val cpLoss = (bestScore - remaining[i].scoreCp).coerceAtLeast(0)
                val targetLoss = if (pickIdx == 0) targetBestDrop else targetBestDrop / 2
                val delta = kotlin.math.abs(cpLoss - targetLoss)
                exp(-delta / temperatureCp)
            }
            val total = weights.sum()
            var r = rng.nextDouble() * total
            var chosenIdx = 0
            for (i in weights.indices) {
                r -= weights[i]
                if (r <= 0.0) {
                    chosenIdx = i
                    break
                }
            }
            picked.add(remaining.removeAt(chosenIdx))
        }

        return picked.sortedByDescending { it.scoreCp }
            .mapIndexed { idx, m -> m.copy(rank = idx + 1) }
    }
}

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

        val (winPct, evalText, cpScore) = if (scoreType == "mate") {
            val pct = if (scoreVal > 0) 99 else 1
            val label = if (scoreVal > 0) "M$scoreVal" else "-M${-scoreVal}"
            val pseudoCp = if (scoreVal > 0) 10000 - scoreVal * 10 else -10000 - scoreVal * 10
            Triple(pct, label, pseudoCp)
        } else {
            val pct = centipawnsToWinPercent(scoreVal)
            val pawns = scoreVal / 100.0
            val label = if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns)
            Triple(pct, label, scoreVal)
        }

        return MoveSuggestion(
            rank = rank,
            uciMove = uci,
            from = from,
            to = to,
            winPercent = winPct,
            evalLabel = evalText,
            depth = depth,
            scoreCp = cpScore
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
 * Mikhail Tal ("The Magician from Riga") tactical candidate re-ranker:
 * Evaluates a MultiPV Stockfish pool and promotes aggressive checks, sound/speculative piece & pawn
 * sacrifices into enemy territory, king-ring attacks, and central/flank pawn storms, while penalizing
 * dry Queen trades — strictly bounded by an anti-blunder centipawn window so it never blunders mate
 * or hangs material without compensation. Keeps Stockfish's objective #1 line at #2 as a safe backup.
 */
object TalStyleEvaluator {
    private fun pieceValue(type: PieceType?): Int = when (type) {
        PieceType.PAWN -> 100
        PieceType.KNIGHT -> 320
        PieceType.BISHOP -> 330
        PieceType.ROOK -> 500
        PieceType.QUEEN -> 900
        PieceType.KING -> 20000
        null -> 0
    }

    private data class ScoredCandidate(
        val cand: MoveSuggestion,
        val bonus: Int,
        val eligible: Boolean
    )

    fun rerankForTal(fen: String, candidates: List<MoveSuggestion>): List<MoveSuggestion> {
        val distinct = candidates.distinctBy { it.uciMove }.sortedByDescending { it.scoreCp }
        if (distinct.isEmpty()) return emptyList()

        val best = distinct.first()
        // Never delay an already-found forced checkmate for us!
        if (best.scoreCp >= 8500) {
            return distinct.take(3).mapIndexed { idx, m ->
                m.copy(rank = idx + 1, isTalMove = (idx == 0))
            }
        }

        val game = try {
            ChessGame.fromFen(fen)
        } catch (_: Exception) {
            return distinct.take(3).mapIndexed { idx, m ->
                m.copy(rank = idx + 1, isTalMove = (idx == 0))
            }
        }

        val legalMoves = game.generateLegalMoves()
        val us = game.sideToMove
        val enemy = us.opposite()
        val enemyKing = game.findKing(enemy)
        val baseKingRingAttacks = countKingRingAttacks(game, enemyKing, us)

        val scored = distinct.map { cand ->
            val legal = legalMoves.firstOrNull { it.toUci() == cand.uciMove }
            if (legal == null) {
                ScoredCandidate(cand, bonus = 0, eligible = (cand == best))
            } else {
                val moving = game.getPiece(legal.from)
                val captured = if (legal.isEnPassant) {
                    com.chesslens.overlay.chess.Piece(enemy, PieceType.PAWN)
                } else {
                    game.getPiece(legal.to)
                }
                val nextGame = game.applyMove(legal)
                val givesCheck = nextGame.isKingInCheck(enemy)

                val movingVal = pieceValue(moving?.type)
                val capturedVal = pieceValue(captured?.type)
                val attackedByEnemy = nextGame.isSquareAttacked(legal.to.row, legal.to.col, enemy)
                val isPieceSacrifice = attackedByEnemy && movingVal >= 320 && (movingVal - capturedVal) >= 200
                val isMinorOrPawnSac = attackedByEnemy && movingVal > capturedVal && !isPieceSacrifice

                val kingDist = if (enemyKing != null) {
                    maxOf(
                        kotlin.math.abs(legal.to.row - enemyKing.row),
                        kotlin.math.abs(legal.to.col - enemyKing.col)
                    )
                } else {
                    7
                }
                val kingRingDelta = countKingRingAttacks(nextGame, enemyKing, us) - baseKingRingAttacks

                var bonus = 0
                if (givesCheck) bonus += 75
                if (isPieceSacrifice) bonus += 95
                if (isMinorOrPawnSac) bonus += 58
                if (kingDist <= 1) bonus += 55 else if (kingDist == 2) bonus += 35
                if (kingRingDelta > 0) bonus += (kingRingDelta * 18).coerceAtMost(54)
                if (captured != null) bonus += 24

                val advancesIntoEnemyHalf = if (us == PieceColor.WHITE) {
                    legal.to.row <= 3 && legal.to.row < legal.from.row
                } else {
                    legal.to.row >= 4 && legal.to.row > legal.from.row
                }
                if (advancesIntoEnemyHalf) {
                    bonus += if (moving?.type == PieceType.PAWN) 26 else 16
                }

                // Tal loved O-O-O followed by an all-out kingside storm!
                if (legal.isCastling && legal.to.col == 2) {
                    bonus += 24
                }

                // Penalize dry Queen trades & passive retreats when attacking
                if (moving?.type == PieceType.QUEEN && captured?.type == PieceType.QUEEN && !givesCheck) {
                    bonus -= 75
                }
                val isPassiveRetreat = !givesCheck && captured == null && (
                    (us == PieceColor.WHITE && legal.to.row > legal.from.row) ||
                        (us == PieceColor.BLACK && legal.to.row < legal.from.row)
                    )
                if (isPassiveRetreat) {
                    bonus -= 18
                }

                val isHighEnergy = givesCheck || isPieceSacrifice || isMinorOrPawnSac || kingDist <= 2 || kingRingDelta >= 2
                val maxDropCp = if (isHighEnergy) 115 else 65
                val cpDrop = best.scoreCp - cand.scoreCp
                val notMateBlunder = cand.scoreCp > -8000
                val notCollapse = !(best.scoreCp > -350 && cand.scoreCp < -550)
                val eligible = (cand == best) || (notMateBlunder && notCollapse && cpDrop <= maxDropCp)

                ScoredCandidate(cand, bonus = bonus, eligible = eligible)
            }
        }

        val talWinner = scored
            .filter { it.eligible }
            .maxByOrNull { it.cand.scoreCp + it.bonus }
            ?.cand ?: best

        val result = ArrayList<MoveSuggestion>(3)
        result.add(talWinner.copy(rank = 1, isTalMove = true))

        // Always keep Stockfish's #1 objective safe move at #2 when Tal picks an aggressive alternative!
        if (talWinner.uciMove != best.uciMove) {
            result.add(best.copy(rank = 2, isTalMove = false))
        }

        for (sc in scored.sortedByDescending { it.cand.scoreCp + it.bonus / 2 }) {
            if (result.size >= 3) break
            if (result.none { it.uciMove == sc.cand.uciMove }) {
                result.add(sc.cand.copy(rank = result.size + 1, isTalMove = false))
            }
        }

        return result
    }

    private fun countKingRingAttacks(game: ChessGame, kingSq: Square?, attacker: PieceColor): Int {
        if (kingSq == null) return 0
        var count = 0
        for (dr in -1..1) {
            for (dc in -1..1) {
                val r = kingSq.row + dr
                val c = kingSq.col + dc
                if (r in 0..7 && c in 0..7 && game.isSquareAttacked(r, c, attacker)) {
                    count++
                }
            }
        }
        return count
    }
}

/**
 * Manages the bundled native Stockfish ARM64 UCI process (jniLibs/arm64-v8a/libstockfish.so)
 * with instant non-blocking search cancellation, dynamic Elo 100..3300, and Mikhail Tal mode.
 */
class StockfishEngine(private val context: Context) {
    private val readMutex = Mutex()
    private val writeLock = Any()

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null
    private var usingNativeStockfish = false

    private var supportsUciElo = false
    private var nativeMinElo = 1320
    private var nativeMaxElo = 3190
    private var appliedConfig: EloProfile.Config? = null

    private val activeGeneration = AtomicInteger(0)

    @Volatile var targetElo: Int = EloProfile.DEFAULT_ELO
        private set

    val engineName: String
        get() = if (usingNativeStockfish) {
            if (supportsUciElo) "Stockfish 19 NNUE" else "Stockfish 11 ARM64"
        } else {
            "Fallback Engine"
        }

    fun setTargetElo(elo: Int) {
        targetElo = EloProfile.clamp(elo)
    }

    /**
     * Immediately interrupts any ongoing Stockfish search so the next position starts
     * without waiting for the previous movetime to expire.
     */
    fun interruptSearch() {
        activeGeneration.incrementAndGet()
        synchronized(writeLock) {
            try {
                writer?.apply {
                    write("stop\n")
                    flush()
                }
            } catch (_: Exception) {
            }
        }
    }

    suspend fun start(): Boolean = withContext(Dispatchers.IO) {
        readMutex.withLock {
            if (process != null && process!!.isAlive) return@withContext true

            val binaryFile = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
            if (!binaryFile.exists() || !binaryFile.canExecute()) {
                Log.w(TAG, "Native Stockfish not found at ${binaryFile.absolutePath}; using Kotlin fallback.")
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
                supportsUciElo = false
                nativeMinElo = 1320
                nativeMaxElo = 3190
                appliedConfig = null

                sendLocked("uci")
                parseUciCapabilitiesLocked(4000)

                val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 2)
                sendLocked("setoption name Threads value $threads")
                sendLocked("setoption name Hash value 32")

                val initialConfig = EloProfile.buildConfig(
                    rawElo = targetElo,
                    baseMoveTimeMs = 500,
                    supportsUciElo = supportsUciElo,
                    nativeMinElo = nativeMinElo,
                    nativeMaxElo = nativeMaxElo
                )
                applyConfigLocked(initialConfig)

                sendLocked("isready")
                val ready = waitForTokenLocked("readyok", 4000)
                usingNativeStockfish = ready
                if (!ready) stopLocked()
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
        moveTimeMs: Int = 500,
        talMode: Boolean = false,
        onProgress: ((List<MoveSuggestion>) -> Unit)? = null
    ): List<MoveSuggestion> = withContext(Dispatchers.IO) {
        // Pre-empt any currently running search immediately (do NOT wait for readMutex first!)
        val myGen = activeGeneration.incrementAndGet()
        synchronized(writeLock) {
            try {
                writer?.apply {
                    write("stop\n")
                    flush()
                }
            } catch (_: Exception) {
            }
        }

        readMutex.withLock {
            if (activeGeneration.get() != myGen) return@withContext emptyList()

            val config = EloProfile.buildConfig(
                rawElo = targetElo,
                baseMoveTimeMs = moveTimeMs,
                supportsUciElo = supportsUciElo,
                nativeMinElo = nativeMinElo,
                nativeMaxElo = nativeMaxElo,
                talMode = talMode
            )

            if (!usingNativeStockfish || process == null || !process!!.isAlive) {
                val fallback = FallbackChessEngine.analyze(fen, config.clampedElo, talMode)
                if (activeGeneration.get() == myGen) onProgress?.invoke(fallback)
                return@withContext fallback
            }

            try {
                // Reconfigure engine options immediately when Elo slider or PlayStyle changes
                if (appliedConfig?.mode != config.mode ||
                    appliedConfig?.clampedElo != config.clampedElo ||
                    appliedConfig?.multiPv != config.multiPv ||
                    appliedConfig?.skillLevel != config.skillLevel
                ) {
                    applyConfigLocked(config)
                    sendLocked("isready")
                    waitForTokenLocked("readyok", 1500)
                }

                if (activeGeneration.get() != myGen) return@withContext emptyList()

                val bestByRank = HashMap<Int, MoveSuggestion>()
                sendLocked("position fen $fen")
                val goCmd = if (config.maxDepth != null) {
                    "go depth ${config.maxDepth} movetime ${config.recommendedMoveTimeMs}"
                } else {
                    "go movetime ${config.recommendedMoveTimeMs}"
                }
                sendLocked(goCmd)

                val deadline = System.currentTimeMillis() + config.recommendedMoveTimeMs + 2500L
                val r = reader ?: return@withContext emptyList()
                var lastEmitDepth = 0
                var lastEmitTime = 0L

                while (System.currentTimeMillis() < deadline) {
                    val line = r.readLine() ?: break
                    if (line.startsWith("bestmove")) {
                        break
                    }
                    if (activeGeneration.get() != myGen) {
                        // Drain until bestmove so the stream stays strictly synchronized for the next search
                        continue
                    }
                    val parsed = UciParser.parseInfoLine(line)
                    if (parsed != null && parsed.rank in 1..config.multiPv) {
                        bestByRank[parsed.rank] = parsed
                        val now = System.currentTimeMillis()
                        val shouldEmit = (config.mode != EloProfile.Mode.LOW_ELO_MULTI_PV || talMode) &&
                            bestByRank.isNotEmpty() &&
                            ((parsed.depth > lastEmitDepth && parsed.depth >= 3) || (now - lastEmitTime) > 110L)
                        if (shouldEmit) {
                            lastEmitDepth = parsed.depth
                            lastEmitTime = now
                            val currentPool = bestByRank.values.sortedBy { it.rank }
                            val currentTop = if (talMode) {
                                TalStyleEvaluator.rerankForTal(fen, currentPool)
                            } else {
                                currentPool.take(3).mapIndexed { idx, m -> m.copy(rank = idx + 1) }
                            }
                            onProgress?.invoke(currentTop)
                        }
                    }
                }

                if (activeGeneration.get() != myGen) return@withContext emptyList()

                val rawPool = bestByRank.values.sortedBy { it.rank }
                val finalMoves = when {
                    talMode -> TalStyleEvaluator.rerankForTal(fen, rawPool)
                    config.mode == EloProfile.Mode.LOW_ELO_MULTI_PV ->
                        EloProfile.selectMovesForElo(rawPool, config.clampedElo, fen)
                    else -> rawPool.take(3).mapIndexed { idx, m -> m.copy(rank = idx + 1) }
                }
                onProgress?.invoke(finalMoves)
                finalMoves
            } catch (e: Exception) {
                Log.e(TAG, "Stockfish analyze failed", e)
                val fallback = FallbackChessEngine.analyze(fen, config.clampedElo, talMode)
                if (activeGeneration.get() == myGen) onProgress?.invoke(fallback)
                fallback
            }
        }
    }

    suspend fun stop() = withContext(Dispatchers.IO) {
        interruptSearch()
        readMutex.withLock {
            stopLocked()
        }
    }

    private fun applyConfigLocked(config: EloProfile.Config) {
        sendLocked("setoption name MultiPV value ${config.multiPv}")
        when (config.mode) {
            EloProfile.Mode.FULL_STRENGTH -> {
                if (supportsUciElo) sendLocked("setoption name UCI_LimitStrength value false")
                sendLocked("setoption name Skill Level value 20")
            }
            EloProfile.Mode.NATIVE_UCI_ELO -> {
                sendLocked("setoption name UCI_LimitStrength value true")
                sendLocked("setoption name UCI_Elo value ${config.clampedElo}")
            }
            EloProfile.Mode.LOW_ELO_MULTI_PV -> {
                if (supportsUciElo) sendLocked("setoption name UCI_LimitStrength value false")
                sendLocked("setoption name Skill Level value ${config.skillLevel}")
            }
        }
        appliedConfig = config
    }

    private fun parseUciCapabilitiesLocked(timeoutMs: Long) {
        val r = reader ?: return
        val minRegex = Regex("\\bmin\\s+(\\d+)")
        val maxRegex = Regex("\\bmax\\s+(\\d+)")
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val line = r.readLine() ?: return
            val trimmed = line.trim()
            if (trimmed.startsWith("option name UCI_Elo")) {
                supportsUciElo = true
                minRegex.find(trimmed)?.groupValues?.get(1)?.toIntOrNull()?.let { nativeMinElo = it }
                maxRegex.find(trimmed)?.groupValues?.get(1)?.toIntOrNull()?.let { nativeMaxElo = it }
            } else if (trimmed == "uciok") {
                return
            }
        }
    }

    private fun sendLocked(cmd: String) {
        synchronized(writeLock) {
            writer?.apply {
                write(cmd)
                newLine()
                flush()
            }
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
        synchronized(writeLock) {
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
            appliedConfig = null
        }
    }

    companion object {
        private const val TAG = "StockfishEngine"
    }
}

/**
 * Lightweight alpha-beta fallback engine used only if the native Stockfish binary is unavailable.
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

    fun analyze(fen: String, targetElo: Int = 1800, talMode: Boolean = false): List<MoveSuggestion> {
        val game = ChessGame.fromFen(fen)
        val moves = game.generateLegalMoves()
        if (moves.isEmpty()) return emptyList()

        val searchDepth = if (targetElo < 800) 1 else 2
        val poolSize = when {
            talMode -> 8
            targetElo < 1200 -> 8
            else -> 3
        }
        val scored = moves.map { move ->
            val next = game.applyMove(move)
            val score = -negamax(next, searchDepth, -999999, 999999)
            move to score
        }.sortedByDescending { it.second }.take(poolSize)

        val candidates = scored.mapIndexed { idx, (move, cp) ->
            val winPct = UciParser.centipawnsToWinPercent(cp)
            val pawns = cp / 100.0
            MoveSuggestion(
                rank = idx + 1,
                uciMove = move.toUci(),
                from = move.from,
                to = move.to,
                winPercent = winPct,
                evalLabel = if (pawns >= 0) String.format("+%.1f", pawns) else String.format("%.1f", pawns),
                depth = searchDepth + 1,
                scoreCp = cp
            )
        }
        return if (talMode) {
            TalStyleEvaluator.rerankForTal(fen, candidates)
        } else {
            EloProfile.selectMovesForElo(candidates, targetElo, fen)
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
