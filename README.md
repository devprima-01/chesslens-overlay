# ChessLens Overlay (Android)

Aplikasi floating overlay Android yang memantau layar (Chrome, Brave, atau aplikasi catur 2D lainnya), membaca langsung **seluruh 64 kotak & jenis bidak (`P, N, B, R, Q, K`)**, lalu menampilkan **3 panah rekomendasi langkah terbaik** beserta persentase peluang menang & evaluasi menggunakan engine **Stockfish 19 NNUE** secara offline.

## Yang Baru di v1.2.0 (Anti-Ngawur / Direct 64-Square Recognition)
- **Direct 64-Square Piece Reader (`DirectBoardReader`)**: Membaca langsung bentuk siluet setiap bidak (`Pawn`, `Rook`, `Knight`, `Bishop`, `Queen`, `King` Putih & Hitam) di seluruh 64 kotak pada setiap giliran — **tidak pernah selisih/drift lagi**, bahkan langsung berfungsi **di tengah permainan (*mid-game*)** tanpa harus memulai dari langkah 1!
- **Anti Polusi Panah & Badge Sendiri (*Chroma-Keyed Overlay* + *Clean-Frame Sync*)**: Warna panah, garis tepi, badge *Royal Indigo*, dan teks *Ice-Cyan* dirancang 100% *chroma-keyed* serta Eval Bar diletakkan di luar tepi papan sehingga tangkapan layar `MediaProjection` tidak pernah mengira panah/badge sebagai bidak catur.
- **1-Pixel Internal Grid Snapper**: Mengunci garis kotak 8×8 papan dengan akurasi 1 piksel.
- **Live 8×8 Board Preview**: Ketuk ikon `⚙` di pil mengambang untuk melihat diagram 8×8 bidak yang sedang terbaca secara *real-time*.
- **Kekuatan Engine Elo 100 – 3300 & Pilihan Warna (`AUTO` / `PUTIH` / `HITAM`)**: Hanya menganalisis saat giliran Anda.

## Unduh APK Terbaru (v1.2.0)
- **[Unduh ChessLens-Stockfish19-v1.2.apk (~84 MB)](https://github.com/devprima-01/chesslens-overlay/raw/main/releases/ChessLens-Stockfish19-v1.2.apk)** — Versi terbaru **v1.2.0** dengan **Stockfish 19 NNUE** (Android 8.0+ ARM64).
- **[Halaman Releases v1.2.0](https://github.com/devprima-01/chesslens-overlay/releases/tag/v1.2.0)**
