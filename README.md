# ChessLens Overlay (Android)

Aplikasi floating overlay Android yang memantau layar (Chrome, Brave, atau aplikasi catur 2D lainnya), mendeteksi papan catur dan posisi awal secara otomatis, melacak langkah legal, lalu menampilkan **3 panah rekomendasi langkah terbaik** beserta persentase peluang menang menggunakan engine **Stockfish** secara offline.

## Fitur Utama
- **Deteksi Papan Otomatis (`BoardDetector`)**: Menemukan koordinat papan 8×8 secara otomatis di layar browser Chrome/Brave.
- **Pelacakan Langkah & Orientasi Otomatis (`BoardStateTracker` + `ChessGame`)**: Mendeteksi mulai permainan, sisi Putih/Hitam di bawah, serta langkah legal (termasuk rokade & *en passant*).
- **Engine Stockfish Offline (`MultiPV = 3`)**: Menampilkan 3 rekomendasi langkah terbaik (Hijau #1, Biru #2, Oranye #3) dengan persentase peluang menang.
- **Floating Overlay Click-Through**: Tidak menghalangi sentuhan layar, dilengkapi kontrol mengambang (`⟳`, `AUTO`/`1-TAP`, `⇅`, `👁`, `✕`).

## Unduh APK
Buka halaman **Releases** di repositori ini untuk mengunduh file `.apk` siap pasang:
- `ChessLens-Stockfish19-v1.0.apk` — Versi penuh dengan **Stockfish 19 NNUE** (Android 8.0+ ARM64).
- `ChessLens-Lite-v1.0.apk` — Versi ringan (~6.5 MB) dengan **Stockfish 11 ARM64**.
