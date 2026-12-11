package com.tinymacgz.gui;

import com.tinymacgz.preset.VillagerTradeCatalog;
import net.minecraft.client.gui.GuiGraphicsExtractor;

public class GuiIconHelper {

    /**
     * Menggambar potret kepala Villager pixel-art 16x16 sesuai profesinya
     * (topi jerami Farmer, topi buku & kacamata Librarian, bulu Fletcher, monokel Cartographer, dll).
     */
    public static void drawVillagerPortrait(GuiGraphicsExtractor g, VillagerTradeCatalog.ProfessionInfo prof, int x, int y) {
        int skin = 0xFFB88763;
        int skinDark = 0xFF96694A;
        int brow = 0xFF4A3121;
        int eyeGreen = 0xFF2E8B57;
        int nose = 0xFFA67554;

        // Bingkai gelap tipis
        g.fill(x, y, x + 16, y + 16, 0xFF141722);
        // Dasar wajah villager
        g.fill(x + 2, y + 3, x + 14, y + 15, skin);
        // Bayangan samping wajah
        g.fill(x + 2, y + 4, x + 3, y + 15, skinDark);
        g.fill(x + 13, y + 4, x + 14, y + 15, skinDark);
        // Alis unibrow khas villager
        g.fill(x + 3, y + 6, x + 13, y + 7, brow);
        // Mata putih + pupil hijau zamrud
        g.fill(x + 4, y + 7, x + 6, y + 9, 0xFFFFFFFF);
        g.fill(x + 5, y + 7, x + 6, y + 9, eyeGreen);
        g.fill(x + 10, y + 7, x + 12, y + 9, 0xFFFFFFFF);
        g.fill(x + 10, y + 7, x + 11, y + 9, eyeGreen);
        // Hidung panjang khas villager
        g.fill(x + 7, y + 8, x + 9, y + 13, nose);
        g.fill(x + 7, y + 12, x + 9, y + 13, skinDark);
        // Kerah jubah profesi di bagian bawah
        g.fill(x + 2, y + 14, x + 14, y + 16, prof.robeColor());

        String id = prof.id();
        switch (id) {
            case "farmer" -> {
                // Topi jerami lebar + pita merah
                g.fill(x + 1, y + 3, x + 15, y + 5, prof.hatColor());
                g.fill(x + 3, y + 1, x + 13, y + 3, prof.hatColor());
                g.fill(x + 3, y + 3, x + 13, y + 4, prof.accentColor());
            }
            case "librarian" -> {
                // Topi buku merah + kacamata
                g.fill(x + 2, y + 1, x + 14, y + 4, prof.hatColor());
                g.fill(x + 3, y + 2, x + 13, y + 3, prof.accentColor());
                g.fill(x + 3, y + 7, x + 7, y + 8, 0xFFE6D48A);
                g.fill(x + 9, y + 7, x + 13, y + 8, 0xFFE6D48A);
                g.fill(x + 7, y + 7, x + 9, y + 8, 0xFFB89E44);
            }
            case "fletcher" -> {
                // Topi pemanah + bulu putih di kanan atas
                g.fill(x + 2, y + 1, x + 14, y + 4, prof.hatColor());
                g.fill(x + 12, y + 0, x + 15, y + 2, prof.accentColor());
                g.fill(x + 11, y + 2, x + 13, y + 3, prof.accentColor());
            }
            case "armorer" -> {
                // Pelindung las besi di dahi
                g.fill(x + 2, y + 1, x + 14, y + 5, prof.hatColor());
                g.fill(x + 4, y + 2, x + 12, y + 4, prof.accentColor());
            }
            case "weaponsmith" -> {
                // Penutup mata hitam di mata kanan
                g.fill(x + 3, y + 6, x + 7, y + 10, 0xFF1E1E1E);
                g.fill(x + 2, y + 5, x + 14, y + 6, 0xFF2B2B2B);
            }
            case "cartographer" -> {
                // Monokel emas di mata kanan
                g.fill(x + 9, y + 6, x + 13, y + 10, prof.accentColor());
                g.fill(x + 10, y + 7, x + 12, y + 9, 0xFF7FD4FF);
            }
            case "butcher" -> {
                // Ikat kepala merah khas butcher
                g.fill(x + 2, y + 3, x + 14, y + 5, prof.hatColor());
            }
            case "cleric" -> {
                // Tudung ungu & aksen emas
                g.fill(x + 2, y + 1, x + 14, y + 4, prof.hatColor());
                g.fill(x + 6, y + 14, x + 10, y + 16, prof.accentColor());
            }
            default -> {
                // Topi/band profesi standar
                g.fill(x + 2, y + 1, x + 14, y + 4, prof.hatColor());
                g.fill(x + 3, y + 3, x + 13, y + 4, prof.accentColor());
            }
        }
    }

    /**
     * Menggambar 1 ikon daging Hunger Bar (10x10 px) di dalam tombol 14x14 px.
     * full = true (daging terisi) / false (slot lapar kosong).
     */
    public static void drawHungerDrumstick(GuiGraphicsExtractor g, int x, int y, boolean full, boolean selected) {
        if (selected) {
            // Sorotan cyan terang untuk posisi trigger yang dipilih user
            g.fill(x - 1, y - 1, x + 15, y + 15, 0xFF66EEFF);
            g.fill(x, y, x + 14, y + 14, 0xFF1A2233);
        }

        int ox = x + 2;
        int oy = y + 2;

        // Outline luar daging (hitam / abu gelap)
        int outline = full ? 0xFF1A0F0A : 0xFF2A2E3A;
        g.fill(ox + 3, oy + 1, ox + 9, oy + 7, outline);
        g.fill(ox + 2, oy + 2, ox + 10, oy + 6, outline);
        g.fill(ox + 1, oy + 6, ox + 5, oy + 9, outline);

        if (full) {
            // Daging coklat-merah penuh khas Minecraft
            g.fill(ox + 3, oy + 2, ox + 9, oy + 6, 0xFFB85D32);
            g.fill(ox + 4, oy + 2, ox + 8, oy + 5, 0xFFD47442);
            // Highlight mengkilap daging
            g.fill(ox + 5, oy + 2, ox + 7, oy + 3, 0xFFF2A679);
            // Tulang putih di kiri bawah
            g.fill(ox + 2, oy + 6, ox + 4, oy + 8, 0xFFF5F5F5);
            g.fill(ox + 1, oy + 7, ox + 3, oy + 9, 0xFFD9D9D9);
        } else {
            // Slot hunger kosong
            g.fill(ox + 3, oy + 2, ox + 9, oy + 6, 0xFF3E4452);
            g.fill(ox + 2, oy + 6, ox + 4, oy + 8, 0xFF555C6B);
        }
    }
}
