package com.tinymacgz.gui;

import com.tinymacgz.blackjack.BlackjackManager;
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
        super(Component.literal("TinyMacGz — BJ Mode (Exact EV Solver)"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        boolean inWorld = this.minecraft != null && this.minecraft.player != null;

        this.panelWidth = Math.min(456, this.width - 16);
        this.panelHeight = Math.min(272, this.height - 12);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int leftX = panelLeft + 10;
        int leftW = 204;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 26;

        // ================= KOLOM KIRI: MODE TARUHAN, PENJELASAN RISIKO & MULAI =================
        int ly = panelTop + 26;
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

        // Kotak penjelasan risiko digambar di extractRenderState pada y = panelTop + 49 .. 113
        ly = panelTop + 117;

        int thirdL = (leftW - 6) / 3;
        int midW = leftW - thirdL * 2 - 6;
        this.addRenderableWidget(Button.builder(
                Component.literal("Dek: " + ("SINGLE".equals(cfg.bjDeckModel) ? "1D" : "∞")),
                b -> {
                    saveFields();
                    cfg.bjDeckModel = "SINGLE".equals(cfg.bjDeckModel) ? "INFINITE" : "SINGLE";
                    ModConfig.save();
                    feedbackText = "Model Dek: " + ("SINGLE".equals(cfg.bjDeckModel) ? "1-Deck (tanpa duplikat)" : "∞-Deck (acak per kartu)");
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
                    feedbackText = "Aturan Dealer Peek: " + formatPeekRule(cfg.bjDealerPeekRule);
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX + thirdL + 3 + midW + 3, ly, thirdL, 18).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal("Chip Cepat: $" + formatChipShort(cfg.bjBaseBet)),
                b -> {
                    saveFields();
                    cfg.bjBaseBet = nextGuiChip(cfg.bjBaseBet);
                    if (cfg.bjMaxBet < cfg.bjBaseBet) {
                        cfg.bjMaxBet = cfg.bjBaseBet;
                    }
                    ModConfig.save();
                    feedbackText = "Bet Dasar -> Chip GUI $" + BlackjackManager.formatMoney(cfg.bjBaseBet);
                    feedbackColor = 0xFF55FF77;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, halfL, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Panel: " + (cfg.bjShowOverlayWhenManual ? "Selalu" : "Auto")),
                b -> {
                    saveFields();
                    cfg.bjShowOverlayWhenManual = !cfg.bjShowOverlayWhenManual;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX + halfL + 4, ly, halfL, 18).build());

        ly += 23;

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
        ).bounds(leftX, ly, leftW, 21).build();
        startStopBtn.active = inWorld || bjActive;
        this.addRenderableWidget(startStopBtn);

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        // ================= KOLOM KANAN: BET, MANAJEMEN RISIKO & DELAY =================
        int halfR = (rightW - 8) / 2;
        int col2X = rightX + halfR + 8;

        int ry = panelTop + 34;
        this.baseBetBox = addNumericBox(rightX, ry, halfR, "BaseBet", String.valueOf(cfg.bjBaseBet), 7);
        this.maxBetBox = addNumericBox(col2X, ry, halfR, "MaxBet", String.valueOf(cfg.bjMaxBet), 7);

        ry += 32;
        this.stopWinBox = addNumericBox(rightX, ry, halfR, "StopWin", String.valueOf(cfg.bjStopWin), 9);
        this.stopLossBox = addNumericBox(col2X, ry, halfR, "StopLoss", String.valueOf(cfg.bjStopLoss), 9);

        ry += 32;
        this.minBalanceBox = addNumericBox(rightX, ry, halfR, "MinBal", String.valueOf(cfg.bjMinBalance), 10);
        this.maxRoundsBox = addNumericBox(col2X, ry, halfR, "MaxRnd", String.valueOf(cfg.bjMaxRounds), 5);

        ry += 32;
        this.clickMinBox = addNumericBox(rightX, ry, halfR, "ClkMin", String.valueOf(cfg.bjClickDelayMinMs), 4);
        this.clickMaxBox = addNumericBox(col2X, ry, halfR, "ClkMax", String.valueOf(cfg.bjClickDelayMaxMs), 4);

        ry += 32;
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
        EditBox box = new EditBox(this.font, x, y, w, 17, Component.literal(label));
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
        int leftX = panelLeft + 10;
        int leftW = 204;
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

        // Kotak Penjelasan Mode Taruhan & Tingkat Risiko
        int boxTop = panelTop + 49;
        int boxBot = panelTop + 113;
        graphics.fill(leftX, boxTop, leftX + leftW, boxBot, 0xCC0E121D);
        graphics.fill(leftX, boxTop, leftX + 3, boxBot, riskAccentColor(cfg.bjBetMode));

        String[] desc = getBetModeDescription(cfg.bjBetMode);
        graphics.text(this.font, Component.literal(desc[0]), leftX + 7, boxTop + 5, riskAccentColor(cfg.bjBetMode));
        graphics.text(this.font, Component.literal(desc[1]), leftX + 7, boxTop + 18, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal(desc[2]), leftX + 7, boxTop + 29, 0xFFBBBBCC);
        graphics.text(this.font, Component.literal(desc[3]), leftX + 7, boxTop + 40, 0xFFBBBBCC);
        graphics.text(this.font, Component.literal(desc[4]), leftX + 7, boxTop + 51, 0xFF88AABB);

        // Info ringkas di bawah tombol Mulai (aman dari overlap di GUI Scale besar)
        int bottomLimit = panelTop + panelHeight - 30;
        boolean isChip = BlackjackManager.isGuiChipPreset(cfg.bjBaseBet);
        if (panelTop + 197 <= bottomLimit) {
            graphics.text(this.font, Component.literal("SINGLE".equals(cfg.bjDeckModel) ? "Exact 1-Deck EV Solver (52 kartu unik)." : "Exact ∞-Deck EV Solver (acak per kartu)."), leftX, panelTop + 189, 0xFF88CCAA);
        }
        if (panelTop + 208 <= bottomLimit) {
            graphics.text(this.font, Component.literal(isChip
                    ? "Bet cocok Chip GUI -> reset instan 0 cmd!"
                    : "Tip: Chip $100/500/1k/5k/25k/100k instan."), leftX, panelTop + 200, isChip ? 0xFF55FF88 : 0xFFFFCC66);
        }
        if (panelTop + 219 <= bottomLimit) {
            graphics.text(this.font, Component.literal("Auto-detect GUI (aman ping/animasi 5s)."), leftX, panelTop + 211, 0xFF99AABB);
        }
        if (panelTop + 230 <= bottomLimit) {
            graphics.text(this.font, Component.literal("Statistik sesi reset otomatis tiap buka."), leftX, panelTop + 222, 0xFF8899AA);
        }

        // Label kolom kanan
        int ry = panelTop + 24;
        graphics.text(this.font, Component.literal("Bet Dasar ($):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max Bet ($):"), col2X, ry, 0xFFDDDDDD);

        ry += 32;
        graphics.text(this.font, Component.literal("Stop Win ($):"), rightX, ry, 0xFF77EE88);
        graphics.text(this.font, Component.literal("Stop Loss ($):"), col2X, ry, 0xFFFF8888);

        ry += 32;
        graphics.text(this.font, Component.literal("Saldo Min ($):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max Ronde (0=∞):"), col2X, ry, 0xFFDDDDDD);

        ry += 32;
        graphics.text(this.font, Component.literal("Delay Klik Min:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max (ms):"), col2X, ry, 0xFFDDDDDD);

        ry += 32;
        graphics.text(this.font, Component.literal("Delay Ronde Min:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max (ms):"), col2X, ry, 0xFFDDDDDD);

        int feedbackY = panelTop + panelHeight - 41;
        if (panelTop + 196 <= feedbackY - 2) {
            graphics.text(this.font, Component.literal("Isi 0/kosong pada batas = nonaktif."), rightX, panelTop + 188, 0xFF8899AA);
        }
        if (panelTop + 207 <= feedbackY - 2) {
            graphics.text(this.font, Component.literal("Batas taruhan server: $100 - $1.000.000."), rightX, panelTop + 199, 0xFF8899AA);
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
                "Cocok untuk sesi panjang + EV eksak."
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
