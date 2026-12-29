# ChessLens Overlay v2.0 (Android)

Aplikasi floating overlay Android untuk analisis catur instan di Chrome, Brave, atau aplikasi catur 2D lainnya — kini dilengkapi **52 Variasi Pembukaan Gambit (26 Putih + 26 Hitam)**, mesin penglihatan **Ultra-Fast 64-Square Vision (<3ms Board Lock)**, dan **Stockfish 19 NNUE** offline dengan pengaturan **Elo 100 – 3300**.

## Pembaruan Besar v2.0.0
1. **Repertoar 52 Variasi Gambit (`GambitBook`)**:
   - **26 Gambit Putih**: *Queen's Gambit*, *King's Gambit*, *Evans Gambit*, *Danish Gambit*, *Vienna Gambit*, *Smith-Morra*, *Scotch Gambit*, *Göring*, *Fried Liver*, *Halloween*, *Blackmar-Diemer*, *Urusov*, *Nakhmanson*, *Italian Gambit*, *Max Lange*, *Muzio*, *Bishop's Gambit*, *Cochrane*, *Boden-Kieseritzky*, *Sicilian Wing*, *Milner-Barry*, *Caro-Kann Fantasy*, *Tal/Caveman*, *Leonhardt Scandi*, *Staunton*, dan *Catalan Gambit*.
   - **26 Gambit Hitam**: *Stafford Gambit*, *Englund Gambit*, *Budapest*, *Fajarowicz*, *Albin Countergambit*, *Benko*, *Blumenfeld*, *Traxler Counterattack*, *Rousseau*, *Blackburne Shilling*, *Elephant*, *Latvian*, *Colorado*, *Schliemann/Jaenisch*, *Marshall Attack*, *Icelandic-Palme*, *Portuguese Scandi*, *Kloosterboer Scandi*, *Alekhine Krejcik*, *Anti-London Steinitz*, *Charlick*, *Von Hennig-Schara*, *Noteboom*, *From's Gambit*, *Calabrese*, dan *Rubinstein Countergambit*.
   - **Hybrid Auto-Handover**: Saat posisi berada di jalur gambit, panah **`★ GAMBIT`** muncul instan (`< 1 ms`) sebagai rekomendasi `#1` didampingi `#2` & `#3` dari Stockfish. Begitu lawan menyimpang atau pembukaan selesai, sistem otomatis menyerahkan kendali penuh ke Stockfish!
2. **Ultra-Fast Board Lock & Respons Instan (Fix Kotak Analisa Lelet)**:
   - **Event-Driven `OnImageAvailableListener` + Stationary Frame Cache (`80 ms`)**: Menghilangkan jeda 1 detik pada Android `VirtualDisplay` saat layar statis (di antara detak jam, lawan Bot, atau game tanpa waktu).
   - **Zero-Bitmap `ByteBuffer` Reader**: Membaca piksel `RGBA_8888` langsung ke *double-buffer* tanpa alokasi `Bitmap`.
   - **1D Separable Grid Snapper (`< 3 ms`) + Tombol `🔒 Kunci` di Panel `⚙`**: Mengunci kotak 8×8 hingga 15× lebih cepat, dengan opsi kunci posisi (`0.0 ms` overhead).

## Unduh APK Terbaru (v2.0.0)
- **[Unduh ChessLens-Stockfish19-v2.0.apk (~84 MB)](https://github.com/devprima-01/chesslens-overlay/raw/main/releases/ChessLens-Stockfish19-v2.0.apk)** — Versi penuh **v2.0.0** dengan **52 Gambit + Stockfish 19 NNUE** (Android 8.0+ ARM64).
- **[Halaman Releases v2.0.0](https://github.com/devprima-01/chesslens-overlay/releases/tag/v2.0.0)**
