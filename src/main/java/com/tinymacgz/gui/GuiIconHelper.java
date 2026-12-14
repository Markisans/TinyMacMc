package com.tinymacgz.gui;

import com.tinymacgz.preset.VillagerTradeCatalog;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.Map;

public class GuiIconHelper {
    private static final Identifier VILLAGER_BASE_TEXTURE =
            Identifier.withDefaultNamespace("textures/entity/villager/villager.png");
    private static final Map<String, Identifier> PROFESSION_TEXTURES = new HashMap<>();

    private static Identifier getProfessionTexture(String professionId) {
        return PROFESSION_TEXTURES.computeIfAbsent(
                professionId,
                id -> Identifier.withDefaultNamespace("textures/entity/villager/profession/" + id + ".png")
        );
    }

    /**
     * Menggambar wajah Villager asli dari aset tekstur bawaan Minecraft (64x64):
     * - Base kepala (u=8, v=8, 8x10) dari villager.png
     * - Layer wajah & topi profesi (u=8, v=8 dan u=40, v=8, 8x10) dari profession/<id>.png
     * - Hidung khas villager (u=26, v=2, 2x4) dari villager.png
     * Dirender pada skala integer 2x (16x20 px) agar tajam dan persis seperti di dalam game.
     */
    public static void drawVillagerPortrait(GuiGraphicsExtractor g, VillagerTradeCatalog.ProfessionInfo prof, int x, int y) {
        Identifier profTex = getProfessionTexture(prof.id());

        // 1. Wajah dasar Villager asli (8x10 -> 16x20)
        g.blit(RenderPipelines.GUI_TEXTURED, VILLAGER_BASE_TEXTURE, x, y, 8.0F, 8.0F, 16, 20, 8, 10, 64, 64);

        // 2. Layer wajah profesi (kacamata, ikat kepala, penutup mata, dll.)
        g.blit(RenderPipelines.GUI_TEXTURED, profTex, x, y, 8.0F, 8.0F, 16, 20, 8, 10, 64, 64);

        // 3. Layer topi/hat profesi (topi bulu Fletcher, topi jerami Farmer, topi buku Librarian, dll.)
        g.blit(RenderPipelines.GUI_TEXTURED, profTex, x, y, 40.0F, 8.0F, 16, 20, 8, 10, 64, 64);

        // 4. Hidung Villager asli di depan wajah (2x4 -> 4x7 di bagian tengah bawah)
        g.blit(RenderPipelines.GUI_TEXTURED, VILLAGER_BASE_TEXTURE, x + 6, y + 13, 26.0F, 2.0F, 4, 7, 2, 4, 64, 64);
    }

    /**
     * Menggambar 1 ikon daging Hunger Bar (10x10 px) di dalam tombol 14x14 px.
     * full = true (daging terisi) / false (slot lapar kosong).
     */
    public static void drawHungerDrumstick(GuiGraphicsExtractor g, int x, int y, boolean full, boolean selected) {
        if (selected) {
            g.fill(x - 1, y - 1, x + 15, y + 15, 0xFF66EEFF);
            g.fill(x, y, x + 14, y + 14, 0xFF1A2233);
        }

        int ox = x + 2;
        int oy = y + 2;

        int outline = full ? 0xFF1A0F0A : 0xFF2A2E3A;
        g.fill(ox + 3, oy + 1, ox + 9, oy + 7, outline);
        g.fill(ox + 2, oy + 2, ox + 10, oy + 6, outline);
        g.fill(ox + 1, oy + 6, ox + 5, oy + 9, outline);

        if (full) {
            g.fill(ox + 3, oy + 2, ox + 9, oy + 6, 0xFFB85D32);
            g.fill(ox + 4, oy + 2, ox + 8, oy + 5, 0xFFD47442);
            g.fill(ox + 5, oy + 2, ox + 7, oy + 3, 0xFFF2A679);
            g.fill(ox + 2, oy + 6, ox + 4, oy + 8, 0xFFF5F5F5);
            g.fill(ox + 1, oy + 7, ox + 3, oy + 9, 0xFFD9D9D9);
        } else {
            g.fill(ox + 3, oy + 2, ox + 9, oy + 6, 0xFF3E4452);
            g.fill(ox + 2, oy + 6, ox + 4, oy + 8, 0xFF555C6B);
        }
    }

    /**
     * CHANGED: Unified 6x6 status indicator square matching TinyMacGzScreen & PresetMacroScreen
     * (bright green 0xFF44FF66 when selected/active, muted slate 0xFF555D6E when unselected, dark 1px border).
     */
    public static void drawStatusSquare(GuiGraphicsExtractor g, int x, int y, boolean active) {
        int col = active ? 0xFF44FF66 : 0xFF555D6E;
        g.fill(x - 1, y - 1, x + 7, y + 7, 0xCC0D1018);
        g.fill(x, y, x + 6, y + 6, col);
    }

    /**
     * CHANGED: Compact vertical scrollbar renderer for scrollable lists.
     */
    public static void drawVerticalScrollbar(
            GuiGraphicsExtractor g,
            int trackX,
            int trackTop,
            int trackHeight,
            int scrollOffset,
            int visibleCount,
            int totalCount
    ) {
        if (totalCount <= visibleCount || trackHeight <= 8) {
            return;
        }
        g.fill(trackX, trackTop, trackX + 3, trackTop + trackHeight, 0x55202838);
        int maxScroll = Math.max(1, totalCount - visibleCount);
        int thumbH = Math.max(14, (int) Math.round(trackHeight * (visibleCount / (double) totalCount)));
        int thumbRange = Math.max(1, trackHeight - thumbH);
        int thumbY = trackTop + (int) Math.round(thumbRange * (scrollOffset / (double) maxScroll));
        g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, 0xCC66EEFF);
    }
}
