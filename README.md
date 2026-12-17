# TinyMacGz (Minecraft Java 26.1.2 - Fabric Client)

Mod client-side universal untuk merekam dan memutar ulang input mouse & keyboard secara presisi, dilengkapi GUI in-game & Mod Menu, Background/Minimize Mode, Natural Timing, Auto-Login, dan Auto-Resume.

## Fitur Utama
- **Universal Input Recorder:** Merekam gerakan mouse (GUI & kamera 3D), klik kiri/kanan/tengah, scroll, dan input keyboard.
- **Background & Minimize Mode:** Makro GUI tetap berjalan mulus saat Minecraft di-minimize tanpa menggerakkan kursor Windows dan tanpa mengubah pengaturan Pause on Lost Focus pemain.
- **Natural Timing:** Variasi jeda Gaussian dan micro pixel jitter agar pola klik tetap natural.
- **Mode Pengulangan Fleksibel:** Sekali (1x), Custom Count, atau Infinity (`∞`) dengan Loop Delay (ms), Speed Multiplier, dan hitung mundur delay (`xxx s`) di HUD.
- **File Browser In-Game + Konfirmasi Hapus:** Simpan, muat, dan hapus file `.json` langsung di GUI dengan popup konfirmasi hapus.
- **Auto-Login & Auto-Resume:** Otomatis mengisi password (tersensor di GUI dengan tombol Show/Hide), mendeteksi tombol login server secara otomatis, dan melanjutkan makro dari titik terakhir setelah reconnect.
- **Mod Menu Support:** Dilengkapi ikon pixel-art dan menu konfigurasi langsung dari Mod Menu sebelum masuk game.

## Cara Build di GitHub Actions
1. Push seluruh isi folder `TinyMacGz` ke repository GitHub.
2. Buka tab **Actions** dan jalankan workflow **Build TinyMacGz (MC 26.1.2)**.
3. Unduh artifact `TinyMacGz-26.1.2`, ekstrak `.jar`, lalu pindahkan ke folder `.minecraft/mods/`.

[![Architecture diagram of markisans/tinymacmc](https://gitdiagram.com/markisans/tinymacmc/diagram.png)](https://gitdiagram.com/markisans/tinymacmc?utm_source=readme&utm_medium=picture)
