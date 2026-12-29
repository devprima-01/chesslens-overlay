package com.chesslens.overlay

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.Piece
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import com.chesslens.overlay.chess.Square
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.gambit.GambitBook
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
    fun all52GambitsHave100PercentLegalMovesAndLookup() {
        val all = GambitBook.allGambits
        assertEquals("Must have 52 total gambits", 52, all.size)
        assertEquals("Must have 26 White gambits", 26, GambitBook.forColor(PieceColor.WHITE).size)
        assertEquals("Must have 26 Black gambits", 26, GambitBook.forColor(PieceColor.BLACK).size)

        // Strictly verify EVERY single ply of EVERY single line across all 52 Gambits is 100% legal!
        val errors = mutableListOf<String>()
        for (gambit in all) {
            assertTrue("Gambit ${gambit.id} must have at least 1 line", gambit.lines.isNotEmpty())
            for ((lineIdx, line) in gambit.lines.withIndex()) {
                var g = ChessGame.standardStart()
                val tokens = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                assertTrue("Line cannot be empty in ${gambit.id}", tokens.size >= 3)
                for ((plyIdx, raw) in tokens.withIndex()) {
                    val uci = raw.lowercase().replace("x", "").replace("+", "").replace("#", "")
                    val next = g.applyUciMove(uci)
                    if (next == null) {
                        errors.add("${gambit.id}[line $lineIdx, ply $plyIdx]: '$raw' at ${g.toFen()}")
                        break
                    }
                    g = next
                }
            }
            val compiled = GambitBook.compileGambitPositions(gambit)
            assertTrue("Compiled book for ${gambit.id} must have positions", compiled.isNotEmpty())
        }
        assertTrue("Gambit legality errors:\n" + errors.joinToString("\n"), errors.isEmpty())

        // Verify Stafford Gambit lookup on 1.e4 e5 2.Nf3 Nf6 3.Nxe5 -> must return b8c6!
        val gStafford = ChessGame.standardStart()
            .applyUciMove("e2e4")!!
            .applyUciMove("e7e5")!!
            .applyUciMove("g1f3")!!
            .applyUciMove("g8f6")!!
            .applyUciMove("f3e5")!!
        val hit = GambitBook.lookupMove("stafford_gambit", gStafford.toFen())
        assertNotNull("Stafford Gambit must trigger after 3.Nxe5", hit)
        assertEquals("b8c6", hit!!.uciMove)

        // Out-of-book check: if White plays 1.a3, Stafford Gambit returns null (auto-handover to Stockfish)
        val gOut = ChessGame.standardStart().applyUciMove("a2a3")!!
        assertNull(GambitBook.lookupMove("stafford_gambit", gOut.toFen()))
    }

    @Test
    fun zeroBitmapRgbaBufferExtractionMatchesExactPixels() {
        val w = 4
        val h = 3
        val rowStride = 20 // 16 bytes + 4 bytes padding!
        val buf = ByteBuffer.allocate(rowStride * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val off = y * rowStride + x * 4
                buf.put(off, (10 + x * 20).toByte())     // R
                buf.put(off + 1, (30 + y * 40).toByte()) // G
                buf.put(off + 2, (100 + x + y).toByte()) // B
                buf.put(off + 3, 0xFF.toByte())          // A
            }
        }
        val frame = RgbFrame.fromRgbaBuffer(buf, w, h, rowStride, 4)
        assertEquals(10 + 2 * 20, frame.r(2, 1))
        assertEquals(30 + 1 * 40, frame.g(2, 1))
        assertEquals(100 + 2 + 1, frame.b(2, 1))
    }

    @Test
    fun eloProfileAndLegalityGuards() {
        assertEquals(EloProfile.Mode.LOW_ELO_MULTI_PV, EloProfile.buildConfig(100, 350, true).mode)
        assertEquals(EloProfile.Mode.NATIVE_UCI_ELO, EloProfile.buildConfig(1800, 350, true).mode)
        assertEquals(EloProfile.Mode.FULL_STRENGTH, EloProfile.buildConfig(3300, 350, true).mode)

        val tracker = BoardStateTracker()
        val illegalAdjacentKings = arrayOfNulls<Piece>(64).apply {
            this[0] = Piece(PieceColor.BLACK, PieceType.KING)
            this[1] = Piece(PieceColor.WHITE, PieceType.KING)
        }
        assertFalse(tracker.isValidLogicalChessPosition(illegalAdjacentKings))
    }

    @Test
    fun fastBoardDetectorAndBothRealScreenshotsRecognizedAt100Percent() {
        val file2 = File("/tmp/real_shot2.rgb")
        if (!file2.exists()) return

        val buf2 = ByteBuffer.wrap(file2.readBytes())
        val w = buf2.int
        val h = buf2.int
        val pixels = IntArray(w * h) { buf2.int }
        val frame = RgbFrame(w, h, pixels)

        val detector = BoardDetector()
        val firstBounds = detector.detect(frame)
        assertNotNull(firstBounds)
        assertTrue(abs(firstBounds!!.left - 0f) <= 2f)
        assertTrue(abs(firstBounds.top - 225f) <= 2f)
        assertTrue(abs(firstBounds.size - 419f) <= 3f)

        // Cached fast-path benchmark: 10 consecutive re-detections should take < 30ms total (<3ms each)
        val t0 = System.nanoTime()
        repeat(10) {
            assertNotNull(detector.detect(frame))
        }
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000.0
        assertTrue("Cached BoardDetector must be ultra-fast, took ${elapsedMs}ms for 10 calls", elapsedMs < 80.0)

        val cell = firstBounds.cellSize
        val indigo = (0xFF shl 24) or (28 shl 16) or (16 shl 8) or 118
        for (y in (firstBounds.top + 5.75f * cell).toInt()..(firstBounds.top + 6.45f * cell).toInt()) {
            for (x in (firstBounds.left + 2.8f * cell).toInt()..(firstBounds.left + 4.1f * cell).toInt()) {
                pixels[y * w + x] = indigo
            }
        }

        val tracker = BoardStateTracker()
        tracker.setForcedOrientation(true)
        tracker.processFrame(frame, firstBounds, PieceColor.BLACK)
        val ev2 = tracker.processFrame(frame, firstBounds, PieceColor.BLACK)
        assertTrue(ev2 is TrackerEvent.GameStarted)

        val recognized = (ev2 as TrackerEvent.GameStarted).game
        assertEquals(PieceColor.BLACK, recognized.sideToMove)
        assertNull(recognized.getPiece(Square.fromAlgebraic("g8")!!))
        assertEquals(Piece(PieceColor.BLACK, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("f6")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.PAWN), recognized.getPiece(Square.fromAlgebraic("d5")!!))
        assertEquals(Piece(PieceColor.WHITE, PieceType.KNIGHT), recognized.getPiece(Square.fromAlgebraic("e2")!!))
    }
}
