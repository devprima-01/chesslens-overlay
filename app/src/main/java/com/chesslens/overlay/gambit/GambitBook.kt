package com.chesslens.overlay.gambit

import com.chesslens.overlay.chess.ChessGame
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.chess.Square

data class GambitDefinition(
    val id: String,
    val name: String,
    val color: PieceColor,
    val signature: String,
    val description: String,
    val lines: List<String> // Space-separated UCI move sequences (main line, traps, declined lines)
)

data class GambitBookHit(
    val gambit: GambitDefinition,
    val uciMove: String,
    val from: Square,
    val to: Square
)

/**
 * Built-in 52-Variation Chess Gambit Repertoire & Opening Book Engine (26 White + 26 Black).
 * Compiles multi-branch UCI theory lines (Accepted, Famous Traps, and Declined responses) into
 * transposition-aware FEN board-placement keys so book moves resolve in <0.1ms and work mid-opening.
 */
object GambitBook {

    const val NONE_ID = "none"

    val allGambits: List<GambitDefinition> = listOf(
        // ==================== 26 GAMBIT PUTIH (WHITE) ====================
        GambitDefinition(
            id = "queens_gambit",
            name = "Queen's Gambit",
            color = PieceColor.WHITE,
            signature = "1.d4 d5 2.c4",
            description = "Gambit klasik paling populer untuk menguasai pusat & menekan d5.",
            lines = listOf(
                // QGA main + trap against b5
                "d2d4 d7d5 c2c4 d5c4 e2e4 b7b5 a2a4 c7c6 a4b5 c6b5 b2b3 c4b3 f1b5 c8d7 d1b3",
                "d2d4 d7d5 c2c4 d5c4 g1f3 g8f6 e2e3 e7e6 f1c4 c7c5 e1g1 a7a6 d1e2",
                // QGD Orthodox & Exchange
                "d2d4 d7d5 c2c4 e7e6 b1c3 g8f6 c1g5 f8e7 e2e3 e8g8 g1f3 h7h6 g5h4",
                // Slav response
                "d2d4 d7d5 c2c4 c7c6 g1f3 g8f6 b1c3 d5c4 a2a4 c8f5 e2e3 e7e6 f1c4",
                // Vs Nf6 Indian -> steer c4
                "d2d4 g8f6 c2c4 e7e6 b1c3 d7d5 c4d5 e6d5 c1g5 c7c6 e2e3"
            )
        ),
        GambitDefinition(
            id = "kings_gambit",
            name = "King's Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.f4",
            description = "Serangan romantis agresif membuka lajur-f langsung ke raja lawan.",
            lines = listOf(
                // Accepted Kieseritzky / Berliner
                "e2e4 e7e5 f2f4 e5f4 g1f3 g7g5 h2h4 g5g4 f3e5 g8f6 f1c4 d7d5 e4d5 f8d6 d2d4",
                // Accepted Classical Fischer Defense
                "e2e4 e7e5 f2f4 e5f4 g1f3 d7d6 d2d4 g7g5 h2h4 g5g4 f3g1 f8h6 b1c3",
                // Declined Bc5
                "e2e4 e7e5 f2f4 f8c5 g1f3 d7d6 c2c3 g8f6 f4e5 d6e5 f3xe5",
                // Falkbeer Countergambit response
                "e2e4 e7e5 f2f4 d7d5 e4d5 e5f4 g1f3 g8f6 f1c4 f6xd5 e1g1"
            )
        ),
        GambitDefinition(
            id = "evans_gambit",
            name = "Evans Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bc4 Bc5 4.b4",
            description = "Korbankan pion b4 di Pembukaan Italia demi pusat cepat & diagonal mematikan.",
            lines = listOf(
                // Accepted Ba5 main attack
                "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 b2b4 c5xb4 c2c3 b4a5 d2d4 e5xd4 e1g1 g8f6 c1a3",
                // Accepted Bc5
                "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 b2b4 c5xb4 c2c3 b4c5 d2d4 e5xd4 c3xd4 c5b4 c1d2",
                // Accepted Be7
                "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 b2b4 c5xb4 c2c3 b4e7 d2d4 c6a5 c4e2",
                // Declined Bb6
                "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 b2b4 c5b6 a2a4 a7a6 b1c3 g8f6 b4b5"
            )
        ),
        GambitDefinition(
            id = "danish_gambit",
            name = "Danish Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.d4 exd4 3.c3 dxc3 4.Bc4",
            description = "Korbankan 2 pion untuk mengaktifkan sepasang gajah menghujam f7 & g7!",
            lines = listOf(
                // Double gambit accepted
                "e2e4 e7e5 d2d4 e5xd4 c2c3 d4xc3 f1c4 c3xb2 c1xb2 d7d5 c4xd5 g8f6 d5xf7 e8xf7 d1xd8",
                "e2e4 e7e5 d2d4 e5xd4 c2c3 d4xc3 f1c4 c3xb2 c1xb2 g8f6 b1c3 f8b4 g1e2 e8g8 e1g1",
                // Schlechter defense d5
                "e2e4 e7e5 d2d4 e5xd4 c2c3 d7d5 e4xd5 d8xd5 c3xd4 b8c6 g1f3 c8g4 f1e2",
                // Declined Qe7 / Nf6
                "e2e4 e7e5 d2d4 e5xd4 c2c3 g8f6 e4e5 f6e4 c3xd4 d7d5 b1c3"
            )
        ),
        GambitDefinition(
            id = "vienna_gambit",
            name = "Vienna Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nc3 Nf6 3.f4",
            description = "Versi modern King's Gambit yang menghukum lawan jika langsung memakan f4!",
            lines = listOf(
                // Bad exf4 punished by e5!
                "e2e4 e7e5 b1c3 g8f6 f2f4 e5xf4 e4e5 f6g8 g1f3 d7d6 d2d4 d6xe5 d1e2",
                // Main line 3...d5
                "e2e4 e7e5 b1c3 g8f6 f2f4 d7d5 f4xe5 f6xe4 g1f3 f8c5 d2d4 c5b4 c1d2",
                // Vs 2...Nc6 -> f4
                "e2e4 e7e5 b1c3 b8c6 f2f4 e5xf4 g1f3 g7g5 h2h4 g5g4 f3g5 h7h6 g5xf7",
                // Vs 2...Bc5 -> Bc4 / Qg4 prep
                "e2e4 e7e5 b1c3 f8c5 f2f4 d7d6 g1f3 g8f6 f1c4 b8c6 d2d3"
            )
        ),
        GambitDefinition(
            id = "smith_morra",
            name = "Smith-Morra Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 c5 2.d4 cxd4 3.c3",
            description = "Senjata tajam penghancur Pertahanan Sisilia (1...c5) dengan pengembangan kilat.",
            lines = listOf(
                // Accepted main line + Siberian trap prevention
                "e2e4 c7c5 d2d4 c5xd4 c2c3 d4xc3 b1xc3 b8c6 g1f3 d7d6 f1c4 e7e6 e1g1 g8f6 d1e2",
                // Accepted e6 Esserman setup
                "e2e4 c7c5 d2d4 c5xd4 c2c3 d4xc3 b1xc3 e7e6 g1f3 b8c6 f1c4 a7a6 e1g1 d7d6 d1e2",
                // Declined 3...Nf6 (Alapin transposition)
                "e2e4 c7c5 d2d4 c5xd4 c2c3 g8f6 e4e5 f6d5 c3xd4 d7d6 g1f3 b8c6 f1c4",
                // Declined 3...d3
                "e2e4 c7c5 d2d4 c5xd4 c2c3 d4d3 f1xd3 b8c6 g1f3 d7d6 e1g1 g8f6"
            )
        ),
        GambitDefinition(
            id = "scotch_gambit",
            name = "Scotch Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nc6 3.d4 exd4 4.Bc4",
            description = "Tekanan instan ke titik lemah f7 dengan rokade cepat & lajur-e terbuka.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 d2d4 e5xd4 f1c4 f8c5 c2c3 g8f6 c3xd4 c5b4 c1d2 f6xe4 d2xb4",
                "e2e4 e7e5 g1f3 b8c6 d2d4 e5xd4 f1c4 f8c5 e1g1 d7d6 c2c3 d4xc3 d1b3 d8d7 b1xc3",
                "e2e4 e7e5 g1f3 b8c6 d2d4 e5xd4 f1c4 g8f6 e1g1 f6xe4 f1e1 d7d5 c4xd5 d8xd5 b1c3"
            )
        ),
        GambitDefinition(
            id = "goring_gambit",
            name = "Göring Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nc6 3.d4 exd4 4.c3",
            description = "Saudara Scotch & Danish Gambit dengan kuda c3 aktif dan serangan cepat.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 d2d4 e5xd4 c2c3 d4xc3 b1xc3 f8b4 f1c4 d7d6 e1g1 g8f6 d1b3",
                "e2e4 e7e5 g1f3 b8c6 d2d4 e5xd4 c2c3 d4xc3 f1c4 c3xb2 c1xb2 f8b4 b1c3 g8f6 d1c2",
                "e2e4 e7e5 g1f3 b8c6 d2d4 e5xd4 c2c3 d7d5 e4xd5 d8xd5 c3xd4 c8g4 f1e2"
            )
        ),
        GambitDefinition(
            id = "fried_liver",
            name = "Fried Liver Attack",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bc4 Nf6 4.Ng5 d5 5.exd5 Nxd5 6.Nxf7",
            description = "Korbankan Kuda di f7 untuk memaksa Raja Hitam keluar ke tengah papan!",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 f3g5 d7d5 e4xd5 f6xd5 g5xf7 e8xf7 d1f3 f7e6 b1c3 c6b4 e1g1",
                // Lolli Attack variant
                "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 f3g5 d7d5 e4xd5 c6a5 c4b5 c7c6 d5xc6 b7xc6 b5d3",
                // Vs Traxler Bc5 -> Bxf7+ safe win
                "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 f3g5 f8c5 c4xf7 e8e7 f7b3 h8f8 e1g1"
            )
        ),
        GambitDefinition(
            id = "halloween_gambit",
            name = "Halloween Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Nc3 Nf6 4.Nxe5",
            description = "Gambit kejutan di Empat Kuda! Korbankan kuda penuh demi badai pion d4-e5.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 b1c3 g8f6 f3xe5 c6xe5 d2d4 e5g6 e4e5 f6g8 f1c4 d7d5 c4xd5",
                "e2e4 e7e5 g1f3 b8c6 b1c3 g8f6 f3xe5 c6xe5 d2d4 e5c6 d4d5 c6e5 f2f4 e5g6 e4e5 f6g8 d5d6"
            )
        ),
        GambitDefinition(
            id = "blackmar_diemer",
            name = "Blackmar-Diemer Gambit",
            color = PieceColor.WHITE,
            signature = "1.d4 d5 2.e4 dxe4 3.Nc3 Nf6 4.f3",
            description = "Gambit agresif pemain 1.d4 untuk membuka lajur-f dan menyerang sayap raja.",
            lines = listOf(
                // Halosar Trap line!
                "d2d4 d7d5 e2e4 d5xe4 b1c3 g8f6 f2f3 e4xf3 d1xf3 d8xd4 c1e3 d4b4 e1c1 c8g4 c3b5",
                // Main accepted line Ryder/Classical
                "d2d4 d7d5 e2e4 d5xe4 b1c3 g8f6 f2f3 e4xf3 g1xf3 c8g4 h2h3 g4xf3 d1xf3 c7c6 c1e3",
                "d2d4 d7d5 e2e4 d5xe4 b1c3 g8f6 f2f3 e4xf3 g1xf3 e7e6 f1d3 f8e7 e1g1 e8g8 d1e1",
                // Vs Caro/Scandi transposition
                "d2d4 g8f6 f2f3 d7d5 e2e4 d5xe4 b1c3 e4xf3 g1xf3"
            )
        ),
        GambitDefinition(
            id = "urusov_gambit",
            name = "Urusov Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Bc4 Nf6 3.d4 exd4 4.Nf3",
            description = "Jebakan tajam Pembukaan Gajah dengan serangan cepat Ng5 & Qxd4.",
            lines = listOf(
                "e2e4 e7e5 f1c4 g8f6 d2d4 e5xd4 g1f3 f6xe4 d1xd4 e4f6 c1g5 f8e7 b1c3 b8c6 d4h4",
                "e2e4 e7e5 f1c4 g8f6 d2d4 e5xd4 g1f3 b8c6 e1g1 f6xe4 f1e1 d7d5 c4xd5 d8xd5 b1c3"
            )
        ),
        GambitDefinition(
            id = "nakhmanson_gambit",
            name = "Nakhmanson Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Bc4 Nf6 3.d4 exd4 4.Nf3 Nc6 5.O-O Nxe4 6.Nc3",
            description = "Gambit super eksplosif! Korbankan Kuda kedua di c3 demi skakmat kilat.",
            lines = listOf(
                "e2e4 e7e5 f1c4 g8f6 d2d4 e5xd4 g1f3 b8c6 e1g1 f6xe4 b1c3 d4xc3 c4xf7 e8xf7 d1d5 f7e8 f1e1",
                "e2e4 e7e5 f1c4 g8f6 d2d4 e5xd4 g1f3 b8c6 e1g1 f8c5 e4e5 d7d5 e5xf6 d5xc4 f1e1 c8e6 f3g5"
            )
        ),
        GambitDefinition(
            id = "italian_gambit",
            name = "Italian Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bc4 Bc5 4.d4",
            description = "Gebrakan pusat langsung di Giuoco Piano untuk membuka jalur serangan.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 d2d4 e5xd4 c2c3 g8f6 e4e5 d7d5 c4b5 f6e4 c3xd4",
                "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 d2d4 c5xd4 f3xd4 c6xd4 c2c3 d4e6 e1g1 g8f6"
            )
        ),
        GambitDefinition(
            id = "max_lange_attack",
            name = "Max Lange Attack",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bc4 Nf6 4.d4 exd4 5.O-O",
            description = "Serangan taktis klasik penuh kombinasi pengorbanan di lajur-e dan f7.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 d2d4 e5xd4 e1g1 f8c5 e4e5 d7d5 e5xf6 d5xc4 f1e1 c8e6 f3g5 d8d5 b1c3",
                "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 d2d4 e5xd4 e1g1 f6xe4 f1e1 d7d5 c4xd5 d8xd5 b1c3 d5a5 c3xe4"
            )
        ),
        GambitDefinition(
            id = "muzio_gambit",
            name = "Muzio Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.f4 exf4 3.Nf3 g5 4.Bc4 g4 5.O-O",
            description = "Korbankan Kuda f3 utuh demi 3 bidak menyerang langsung ke f7!",
            lines = listOf(
                "e2e4 e7e5 f2f4 e5xf4 g1f3 g7g5 f1c4 g5g4 e1g1 g4xf3 d1xf3 d8f6 e4e5 f6xe5 d2d3 f8h6 b1c3"
            )
        ),
        GambitDefinition(
            id = "bishops_gambit",
            name = "Bishop's Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.f4 exf4 3.Bc4",
            description = "Variasi King's Gambit favorit legenda untuk mengundang Qh4+ lalu menyerang balik.",
            lines = listOf(
                "e2e4 e7e5 f2f4 e5xf4 f1c4 d8h4 e1f1 d7d6 b1c3 c8e6 c4xe6 f7xe6 g1f3 h4h5 d2d4",
                "e2e4 e7e5 f2f4 e5xf4 f1c4 g8f6 b1c3 c7c6 d2d4 d7d5 e4xd5 f6xd5 g1f3"
            )
        ),
        GambitDefinition(
            id = "cochrane_gambit",
            name = "Cochrane Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Nf3 Nf6 3.Nxe5 d6 4.Nxf7",
            description = "Hancurkan Pertahanan Petrov yang solid dengan korbankan Kuda di f7!",
            lines = listOf(
                "e2e4 e7e5 g1f3 g8f6 f3xe5 d7d6 e5xf7 e8xf7 d2d4 c7c5 b1c3 c5xd4 f1c4 c8e6 c4xe6 f7xe6 d1xd4 b8c6"
            )
        ),
        GambitDefinition(
            id = "boden_kieseritzky",
            name = "Boden-Kieseritzky Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 e5 2.Bc4 Nf6 3.Nf3 Nxe4 4.Nc3",
            description = "Jebakan tajam lawan Petrov/Bishop's Opening dengan rokade panjang & Re1.",
            lines = listOf(
                "e2e4 e7e5 f1c4 g8f6 g1f3 f6xe4 b1c3 e4xc3 d2xc3 f7f6 e1g1 d7d6 f3h4 g7g6 f2f4"
            )
        ),
        GambitDefinition(
            id = "sicilian_wing",
            name = "Sicilian Wing Gambit",
            color = PieceColor.WHITE,
            signature = "1.e4 c5 2.b4",
            description = "Singkirkan pion c5 Sisilia sejak langkah ke-2 untuk menguasai pusat d4!",
            lines = listOf(
                "e2e4 c7c5 b2b4 c5xb4 a2a3 b4xa3 b1xa3 d7d6 d2d4 g8f6 f1d3 b8c6 c2c3",
                "e2e4 c7c5 b2b4 c5xb4 a2a3 d7d5 e4xd5 d8xd5 g1f3 e7e5 a3xb4 f8xb4 c2c3"
            )
        ),
        GambitDefinition(
            id = "milner_barry",
            name = "Milner-Barry Gambit (French)",
            color = PieceColor.WHITE,
            signature = "1.e4 e6 2.d4 d5 3.e5 c5 4.c3 Nc6 5.Nf3 Qb6 6.Bd3",
            description = "Gambit mematikan untuk membongkar Pertahanan Prancis (French Defense).",
            lines = listOf(
                "e2e4 e7e6 d2d4 d7d5 e4e5 c7c5 c2c3 b8c6 g1f3 d8b6 f1d3 c5xd4 c3xd4 c8d7 e1g1 c6xd4 f3xd4 b6xd4 b1c3"
            )
        ),
        GambitDefinition(
            id = "caro_fantasy",
            name = "Fantasy Gambit (Caro-Kann)",
            color = PieceColor.WHITE,
            signature = "1.e4 c6 2.d4 d5 3.f3",
            description = "Pertahankan pusat ideal e4+d4 dan buka lajur-f melawan Caro-Kann!",
            lines = listOf(
                "e2e4 c7c6 d2d4 d7d5 f2f3 d5xe4 f3xe4 e7e5 g1f3 c8g4 f1c4 b8d7 e1g1 g8f6 c2c3",
                "e2e4 c7c6 d2d4 d7d5 f2f3 e7e6 b1c3 f8b4 c1f4 g8e7 d1d2"
            )
        ),
        GambitDefinition(
            id = "caro_tal_caveman",
            name = "Tal / Caveman Attack (Caro-Kann)",
            color = PieceColor.WHITE,
            signature = "1.e4 c6 2.d4 d5 3.e5 Bf5 4.h4",
            description = "Serangan Mikhail Tal memburu Gajah Caro-Kann dengan badai pion h4-g4!",
            lines = listOf(
                "e2e4 c7c6 d2d4 d7d5 e4e5 c8f5 h2h4 h7h5 c1g5 d8b6 f1d3 f5xd3 d1xd3 e7e6 b1d2"
            )
        ),
        GambitDefinition(
            id = "leonhardt_scandi",
            name = "Leonhardt Gambit (Scandinavian)",
            color = PieceColor.WHITE,
            signature = "1.e4 d5 2.exd5 Qxd5 3.Nc3 Qa5 4.b4",
            description = "Hukum Menteri Hitam di a5 pada Pertahanan Skandinavia dengan pion b4!",
            lines = listOf(
                "e2e4 d7d5 e4xd5 d8xd5 b1c3 d5a5 b2b4 a5xb4 a1b1 b4d6 g1f3 g8f6 d2d4 c7c6 f1c4"
            )
        ),
        GambitDefinition(
            id = "staunton_gambit",
            name = "Staunton Gambit (vs Dutch)",
            color = PieceColor.WHITE,
            signature = "1.d4 f5 2.e4",
            description = "Hancurkan Pertahanan Belanda (1...f5) langsung di langkah ke-2!",
            lines = listOf(
                "d2d4 f7f5 e2e4 f5xe4 b1c3 g8f6 c1g5 c7c6 f2f3 e4xf3 g1xf3 d7d5 f1d3"
            )
        ),
        GambitDefinition(
            id = "catalan_gambit",
            name = "Catalan Gambit",
            color = PieceColor.WHITE,
            signature = "1.d4 Nf6 2.c4 e6 3.g3 d5 4.Bg2 dxc4",
            description = "Gambit posisional elit Grandmaster dengan tekanan diagonal panjang Bg2.",
            lines = listOf(
                "d2d4 g8f6 c2c4 e7e6 g2g3 d7d5 f1g2 d5xc4 g1f3 f8e7 e1g1 e8g8 d1c2 a7a6 a2a4"
            )
        ),
        GambitDefinition(
            id = "alien_gambit",
            name = "Alien Gambit (Caro-Kann)",
            color = PieceColor.WHITE,
            signature = "1.e4 c6 2.d4 d5 3.Nc3 dxe4 4.Nxe4 Nf6 5.Ng5 h6 6.Nxf7!!",
            description = "Gambit viral Witty Alien! Korbankan Kuda di f7 untuk menyeret Raja Hitam keluar!",
            lines = listOf(
                // Main Alien Gambit 5...h6 6.Nxf7!! Kxf7
                "e2e4 c7c6 d2d4 d7d5 b1c3 d5xe4 c3xe4 g8f6 e4g5 h7h6 g5xf7 e8xf7 g1f3 b8d7 f1d3 e7e6 d1e2 f8d6 e1g1",
                // Vs 4...Nd7 -> 5.Ng5 Ngf6 6.Bd3 e6 7.N1f3 h6 8.Nxe6!! (Smothered Queen/Mate Trap!)
                "e2e4 c7c6 d2d4 d7d5 b1c3 d5xe4 c3xe4 b8d7 e4g5 g8f6 f1d3 e7e6 g1f3 h7h6 g5xe6 d8e7 e1g1 f7xe6 d3g6 e8d8",
                // Vs 4...Bf5 Classical Caro-Kann -> Ng3 Bg6 h4 h6 Nf3 Nd7 h5
                "e2e4 c7c6 d2d4 d7d5 b1c3 d5xe4 c3xe4 c8f5 e4g3 f5g6 h2h4 h7h6 g1f3 b8d7 h4h5 g6h7 f1d3"
            )
        ),
        GambitDefinition(
            id = "martian_gambit",
            name = "Martian Gambit (Alien vs French)",
            color = PieceColor.WHITE,
            signature = "1.e4 e6 2.d4 d5 3.Nc3 dxe4 4.Nxe4 Nf6 5.Ng5 h6 6.Nxf7!!",
            description = "Kembaran Alien Gambit melawan Pertahanan Prancis (1...e6) dengan pengorbanan Nxf7!!",
            lines = listOf(
                // Rubinstein French -> Alien Nxf7!!
                "e2e4 e7e6 d2d4 d7d5 b1c3 d5xe4 c3xe4 g8f6 e4g5 h7h6 g5xf7 e8xf7 g1f3 f8d6 f1d3 h8f8 d1e2 f7g8",
                // Vs 3...Nf6 Classical French -> Bg5 Be7 Bxf6 Bxf6 Nf3 followed by Qd2 & O-O-O attack
                "e2e4 e7e6 d2d4 d7d5 b1c3 g8f6 c1g5 f8e7 e4e5 f6d7 h2h4 e7xg5 h4xg5 d8xg5 g1h3 g5e7 h3f4"
            )
        ),

        // ==================== 28 GAMBIT HITAM (BLACK) ====================
        GambitDefinition(
            id = "stafford_gambit",
            name = "Stafford Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nf6 3.Nxe5 Nc6",
            description = "Gambit Hitam paling viral! Penuh jebakan mematikan 'Oh No My Queen'!",
            lines = listOf(
                // Eric Rosen "Oh No My Queen" trap & main d3 line
                "e2e4 e7e5 g1f3 g8f6 f3xe5 b8c6 e5xc6 d7xc6 d2d3 f8c5 f1e2 h7h5 c2c3 f6g4 d3d4 d8h4",
                "e2e4 e7e5 g1f3 g8f6 f3xe5 b8c6 e5xc6 d7xc6 e4e5 f6e4 d2d4 d8h4 c1e3 c8f5 f1d3",
                // Vs 4.Nc3 Bc5
                "e2e4 e7e5 g1f3 g8f6 f3xe5 b8c6 e5xc6 d7xc6 b1c3 f8c5 h2h3 d8d4 d1f3",
                // Vs 3.d4 Nxe4
                "e2e4 e7e5 g1f3 g8f6 d2d4 f6xe4 f1d3 d7d5 f3xe5 b8d7",
                // Vs 2.Bc4 -> Nf6 (steer toward Boden/Petrov traps)
                "e2e4 e7e5 f1c4 g8f6 d2d3 f8c5 g1f3 d7d6"
            )
        ),
        GambitDefinition(
            id = "englund_gambit",
            name = "Englund Gambit",
            color = PieceColor.BLACK,
            signature = "1.d4 e5 2.dxe5 Nc6 3.Nf3 Qe7",
            description = "Jebakan kilat melawan 1.d4 dengan baterai Qe7 + Qb4+ dan tekanan b2!",
            lines = listOf(
                // Famous Bf4 Qb4+ trap!
                "d2d4 e7e5 d4xe5 b8c6 g1f3 d8e7 c1f4 e7b4 f4d2 b4xb2 c2c3 f8b4 c3xb4 c6xb4",
                // Main Nc3 Nxe5
                "d2d4 e7e5 d4xe5 b8c6 g1f3 d8e7 b1c3 c6xe5 e2e4 g8f6 c1g5 c7c6",
                // Zilbermints Nge7 variant vs Bf4
                "d2d4 e7e5 d4xe5 b8c6 c1f4 g8e7 g1f3 e7g6 f4g3 d8e7"
            )
        ),
        GambitDefinition(
            id = "budapest_gambit",
            name = "Budapest Gambit",
            color = PieceColor.BLACK,
            signature = "1.d4 Nf6 2.c4 e5",
            description = "Kejutkan pemain Queen's Gambit dengan serangan kuda aktif Ng4/Ne4 & Bb4+!",
            lines = listOf(
                // Adler / Rubinstein main line
                "d2d4 g8f6 c2c4 e7e5 d4xe5 f6g4 g1f3 f8c5 e2e3 b8c6 f1e2 g4xe5 f3xe5 c6xe5",
                "d2d4 g8f6 c2c4 e7e5 d4xe5 f6g4 c1f4 f8b4 b1d2 b8c6 g1f3 d8e7 a2a3 g4xe5",
                // Vs 2.Nf3 -> e6/c5 steer
                "d2d4 g8f6 g1f3 c7c5 d4d5 b7b5"
            )
        ),
        GambitDefinition(
            id = "fajarowicz_gambit",
            name = "Fajarowicz Gambit (Budapest)",
            color = PieceColor.BLACK,
            signature = "1.d4 Nf6 2.c4 e5 3.dxe5 Ne4",
            description = "Variasi tajam Budapest dengan Ne4 langsung mengancam Bb4+ & Qh4!",
            lines = listOf(
                "d2d4 g8f6 c2c4 e7e5 d4xe5 f6e4 g1f3 f8b4 b1d2 b8c6 a2a3 e4xd2 c1xd2 b4xd2 d1xd2 d8e7",
                "d2d4 g8f6 c2c4 e7e5 d4xe5 f6e4 a2a3 d7d6 e5xd6 f8xd6 g1f3 c8f5"
            )
        ),
        GambitDefinition(
            id = "albin_countergambit",
            name = "Albin Countergambit",
            color = PieceColor.BLACK,
            signature = "1.d4 d5 2.c4 e5",
            description = "Balas Queen's Gambit dengan dorongan pion duri d4 & jebakan Lasker (promosi Kuda)!",
            lines = listOf(
                // Lasker Trap (exf2+ Kxf2 Qh4+!)
                "d2d4 d7d5 c2c4 e7e5 d4xe5 d5d4 e2e3 f8b4 c1d2 d4xe3 d2xb4 e3xf2 e1e2 f2xg1n h1xg1 c8g4",
                // Modern main line 4.Nf3 Nc6
                "d2d4 d7d5 c2c4 e7e5 d4xe5 d5d4 g1f3 b8c6 g2g3 c8e6 b1d2 d8d7 f1g2 e8c8"
            )
        ),
        GambitDefinition(
            id = "benko_gambit",
            name = "Benko Gambit",
            color = PieceColor.BLACK,
            signature = "1.d4 Nf6 2.c4 c5 3.d5 b5",
            description = "Gambit favorit Grandmaster untuk mendominasi lajur a & b sepanjang permainan.",
            lines = listOf(
                "d2d4 g8f6 c2c4 c7c5 d4d5 b7b5 c4xb5 a7a6 b5xa6 g7g6 b1c3 c8xa6 e2e4 a6xf1 e1xf1 d7d6 g2g3 f8g7"
            )
        ),
        GambitDefinition(
            id = "blumenfeld_gambit",
            name = "Blumenfeld Countergambit",
            color = PieceColor.BLACK,
            signature = "1.d4 Nf6 2.c4 e6 3.Nf3 c5 4.d5 b5",
            description = "Korbankan pion sayap b5 untuk membangun pusat raksasa d5+e6+f5!",
            lines = listOf(
                "d2d4 g8f6 c2c4 e7e6 g1f3 c7c5 d4d5 b7b5 d5xe6 f7xe6 c4xb5 d7d5 e2e3 f8d6"
            )
        ),
        GambitDefinition(
            id = "traxler_counterattack",
            name = "Traxler Counterattack",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bc4 Nf6 4.Ng5 Bc5",
            description = "Balasan paling gila terhadap Fried Liver! Biarkan Nxf7 lalu hantam Bxf2+!",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 f3g5 f8c5 g5xf7 c5xf2 e1xf2 f6xe4 f2g1 d8h4 g2g3 e4xg3",
                "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 f3g5 f8c5 c4xf7 e8e7 f7b3 h8f8 e1g1 d7d6"
            )
        ),
        GambitDefinition(
            id = "rousseau_gambit",
            name = "Rousseau Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bc4 f5",
            description = "King's Gambit terbalik melawan Pembukaan Italia untuk merebut inisiatif cepat!",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1c4 f7f5 e4xf5 e5e4 f3g1 g8f6 d2d3 d7d5 c4b5 c8xf5",
                "e2e4 e7e5 g1f3 b8c6 f1c4 f7f5 d2d3 g8f6 b1c3 f8b4 e1g1 d7d6"
            )
        ),
        GambitDefinition(
            id = "blackburne_shilling",
            name = "Blackburne Shilling Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bc4 Nd4",
            description = "Umpan pion e5! Jika Putih tamak 4.Nxe5, langsung jebak dengan Qg5 & Qxg2 Nf3#!",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1c4 c6d4 f3xe5 d8g5 e5xf7 g5xg2 h1f1 g2xe4 c4e2 d4f3",
                "e2e4 e7e5 g1f3 b8c6 f1c4 c6d4 f3xd4 e5xd4 e1g1 d7d6 c2c3 g8f6"
            )
        ),
        GambitDefinition(
            id = "elephant_gambit",
            name = "Elephant Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 d5",
            description = "Gebrakan pusat mengejutkan di langkah ke-2 untuk permainan terbuka cepat.",
            lines = listOf(
                "e2e4 e7e5 g1f3 d7d5 e4xd5 e5e4 d1e2 g8f6 d2d3 f8e7 d3xe4 e8g8 b1c3 f8e8",
                "e2e4 e7e5 g1f3 d7d5 f3xe5 f8d6 d2d4 d5xe4 b1c3 g8f6 f1c4 e8g8"
            )
        ),
        GambitDefinition(
            id = "latvian_gambit",
            name = "Latvian Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 f5",
            description = "Gambit super tajam sejak langkah ke-2 membuka lajur-f untuk Benteng Hitam!",
            lines = listOf(
                "e2e4 e7e5 g1f3 f7f5 f3xe5 d8f6 d2d4 d7d6 e5c4 f5xe4 b1c3 f6g6 f2f3 e4xf3",
                "e2e4 e7e5 g1f3 f7f5 f1c4 f5xe4 f3xe5 d8g5 d2d4 g5xg2 h1f1 g8f6"
            )
        ),
        GambitDefinition(
            id = "colorado_gambit",
            name = "Colorado Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 Nc6 2.Nf3 f5",
            description = "Senjata kejutan Nimzowitsch 1...Nc6 2...f5 yang jarang dihafal lawan.",
            lines = listOf(
                "e2e4 b8c6 g1f3 f7f5 e4xf5 d7d5 d2d4 c8xf5 f1d3 d8d7 e1g1 e8c8"
            )
        ),
        GambitDefinition(
            id = "schliemann_gambit",
            name = "Schliemann / Jaenisch Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bb5 f5",
            description = "Penghancur Ruy Lopez paling agresif dengan serangan lajur-f langsung.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1b5 f7f5 b1c3 f5xe4 c3xe4 d7d5 f3xe5 d5xe4 e5xc6 d8g5",
                "e2e4 e7e5 g1f3 b8c6 f1b5 f7f5 d2d3 f5xe4 d3xe4 g8f6 e1g1 f8c5"
            )
        ),
        GambitDefinition(
            id = "marshall_attack",
            name = "Marshall Attack (Ruy Lopez)",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Bb5 a6 4.Ba4 Nf6 5.O-O Be7 6.Re1 b5 7.Bb3 O-O 8.c3 d5",
            description = "Gambit legendaris Frank Marshall yang dipakai juara dunia untuk menyerang raja Putih.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 f1b5 a7a6 b5a4 g8f6 e1g1 f8e7 f1e1 b7b5 a4b3 e8g8 c2c3 d7d5 e4xd5 f6xd5 f3xe5 c6xe5 e1xe5 c7c6 d2d4 e7d6"
            )
        ),
        GambitDefinition(
            id = "icelandic_gambit",
            name = "Icelandic-Palme Gambit",
            color = PieceColor.BLACK,
            signature = "1.e4 d5 2.exd5 Nf6 3.c4 e6",
            description = "Gambit Skandinavia modern dengan pengembangan perwira super cepat.",
            lines = listOf(
                "e2e4 d7d5 e4xd5 g8f6 c2c4 e7e6 d5xe6 c8xe6 d2d4 f8b4 b1c3 f6e4 d1d3 e6f5",
                "e2e4 d7d5 e4xd5 g8f6 d2d4 f6xd5 g1f3 c8g4 f1e2 e7e6"
            )
        ),
        GambitDefinition(
            id = "portuguese_gambit",
            name = "Portuguese Gambit (Scandinavian)",
            color = PieceColor.BLACK,
            signature = "1.e4 d5 2.exd5 Nf6 3.d4 Bg4",
            description = "Serangan Skandinavia eksplosif dengan rokade panjang & tekanan d4-f2!",
            lines = listOf(
                "e2e4 d7d5 e4xd5 g8f6 d2d4 c8g4 f2f3 g4f5 c2c4 e7e6 d5xe6 b8c6 e6xf7 e8xf7"
            )
        ),
        GambitDefinition(
            id = "scandi_kloosterboer",
            name = "Kloosterboer / Blackmar Scandi",
            color = PieceColor.BLACK,
            signature = "1.e4 d5 2.exd5 c6",
            description = "Blackmar-Diemer versi Hitam! Buka lajur menteri & diagonal gajah instan.",
            lines = listOf(
                "e2e4 d7d5 e4xd5 c7c6 d5xc6 b8xc6 g1f3 e7e5 f1b5 f8d6 e1g1 g8e7"
            )
        ),
        GambitDefinition(
            id = "krejcik_alekhine",
            name = "Alekhine Krejcik Counter",
            color = PieceColor.BLACK,
            signature = "1.e4 Nf6 2.e5 Nd5 3.c4 Nb6",
            description = "Pancing pion Putih maju terlalu jauh lalu runtuhkan pusatnya dengan d6 & c5!",
            lines = listOf(
                "e2e4 g8f6 e4e5 f6d5 d2d4 d7d6 c2c4 d5b6 f2f4 d6xe5 f4xe5 b8c6 c1e3 c8f5",
                "e2e4 g8f6 b1c3 d7d5 e4xd5 f6xd5 f1c4 d5b6 c4b3 b8c6"
            )
        ),
        GambitDefinition(
            id = "anti_london_steinitz",
            name = "Anti-London Steinitz Gambit",
            color = PieceColor.BLACK,
            signature = "1.d4 d5 2.Bf4 c5",
            description = "Bongkar Sistem London yang membosankan dengan serangan langsung Qb6 ke b2!",
            lines = listOf(
                "d2d4 d7d5 c1f4 c7c5 d4xc5 b8c6 g1f3 f7f6 e2e4 e7e5 e4xd5 e5xf4 d5xc6 d8xd1 e1xd1 f8xc5",
                "d2d4 d7d5 c1f4 c7c5 e2e3 b8c6 c2c3 d8b6 d1b3 c5c4 b3c2 c8f5"
            )
        ),
        GambitDefinition(
            id = "charlick_gambit",
            name = "Charlick Englund Gambit",
            color = PieceColor.BLACK,
            signature = "1.d4 d6 2.Nf3 e5",
            description = "Pancing pemain 1.d4 menukar Menteri atau kehilangan hak rokade sejak awal.",
            lines = listOf(
                "d2d4 d7d6 g1f3 e7e5 d4xe5 b8c6 e5xd6 f8xd6 b1c3 c8g4 e2e4 d8e7",
                "d2d4 d7d6 c1f4 e7e5 d4xe5 b8c6 g1f3 c8g4"
            )
        ),
        GambitDefinition(
            id = "schara_hennig",
            name = "Von Hennig-Schara Gambit",
            color = PieceColor.BLACK,
            signature = "1.d4 d5 2.c4 e6 3.Nc3 c5 4.cxd5 cxd4",
            description = "Korbankan pion d5 di Tarrasch QGD demi rokade panjang & serangan mematikan!",
            lines = listOf(
                "d2d4 d7d5 c2c4 e7e6 b1c3 c7c5 c4xd5 c5xd4 d1xd4 b8c6 d4d1 e6xd5 d1xd5 c8e6 d5xd8 a8xd8"
            )
        ),
        GambitDefinition(
            id = "noteboom_gambit",
            name = "Noteboom Triangle Gambit",
            color = PieceColor.BLACK,
            signature = "1.d4 d5 2.c4 e6 3.Nc3 c6 4.Nf3 dxc4",
            description = "Rebut pion c4 dan ciptakan dua pion bebas kembar b5+c4 di sayap menteri!",
            lines = listOf(
                "d2d4 d7d5 c2c4 e7e6 b1c3 c7c6 g1f3 d5xc4 a2a4 f8b4 e2e3 b7b5 c1d2 a7a5"
            )
        ),
        GambitDefinition(
            id = "froms_gambit",
            name = "From's Gambit",
            color = PieceColor.BLACK,
            signature = "1.f4 e5",
            description = "Hukum Pembukaan Bird (1.f4) dengan ancaman skakmat diagonal Qh4+!",
            lines = listOf(
                "f2f4 e7e5 f4xe5 d7d6 e5xd6 f8xd6 g1f3 g7g5 d2d4 g5g4 f3e5 d6xe5 d4xe5 d8xd1 e1xd1 b8c6"
            )
        ),
        GambitDefinition(
            id = "calabrese_gambit",
            name = "Calabrese Countergambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Bc4 f5",
            description = "Serang balik Pembukaan Gajah (2.Bc4) langsung di sayap raja!",
            lines = listOf(
                "e2e4 e7e5 f1c4 f7f5 d2d3 g8f6 f2f4 e5xf4 c1xf4 f5xe4 d3xe4 d8e7"
            )
        ),
        GambitDefinition(
            id = "rubinstein_four_knights",
            name = "Rubinstein Countergambit",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nc6 3.Nc3 Nf6 4.Bb5 Nd4",
            description = "Gambit aktif melawan Empat Kuda Spanyol untuk merusak struktur Putih.",
            lines = listOf(
                "e2e4 e7e5 g1f3 b8c6 b1c3 g8f6 f1b5 c6d4 f3xe5 d8e7 e5f3 d4xb5 c3xb5 e7xe4 d1e2 e4xe2 e1xe2 f6d5"
            )
        ),
        GambitDefinition(
            id = "tal_modern_benoni",
            name = "Tal Modern Benoni Attack",
            color = PieceColor.BLACK,
            signature = "1.d4 Nf6 2.c4 c5 3.d5 e6 4.Nc3 exd5 5.cxd5 d6",
            description = "Senjata legendaris Mikhail Tal saat memegang Hitam! Gajah g7 & taktik lajur-e tajam.",
            lines = listOf(
                "d2d4 g8f6 c2c4 c7c5 d4d5 e7e6 b1c3 e6xd5 c4xd5 d7d6 e2e4 g7g6 g1f3 f8g7 f1e2 e8g8 e1g1 f8e8",
                "d2d4 g8f6 c2c4 c7c5 d4d5 e7e6 g1f3 e6xd5 c4xd5 d7d6 b1c3 g7g6 e2e4 f8g7"
            )
        ),
        GambitDefinition(
            id = "alien_black_trap",
            name = "Alien / Oh-No-My-Queen Trap",
            color = PieceColor.BLACK,
            signature = "1.e4 e5 2.Nf3 Nf6 3.Nxe5 Nc6 4.Nxc6 dxc6 5.d3 Bc5 6.Be2 Nxe4!!",
            description = "Korbankan Menteri d8 ala Alien/Rosen dengan Nxe4!! & Bxf2+ skakmat mematikan!",
            lines = listOf(
                // Famous Nxe4!! Bxd8 Bxf2+ Kf1 Ng3# / Bg4!!
                "e2e4 e7e5 g1f3 g8f6 f3xe5 b8c6 e5xc6 d7xc6 d2d3 f8c5 c1g5 f6xe4 g5xd8 c5xf2 e1e2 c8g4",
                "e2e4 e7e5 g1f3 g8f6 f3xe5 b8c6 e5xc6 d7xc6 d2d3 f8c5 f1e2 f6xe4 d3xe4 d8h4 e1g1 c5d6"
            )
        )
    )

    // Priority repertoire consulted automatically when Mikhail Tal Mode is ON and no single gambit is forced
    private val talWhitePriorityIds = listOf(
        "alien_gambit",
        "caro_tal_caveman",
        "smith_morra",
        "martian_gambit",
        "milner_barry",
        "evans_gambit",
        "nakhmanson_gambit",
        "muzio_gambit",
        "kings_gambit",
        "danish_gambit",
        "fried_liver",
        "leonhardt_scandi",
        "staunton_gambit",
        "blackmar_diemer"
    )

    private val talBlackPriorityIds = listOf(
        "traxler_counterattack",
        "alien_black_trap",
        "stafford_gambit",
        "marshall_attack",
        "schliemann_gambit",
        "tal_modern_benoni",
        "benko_gambit",
        "albin_countergambit",
        "budapest_gambit",
        "anti_london_steinitz",
        "portuguese_gambit",
        "froms_gambit",
        "calabrese_gambit"
    )

    private val gambitsById: Map<String, GambitDefinition> by lazy {
        allGambits.associateBy { it.id }
    }

    // Lazily compiled per-gambit FEN position -> UCI move lookup map
    private val compiledBooks = HashMap<String, Map<String, String>>()

    fun findById(id: String?): GambitDefinition? {
        if (id == null || id == NONE_ID) return null
        return gambitsById[id]
    }

    fun forColor(color: PieceColor?): List<GambitDefinition> {
        if (color == null) return allGambits
        return allGambits.filter { it.color == color }
    }

    /**
     * Looks up a prepared gambit book move for [fen] if [gambitId] is active and matches
     * the side to move. Resolves in <0.1ms and supports move-order transpositions automatically.
     */
    fun lookupMove(gambitId: String?, fen: String): GambitBookHit? {
        val gambit = findById(gambitId) ?: return null
        val game = ChessGame.fromFen(fen)
        if (game.sideToMove != gambit.color) return null

        val book = synchronized(compiledBooks) {
            compiledBooks.getOrPut(gambit.id) { compileGambitPositions(gambit) }
        }

        val key = positionKey(fen)
        val uci = book[key] ?: return null

        val legalMatch = game.generateLegalMoves().firstOrNull { it.toUci() == uci } ?: return null
        return GambitBookHit(
            gambit = gambit,
            uciMove = legalMatch.toUci(),
            from = legalMatch.from,
            to = legalMatch.to
        )
    }

    /**
     * Automatic Mikhail Tal opening repertoire lookup when Tal Mode is active and no single
     * specific gambit was locked. Picks Tal's sharpest gambit matching whatever defense is on board!
     */
    fun lookupTalRepertoireMove(fen: String): GambitBookHit? {
        val game = ChessGame.fromFen(fen)
        // On White's very first move (standard start), play Mikhail Tal's favorite 1.e4!
        if (fen.startsWith("rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w")) {
            return lookupMove("kings_gambit", fen)
        }
        val pool = if (game.sideToMove == PieceColor.WHITE) talWhitePriorityIds else talBlackPriorityIds
        for (id in pool) {
            lookupMove(id, fen)?.let { return it }
        }
        return null
    }

    /**
     * Cycles to the next/previous gambit matching [filterColor] (or all gambits if null),
     * including NONE_ID ("Stockfish Murni") at index 0.
     */
    fun cycleGambit(currentId: String?, delta: Int, filterColor: PieceColor?): String {
        val pool = listOf(NONE_ID) + forColor(filterColor).map { it.id }
        val currIdx = pool.indexOf(currentId ?: NONE_ID).let { if (it < 0) 0 else it }
        val nextIdx = (currIdx + delta).mod(pool.size)
        return pool[nextIdx]
    }

    internal fun compileGambitPositions(gambit: GambitDefinition): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (line in gambit.lines.asReversed()) {
            var g = ChessGame.standardStart()
            val tokens = line.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            for (raw in tokens) {
                val uci = raw.lowercase().replace("x", "").replace("+", "").replace("#", "")
                val key = positionKey(g.toFen())
                if (g.sideToMove == gambit.color) {
                    map[key] = uci
                }
                val next = g.applyUciMove(uci) ?: break
                g = next
            }
        }
        return map
    }

    internal fun positionKey(fen: String): String {
        val parts = fen.trim().split(Regex("\\s+"))
        val placement = parts.getOrElse(0) { "" }
        val side = parts.getOrElse(1) { "w" }
        return "$placement $side"
    }
}
