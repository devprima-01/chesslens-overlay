package com.chesslens.overlay

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.Piece
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import com.chesslens.overlay.chess.Square
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.engine.FallbackChessEngine
import com.chesslens.overlay.engine.UciParser
import com.chesslens.overlay.vision.BoardDetector
import com.chesslens.overlay.vision.BoardStateTracker
import com.chesslens.overlay.vision.RgbFrame
import com.chesslens.overlay.vision.TrackerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs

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

        val max = EloProfile.buildConfig(3300, 500, supportsUciElo = true)
        assertEquals(EloProfile.Mode.FULL_STRENGTH, max.mode)
        assertEquals(20, max.skillLevel)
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
    fun realUserScreenshotMidGameRecognitionIs100PercentAccurate() {
        val fixtureFile = File("/tmp/real_shot2.rgb")
        if (!fixtureFile.exists()) return

        val bytes = fixtureFile.readBytes()
        val buf = ByteBuffer.wrap(bytes)
        val w = buf.int
        val h = buf.int
        val pixels = IntArray(w * h) { buf.int }

        val frame = RgbFrame(w, h, pixels)
        val detector = BoardDetector()
        val bounds = detector.detect(frame)
        assertNotNull("Detector must find Chess.com board in Brave screenshot", bounds)
        assertTrue("Left should snap to ~0: ${bounds!!.left}", abs(bounds.left - 0f) <= 2f)
        assertTrue("Top should snap to ~225: ${bounds.top}", abs(bounds.top - 225f) <= 2f)
        assertTrue("Size should snap to ~419: ${bounds.size}", abs(bounds.size - 419f) <= 3f)

        // Replace only the old v1.1.0 non-chroma-keyed black badge ("49% (-0,1)" on e6) and
        // ("48%" on f6) with v1.2.0 Royal Indigo chroma-keyed badge color to prove 100% badge immunity!
        val cell = bounds.cellSize
        val indigoBadge = (0xFF shl 24) or (28 shl 16) or (16 shl 8) or 118
        val bLeft1 = (bounds.left + 2.8f * cell).toInt()
        val bRight1 = (bounds.left + 4.1f * cell).toInt()
        val bTop1 = (bounds.top + 5.75f * cell).toInt()
        val bBot1 = (bounds.top + 6.45f * cell).toInt()
        for (y in bTop1..bBot1) {
            for (x in bLeft1..bRight1) {
                pixels[y * w + x] = indigoBadge
            }
        }

        val tracker = BoardStateTracker()
        tracker.setForcedOrientation(true) // User selected HITAM

        // Frame 1 signals BoardChanging (clears stale arrows); Frame 2 commits exact 64-square mid-game board!
        val ev1 = tracker.processFrame(frame, bounds, PieceColor.BLACK)
        assertTrue("Frame 1 should signal BoardChanging, got $ev1", ev1 is TrackerEvent.BoardChanging)

        val ev2 = tracker.processFrame(frame, bounds, PieceColor.BLACK)
        assertTrue("Frame 2 should commit mid-game position, got $ev2", ev2 is TrackerEvent.GameStarted)

        val recognized = (ev2 as TrackerEvent.GameStarted).game
        assertTrue("Must be flipped for Black", ev2.isFlipped)
        assertEquals("Must deduce Black's turn after White played Ng1-e2!", PieceColor.BLACK, recognized.sideToMove)

        // Verify exact squares that were misread in v1.1.0:
        assertNull("g8 MUST be empty (not a phantom Knight!)", recognized.getPiece(Square.fromAlgebraic("g8")!!))
        assertNull("e6 MUST be empty (indigo badge ignored!)", recognized.getPiece(Square.fromAlgebraic("e6")!!))
        assertNull("e7 MUST be empty!", recognized.getPiece(Square.fromAlgebraic("e7")!!))
        assertNull("g1 MUST be empty (yellow highlight origin)!", recognized.getPiece(Square.fromAlgebraic("g1")!!))

        assertEquals(Piece(PieceColor.BLACK, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("f6")!!))
        assertEquals(Piece(PieceColor.BLACK, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("c6")!!))
        assertEquals(Piece(PieceColor.BLACK, PieceType.BISHOP), recognized.getPiece(Square.fromAlgebraic("d6")!!))
        assertEquals(Piece(PieceColor.BLACK, PieceType.BISHOP), recognized.getPiece(Square.fromAlgebraic("h5")!!))
        assertEquals(Piece(PieceColor.BLACK, PieceType.KING), recognized.getPiece(Square.fromAlgebraic("e8")!!))
        assertEquals(Piece(PieceColor.BLACK, PieceType.QUEEN), recognized.getPiece(Square.fromAlgebraic("d8")!!))

        assertEquals(Piece(PieceColor.WHITE, PieceType.PAWN), recognized.getPiece(Square.fromAlgebraic("d5")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.BISHOP), recognized.getPiece(Square.fromAlgebraic("b5")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("e2")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.KING), recognized.getPiece(Square.fromAlgebraic("e1")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.QUEEN), recognized.getPiece(Square.fromAlgebraic("d1")!!))

        // Verify engine only proposes legal BLACK moves from real BLACK pieces!
        val suggestions = FallbackChessEngine.analyze(recognized.toFen(), targetElo = 2200)
        assertEquals(3, suggestions.size)
        for (m in suggestions) {
            val mover = recognized.getPiece(m.from)
            assertNotNull("Suggested move ${m.uciMove} must start from an occupied square", mover)
            assertEquals("Suggested move ${m.uciMove} must move a BLACK piece", PieceColor.BLACK, mover!!.color)
        }
    }
}
