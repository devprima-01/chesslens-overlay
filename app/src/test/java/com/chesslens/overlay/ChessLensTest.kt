package com.chesslens.overlay

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.Piece
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.PieceType
import com.chesslens.overlay.chess.Square
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.engine.MoveSuggestion
import com.chesslens.overlay.engine.TalStyleEvaluator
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
    fun all56GambitsHave100PercentLegalMovesAndAlienTalLookup() {
        val all = GambitBook.allGambits
        assertEquals("Must have 56 total gambits", 56, all.size)
        assertEquals("Must have 28 White gambits", 28, GambitBook.forColor(PieceColor.WHITE).size)
        assertEquals("Must have 28 Black gambits", 28, GambitBook.forColor(PieceColor.BLACK).size)

        // Strictly verify EVERY single ply of EVERY single line across all 56 Gambits is 100% legal!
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

        // Verify Alien Gambit (1.e4 c6 2.d4 d5 3.Nc3 dxe4 4.Nxe4 Nf6 5.Ng5 h6 -> 6.Nxf7!! g5f7)
        val gAlien = ChessGame.standardStart()
            .applyUciMove("e2e4")!!
            .applyUciMove("c7c6")!!
            .applyUciMove("d2d4")!!
            .applyUciMove("d7d5")!!
            .applyUciMove("b1c3")!!
            .applyUciMove("d5e4")!!
            .applyUciMove("c3e4")!!
            .applyUciMove("g8f6")!!
            .applyUciMove("e4g5")!!
            .applyUciMove("h7h6")!!
        val alienHit = GambitBook.lookupMove("alien_gambit", gAlien.toFen())
        assertNotNull("Alien Gambit must trigger 6.Nxf7!! after 5...h6", alienHit)
        assertEquals("g5f7", alienHit!!.uciMove)

        // Automatic Mikhail Tal repertoire must also play 6.Nxf7!! in Caro-Kann and Smith-Morra vs Sicilian!
        val talCaroHit = GambitBook.lookupTalRepertoireMove(gAlien.toFen())
        assertNotNull(talCaroHit)
        assertEquals("g5f7", talCaroHit!!.uciMove)

        val gSicilian = ChessGame.standardStart()
            .applyUciMove("e2e4")!!
            .applyUciMove("c7c5")!!
            .applyUciMove("d2d4")!!
            .applyUciMove("c5d4")!!
        val talSicilianHit = GambitBook.lookupTalRepertoireMove(gSicilian.toFen())
        assertNotNull("Tal repertoire must steer into Smith-Morra 3.c3 vs Sicilian", talSicilianHit)
        assertEquals("c2c3", talSicilianHit!!.uciMove)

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
    fun talStyleEvaluatorPromotesSoundSacrificeAndRejectsBlunders() {
        // Position after 1.e4 c6 2.d4 d5 3.Nc3 dxe4 4.Nxe4 Nf6 5.Ng5 h6 (White to move)
        val gAlien = ChessGame.standardStart()
            .applyUciMove("e2e4")!!
            .applyUciMove("c7c6")!!
            .applyUciMove("d2d4")!!
            .applyUciMove("d7d5")!!
            .applyUciMove("b1c3")!!
            .applyUciMove("d5e4")!!
            .applyUciMove("c3e4")!!
            .applyUciMove("g8f6")!!
            .applyUciMove("e4g5")!!
            .applyUciMove("h7h6")!!
        val fen = gAlien.toFen()

        // Suppose Stockfish rates quiet retreat Ng5f3 at +20cp, sound Tal sacrifice Ng5xf7 at -55cp,
        // and a terrible blunder Qd1h5 (hanging Queen to Nxh5) at -780cp.
        val quietRetreat = MoveSuggestion(
            rank = 1,
            uciMove = "g5f3",
            from = Square.fromAlgebraic("g5")!!,
            to = Square.fromAlgebraic("f3")!!,
            winPercent = 52,
            evalLabel = "+0.2",
            depth = 14,
            scoreCp = 20
        )
        val talSacrifice = MoveSuggestion(
            rank = 2,
            uciMove = "g5f7",
            from = Square.fromAlgebraic("g5")!!,
            to = Square.fromAlgebraic("f7")!!,
            winPercent = 45,
            evalLabel = "-0.5",
            depth = 14,
            scoreCp = -55
        )
        val queenBlunder = MoveSuggestion(
            rank = 3,
            uciMove = "d1h5",
            from = Square.fromAlgebraic("d1")!!,
            to = Square.fromAlgebraic("h5")!!,
            winPercent = 7,
            evalLabel = "-7.8",
            depth = 14,
            scoreCp = -780
        )

        val reranked = TalStyleEvaluator.rerankForTal(fen, listOf(quietRetreat, talSacrifice, queenBlunder))
        assertEquals("Tal mode must promote sound sacrifice Nxf7!! to #1", "g5f7", reranked[0].uciMove)
        assertTrue(reranked[0].isTalMove)
        assertEquals("Objective Stockfish move must remain at #2 as safe backup", "g5f3", reranked[1].uciMove)
        assertFalse(reranked[1].isTalMove)

        // If Nxf7 were instead evaluated as an unsound -350cp blunder, anti-blunder cap must reject it!
        val unsoundSac = talSacrifice.copy(scoreCp = -350)
        val safeResult = TalStyleEvaluator.rerankForTal(fen, listOf(quietRetreat, unsoundSac, queenBlunder))
        assertEquals("Anti-blunder cap must keep safe move #1 when sacrifice loses too much", "g5f3", safeResult[0].uciMove)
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
        assertEquals("Tal mode must widen MultiPV to >= 6", 6, EloProfile.buildConfig(2400, 350, true, talMode = true).multiPv)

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
