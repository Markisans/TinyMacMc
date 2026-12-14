package com.tinymacgz.gui;

import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.blackjack.BlackjackProfile;
import com.tinymacgz.blackjack.BlackjackStrategy;
import com.tinymacgz.config.ModConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;

/**
 * Panel kontrol & statistik live di samping kanan GUI MEJA BLACKJACK:
 * - Info aturan aktif (Single-Deck EV | S17/H17 | Peek/NoPk)
 * - Saran langkah optimal + perbandingan EV eksak (ST / HT / DB / SR)
 * - Statistik sesi berjalan (reset otomatis tiap sesi baru)
 * - Tombol "Ambil Alih" / "Lanjut Auto", "Exit Ronde Berikutnya", dan "Exit" (auto-detect).
 */
public final class BlackjackOverlay {
    // CHANGED: Widen panel from 152 -> 176 so Ronde + WR + Loop:xxx never clips on the right
    private static final int PANEL_W = 176;
    private static final int PANEL_H = 228;

    private static boolean panelVisible = false;
    private static int btnTakeoverX, btnTakeoverY, btnTakeoverW, btnTakeoverH;
    private static int btnExitNextX, btnExitNextY, btnExitNextW, btnExitNextH;
    private static int btnExitNowX, btnExitNowY, btnExitNowW, btnExitNowH;

    private BlackjackOverlay() {
    }

    public static void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        Minecraft mc = Minecraft.getInstance();
        BlackjackManager mgr = BlackjackManager.getInstance();
        ModConfig cfg = ModConfig.get();

        if (mc.player == null || mc.screen == null || !mgr.isBlackjackScreen(mc.screen)) {
            panelVisible = false;
            return;
        }
        if (!cfg.bjShowOverlayWhenManual && mgr.isManualOverride() && !mgr.isPendingExitAfterSurrender()) {
            panelVisible = false;
            return;
        }

        Screen screen = mc.screen;
        int chestRight = (screen.width + 176) / 2;
        int availRight = screen.width - chestRight - 8;
        int panelW = (availRight >= 118) ? Math.min(PANEL_W, availRight) : Math.min(PANEL_W, Math.max(118, screen.width - 8));
        int px = Math.min(screen.width - panelW - 4, chestRight + 6);
        int py = Math.max(6, (screen.height - PANEL_H) / 2);
        panelVisible = true;

        // Latar panel
        graphics.fill(px, py, px + panelW, py + PANEL_H, 0xEA121622);
        graphics.fill(px, py, px + panelW, py + 18, 0xFF1D2438);
        graphics.fill(px, py, px + panelW, py + 1, 0x9944CCFF);
        graphics.fill(px, py + PANEL_H - 1, px + panelW, py + PANEL_H, 0x6644CCFF);
        graphics.fill(px, py, px + 1, py + PANEL_H, 0x6644CCFF);
        graphics.fill(px + panelW - 1, py, px + panelW, py + PANEL_H, 0x6644CCFF);

        // Header + Status Badge
        graphics.text(mc.font, Component.literal("✦ BJ MODE"), px + 6, py + 5, 0xFF66EEFF);
        String badge;
        int badgeColor;
        if (mgr.isPendingExitAfterSurrender()) {
            badge = "EXIT...";
            badgeColor = 0xFFFF6666;
        } else if (mgr.isManualOverride()) {
            badge = "MANUAL";
            badgeColor = 0xFFFFCC44;
        } else {
            badge = "AUTO";
            badgeColor = 0xFF44FF66;
        }
        int bw = mc.font.width(badge);
        graphics.text(mc.font, Component.literal(badge), px + panelW - bw - 6, py + 5, badgeColor);

        int y = py + 23;
        int lx = px + 7;

        // Mode taruhan, aturan aktif, & status AI Self-Learning per server
        boolean isH17 = mgr.resolveEffectiveH17(cfg);
        boolean peeks = mgr.resolveEffectiveDealerPeeks(cfg);
        boolean infDeck = mgr.resolveEffectiveInfiniteDeck(cfg);
        String modeName = formatBetModeShort(cfg.bjBetMode);
        String deckStr = infDeck ? "∞D" : "1D";
        String ruleStr = (isH17 ? "H17" : "S17") + "/" + (peeks ? "Pk" : "NoPk");
        graphics.text(mc.font, Component.literal(trimText(mc, modeName + " | " + deckStr + " " + ruleStr, panelW - 14)), lx, y, 0xFFDCE6F5);
        y += 11;

        BlackjackProfile prof = mgr.getActiveProfile();
        String aiText = (prof != null)
                ? prof.getStatusBadgeText(cfg.bjAdaptiveLearning, isH17, peeks)
                : (cfg.bjAdaptiveLearning ? "AI: Memuat..." : "AI: OFF (Teori)");
        int aiCol = (prof != null)
                ? prof.getStatusBadgeColor(cfg.bjAdaptiveLearning, isH17, peeks)
                : 0xFF99AABB;
        graphics.text(mc.font, Component.literal(trimText(mc, aiText, panelW - 14)), lx, y, aiCol);
        y += 11;

        long curBet = mgr.getCurrentTableBet();
        long nextBet = mgr.getNextPlannedBet();
        graphics.text(mc.font, Component.literal(trimText(mc, "Bet: $" + formatCompact(curBet) + " -> $" + formatCompact(nextBet), panelW - 14)), lx, y, 0xFFFFDD66);
        y += 11;

        // Kartu & Saran EV Eksak
        BlackjackManager.TableSnapshot snap = mgr.getLatestSnapshot();
        BlackjackStrategy.Decision dec = mgr.getLatestDecision();

        String handLine = "Kartu: Menunggu...";
        if (snap != null && !snap.playerCards().isEmpty()) {
            BlackjackStrategy.HandInfo pInfo = BlackjackStrategy.evaluateHand(snap.playerCards());
            String dUp = !snap.dealerCards().isEmpty() ? snap.dealerCards().get(0).shortLabel() : "?";
            handLine = pInfo.describe() + " vs D:" + dUp;
        }
        graphics.text(mc.font, Component.literal(trimText(mc, handLine, panelW - 14)), lx, y, 0xFFEEEEEE);
        y += 12;

        // Kotak Saran & EV Eksak 3 baris
        graphics.fill(lx - 2, y - 2, px + panelW - 5, y + 31, 0xBB192033);
        if (dec != null) {
            graphics.text(mc.font, Component.literal(trimText(mc, "Aksi: " + dec.action().label + " (" + BlackjackStrategy.formatEvPct(dec.bestEv()) + ")", panelW - 14)), lx + 1, y, dec.action().color);
            String evLine1 = "ST:" + BlackjackStrategy.formatEvPct(dec.evStand())
                    + "  HT:" + BlackjackStrategy.formatEvPct(dec.evHit());
            String evLine2 = "DB:" + BlackjackStrategy.formatEvPct(dec.evDouble())
                    + "  SR:" + BlackjackStrategy.formatEvPct(dec.evSurrender());
            graphics.text(mc.font, Component.literal(trimText(mc, evLine1, panelW - 14)), lx + 1, y + 10, 0xFF9FB4CC);
            graphics.text(mc.font, Component.literal(trimText(mc, evLine2, panelW - 14)), lx + 1, y + 20, 0xFF8EA3BB);
        } else {
            graphics.text(mc.font, Component.literal(cfg.bjAdaptiveLearning ? "Bayesian Adaptive EV" : ("Exact " + (infDeck ? "∞-Deck" : "1-Deck") + " EV")), lx + 1, y, 0xFF88AACC);
            graphics.text(mc.font, Component.literal(trimText(mc, mgr.getStatusText(), panelW - 14)), lx + 1, y + 11, 0xFFCCDDEE);
            graphics.text(mc.font, Component.literal("Siap membaca kartu..."), lx + 1, y + 21, 0xFF7D90A8);
        }
        y += 35;

        // Garis pemisah Statistik Sesi
        graphics.fill(lx - 1, y, px + panelW - 6, y + 1, 0x44FFFFFF);
        y += 4;

        int rounds = mgr.getRoundsPlayed();
        int decided = mgr.getWins() + mgr.getLosses() + mgr.getSurrenders();
        double wr = decided > 0 ? (mgr.getWins() * 100.0 / decided) : 0.0;
        // CHANGED: Format loop counter cleanly as Loop:xxx
        String loopBadge = cfg.bjAutoLoop ? (" | Loop:" + mgr.getLoopSessionNumber()) : "";
        graphics.text(mc.font, Component.literal(trimText(mc, String.format(Locale.US, "Ronde: %d | WR: %.0f%%%s", rounds, wr, loopBadge), panelW - 14)), lx, y, 0xFF99EEFF);
        y += 11;

        String wlp = "W:" + mgr.getWins() + " L:" + mgr.getLosses() + " P:" + mgr.getPushes()
                + " BJ:" + mgr.getBlackjacks() + " SR:" + mgr.getSurrenders();
        graphics.text(mc.font, Component.literal(trimText(mc, wlp, panelW - 14)), lx, y, 0xFFDDDDDD);
        y += 11;

        double profit = mgr.getSessionProfit();
        int profColor = profit > 0.5 ? 0xFF44FF66 : (profit < -0.5 ? 0xFFFF5555 : 0xFFCCCCCC);
        String profLine = "Profit: " + BlackjackManager.formatSignedMoney(profit);
        if (mgr.isTrailingStopArmed(cfg)) {
            long floorVal = Math.round(mgr.getTrailingStopFloor(cfg));
            profLine += " [Lk:" + (floorVal >= 0 ? "+" : "-") + "$" + formatCompact(Math.abs(floorVal)) + "]";
        }
        graphics.text(mc.font, Component.literal(trimText(mc, profLine, panelW - 14)), lx, y, profColor);
        y += 11;

        String balStr = mgr.getLastKnownBalance() >= 0.0
                ? ("$" + formatCompact(Math.round(mgr.getLastKnownBalance())))
                : "-";
        graphics.text(mc.font, Component.literal(trimText(mc, "Saldo: " + balStr, panelW - 14)), lx, y, 0xFF88CCAA);
        y += 14;

        // ==================== 3 TOMBOL KONTROL PANEL KANAN ====================
        int btnW = panelW - 12;
        int btnX = px + 6;
        int btnH = 18;

        // 1. Ambil Alih / Lanjut Auto
        btnTakeoverX = btnX;
        btnTakeoverY = y;
        btnTakeoverW = btnW;
        btnTakeoverH = btnH;
        boolean manual = mgr.isManualOverride();
        drawOverlayButton(
                graphics, mc, btnX, y, btnW, btnH,
                manual ? "▶ Lanjut Auto" : "✋ Ambil Alih",
                manual ? 0xFF1F5A33 : 0xFF4F3E18,
                manual ? 0xFF2D7A48 : 0xFF705822,
                true, mouseX, mouseY
        );
        y += btnH + 4;

        // 2. Exit Ronde Berikutnya
        btnExitNextX = btnX;
        btnExitNextY = y;
        btnExitNextW = btnW;
        btnExitNextH = btnH;
        boolean exitNext = mgr.isExitNextRound();
        drawOverlayButton(
                graphics, mc, btnX, y, btnW, btnH,
                exitNext ? "✓ Exit Ronde Berikutnya" : "Exit Ronde Berikutnya",
                exitNext ? 0xFF7A4414 : 0xFF232C42,
                exitNext ? 0xFF9C591B : 0xFF334160,
                true, mouseX, mouseY
        );
        y += btnH + 4;

        // 3. Exit (Auto-detect: aktif HANYA jika SURRENDER atau KELUAR MEJA ada di GUI!)
        btnExitNowX = btnX;
        btnExitNowY = y;
        btnExitNowW = btnW;
        btnExitNowH = btnH;
        boolean canExit = mgr.canSafeExitNow();
        String exitLabel;
        if (!canExit) {
            exitLabel = "Exit (Terkunci)";
        } else if (snap != null && snap.slotExitTable() >= 0) {
            exitLabel = "✖ Exit Meja";
        } else {
            exitLabel = "✖ Exit (Surrender)";
        }
        drawOverlayButton(
                graphics, mc, btnX, y, btnW, btnH,
                exitLabel,
                0xFF6E2020, 0xFF922C2C,
                canExit, mouseX, mouseY
        );
    }

    
    public static boolean handleMouseClick(Minecraft mc, double guiX, double guiY, int button) {
        if (!panelVisible || button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return false;
        }
        BlackjackManager mgr = BlackjackManager.getInstance();
        if (mc == null || mc.screen == null || !mgr.isBlackjackScreen(mc.screen)) {
            return false;
        }

        if (hit(guiX, guiY, btnTakeoverX, btnTakeoverY, btnTakeoverW, btnTakeoverH)) {
            mgr.toggleManualOverride();
            return true;
        }
        if (hit(guiX, guiY, btnExitNextX, btnExitNextY, btnExitNextW, btnExitNextH)) {
            mgr.toggleExitNextRound();
            return true;
        }
        if (hit(guiX, guiY, btnExitNowX, btnExitNowY, btnExitNowW, btnExitNowH)) {
            if (mgr.canSafeExitNow()) {
                mgr.requestSafeExit(mc);
            }
            return true;
        }
        return false;
    }

    private static void drawOverlayButton(
            GuiGraphicsExtractor graphics,
            Minecraft mc,
            int x,
            int y,
            int w,
            int h,
            String label,
            int bgNormal,
            int bgHover,
            boolean enabled,
            int mouseX,
            int mouseY
    ) {
        boolean hovered = enabled && hit(mouseX, mouseY, x, y, w, h);
        int bg = !enabled ? 0xAA252830 : (hovered ? bgHover : bgNormal);
        int border = !enabled ? 0x55555566 : (hovered ? 0xCCFFFFFF : 0x7799BBDD);
        int txtCol = !enabled ? 0xFF777B88 : 0xFFFFFFFF;

        graphics.fill(x, y, x + w, y + h, bg);
        graphics.fill(x, y, x + w, y + 1, border);
        graphics.fill(x, y + h - 1, x + w, y + h, border);
        graphics.fill(x, y, x + 1, y + h, border);
        graphics.fill(x + w - 1, y, x + w, y + h, border);

        String fitLabel = trimText(mc, label, w - 6);
        int tw = mc.font.width(fitLabel);
        graphics.text(mc.font, Component.literal(fitLabel), x + (w - tw) / 2, y + (h - 8) / 2, txtCol);
    }

    private static String trimText(Minecraft mc, String text, int maxPx) {
        if (text == null || text.isEmpty() || mc.font.width(text) <= maxPx) {
            return text == null ? "" : text;
        }
        String ell = "..";
        int limit = Math.max(8, maxPx - mc.font.width(ell));
        int end = text.length();
        while (end > 0 && mc.font.width(text.substring(0, end)) > limit) {
            end--;
        }
        return text.substring(0, end) + ell;
    }

    private static boolean hit(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx <= x + w && my >= y && my <= y + h;
    }

    private static String formatBetModeShort(String mode) {
        if (mode == null) return "Flat";
        return switch (mode) {
            case "MARTINGALE" -> "Martingale";
            case "PAROLI" -> "Paroli";
            default -> "Flat";
        };
    }

    private static String formatCompact(long v) {
        if (Math.abs(v) >= 1_000_000L) {
            return String.format(Locale.US, "%.2fM", v / 1_000_000.0);
        }
        if (Math.abs(v) >= 10_000L) {
            return String.format(Locale.US, "%.1fk", v / 1_000.0);
        }
        return BlackjackManager.formatMoney(v);
    }
}
