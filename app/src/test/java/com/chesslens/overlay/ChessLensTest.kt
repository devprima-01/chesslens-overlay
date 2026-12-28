package com.chesslens.overlay

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.PieceColor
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
        assertTrue(parsed1.winPercent in 51..60)

        val lineMate = "info depth 14 multipv 2 score mate 3 pv d1h5 g7g6 h5e5"
        val parsedMate = UciParser.parseInfoLine(lineMate)
        assertNotNull(parsedMate)
        assertEquals(2, parsedMate!!.rank)
        assertEquals("M3", parsedMate.evalLabel)
        assertEquals(99, parsedMate.winPercent)
    }

    @Test
    fun fallbackEngineReturnsTop3Suggestions() {
        val moves = FallbackChessEngine.analyze(ChessGame.START_FEN)
        assertEquals(3, moves.size)
        assertEquals(1, moves[0].rank)
    }

    @Test
    fun boardDetectorAndTrackerAutoDetectStartAndE2E4() {
        val startGame = ChessGame.standardStart()
        val frame1 = renderSyntheticBrowserScreen(startGame, isFlipped = false)

        val detector = BoardDetector()
        val bounds = detector.detect(frame1)
        assertNotNull("Board should be detected in synthetic Chrome screen", bounds)
        assertTrue("Confidence should be high: ${bounds!!.confidence}", bounds.confidence >= 0.75f)

        val tracker = BoardStateTracker()
        val startEvent = tracker.processFrame(frame1, bounds)
        assertTrue("Expected GameStarted, got $startEvent", startEvent is TrackerEvent.GameStarted)
        assertFalse("White is at bottom -> not flipped", (startEvent as TrackerEvent.GameStarted).isFlipped)

        // Now simulate White playing e2e4
        val afterE4 = startGame.applyUciMove("e2e4")!!
        val frame2 = renderSyntheticBrowserScreen(afterE4, isFlipped = false)

        // First frame after move (debouncing)
        tracker.processFrame(frame2, bounds)
        // Second identical stable frame triggers MoveDetected
        val moveEvent = tracker.processFrame(frame2, bounds)
        assertTrue("Expected MoveDetected, got $moveEvent", moveEvent is TrackerEvent.MoveDetected)
        assertEquals("e2e4", (moveEvent as TrackerEvent.MoveDetected).lastMove.toUci())
    }

    /**
     * Renders a 360x760 synthetic portrait browser screen (dark Chrome header + centered 336x336 chessboard)
     * with classic green/cream squares and white/black pieces.
     */
    private fun renderSyntheticBrowserScreen(game: ChessGame, isFlipped: Boolean): RgbFrame {
        val w = 360
        val h = 760
        val pixels = IntArray(w * h) { 0xFF1A1E24.toInt() } // dark browser background

        val boardSize = 336
        val left = (w - boardSize) / 2 // 12
        val top = 180
        val cell = boardSize / 8 // 42

        val lightSq = 0xFFEEEED2.toInt()
        val darkSq = 0xFF769656.toInt()
        val whitePiece = 0xFFFDFDFD.toInt()
        val blackPiece = 0xFF1E1E1E.toInt()

        for (vr in 0..7) {
            for (vc in 0..7) {
                val bg = if ((vr + vc) % 2 == 0) lightSq else darkSq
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
                if (piece != null) {
                    val pColor = if (piece.color == PieceColor.WHITE) whitePiece else blackPiece
                    val cx = x0 + cell / 2
                    val cy = y0 + cell / 2
                    val radius = (cell * 0.28f).toInt()
                    for (y in (cy - radius)..(cy + radius)) {
                        for (x in (cx - radius)..(cx + radius)) {
                            val dx = x - cx
                            val dy = y - cy
                            if (dx * dx + dy * dy <= radius * radius) {
                                pixels[y * w + x] = pColor
                            }
                        }
                    }
                }
            }
        }
        return RgbFrame(w, h, pixels)
    }
}
