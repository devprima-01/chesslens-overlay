# ChessLens Overlay (Android)

Aplikasi floating overlay Android yang memantau layar (Chrome, Brave, atau aplikasi catur 2D lainnya), membaca langsung **seluruh 64 kotak & jenis bidak (`P, N, B, R, Q, K`)** pada frame bersih tanpa kedipan (*Zero-Flicker 2-State Vision*), lalu menampilkan **3 panah rekomendasi langkah terbaik** beserta persentase peluang menang & evaluasi menggunakan engine **Stockfish 19 NNUE** secara offline.

## Yang Baru di v1.3.0 (Zero-Flicker 2-State Vision)
- **Zero-Flicker 2-State Engine (`SCANNING_CLEAN` ↔ `SHOWING_ARROWS`)**:
  - Analisis hanya pernah membaca frame papan yang **100% bersih tanpa panah/badge**, sehingga grafik panah tidak mungkin mencemari pengenalan bidak.
  - Saat panah tampil, sistem mengunci *post-arrow RGB snapshot* sehingga panah **tidak berkedip** ketika Anda berpikir atau mengetuk bidak pertama kali (*Tap #1*), dan **langsung bersih `<140ms`** begitu langkah dijalankan.
- **Hybrid 20×20 + 16×16 Direct Piece Classifier**:
  - Mengenali seluruh 64 kotak secara langsung setiap giliran (tidak pernah *drift*/selisih lagi & langsung jalan walau dinyalakan di tengah permainan).
  - Kebal terhadap **sorotan merah Raja Skak (*Check*)**, titik/ring langkah legal Chess.com, serta kuda menghadap kiri maupun kanan.
  - Validasi hukum catur menolak layar *pop-up Game Over / Promosi* agar tidak merusak posisi.
- **Koreksi Offset Layar Fisik 1:1 (`getLocationOnScreen`)**: Memastikan koordinat panah presisi di semua HP (Samsung One UI, Xiaomi, Oppo, Vivo, *punch-hole/notch*).
- **Panel Mengambang `⚙` Lengkap**: Slider/preset **Elo 100 – 3300**, pilihan warna **`AUTO` / `PUTIH` / `HITAM`**, **Daftar Teks Top 3 Langkah**, dan **Diagram Papan 8×8 Live**.

## Unduh APK Terbaru (v1.3.0)
- **[Unduh ChessLens-Stockfish19-v1.3.apk (~84 MB)](https://github.com/devprima-01/chesslens-overlay/raw/main/releases/ChessLens-Stockfish19-v1.3.apk)** — Versi penuh **v1.3.0** dengan **Stockfish 19 NNUE** (Android 8.0+ ARM64).
- **[Halaman Releases v1.3.0](https://github.com/devprima-01/chesslens-overlay/releases/tag/v1.3.0)**
