# ChessLens Overlay (Android)

Aplikasi floating overlay Android yang memantau layar (Chrome, Brave, atau aplikasi catur 2D lainnya), mendeteksi papan catur dan posisi awal secara otomatis, melacak langkah legal, lalu menampilkan **3 panah rekomendasi langkah terbaik** beserta persentase peluang menang & evaluasi menggunakan engine **Stockfish 19 NNUE** secara offline.

## Yang Baru di v1.1.0
- **Kekuatan Engine Elo 100 – 3300**: Slider di aplikasi utama serta tombol `−100` / `+100` dan preset cepat (`200`, `600`, `1000`, `1400`, `1800`, `2200`, `2600`, `MAX`) di panel mengambang (`⚙`).
- **Pilih Warna Pemain (`AUTO` / `PUTIH` / `HITAM`)**: Analisis & panah hanya tampil saat giliran Anda; saat giliran lawan, pencarian langsung dihentikan dan panah dibersihkan.
- **Perbaikan Deteksi Orientasi Chess.com**: Deteksi bidak putih bergaris tepi gelap di kotak terang diperbaiki menggunakan luminansi inti bidak (`core 2×2`).
- **Respon ~3× Lebih Cepat (160 ms)**: Pembatalan pencarian Stockfish non-blocking + penghapusan instan panah lama begitu bidak berpindah.
- **Tahan Sorotan Kuning & Titik Langkah Legal Chess.com**: Deteksi langkah lebih stabil tanpa harus menekan restart berulang kali.
- **Live Evaluation Bar**: Indikator keunggulan vertikal di sisi kiri papan + badge win% anti-tumpuk.

## Unduh APK
- **[Unduh ChessLens-Stockfish19-v1.1.apk (~84 MB)](https://github.com/devprima-01/chesslens-overlay/raw/main/releases/ChessLens-Stockfish19-v1.1.apk)** — Versi terbaru v1.1.0 dengan **Stockfish 19 NNUE** (Android 8.0+ ARM64).
- **[Halaman Releases](https://github.com/devprima-01/chesslens-overlay/releases/tag/v1.1.0)**
