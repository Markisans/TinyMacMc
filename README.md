# TinyMacGz (Minecraft Java 26.1.2 - Fabric Client)

Mod client-side universal untuk merekam dan memutar ulang input mouse & keyboard secara presisi, dilengkapi GUI in-game (file browser makro seperti Litematica), Humanizer, dan fitur **Auto-Login** untuk layar dialog password server.

## Fitur Utama
- **Universal Input Recorder:** Merekam gerakan mouse (GUI & kamera 3D), klik kiri/kanan/tengah (press & release), scroll, dan input keyboard.
- **Presisi Koordinat GUI:** Posisi klik disimpan relatif terhadap titik tengah GUI sehingga tetap akurat meskipun ukuran jendela berubah.
- **Humanizer:** Timing jitter (distribusi Gaussian) dan micro pixel jitter agar pola klik lebih natural melalui pipeline input native Minecraft.
- **Mode Pengulangan Fleksibel:** Sekali (1x), Custom Count (angka bebas), atau Infinity (`∞`) dengan pengaturan Loop Delay (ms) dan Speed Multiplier.
- **File Browser In-Game:** Simpan, muat, hapus, dan pilih file `.json` langsung di GUI tanpa keluar Minecraft (`.minecraft/config/tinymacgz/macros/`).
- **Auto-Login Dialog:** Otomatis mengisi kolom Password dan mengklik tombol `Log In` pada layar dialog login server (bekerja baik di tahap Configuration Phase maupun in-game).

## Hotkey Default
- `G` — Buka GUI TinyMacGz
- `F6` — Mulai / Stop Rekam (bisa dipakai langsung di dalam Chest/Spawner GUI)
- `F7` — Mulai / Stop Putar Makro
- `F8` — Emergency Stop

## Cara Build di GitHub Actions
1. Push seluruh isi folder `TinyMacGz` ke repository GitHub.
2. Buka tab **Actions** dan jalankan workflow **Build TinyMacGz (MC 26.1.2)**.
3. Unduh artifact `TinyMacGz-26.1.2`, ekstrak `.jar`, lalu pindahkan ke folder `.minecraft/mods/`.
