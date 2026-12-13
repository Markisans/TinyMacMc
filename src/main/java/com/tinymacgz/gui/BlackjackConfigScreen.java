package com.tinymacgz.gui;

import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.blackjack.BlackjackProfile;
import com.tinymacgz.config.ModConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class BlackjackConfigScreen extends Screen {
    private final Screen parent;

    private EditBox baseBetBox;
    private EditBox maxBetBox;
    private EditBox stopWinBox;
    private EditBox stopLossBox;
    private EditBox trailingStartBox;
    private EditBox trailingDropBox;
    private EditBox minBalanceBox;
    private EditBox maxRoundsBox;
    private EditBox clickMinBox;
    private EditBox clickMaxBox;
    private EditBox roundMinBox;
    private EditBox roundMaxBox;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private String feedbackText = "";
    private int feedbackColor = 0xFF55FF77;

    public BlackjackConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — BJ Mode (Adaptive AI v1.8.1)"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        boolean inWorld = this.minecraft != null && this.minecraft.player != null;
        if (inWorld) {
            BlackjackManager.getInstance().ensureProfileLoaded(this.minecraft, cfg.bjBaseBet);
        }

        this.panelWidth = Math.min(460, this.width - 14);
        this.panelHeight = Math.min(286, this.height - 10);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int leftX = panelLeft + 10;
        int leftW = 206;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 25;

        // ================= KOLOM KIRI: MODE TARUHAN, AI PER-TIER & MULAI =================
        int ly = panelTop + 25;
        int thirdL = (leftW - 6) / 3;
        int midW = leftW - thirdL * 2 - 6;
        int halfL = (leftW - 4) / 2;

        this.addRenderableWidget(Button.builder(
                Component.literal("Mode Taruhan: " + formatBetMode(cfg.bjBetMode)),
                b -> {
                    saveFields();
                    cfg.bjBetMode = nextBetMode(cfg.bjBetMode);
                    ModConfig.save();
                    feedbackText = "Mode diubah ke " + formatBetMode(cfg.bjBetMode);
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        // CHANGED: Compact scaled bet-mode description box sits at panelTop + 47 .. 98
        ly = panelTop + 102;

        this.addRenderableWidget(Button.builder(
                Component.literal("Dek:" + formatDeckShort(cfg.bjDeckModel)),
                b -> {
                    saveFields();
                    cfg.bjDeckModel = nextDeckModel(cfg.bjDeckModel);
                    ModConfig.save();
                    feedbackText = "Model Dek: " + cfg.bjDeckModel;
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, thirdL, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Dlr:" + cfg.bjDealerRule),
                b -> {
                    saveFields();
                    cfg.bjDealerRule = nextDealerRule(cfg.bjDealerRule);
                    ModConfig.save();
                    feedbackText = "Aturan Soft 17: " + cfg.bjDealerRule;
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX + thirdL + 3, ly, midW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Pk:" + formatPeekShort(cfg.bjDealerPeekRule)),
                b -> {
                    saveFields();
                    cfg.bjDealerPeekRule = nextPeekRule(cfg.bjDealerPeekRule);
                    ModConfig.save();
                    feedbackText = "Aturan Peek: " + formatPeekRule(cfg.bjDealerPeekRule);
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX + thirdL + 3 + midW + 3, ly, thirdL, 18).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal("AI:" + (cfg.bjAdaptiveLearning ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.bjAdaptiveLearning = !cfg.bjAdaptiveLearning;
                    ModConfig.save();
                    feedbackText = cfg.bjAdaptiveLearning
                            ? "AI Adaptif per-tier aktif (log + live)."
                            : "AI Adaptif mati (mode teori murni).";
                    feedbackColor = cfg.bjAdaptiveLearning ? 0xFF55FF77 : 0xFFFFCC44;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, thirdL, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Chip:$" + formatChipShort(cfg.bjBaseBet)),
                b -> {
                    saveFields();
                    cfg.bjBaseBet = nextGuiChip(cfg.bjBaseBet);
                    if (cfg.bjMaxBet < cfg.bjBaseBet) {
                        cfg.bjMaxBet = cfg.bjBaseBet;
                    }
                    ModConfig.save();
                    feedbackText = "Bet Dasar -> Chip $" + BlackjackManager.formatMoney(cfg.bjBaseBet);
                    feedbackColor = 0xFF55FF77;
                    this.rebuildWidgets();
                }
        ).bounds(leftX + thirdL + 3, ly, midW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Pnl:" + (cfg.bjShowOverlayWhenManual ? "All" : "Auto")),
                b -> {
                    saveFields();
                    cfg.bjShowOverlayWhenManual = !cfg.bjShowOverlayWhenManual;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX + thirdL + 3 + midW + 3, ly, thirdL, 18).build());

        ly += 21;

        Button importLogBtn = Button.builder(
                Component.literal("Impor Log Tier"),
                b -> {
                    saveFields();
                    int imported = BlackjackManager.getInstance().reimportLogIntoActiveProfile(this.minecraft);
                    String tierLbl = BlackjackProfile.formatTierShort(BlackjackProfile.resolveBetTier(cfg.bjBaseBet));
                    feedbackText = imported > 0
                            ? ("Impor [" + tierLbl + "]: " + imported + " ronde dipelajari!")
                            : "Belum ada data [" + tierLbl + "] di blackjack.log.";
                    feedbackColor = imported > 0 ? 0xFF55FF77 : 0xFFFFCC44;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, halfL, 17).build();
        importLogBtn.active = inWorld;
        this.addRenderableWidget(importLogBtn);

        Button resetAiBtn = Button.builder(
                Component.literal("Reset Tier AI"),
                b -> {
                    saveFields();
                    BlackjackManager.getInstance().resetActiveServerProfile(this.minecraft);
                    String tierLbl = BlackjackProfile.formatTierShort(BlackjackProfile.resolveBetTier(cfg.bjBaseBet));
                    feedbackText = "Profil AI tier [" + tierLbl + "] direset ke 0.";
                    feedbackColor = 0xFFFFAA44;
                    this.rebuildWidgets();
                }
        ).bounds(leftX + halfL + 4, ly, halfL, 17).build();
        resetAiBtn.active = inWorld;
        this.addRenderableWidget(resetAiBtn);

        ly += 21;

        boolean bjActive = BlackjackManager.getInstance().isSessionActive();
        Button startStopBtn = Button.builder(
                Component.literal(bjActive ? "■ Hentikan BJ Mode" : "▶ Mulai BJ Mode (/blackjack)"),
                b -> {
                    saveFields();
                    if (bjActive) {
                        BlackjackManager.getInstance().stopSession(this.minecraft, "✦ BJ Mode dihentikan dari menu.", 0xFFFFCC44);
                        feedbackText = "BJ Mode dihentikan.";
                        feedbackColor = 0xFFFFCC44;
                        this.rebuildWidgets();
                    } else if (this.minecraft != null && this.minecraft.player != null) {
                        this.minecraft.setScreen(null);
                        BlackjackManager.getInstance().startAutoSession(this.minecraft);
                    }
                }
        ).bounds(leftX, ly, leftW, 20).build();
        startStopBtn.active = inWorld || bjActive;
        this.addRenderableWidget(startStopBtn);

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        // ================= KOLOM KANAN: BET, RISK GUARD, TRAILING STOP & DELAY =================
        int halfR = (rightW - 8) / 2;
        int col2X = rightX + halfR + 8;

        int ry = panelTop + 32;
        this.baseBetBox = addNumericBox(rightX, ry, halfR, "BaseBet", String.valueOf(cfg.bjBaseBet), 7);
        this.maxBetBox = addNumericBox(col2X, ry, halfR, "MaxBet", String.valueOf(cfg.bjMaxBet), 7);

        ry += 29;
        this.stopWinBox = addNumericBox(rightX, ry, halfR, "StopWin", String.valueOf(cfg.bjStopWin), 9);
        this.stopLossBox = addNumericBox(col2X, ry, halfR, "StopLoss", String.valueOf(cfg.bjStopLoss), 9);

        ry += 29;
        this.trailingStartBox = addNumericBox(rightX, ry, halfR, "TrailStart", String.valueOf(cfg.bjTrailingStart), 9);
        this.trailingDropBox = addNumericBox(col2X, ry, halfR, "TrailDrop", String.valueOf(cfg.bjTrailingDrop), 9);

        ry += 29;
        this.minBalanceBox = addNumericBox(rightX, ry, halfR, "MinBal", String.valueOf(cfg.bjMinBalance), 10);
        this.maxRoundsBox = addNumericBox(col2X, ry, halfR, "MaxRnd", String.valueOf(cfg.bjMaxRounds), 5);

        ry += 29;
        this.clickMinBox = addNumericBox(rightX, ry, halfR, "ClkMin", String.valueOf(cfg.bjClickDelayMinMs), 4);
        this.clickMaxBox = addNumericBox(col2X, ry, halfR, "ClkMax", String.valueOf(cfg.bjClickDelayMaxMs), 4);

        ry += 29;
        this.roundMinBox = addNumericBox(rightX, ry, halfR, "RndMin", String.valueOf(cfg.bjRoundDelayMinMs), 4);
        this.roundMaxBox = addNumericBox(col2X, ry, halfR, "RndMax", String.valueOf(cfg.bjRoundDelayMaxMs), 4);

        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedbackText = "Pengaturan BJ Mode tersimpan!";
                    feedbackColor = 0xFF55FF77;
                    this.rebuildWidgets();
                }
        ).bounds(rightX, bottomY, rightW, 19).build());
    }

    private EditBox addNumericBox(int x, int y, int w, String label, String value, int maxLen) {
        EditBox box = new EditBox(this.font, x, y, w, 16, Component.literal(label));
        box.setMaxLength(maxLen);
        box.setValue(value);
        this.addRenderableWidget(box);
        return box;
    }

    private void saveFields() {
        ModConfig cfg = ModConfig.get();
        if (baseBetBox != null) cfg.bjBaseBet = parseLongSafe(baseBetBox.getValue(), cfg.bjBaseBet);
        if (maxBetBox != null) cfg.bjMaxBet = parseLongSafe(maxBetBox.getValue(), cfg.bjMaxBet);
        if (stopWinBox != null) cfg.bjStopWin = parseLongOrZero(stopWinBox.getValue(), cfg.bjStopWin);
        if (stopLossBox != null) cfg.bjStopLoss = parseLongOrZero(stopLossBox.getValue(), cfg.bjStopLoss);
        if (trailingStartBox != null) cfg.bjTrailingStart = parseLongOrZero(trailingStartBox.getValue(), cfg.bjTrailingStart);
        if (trailingDropBox != null) cfg.bjTrailingDrop = parseLongOrZero(trailingDropBox.getValue(), cfg.bjTrailingDrop);
        if (minBalanceBox != null) cfg.bjMinBalance = parseLongOrZero(minBalanceBox.getValue(), cfg.bjMinBalance);
        if (maxRoundsBox != null) cfg.bjMaxRounds = (int) parseLongOrZero(maxRoundsBox.getValue(), cfg.bjMaxRounds);
        if (clickMinBox != null) cfg.bjClickDelayMinMs = (int) parseLongSafe(clickMinBox.getValue(), cfg.bjClickDelayMinMs);
        if (clickMaxBox != null) cfg.bjClickDelayMaxMs = (int) parseLongSafe(clickMaxBox.getValue(), cfg.bjClickDelayMaxMs);
        if (roundMinBox != null) cfg.bjRoundDelayMinMs = (int) parseLongSafe(roundMinBox.getValue(), cfg.bjRoundDelayMinMs);
        if (roundMaxBox != null) cfg.bjRoundDelayMaxMs = (int) parseLongSafe(roundMaxBox.getValue(), cfg.bjRoundDelayMaxMs);
        ModConfig.save();
    }

    private long parseLongSafe(String text, long fallback) {
        if (text == null) return fallback;
        String digits = text.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return fallback;
        try {
            return Long.parseLong(digits);
        } catch (Exception e) {
            return fallback;
        }
    }

    private long parseLongOrZero(String text, long fallback) {
        if (text == null) return fallback;
        if (text.trim().isEmpty()) return 0L;
        return parseLongSafe(text, fallback);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        ModConfig cfg = ModConfig.get();
        BlackjackManager mgr = BlackjackManager.getInstance();
        int leftX = panelLeft + 10;
        int leftW = 206;
        int dividerX = leftX + leftW + 7;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;
        int halfR = (rightW - 8) / 2;
        int col2X = rightX + halfR + 8;

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(dividerX, panelTop + 22, dividerX + 1, panelTop + panelHeight - 6, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        // CHANGED: Render bet-mode description with crisp 0.78x scaled text so it stays compact & neat without crowding the GUI
        int boxTop = panelTop + 47;
        int boxBot = panelTop + 98;
        graphics.fill(leftX, boxTop, leftX + leftW, boxBot, 0xCC0E121D);
        graphics.fill(leftX, boxTop, leftX + 3, boxBot, riskAccentColor(cfg.bjBetMode));

        String[] desc = getBetModeDescription(cfg.bjBetMode);
        float descScale = 0.78F;
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(leftX + 7.0F, boxTop + 4.0F);
        pose.scale(descScale, descScale);
        graphics.text(this.font, Component.literal(desc[0]), 0, 0, riskAccentColor(cfg.bjBetMode));
        graphics.text(this.font, Component.literal(desc[1]), 0, 12, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal(desc[2]), 0, 23, 0xFFBBBBCC);
        graphics.text(this.font, Component.literal(desc[3]), 0, 34, 0xFFBBBBCC);
        graphics.text(this.font, Component.literal(desc[4]), 0, 45, 0xFF88AABB);
        pose.popMatrix();

        // Kotak Status Profil AI Per-Server & Per-Tier di bawah tombol Mulai
        int infoTop = panelTop + 190;
        int bottomLimit = panelTop + panelHeight - 28;
        if (infoTop + 34 <= bottomLimit) {
            BlackjackProfile prof = mgr.getActiveProfile();
            boolean isH17 = mgr.resolveEffectiveH17(cfg);
            boolean peeks = mgr.resolveEffectiveDealerPeeks(cfg);
            boolean infDeck = mgr.resolveEffectiveInfiniteDeck(cfg);
            String curTier = (prof != null) ? prof.betTier : BlackjackProfile.resolveBetTier(cfg.bjBaseBet);
            int infoBot = Math.min(bottomLimit, infoTop + 54);
            graphics.fill(leftX, infoTop, leftX + leftW, infoBot, 0xCC0E1420);
            int aiCol = (prof != null) ? prof.getStatusBadgeColor(cfg.bjAdaptiveLearning, isH17, peeks) : 0xFF66EEFF;
            graphics.fill(leftX, infoTop, leftX + 3, infoBot, aiCol);

            String srvName = (prof != null) ? prof.serverKey : "offline";
            if (srvName.length() > 19) srvName = srvName.substring(0, 17) + "..";
            graphics.text(this.font, Component.literal("Profil: " + srvName), leftX + 7, infoTop + 4, 0xFF99EEFF);

            String aiLine = (prof != null)
                    ? prof.getStatusBadgeText(cfg.bjAdaptiveLearning, isH17, peeks)
                    : "Masuk server utk muat profil AI";
            graphics.text(this.font, Component.literal(aiLine), leftX + 7, infoTop + 15, aiCol);

            String rulesLine = "Tier " + BlackjackProfile.formatTierRange(curTier)
                    + " | " + (infDeck ? "∞D" : "1D")
                    + " " + (isH17 ? "H17" : "S17")
                    + "/" + (peeks ? "Pk" : "NoPk");
            if (infoTop + 34 <= infoBot) {
                graphics.text(this.font, Component.literal(rulesLine), leftX + 7, infoTop + 26, 0xFFBBBBCC);
            }
            if (infoTop + 46 <= infoBot) {
                graphics.text(this.font, Component.literal("Profil terpisah otomatis per tier bet."), leftX + 7, infoTop + 38, 0xFF8899AA);
            }
        }

        // Label kolom kanan (6 baris rapi)
        int ry = panelTop + 22;
        graphics.text(this.font, Component.literal("Bet Dasar ($):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max Bet ($):"), col2X, ry, 0xFFDDDDDD);

        ry += 29;
        graphics.text(this.font, Component.literal("Stop Win ($):"), rightX, ry, 0xFF77EE88);
        graphics.text(this.font, Component.literal("Stop Loss ($):"), col2X, ry, 0xFFFF8888);

        ry += 29;
        graphics.text(this.font, Component.literal("Lock Mulai ($):"), rightX, ry, 0xFF66EEFF);
        graphics.text(this.font, Component.literal("Max Turun ($):"), col2X, ry, 0xFFFFCC66);

        ry += 29;
        graphics.text(this.font, Component.literal("Saldo Min ($):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max Ronde (0=∞):"), col2X, ry, 0xFFDDDDDD);

        ry += 29;
        graphics.text(this.font, Component.literal("Delay Klik Min:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max (ms):"), col2X, ry, 0xFFDDDDDD);

        ry += 29;
        graphics.text(this.font, Component.literal("Delay Ronde Min:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max (ms):"), col2X, ry, 0xFFDDDDDD);

        int feedbackY = panelTop + panelHeight - 40;
        if (panelTop + 207 <= feedbackY - 2) {
            graphics.text(this.font, Component.literal("Isi 0 pada Stop/Lock/Saldo = nonaktif."), rightX, panelTop + 199, 0xFF8899AA);
        }
        if (panelTop + 218 <= feedbackY - 2) {
            graphics.text(this.font, Component.literal("Lock: keluar jika turun dari puncak profit."), rightX, panelTop + 210, 0xFF77AACC);
        }
        if (panelTop + 229 <= feedbackY - 2) {
            boolean isChip = BlackjackManager.isGuiChipPreset(cfg.bjBaseBet);
            graphics.text(this.font, Component.literal(isChip
                    ? "Chip GUI cocok -> reset bet instan!"
                    : "Tip: Chip $100/500/1k/5k/25k/100k."), rightX, panelTop + 221, isChip ? 0xFF55FF88 : 0xFFFFCC66);
        }

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), rightX, feedbackY, feedbackColor);
        }
    }

    private String formatBetMode(String mode) {
        if (mode == null) return "Flat Bet";
        return switch (mode) {
            case "MARTINGALE" -> "Martingale (2x Kalah)";
            case "PAROLI" -> "Paroli (2x Menang)";
            default -> "Flat Bet";
        };
    }

    private String nextBetMode(String mode) {
        if (mode == null) return "MARTINGALE";
        return switch (mode) {
            case "FLAT" -> "MARTINGALE";
            case "MARTINGALE" -> "PAROLI";
            default -> "FLAT";
        };
    }

    private String formatDeckShort(String model) {
        if ("SINGLE".equals(model)) return "1D";
        if ("INFINITE".equals(model)) return "∞";
        return "AUTO";
    }

    private String nextDeckModel(String model) {
        if ("AUTO".equals(model)) return "INFINITE";
        if ("INFINITE".equals(model)) return "SINGLE";
        return "AUTO";
    }

    private String nextDealerRule(String rule) {
        if (rule == null) return "S17";
        return switch (rule) {
            case "AUTO" -> "S17";
            case "S17" -> "H17";
            default -> "AUTO";
        };
    }

    private String formatPeekRule(String rule) {
        if ("PEEK".equals(rule)) return "Peek";
        if ("NO_PEEK".equals(rule)) return "No-Peek";
        return "AUTO";
    }

    private String formatPeekShort(String rule) {
        if ("PEEK".equals(rule)) return "ON";
        if ("NO_PEEK".equals(rule)) return "OFF";
        return "AUTO";
    }

    private String nextPeekRule(String rule) {
        if (rule == null) return "PEEK";
        return switch (rule) {
            case "AUTO" -> "PEEK";
            case "PEEK" -> "NO_PEEK";
            default -> "AUTO";
        };
    }

    private long nextGuiChip(long current) {
        for (long chip : BlackjackManager.GUI_CHIP_PRESETS) {
            if (chip > current) {
                return chip;
            }
        }
        return BlackjackManager.GUI_CHIP_PRESETS[0];
    }

    private String formatChipShort(long v) {
        if (v >= 1000L && v % 1000L == 0L) {
            return (v / 1000L) + "k";
        }
        return String.valueOf(v);
    }

    private int riskAccentColor(String mode) {
        if (mode == null) return 0xFF55FF77;
        return switch (mode) {
            case "MARTINGALE" -> 0xFFFF5555;
            case "PAROLI" -> 0xFFFFCC44;
            default -> 0xFF55FF77;
        };
    }

    private String[] getBetModeDescription(String mode) {
        if ("MARTINGALE".equals(mode)) {
            return new String[]{
                    "Risiko: TINGGI (2x Setiap Kalah)",
                    "Kalah/Surrender: klik 2x TARUHAN di GUI.",
                    "Menang: reset via GANTI TARUHAN (Chip).",
                    "Cepat balik modal, rentan streak kalah!",
                    "WAJIB pasang Max Bet & Stop Loss."
            };
        }
        if ("PAROLI".equals(mode)) {
            return new String[]{
                    "Risiko: SEDANG (2x Setiap Menang)",
                    "Menang: klik 2x TARUHAN (maks 3x streak)",
                    "lalu kunci profit & reset via Chip GUI.",
                    "Kalah: langsung reset ke Bet Dasar.",
                    "Modal aman, kejar momentum menang."
            };
        }
        return new String[]{
                "Risiko: RENDAH (Paling Stabil)",
                "Taruhan selalu tetap tiap ronde.",
                "Langsung klik MAIN LAGI tanpa delay 5s.",
                "Fluktuasi saldo paling kecil & konsisten.",
                "Cocok untuk sesi panjang + AI per-tier."
        };
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        saveFields();
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
