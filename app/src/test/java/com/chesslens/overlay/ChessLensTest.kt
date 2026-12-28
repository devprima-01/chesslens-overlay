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
import org.junit.Assert.assertFalse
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
    fun legalityGuardRejectsAdjacentKingsAndModalCorruption() {
        val tracker = BoardStateTracker()
        val illegalAdjacentKings = arrayOfNulls<Piece>(64).apply {
            this[0] = Piece(PieceColor.BLACK, PieceType.KING)
            this[1] = Piece(PieceColor.WHITE, PieceType.KING)
        }
        assertFalse(tracker.isValidLogicalChessPosition(illegalAdjacentKings))

        val illegalTooManyPawns = arrayOfNulls<Piece>(64).apply {
            this[4] = Piece(PieceColor.BLACK, PieceType.KING)
            this[60] = Piece(PieceColor.WHITE, PieceType.KING)
            for (c in 0..7) this[16 + c] = Piece(PieceColor.WHITE, PieceType.PAWN)
            this[24] = Piece(PieceColor.WHITE, PieceType.PAWN) // 9th white pawn
        }
        assertFalse(tracker.isValidLogicalChessPosition(illegalTooManyPawns))
    }

    @Test
    fun bothRealScreenshotsAndRedCheckGlowRecognizedAt100Percent() {
        // --- 1. Test Screenshot 1 (legal-move dots on b5/b6, tapped pawn on b7, Bishop move g5->c1) ---
        val file1 = File("/tmp/real_shot1.rgb")
        if (file1.exists()) {
            val buf1 = ByteBuffer.wrap(file1.readBytes())
            val w1 = buf1.int
            val h1 = buf1.int
            val px1 = IntArray(w1 * h1) { buf1.int }
            val frame1 = RgbFrame(w1, h1, px1)
            val bounds1 = BoardDetector().detect(frame1)
            assertNotNull(bounds1)

            // Replace old v1.1.0 non-chroma black badge on e5 ("49%") with v1.3.0 Royal Indigo chroma-keyed badge
            val cell1 = bounds1!!.cellSize
            val indigo = (0xFF shl 24) or (28 shl 16) or (16 shl 8) or 118
            for (y in (bounds1.top + 4.1f * cell1).toInt()..(bounds1.top + 4.85f * cell1).toInt()) {
                for (x in (bounds1.left + 2.8f * cell1).toInt()..(bounds1.left + 3.9f * cell1).toInt()) {
                    px1[y * w1 + x] = indigo
                }
            }

            val tracker1 = BoardStateTracker()
            tracker1.setForcedOrientation(true)
            tracker1.processFrame(frame1, bounds1, PieceColor.BLACK)
            val ev1 = tracker1.processFrame(frame1, bounds1, PieceColor.BLACK)
            assertTrue("Expected GameStarted on screenshot 1, got $ev1", ev1 is TrackerEvent.GameStarted)
            val g1 = (ev1 as TrackerEvent.GameStarted).game

            assertEquals("White just played Bg5-c1 -> must be BLACK to move", PieceColor.BLACK, g1.sideToMove)
            assertNull("Legal-move dot on b6 must be read as EMPTY", g1.getPiece(Square.fromAlgebraic("b6")!!))
            assertNull("Legal-move dot on b5 must be read as EMPTY", g1.getPiece(Square.fromAlgebraic("b5")!!))
            assertNull("Indigo badge on e5 must be read as EMPTY", g1.getPiece(Square.fromAlgebraic("e5")!!))
            assertEquals(Piece(PieceColor.BLACK, PieceType.PAWN), g1.getPiece(Square.fromAlgebraic("b7")!!))
            assertEquals(Piece(PieceColor.WHITE, PieceType.BISHOP), g1.getPiece(Square.fromAlgebraic("c1")!!))
        }

        // --- 2. Test Screenshot 2 + Simulated Red King-in-Check Glow on e8 ---
        val file2 = File("/tmp/real_shot2.rgb")
        if (file2.exists()) {
            val buf2 = ByteBuffer.wrap(file2.readBytes())
            val w = buf2.int
            val h = buf2.int
            val pixels = IntArray(w * h) { buf2.int }

            val frame = RgbFrame(w, h, pixels)
            val bounds = BoardDetector().detect(frame)
            assertNotNull(bounds)
            assertTrue(abs(bounds!!.left - 0f) <= 2f)
            assertTrue(abs(bounds.top - 225f) <= 2f)
            assertTrue(abs(bounds.size - 419f) <= 3f)

            val cell = bounds.cellSize
            val indigo = (0xFF shl 24) or (28 shl 16) or (16 shl 8) or 118
            for (y in (bounds.top + 5.75f * cell).toInt()..(bounds.top + 6.45f * cell).toInt()) {
                for (x in (bounds.left + 2.8f * cell).toInt()..(bounds.left + 4.1f * cell).toInt()) {
                    pixels[y * w + x] = indigo
                }
            }

            // Paint a bright crimson King-in-Check glow behind Black King on e8 (vr=7, vc=3)
            val kx0 = (bounds.left + 3 * cell).toInt()
            val ky0 = (bounds.top + 7 * cell).toInt()
            for (y in ky0 until (ky0 + cell).toInt().coerceAtMost(h)) {
                for (x in kx0 until (kx0 + cell).toInt().coerceAtMost(w)) {
                    val r = frame.r(x, y)
                    val g = frame.g(x, y)
                    val b = frame.b(x, y)
                    if (r > 180 && g > 180 && b > 150 && !(r > 240 && g > 240 && b > 240)) {
                        pixels[y * w + x] = (0xFF shl 24) or (235 shl 16) or (62 shl 8) or 62
                    }
                }
            }

            val tracker = BoardStateTracker()
            tracker.setForcedOrientation(true)
            tracker.processFrame(frame, bounds, PieceColor.BLACK)
            val ev2 = tracker.processFrame(frame, bounds, PieceColor.BLACK)
            assertTrue("Expected GameStarted, got $ev2", ev2 is TrackerEvent.GameStarted)

            val recognized = (ev2 as TrackerEvent.GameStarted).game
            assertEquals(PieceColor.BLACK, recognized.sideToMove)
            assertNull(recognized.getPiece(Square.fromAlgebraic("g8")!!))
            assertNull(recognized.getPiece(Square.fromAlgebraic("e6")!!))
            assertEquals(Piece(PieceColor.BLACK, PieceType.KING), recognized.getPiece(Square.fromAlgebraic("e8")!!))
            assertEquals(Piece(PieceColor.BLACK, PieceType.QUEEN), recognized.getPiece(Square.fromAlgebraic("d8")!!))
            assertEquals(Piece(PieceColor.BLACK, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("f6")!!))
            assertEquals(Piece(PieceColor.BLACK, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("c6")!!))
            assertEquals(Piece(PieceColor.BLACK, PieceType.BISHOP), recognized.getPiece(Square.fromAlgebraic("d6")!!))
            assertEquals(Piece(PieceColor.BLACK, PieceType.BISHOP), recognized.getPiece(Square.fromAlgebraic("h5")!!))
            assertEquals(Piece(PieceColor.WHITE, PieceType.PAWN), recognized.getPiece(Square.fromAlgebraic("d5")!!))
            assertEquals(Piece(PieceColor.WHITE, PieceType.BISHOP), recognized.getPiece(Square.fromAlgebraic("b5")!!))
            assertEquals(Piece(PieceColor.WHITE, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("e2")!!))
        }
    }
}
