# ChessLens Overlay v2.1 (Android)

Aplikasi floating overlay Android untuk analisis & pembelajaran catur instan di Chrome, Brave, atau aplikasi catur 2D lainnya — kini dilengkapi **🔥 Mode Mikhail Tal (Playstyle Engine)**, **56 Variasi Pembukaan Gambit (28 Putih + 28 Hitam, termasuk 👽 Alien Gambit & Martian Gambit)**, mesin penglihatan **Ultra-Fast 64-Square Vision (<3ms Board Lock)**, dan **Stockfish 19 NNUE** offline dengan pengaturan **Elo 100 – 3300**.

## Pembaruan v2.1.0 (Mikhail Tal Mode & Alien Gambit)
1. **🔥 Menu Mode Mikhail Tal (`PlayStyleMode.MIKHAIL_TAL` & `TalStyleEvaluator`)**:
   - Dapat diaktifkan langsung dari **Menu Utama aplikasi** maupun **1-ketukan tombol `TAL`** di kapsul melayang & panel `⚙`.
   - **Fase Pembukaan**: Jika tidak ada 1 gambit tunggal yang dikunci, otomatis mengarahkan pembukaan ke repertoar tajam Mikhail Tal sesuai pertahanan lawan (*Alien Gambit*, *Tal Caro-Kann*, *Smith-Morra*, *Evans Gambit*, *Nakhmanson*, *Traxler Counterattack*, *Stafford*, *Tal Modern Benoni*, dll).
   - **Fase Middlegame (`TalStyleEvaluator`)**: Membuka pencarian `MultiPV 6+` pada Stockfish 19 NNUE lalu memprioritaskan **pengorbanan bidak terukur**, **skak agresif**, **badai pion**, dan **serangan ke lingkar Raja lawan** (`#1 ★ TAL`), sekaligus menghindari pertukaran Menteri pasif — dilengkapi **pengaman Anti-Blunder** serta tetap menampilkan langkah objektif aman Stockfish di `#2`!
2. **👽 Alien Gambit, Martian Gambit & 56 Variasi Gambit (`GambitBook`)**:
   - **28 Gambit Putih**: Ditambah **Alien Gambit (`1.e4 c6 2.d4 d5 3.Nc3 dxe4 4.Nxe4 Nf6 5.Ng5 h6 6.Nxf7!!`)** beserta jebakan `8.Nxe6!!` dan **Martian Gambit (Alien vs French `1...e6`)**.
   - **28 Gambit Hitam**: Ditambah **Tal Modern Benoni Attack** dan **Alien / Oh-No-My-Queen Trap (`Nxe4!!`)**.
3. **Ultra-Fast Board Lock (`< 3 ms`) & `🔒 Kunci Kotak`**:
   - Event-driven `OnImageAvailableListener` + `80 ms` Stationary Frame Cache + Zero-Bitmap `ByteBuffer` reader.

## Unduh APK Terbaru (v2.1.0)
- **[Unduh ChessLens-Stockfish19-v2.1.apk (~84 MB)](https://github.com/devprima-01/chesslens-overlay/raw/main/releases/ChessLens-Stockfish19-v2.1.apk)** — Versi penuh **v2.1.0** dengan **Mode Mikhail Tal + Alien Gambit + 56 Gambit + Stockfish 19 NNUE** (Android 8.0+ ARM64).
- **[Halaman Releases v2.1.0](https://github.com/devprima-01/chesslens-overlay/releases/tag/v2.1.0)**
