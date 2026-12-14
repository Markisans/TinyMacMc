package com.tinymacgz.gui;

import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.blackjack.BlackjackProfile;
import com.tinymacgz.blackjack.BlackjackStats;
import com.tinymacgz.blackjack.BlackjackStatsLogic;
import com.tinymacgz.config.ModConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * CHANGED: Upgraded BJ Mode screen with 2 tabs:
 * - Tab 0 (Konfigurasi): Full bet mode, rules, Adaptive AI, risk guard, & start controls.
 * - Tab 1 (Statistik): Live session stats, persistent lifetime totals (profit/round, ROI, streaks),
 *   and Low / Mid / High tier comparison table with Reset Sesi & Reset Total buttons.
 */
public class BlackjackConfigScreen extends Screen {
    private static final int TAB_CONFIG = 0;
    private static final int TAB_STATS = 1;

    private final Screen parent;
    private int activeTab = TAB_CONFIG;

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
    // CHANGED: Auto-Loop delay (seconds) EditBox
    private EditBox loopDelayBox;

    // Pre-cached per-tier AI profiles loaded once in init() (zero disk I/O in render loop)
    private BlackjackProfile cachedLowProf;
    private BlackjackProfile cachedMidProf;
    private BlackjackProfile cachedHighProf;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private String feedbackText = "";
    private int feedbackColor = 0xFF55FF77;

    public BlackjackConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — BJ Mode (Adaptive AI)"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        this.baseBetBox = null;
        this.maxBetBox = null;
        this.stopWinBox = null;
        this.stopLossBox = null;
        this.trailingStartBox = null;
        this.trailingDropBox = null;
        this.minBalanceBox = null;
        this.maxRoundsBox = null;
        this.clickMinBox = null;
        this.clickMaxBox = null;
        this.roundMinBox = null;
        this.roundMaxBox = null;
        this.loopDelayBox = null;

        boolean inWorld = this.minecraft != null && this.minecraft.player != null;
        if (inWorld) {
            BlackjackManager mgr = BlackjackManager.getInstance();
            mgr.ensureProfileLoaded(this.minecraft, cfg.bjBaseBet);
            if (activeTab == TAB_STATS) {
                this.cachedLowProf = mgr.getTierProfileCached(this.minecraft, BlackjackProfile.TIER_LOW);
                this.cachedMidProf = mgr.getTierProfileCached(this.minecraft, BlackjackProfile.TIER_MID);
                this.cachedHighProf = mgr.getTierProfileCached(this.minecraft, BlackjackProfile.TIER_HIGH);
            }
        }

        this.panelWidth = Math.min(460, this.width - 14);
        this.panelHeight = Math.min(304, this.height - 8);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        // CHANGED: Top 2-tab navigation bar (Konfigurasi | Statistik)
        int innerX = panelLeft + 10;
        int innerW = panelWidth - 20;
        int tabY = panelTop + 23;
        int tabW = (innerW - 4) / 2;

        this.addRenderableWidget(Button.builder(
                Component.literal((activeTab == TAB_CONFIG ? "» " : "") + "Konfigurasi"),
                b -> switchTab(TAB_CONFIG)
        ).bounds(innerX, tabY, tabW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeTab == TAB_STATS ? "» " : "") + "Statistik"),
                b -> switchTab(TAB_STATS)
        ).bounds(innerX + tabW + 4, tabY, innerW - tabW - 4, 18).build());

        int leftX = panelLeft + 10;
        int leftW = 206;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 25;

        if (activeTab == TAB_CONFIG) {
            initConfigTab(cfg, inWorld, leftX, leftW, rightX, rightW, bottomY);
        } else {
            initStatsTab(leftX, leftW, rightX, rightW, bottomY);
        }
    }

    private void switchTab(int nextTab) {
        saveFields();
        activeTab = nextTab;
        feedbackText = "";
        this.rebuildWidgets();
    }

    private void initConfigTab(ModConfig cfg, boolean inWorld, int leftX, int leftW, int rightX, int rightW, int bottomY) {
        int ly = panelTop + 47;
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

        // Compact scaled bet-mode description box sits at panelTop + 69 .. 120
        ly = panelTop + 124;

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

        int halfR = (rightW - 8) / 2;
        int col2X = rightX + halfR + 8;

        int ry = panelTop + 55;
        this.baseBetBox = addNumericBox(rightX, ry, halfR, "BaseBet", String.valueOf(cfg.bjBaseBet), 7);
        this.maxBetBox = addNumericBox(col2X, ry, halfR, "MaxBet", String.valueOf(cfg.bjMaxBet), 7);

        ry += 28;
        this.stopWinBox = addNumericBox(rightX, ry, halfR, "StopWin", String.valueOf(cfg.bjStopWin), 9);
        this.stopLossBox = addNumericBox(col2X, ry, halfR, "StopLoss", String.valueOf(cfg.bjStopLoss), 9);

        ry += 28;
        this.trailingStartBox = addNumericBox(rightX, ry, halfR, "TrailStart", String.valueOf(cfg.bjTrailingStart), 9);
        this.trailingDropBox = addNumericBox(col2X, ry, halfR, "TrailDrop", String.valueOf(cfg.bjTrailingDrop), 9);

        ry += 28;
        this.minBalanceBox = addNumericBox(rightX, ry, halfR, "MinBal", String.valueOf(cfg.bjMinBalance), 10);
        this.maxRoundsBox = addNumericBox(col2X, ry, halfR, "MaxRnd", String.valueOf(cfg.bjMaxRounds), 5);

        ry += 28;
        this.clickMinBox = addNumericBox(rightX, ry, halfR, "ClkMin", String.valueOf(cfg.bjClickDelayMinMs), 4);
        this.clickMaxBox = addNumericBox(col2X, ry, halfR, "ClkMax", String.valueOf(cfg.bjClickDelayMaxMs), 4);

        ry += 28;
        this.roundMinBox = addNumericBox(rightX, ry, halfR, "RndMin", String.valueOf(cfg.bjRoundDelayMinMs), 4);
        this.roundMaxBox = addNumericBox(col2X, ry, halfR, "RndMax", String.valueOf(cfg.bjRoundDelayMaxMs), 4);

        // CHANGED: Auto-Loop Stop Win toggle + Loop Delay (sec) EditBox
        ry += 28;
        this.addRenderableWidget(Button.builder(
                Component.literal("Loop Win: " + (cfg.bjAutoLoop ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.bjAutoLoop = !cfg.bjAutoLoop;
                    ModConfig.save();
                    feedbackText = cfg.bjAutoLoop
                            ? "Auto-Loop Stop Win ON: otomatis mulai sesi baru!"
                            : "Auto-Loop Stop Win OFF.";
                    feedbackColor = cfg.bjAutoLoop ? 0xFF55FF77 : 0xFFFFCC44;
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, halfR, 16).build());
        this.loopDelayBox = addNumericBox(col2X, ry, halfR, "LoopDelay", String.valueOf(cfg.bjLoopDelaySec), 3);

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

    // CHANGED: Dedicated Statistik tab controls (Back, Reset Sesi, Reset Total)
    private void initStatsTab(int leftX, int leftW, int rightX, int rightW, int bottomY) {
        int halfR = (rightW - 4) / 2;

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Sesi"),
                b -> {
                    BlackjackManager.getInstance().resetSessionStatsFromGui();
                    feedbackText = "Statistik sesi Blackjack direset.";
                    feedbackColor = 0xFFFFCC44;
                }
        ).bounds(rightX, bottomY, halfR, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Total"),
                b -> {
                    BlackjackManager.getInstance().resetLifetimeStatsFromGui();
                    feedbackText = "Statistik akumulasi Blackjack direset.";
                    feedbackColor = 0xFFFF7766;
                }
        ).bounds(rightX + halfR + 4, bottomY, rightW - halfR - 4, 19).build());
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
        if (stopWinBox != null) cfg.bjStopWin = parseLongSafe(stopWinBox.getValue(), cfg.bjStopWin);
        if (stopLossBox != null) cfg.bjStopLoss = parseLongSafe(stopLossBox.getValue(), cfg.bjStopLoss);
        if (trailingStartBox != null) cfg.bjTrailingStart = parseLongSafe(trailingStartBox.getValue(), cfg.bjTrailingStart);
        if (trailingDropBox != null) cfg.bjTrailingDrop = parseLongSafe(trailingDropBox.getValue(), cfg.bjTrailingDrop);
        if (minBalanceBox != null) cfg.bjMinBalance = parseLongSafe(minBalanceBox.getValue(), cfg.bjMinBalance);
        if (maxRoundsBox != null) cfg.bjMaxRounds = parseIntSafe(maxRoundsBox.getValue(), cfg.bjMaxRounds);
        if (clickMinBox != null) cfg.bjClickDelayMinMs = parseIntSafe(clickMinBox.getValue(), cfg.bjClickDelayMinMs);
        if (clickMaxBox != null) cfg.bjClickDelayMaxMs = parseIntSafe(clickMaxBox.getValue(), cfg.bjClickDelayMaxMs);
        if (roundMinBox != null) cfg.bjRoundDelayMinMs = parseIntSafe(roundMinBox.getValue(), cfg.bjRoundDelayMinMs);
        if (roundMaxBox != null) cfg.bjRoundDelayMaxMs = parseIntSafe(roundMaxBox.getValue(), cfg.bjRoundDelayMaxMs);
        if (loopDelayBox != null) cfg.bjLoopDelaySec = parseIntSafe(loopDelayBox.getValue(), cfg.bjLoopDelaySec);
        ModConfig.save();
    }

    private long parseLongSafe(String text, long fallback) {
        if (text == null) return fallback;
        String digits = text.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0L;
        try {
            return Long.parseLong(digits);
        } catch (Exception e) {
            return fallback;
        }
    }

    private int parseIntSafe(String text, int fallback) {
        if (text == null) return fallback;
        String digits = text.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        try {
            return Integer.parseInt(digits);
        } catch (Exception e) {
            return fallback;
        }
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

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(panelLeft + 8, panelTop + 43, panelLeft + panelWidth - 8, panelTop + 44, 0x4466EEFF);
        graphics.fill(dividerX, panelTop + 46, dividerX + 1, panelTop + panelHeight - 6, 0x55FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        if (activeTab == TAB_CONFIG) {
            renderConfigTab(graphics, cfg, mgr, leftX, leftW, rightX, rightW);
        } else {
            renderStatsTab(graphics, cfg, mgr, leftX, leftW, rightX, rightW);
        }

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), rightX, panelTop + panelHeight - 38, feedbackColor);
        }
    }

    private void renderConfigTab(
            GuiGraphicsExtractor graphics,
            ModConfig cfg,
            BlackjackManager mgr,
            int leftX,
            int leftW,
            int rightX,
            int rightW
    ) {
        int halfR = (rightW - 8) / 2;
        int col2X = rightX + halfR + 8;

        int boxTop = panelTop + 69;
        int boxBot = panelTop + 120;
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

        int infoTop = panelTop + 211;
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

        int ry = panelTop + 46;
        graphics.text(this.font, Component.literal("Bet Dasar ($):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max Bet ($):"), col2X, ry, 0xFFDDDDDD);

        ry += 28;
        graphics.text(this.font, Component.literal("Stop Win ($):"), rightX, ry, 0xFF77EE88);
        graphics.text(this.font, Component.literal("Stop Loss ($):"), col2X, ry, 0xFFFF8888);

        ry += 28;
        graphics.text(this.font, Component.literal("Lock Mulai ($):"), rightX, ry, 0xFF66EEFF);
        graphics.text(this.font, Component.literal("Max Turun ($):"), col2X, ry, 0xFFFFCC66);

        ry += 28;
        graphics.text(this.font, Component.literal("Saldo Min ($):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max Ronde (0=∞):"), col2X, ry, 0xFFDDDDDD);

        ry += 28;
        graphics.text(this.font, Component.literal("Delay Klik Min:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max (ms):"), col2X, ry, 0xFFDDDDDD);

        ry += 28;
        graphics.text(this.font, Component.literal("Delay Ronde Min:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Max (ms):"), col2X, ry, 0xFFDDDDDD);

        graphics.text(this.font, Component.literal("Auto-Loop Sesi:"), rightX, panelTop + 214, 0xFF66EEFF);
        graphics.text(this.font, Component.literal("Jeda Loop (dtk):"), col2X, panelTop + 214, 0xFFDDDDDD);
        if (panelTop + 236 <= feedbackY - 2) {
            graphics.text(this.font, Component.literal("Lock: keluar jika turun dari puncak profit."), rightX, panelTop + 228, 0xFF77AACC);
        }
        if (panelTop + 247 <= feedbackY - 2) {
            boolean isChip = BlackjackManager.isGuiChipPreset(cfg.bjBaseBet);
            graphics.text(this.font, Component.literal(isChip
                    ? "Chip GUI cocok -> reset bet instan!"
                    : "Tip: Chip $100/500/1k/5k/25k/100k."), rightX, panelTop + 239, isChip ? 0xFF55FF88 : 0xFFFFCC66);
        }
    }

    // CHANGED: Dedicated Statistik tab renderer (Session + Lifetime Totals + Low/Mid/High Tier Comparison)
    private void renderStatsTab(
            GuiGraphicsExtractor graphics,
            ModConfig cfg,
            BlackjackManager mgr,
            int leftX,
            int leftW,
            int rightX,
            int rightW
    ) {
        BlackjackStats stats = mgr.getStats();
        BlackjackStats.TierBucket ses = stats.session;
        BlackjackStats.TierBucket life = stats.lifetimeAll;

        int cardTop = panelTop + 48;
        int cardBot = panelTop + panelHeight - 44;

        // ================= KOLOM KIRI: STATISTIK SESI =================
        graphics.fill(leftX, cardTop, leftX + leftW, cardBot, 0xCC0E1420);
        int sesAccent = ses.totalProfit >= 0.0 ? 0xFF44FF88 : 0xFFFF6666;
        graphics.fill(leftX, cardTop, leftX + 3, cardBot, sesAccent);

        int y = cardTop + 6;
        String statusLbl = mgr.isSessionActive() ? (mgr.isManualOverride() ? "MANUAL" : "AKTIF") : "IDLE";
        int statusCol = mgr.isSessionActive() ? 0xFF44FF66 : 0xFFFFCC66;
        graphics.text(this.font, Component.literal("STATISTIK SESI (" + statusLbl + ")"), leftX + 8, y, statusCol);
        y += 15;

        String modeShort = switch (cfg.bjBetMode) {
            case "MARTINGALE" -> "Martingale";
            case "PAROLI" -> "Paroli";
            default -> "Flat Bet";
        };
        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Mode / Base:",
                modeShort + " • $" + formatChipShort(cfg.bjBaseBet), 0xFF99EEFF);
        y += 14;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Ronde / WR:",
                ses.rounds + "R (" + BlackjackStatsLogic.formatWinRate(ses.wins, ses.losses, ses.surrenders) + ")", 0xFFFFFFFF);
        y += 14;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "W / L / P:",
                ses.wins + " / " + ses.losses + " / " + ses.pushes, 0xFFDDE6F5);
        y += 14;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "BJ / SR / Dbl:",
                ses.blackjacks + " / " + ses.surrenders + " / " + ses.doubleDowns, 0xFFBBBBCC);
        y += 14;

        int sesProfitCol = ses.totalProfit > 0.5 ? 0xFF44FF66 : (ses.totalProfit < -0.5 ? 0xFFFF6666 : 0xFFDDDDDD);
        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Profit Sesi:",
                BlackjackStatsLogic.formatSignedCompactMoney(ses.totalProfit), sesProfitCol);
        y += 14;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Peak Profit:",
                BlackjackStatsLogic.formatSignedCompactMoney(ses.peakProfit), 0xFF66EEFF);
        y += 14;

        double sesPerRnd = BlackjackStatsLogic.computeProfitPerRound(ses.totalProfit, ses.rounds);
        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Profit / Ronde:",
                BlackjackStatsLogic.formatSignedCompactMoney(sesPerRnd), sesPerRnd >= 0.0 ? 0xFF88EEAA : 0xFFFF8888);
        y += 14;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Total Taruhan:",
                BlackjackStatsLogic.formatCompactMoney(ses.totalWagered), 0xFFFFDD66);
        y += 14;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "ROI Sesi:",
                BlackjackStatsLogic.formatRoi(ses.totalProfit, ses.totalWagered), sesProfitCol);
        y += 14;

        if (y + 10 <= cardBot) {
            drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Streak W / L:",
                    "Max " + ses.bestWinStreak + "W / " + ses.worstLossStreak + "L", 0xFF99AABB);
        }

        // ================= KOLOM KANAN ATAS: AKUMULASI TOTAL (TERSIMPAN) =================
        int topCardBot = cardTop + 114;
        graphics.fill(rightX, cardTop, rightX + rightW, topCardBot, 0xCC0E1420);
        graphics.fill(rightX, cardTop, rightX + 3, topCardBot, 0xFF66EEFF);

        int ry = cardTop + 6;
        graphics.text(this.font, Component.literal("AKUMULASI TOTAL (TERSIMPAN)"), rightX + 8, ry, 0xFF66EEFF);
        ry += 14;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Ronde:",
                String.format("%,dR (%s)", life.rounds, BlackjackStatsLogic.formatWinRate(life.wins, life.losses, life.surrenders)), 0xFFFFFFFF);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "W / L / P / BJ:",
                life.wins + "/" + life.losses + "/" + life.pushes + "/" + life.blackjacks, 0xFFDDE6F5);
        ry += 13;

        int lifeProfitCol = life.totalProfit > 0.5 ? 0xFF44FF66 : (life.totalProfit < -0.5 ? 0xFFFF6666 : 0xFFDDDDDD);
        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Profit:",
                BlackjackStatsLogic.formatSignedCompactMoney(life.totalProfit), lifeProfitCol);
        ry += 13;

        double lifePerRnd = BlackjackStatsLogic.computeProfitPerRound(life.totalProfit, life.rounds);
        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Profit / Ronde:",
                BlackjackStatsLogic.formatSignedCompactMoney(lifePerRnd), lifePerRnd >= 0.0 ? 0xFF88EEAA : 0xFFFF8888);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Taruhan / ROI:",
                BlackjackStatsLogic.formatCompactMoney(life.totalWagered) + " (" + BlackjackStatsLogic.formatRoi(life.totalProfit, life.totalWagered) + ")", 0xFFFFDD66);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Rekor Streak:",
                life.bestWinStreak + "W terbaik | " + life.worstLossStreak + "L terburuk", 0xFF99AABB);

        // ================= KOLOM KANAN BAWAH: PERBANDINGAN TIER BET (LOW / MID / HIGH) =================
        int tierTop = topCardBot + 6;
        if (cardBot - tierTop >= 60) {
            graphics.fill(rightX, tierTop, rightX + rightW, cardBot, 0xCC0E1420);
            graphics.fill(rightX, tierTop, rightX + 3, cardBot, 0xFFFFCC44);

            int ty = tierTop + 5;
            graphics.text(this.font, Component.literal("PERBANDINGAN TIER (LOW / MID / HIGH)"), rightX + 8, ty, 0xFFFFCC44);
            ty += 13;

            boolean isH17 = mgr.resolveEffectiveH17(cfg);
            boolean peeks = mgr.resolveEffectiveDealerPeeks(cfg);

            float scale = 0.85F;
            var pose = graphics.pose();
            pose.pushMatrix();
            pose.translate(rightX + 8.0F, ty);
            pose.scale(scale, scale);

            graphics.text(this.font, Component.literal("Tier"), 0, 0, 0xFF8899AA);
            graphics.text(this.font, Component.literal("Ronde"), 56, 0, 0xFF8899AA);
            graphics.text(this.font, Component.literal("WR%"), 98, 0, 0xFF8899AA);
            graphics.text(this.font, Component.literal("Profit"), 136, 0, 0xFF8899AA);
            graphics.text(this.font, Component.literal("AI"), 198, 0, 0xFF8899AA);

            drawTierComparisonRow(graphics, 13, "Low", stats.lifetimeLow, cachedLowProf, cfg.bjAdaptiveLearning, isH17, peeks);
            drawTierComparisonRow(graphics, 26, "Mid", stats.lifetimeMid, cachedMidProf, cfg.bjAdaptiveLearning, isH17, peeks);
            drawTierComparisonRow(graphics, 39, "High", stats.lifetimeHigh, cachedHighProf, cfg.bjAdaptiveLearning, isH17, peeks);
            pose.popMatrix();
        }
    }

    private void drawTierComparisonRow(
            GuiGraphicsExtractor g,
            int y,
            String tierLabel,
            BlackjackStats.TierBucket b,
            BlackjackProfile prof,
            boolean aiOn,
            boolean isH17,
            boolean peeks
    ) {
        g.text(this.font, Component.literal(tierLabel), 0, y, 0xFF99EEFF);
        g.text(this.font, Component.literal(b.rounds + "R"), 56, y, 0xFFDDDDDD);
        g.text(this.font, Component.literal(BlackjackStatsLogic.formatWinRate(b.wins, b.losses, b.surrenders)), 98, y, 0xFFCCCCCC);
        int pCol = b.totalProfit > 0.5 ? 0xFF44FF66 : (b.totalProfit < -0.5 ? 0xFFFF6666 : 0xFFAAAAAA);
        g.text(this.font, Component.literal(BlackjackStatsLogic.formatSignedCompactMoney(b.totalProfit)), 136, y, pCol);

        String aiShort = "-";
        int aiCol = 0xFF8899AA;
        if (prof != null) {
            aiCol = prof.getStatusBadgeColor(aiOn, isH17, peeks);
            if (!aiOn) {
                aiShort = "OFF";
            } else if (prof.getEffectivePlayoutWeight() < 20.0) {
                aiShort = prof.totalRounds + "R";
            } else {
                double d = prof.getObservedBustDelta(isH17, peeks);
                aiShort = (d <= -0.05) ? "Bias" : (d >= 0.05 ? "Ramah" : "Fair");
            }
        }
        g.text(this.font, Component.literal(aiShort), 198, y, aiCol);
    }

    private void drawStatRow(GuiGraphicsExtractor g, int xLeft, int xRight, int y, String label, String value, int valColor) {
        g.text(this.font, Component.literal(label), xLeft, y, 0xFF99AABB);
        int vw = this.font.width(value);
        g.text(this.font, Component.literal(value), Math.max(xLeft + 74, xRight - vw), y, valColor);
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

    private String formatDeckShort(String m) {
        if (m == null) return "Auto";
        return switch (m) {
            case "INFINITE" -> "∞D";
            case "SINGLE" -> "1D";
            default -> "Auto";
        };
    }

    private String nextDeckModel(String m) {
        if (m == null) return "INFINITE";
        return switch (m) {
            case "AUTO" -> "INFINITE";
            case "INFINITE" -> "SINGLE";
            default -> "AUTO";
        };
    }

    private String nextDealerRule(String r) {
        if (r == null) return "S17";
        return switch (r) {
            case "AUTO" -> "S17";
            case "S17" -> "H17";
            default -> "AUTO";
        };
    }

    private String formatPeekRule(String r) {
        if (r == null) return "Auto";
        return switch (r) {
            case "PEEK" -> "Peek";
            case "NO_PEEK" -> "No-Peek";
            default -> "Auto";
        };
    }

    private String formatPeekShort(String r) {
        if (r == null) return "Auto";
        return switch (r) {
            case "PEEK" -> "Pk";
            case "NO_PEEK" -> "NoPk";
            default -> "Auto";
        };
    }

    private String nextPeekRule(String r) {
        if (r == null) return "PEEK";
        return switch (r) {
            case "AUTO" -> "PEEK";
            case "PEEK" -> "NO_PEEK";
            default -> "AUTO";
        };
    }

    private long nextGuiChip(long cur) {
        long[] chips = {100L, 500L, 1_000L, 5_000L, 25_000L, 100_000L};
        for (long c : chips) {
            if (c > cur) return c;
        }
        return chips[0];
    }

    private String formatChipShort(long amount) {
        if (amount >= 1_000_000L) return (amount / 1_000_000L) + "M";
        if (amount >= 1_000L) return (amount / 1_000L) + "k";
        return String.valueOf(amount);
    }

    private int riskAccentColor(String mode) {
        if ("MARTINGALE".equals(mode)) return 0xFFFF6666;
        if ("PAROLI".equals(mode)) return 0xFFFFCC44;
        return 0xFF44FF88;
    }

    private String[] getBetModeDescription(String mode) {
        if ("MARTINGALE".equals(mode)) {
            return new String[]{
                    "Risiko: TINGGI (Martingale 2x Kalah)",
                    "Taruhan dikali 2x setiap kali kalah, lalu",
                    "kembali ke Bet Dasar setelah menang 1x.",
                    "Cepat balik modal, tapi rawan habis saldo",
                    "jika kalah beruntun! Wajib pasang Stop Loss."
            };
        }
        if ("PAROLI".equals(mode)) {
            return new String[]{
                    "Risiko: SEDANG (Paroli 2x Menang)",
                    "Taruhan dikali 2x saat menang (maks 3x",
                    "beruntun), langsung reset ke dasar jika kalah.",
                    "Rugi per ronde tetap kecil, profit melejit",
                    "saat beruntun menang. Cocok + Trailing Stop."
            };
        }
        return new String[]{
                "Risiko: RENDAH (Flat Bet — Stabil)",
                "Taruhan selalu tetap di Bet Dasar setiap",
                "ronde (menang atau kalah tidak berubah).",
                "Paling aman utk jangka panjang + EV optimal",
                "mengikuti strategi dek tanpa takut streak."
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
