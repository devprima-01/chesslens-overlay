package com.chesslens.overlay

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.engine.FallbackChessEngine
import com.chesslens.overlay.engine.UciParser
import com.chesslens.overlay.vision.BoardDetector
import com.chesslens.overlay.vision.BoardStateTracker
import com.chesslens.overlay.vision.RgbFrame
import com.chesslens.overlay.vision.TrackerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChessLensTest {

    @Test
    fun chessGameStartAndLegalMoves() {
        val game = ChessGame.standardStart()
        assertEquals(ChessGame.START_FEN, game.toFen())
        assertEquals(20, game.generateLegalMoves().size)

        val afterE4 = game.applyUciMove("e2e4")
        assertNotNull(afterE4)
        assertEquals(PieceColor.BLACK, afterE4!!.sideToMove)
        assertTrue(afterE4.toFen().contains(" e3 "))
        assertEquals(20, afterE4.generateLegalMoves().size)
    }

    @Test
    fun uciParserParsesMultiPvAndMate() {
        val line1 = "info depth 18 seldepth 24 multipv 1 score cp 42 nodes 512000 pv e2e4 e7e5 g1f3"
        val parsed1 = UciParser.parseInfoLine(line1)
        assertNotNull(parsed1)
        assertEquals(1, parsed1!!.rank)
        assertEquals("e2e4", parsed1.uciMove)
        assertEquals(42, parsed1.scoreCp)
        assertTrue(parsed1.winPercent in 51..60)

        val lineMate = "info depth 14 multipv 2 score mate 3 pv d1h5 g7g6 h5e5"
        val parsedMate = UciParser.parseInfoLine(lineMate)
        assertNotNull(parsedMate)
        assertEquals(2, parsedMate!!.rank)
        assertEquals("M3", parsedMate.evalLabel)
        assertEquals(99, parsedMate.winPercent)
    }

    @Test
    fun eloProfileCovers100To3300() {
        val low = EloProfile.buildConfig(100, 500, supportsUciElo = true)
        assertEquals(EloProfile.Mode.LOW_ELO_MULTI_PV, low.mode)
        assertTrue(low.multiPv >= 8)

        val mid = EloProfile.buildConfig(1800, 500, supportsUciElo = true)
        assertEquals(EloProfile.Mode.NATIVE_UCI_ELO, mid.mode)
        assertEquals(1800, mid.clampedElo)

        val liteMid = EloProfile.buildConfig(1800, 500, supportsUciElo = false)
        assertEquals(EloProfile.Mode.LOW_ELO_MULTI_PV, liteMid.mode)

        val max = EloProfile.buildConfig(3300, 500, supportsUciElo = true)
        assertEquals(EloProfile.Mode.FULL_STRENGTH, max.mode)
        assertEquals(20, max.skillLevel)

        assertEquals("Pemula", EloProfile.tierLabel(250))
        assertEquals("Stockfish Penuh", EloProfile.tierLabel(3300))
    }

    @Test
    fun fallbackEngineReturnsTop3SuggestionsAtLowAndHighElo() {
        val lowMoves = FallbackChessEngine.analyze(ChessGame.START_FEN, targetElo = 300)
        assertEquals(3, lowMoves.size)
        assertEquals(1, lowMoves[0].rank)

        val highMoves = FallbackChessEngine.analyze(ChessGame.START_FEN, targetElo = 2800)
        assertEquals(3, highMoves.size)
        assertEquals(1, highMoves[0].rank)
    }

    @Test
    fun boardDetectorAndTrackerAutoDetectStartAndE2E4WithOutlinedWhitePieces() {
        val startGame = ChessGame.standardStart()
        val frame1 = renderSyntheticBrowserScreen(startGame, isFlipped = false)

        val detector = BoardDetector()
        val bounds = detector.detect(frame1)
        assertNotNull("Board should be detected in synthetic Chrome screen", bounds)
        assertTrue("Confidence should be high: ${bounds!!.confidence}", bounds.confidence >= 0.75f)
        assertTrue("isStillValid should return true for locked board", detector.isStillValid(frame1, bounds))

        val tracker = BoardStateTracker()
        val startEvent = tracker.processFrame(frame1, bounds)
        assertTrue("Expected GameStarted, got $startEvent", startEvent is TrackerEvent.GameStarted)
        assertFalse("White is at bottom -> not flipped", (startEvent as TrackerEvent.GameStarted).isFlipped)

        // Simulate White playing e2e4 with yellow last-move highlights + a legal move dot on b6
        val afterE4 = startGame.applyUciMove("e2e4")!!
        val frame2 = renderSyntheticBrowserScreen(
            afterE4,
            isFlipped = false,
            highlighted = setOf(Pair(6, 4), Pair(4, 4)),
            dotSquare = Pair(5, 1)
        )

        tracker.processFrame(frame2, bounds) // debounce frame 1
        val moveEvent = tracker.processFrame(frame2, bounds) // stable frame 2
        assertTrue("Expected MoveDetected, got $moveEvent", moveEvent is TrackerEvent.MoveDetected)
        assertEquals("e2e4", (moveEvent as TrackerEvent.MoveDetected).lastMove.toUci())
    }

    @Test
    fun blackOrientationDetectedCorrectlyWithOutlinedWhitePieces() {
        val startGame = ChessGame.standardStart()
        val blackBottomFrame = renderSyntheticBrowserScreen(startGame, isFlipped = true)

        val detector = BoardDetector()
        val bounds = detector.detect(blackBottomFrame)
        assertNotNull(bounds)

        val tracker = BoardStateTracker()
        val startEvent = tracker.processFrame(blackBottomFrame, bounds!!)
        assertTrue("Expected GameStarted, got $startEvent", startEvent is TrackerEvent.GameStarted)
        assertTrue("Black is at bottom -> must be flipped=true", (startEvent as TrackerEvent.GameStarted).isFlipped)
    }

    /**
     * Renders a 360x760 synthetic portrait browser screen (dark Brave header + centered 336x336 chessboard)
     * with Chess.com-style green/cream squares, dark-outlined WHITE pieces, solid dark BLACK pieces,
     * optional yellow highlights, and optional translucent legal-move dot.
     */
    private fun renderSyntheticBrowserScreen(
        game: ChessGame,
        isFlipped: Boolean,
        highlighted: Set<Pair<Int, Int>> = emptySet(),
        dotSquare: Pair<Int, Int>? = null
    ): RgbFrame {
        val w = 360
        val h = 760
        val pixels = IntArray(w * h) { 0xFF1A1E24.toInt() }

        val boardSize = 336
        val left = (w - boardSize) / 2
        val top = 180
        val cell = boardSize / 8 // 42

        val lightSq = 0xFFEEEED2.toInt()
        val darkSq = 0xFF769656.toInt()
        val lightHl = 0xFFF6F669.toInt()
        val darkHl = 0xFFBACA2B.toInt()
        val whiteFill = 0xFFF8F8F8.toInt()
        val whiteOutline = 0xFF2B2B2B.toInt()
        val blackFill = 0xFF34363A.toInt()

        for (vr in 0..7) {
            for (vc in 0..7) {
                val isLight = (vr + vc) % 2 == 0
                val isHl = Pair(vr, vc) in highlighted
                val bg = when {
                    isHl && isLight -> lightHl
                    isHl && !isLight -> darkHl
                    isLight -> lightSq
                    else -> darkSq
                }
                val x0 = left + vc * cell
                val y0 = top + vr * cell
                for (y in y0 until y0 + cell) {
                    for (x in x0 until x0 + cell) {
                        pixels[y * w + x] = bg
                    }
                }

                val lr = if (isFlipped) 7 - vr else vr
                val lc = if (isFlipped) 7 - vc else vc
                val piece = game.getPiece(lr, lc)
                val cx = x0 + cell / 2
                val cy = y0 + cell / 2
                if (piece != null) {
                    val radius = (cell * 0.30f).toInt()
                    val innerR = radius - 3
                    for (y in (cy - radius)..(cy + radius)) {
                        for (x in (cx - radius)..(cx + radius)) {
                            val dx = x - cx
                            val dy = y - cy
                            val d2 = dx * dx + dy * dy
                            if (d2 <= radius * radius) {
                                pixels[y * w + x] = if (piece.color == PieceColor.WHITE) {
                                    if (d2 >= innerR * innerR) whiteOutline else whiteFill
                                } else {
                                    blackFill
                                }
                            }
                        }
                    }
                } else if (dotSquare == Pair(vr, vc)) {
                    val dotR = 5
                    for (y in (cy - dotR)..(cy + dotR)) {
                        for (x in (cx - dotR)..(cx + dotR)) {
                            val dx = x - cx
                            val dy = y - cy
                            if (dx * dx + dy * dy <= dotR * dotR) {
                                pixels[y * w + x] = 0xFF9EA08A.toInt()
                            }
                        }
                    }
                }
            }
        }
        return RgbFrame(w, h, pixels)
    }
}
