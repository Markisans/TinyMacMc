package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.AutoFarmLogic;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.AutoFarmStats;
import com.tinymacgz.preset.PresetMacroManager;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * CHANGED: Upgraded standalone Auto Farm studio screen separated from Preset Macro,
 * organized into 3 clean tabs: Kontrol & Mode, Area & Kalibrasi, and Statistik.
 */
public class AutoFarmConfigScreen extends Screen {
    private static final int TAB_CONTROL = 0;
    private static final int TAB_CALIBRATION = 1;
    private static final int TAB_STATS = 2;

    private final Screen parent;
    private int activeTab = TAB_CONTROL;
    private boolean listeningForKeybind = false;

    private Button farmToggleButton;
    private EditBox pitchBox;
    private EditBox safeSlotsBox;
    private EditBox turnDelayBox;
    private EditBox sellCmdBox;
    // CHANGED: User-editable Auto-Loop min maturity % (40..100, e.g. 98) & obstacle break exclude list
    private EditBox loopPctBox;
    private EditBox excludeBlocksBox;
    // CHANGED: Optional Watchdog backup home command EditBox
    private EditBox backupHomeBox;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private String feedbackText = "";
    private int feedbackColor = 0xFF55FF77;

    public AutoFarmConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Auto Farm Studio"));
        this.parent = parent;
    }

    public boolean isListeningForKeybind() {
        return listeningForKeybind;
    }

    public void handleCapturedKey(KeyEvent keyEvent) {
        if (!listeningForKeybind) return;
        int key = keyEvent.key();

        if (key == GLFW.GLFW_KEY_ESCAPE) {
            listeningForKeybind = false;
            this.rebuildWidgets();
            return;
        }
        if (PresetMacroManager.isModifierOnlyKey(key)) {
            return;
        }

        ModConfig cfg = ModConfig.get();
        int mods = keyEvent.modifiers() & PresetMacroManager.RELEVANT_MODS_MASK;
        if (key == GLFW.GLFW_KEY_BACKSPACE || key == GLFW.GLFW_KEY_DELETE) {
            cfg.presetAutoFarmKey = -1;
            cfg.presetAutoFarmMods = 0;
            feedbackText = "Keybind Auto Farm dihapus.";
            feedbackColor = 0xFFFFCC44;
        } else {
            cfg.presetAutoFarmKey = key;
            cfg.presetAutoFarmMods = mods;
            feedbackText = "Keybind diset: " + PresetMacroManager.formatKeybind(key, mods);
            feedbackColor = 0xFF55FF77;
        }
        listeningForKeybind = false;
        ModConfig.save();
        this.rebuildWidgets();
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        this.farmToggleButton = null;
        this.pitchBox = null;
        this.safeSlotsBox = null;
        this.turnDelayBox = null;
        this.sellCmdBox = null;
        this.loopPctBox = null;
        this.excludeBlocksBox = null;
        this.backupHomeBox = null;

        this.panelWidth = Math.min(458, this.width - 14);
        this.panelHeight = Math.min(282, this.height - 10);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int innerX = panelLeft + 10;
        int innerW = panelWidth - 20;
        int tabY = panelTop + 23;
        int tabGap = 4;
        int tabW = (innerW - tabGap * 2) / 3;

        this.addRenderableWidget(Button.builder(
                Component.literal((activeTab == TAB_CONTROL ? "» " : "") + "Kontrol & Mode"),
                b -> switchTab(TAB_CONTROL)
        ).bounds(innerX, tabY, tabW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeTab == TAB_CALIBRATION ? "» " : "") + "Area & Kalibrasi"),
                b -> switchTab(TAB_CALIBRATION)
        ).bounds(innerX + tabW + tabGap, tabY, tabW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeTab == TAB_STATS ? "» " : "") + "Statistik"),
                b -> switchTab(TAB_STATS)
        ).bounds(innerX + (tabW + tabGap) * 2, tabY, innerW - (tabW + tabGap) * 2, 18).build());

        int leftX = panelLeft + 10;
        int leftW = 204;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 25;

        switch (activeTab) {
            case TAB_CONTROL -> initControlTab(cfg, leftX, leftW, rightX, rightW, bottomY);
            case TAB_CALIBRATION -> initCalibrationTab(cfg, leftX, leftW, rightX, rightW, bottomY);
            case TAB_STATS -> initStatsTab(leftX, leftW, rightX, rightW, bottomY);
        }
    }

    private void switchTab(int nextTab) {
        saveFields();
        listeningForKeybind = false;
        activeTab = nextTab;
        feedbackText = "";
        this.rebuildWidgets();
    }

    private void initControlTab(ModConfig cfg, int leftX, int leftW, int rightX, int rightW, int bottomY) {
        int halfL = (leftW - 4) / 2;
        int ly = panelTop + 47;

        boolean farmActive = cfg.presetAutoFarmEnabled || AutoFarmManager.getInstance().isRunning();
        this.farmToggleButton = Button.builder(
                Component.literal("Auto Farm: " + (farmActive ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    listeningForKeybind = false;
                    boolean nextOn = !cfg.presetAutoFarmEnabled;
                    cfg.presetAutoFarmEnabled = nextOn;
                    ModConfig.save();
                    if (!nextOn) {
                        AutoFarmManager.getInstance().stop(this.minecraft, "✦ Auto Farm dimatikan.", false);
                        feedbackText = "Auto Farm dimatikan.";
                        feedbackColor = 0xFFFFCC44;
                    } else {
                        feedbackText = "Auto Farm dinyalakan (tutup menu untuk mulai).";
                        feedbackColor = 0xFF55FF77;
                    }
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build();
        this.addRenderableWidget(this.farmToggleButton);

        ly += 22;

        String bindText = listeningForKeybind
                ? "Tekan tombol..."
                : "Bind: " + PresetMacroManager.formatKeybind(cfg.presetAutoFarmKey, cfg.presetAutoFarmMods);
        this.addRenderableWidget(Button.builder(
                Component.literal(bindText),
                b -> {
                    saveFields();
                    listeningForKeybind = !listeningForKeybind;
                    feedbackText = listeningForKeybind ? "Tekan tombol (Backspace=Hapus, Esc=Batal)." : "";
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 18).build());

        ly += 21;

        String cycleLabel = switch (cfg.presetAutoFarmCycleMode) {
            case "HARVEST" -> "Siklus: Panen";
            case "PLANT" -> "Siklus: Tanam";
            case "FULL_MONEY" -> "Siklus: Full Money";
            default -> "Siklus: Penuh";
        };
        this.addRenderableWidget(Button.builder(
                Component.literal(cycleLabel),
                b -> {
                    saveFields();
                    listeningForKeybind = false;
                    cfg.presetAutoFarmCycleMode = switch (cfg.presetAutoFarmCycleMode) {
                        case "FULL" -> "HARVEST";
                        case "HARVEST" -> "PLANT";
                        case "PLANT" -> "FULL_MONEY";
                        default -> "FULL";
                    };
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 22;

        String moveLabel = switch (cfg.presetAutoFarmMoveMode) {
            case "WALK" -> "Gerak: Jalan";
            case "SPRINT" -> "Gerak: Lari";
            default -> "Gerak: Fly";
        };
        this.addRenderableWidget(Button.builder(
                Component.literal(moveLabel),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmMoveMode = switch (cfg.presetAutoFarmMoveMode) {
                        case "FLY" -> "SPRINT";
                        case "SPRINT" -> "WALK";
                        default -> "FLY";
                    };
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, halfL, 18).build());

        boolean isTap = "TAP".equals(cfg.presetAutoFarmClickType);
        this.addRenderableWidget(Button.builder(
                Component.literal("Klik: " + (isTap ? "Tap" : "Hold")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmClickType = isTap ? "HOLD" : "TAP";
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX + halfL + 4, ly, halfL, 18).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal("Auto Lantai: " + (cfg.presetAutoFarmMultiFloor ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmMultiFloor = !cfg.presetAutoFarmMultiFloor;
                    ModConfig.save();
                    feedbackText = cfg.presetAutoFarmMultiFloor
                            ? "Auto Pindah Lantai ON (semua mode)."
                            : "Auto Pindah Lantai OFF (1 lantai saja).";
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 18).build());

        ly += 21;

        // CHANGED: 24/7 Auto-Loop ON/OFF + Regrow Maturity Threshold buttons
        this.addRenderableWidget(Button.builder(
                Component.literal("Auto-Loop: " + (cfg.presetAutoFarmAutoLoop ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmAutoLoop = !cfg.presetAutoFarmAutoLoop;
                    ModConfig.save();
                    feedbackText = cfg.presetAutoFarmAutoLoop
                            ? "Auto-Loop 24/7 ON: tunggu matang lalu panen lagi."
                            : "Auto-Loop OFF: berhenti setelah selesai.";
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, halfL, 18).build());

        // CHANGED: Direct numeric EditBox for exact target maturity % (e.g. 98%)
        this.loopPctBox = new EditBox(this.font, leftX + leftW - 34, ly, 34, 18, Component.literal("LoopPct"));
        this.loopPctBox.setMaxLength(3);
        this.loopPctBox.setValue(String.valueOf(cfg.presetAutoFarmLoopMinMaturePct));
        this.addRenderableWidget(this.loopPctBox);

        int ry = panelTop + 47;
        int halfR = (rightW - 4) / 2;

        boolean isFullMoney = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode);
        int curHarvestStep = isFullMoney ? cfg.presetAutoFarmFullMoneyHarvestStep : cfg.presetAutoFarmHarvestStep;
        String harvestBtnLabel = (isFullMoney ? "Panen$: " : "Panen: ") + curHarvestStep + "×" + curHarvestStep;
        this.addRenderableWidget(Button.builder(
                Component.literal(harvestBtnLabel),
                b -> {
                    saveFields();
                    if ("FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)) {
                        cfg.presetAutoFarmFullMoneyHarvestStep = ModConfig.nextOddStep(cfg.presetAutoFarmFullMoneyHarvestStep);
                        ModConfig.save();
                        feedbackText = "Step Panen Full Money: " + cfg.presetAutoFarmFullMoneyHarvestStep + "×" + cfg.presetAutoFarmFullMoneyHarvestStep;
                    } else {
                        cfg.presetAutoFarmHarvestStep = ModConfig.nextOddStep(cfg.presetAutoFarmHarvestStep);
                        ModConfig.save();
                        feedbackText = "Step Panen diubah ke " + cfg.presetAutoFarmHarvestStep + "×" + cfg.presetAutoFarmHarvestStep;
                    }
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, halfR, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Tanam: " + cfg.presetAutoFarmPlantStep + "×" + cfg.presetAutoFarmPlantStep),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmPlantStep = ModConfig.nextOddStep(cfg.presetAutoFarmPlantStep);
                    ModConfig.save();
                    feedbackText = "Step Tanam diubah ke " + cfg.presetAutoFarmPlantStep + "×" + cfg.presetAutoFarmPlantStep;
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(rightX + halfR + 4, ry, halfR, 19).build());

        ry += 22;

        this.addRenderableWidget(Button.builder(
                Component.literal("Crop: " + formatCropOverride(cfg.presetAutoFarmCropOverride)),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmCropOverride = nextCropOverride(cfg.presetAutoFarmCropOverride);
                    ModConfig.save();
                    feedbackText = "Mode tanaman: " + formatCropOverride(cfg.presetAutoFarmCropOverride);
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, halfR, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Fly Y: " + (cfg.presetAutoFarmOptimalFlyHeight ? "Optimal" : "Manual")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmOptimalFlyHeight = !cfg.presetAutoFarmOptimalFlyHeight;
                    ModConfig.save();
                    feedbackText = cfg.presetAutoFarmOptimalFlyHeight
                            ? "Tinggi Fly: Optimal (anti-naik)"
                            : "Tinggi Fly: Mengikuti Y saat Start";
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(rightX + halfR + 4, ry, halfR, 18).build());

        ry += 23;

        this.pitchBox = new EditBox(this.font, rightX + 58, ry, 34, 17, Component.literal("Pitch"));
        this.pitchBox.setMaxLength(2);
        this.pitchBox.setValue(String.valueOf(cfg.presetAutoFarmPitch));
        this.addRenderableWidget(this.pitchBox);

        this.safeSlotsBox = new EditBox(this.font, rightX + rightW - 30, ry, 30, 17, Component.literal("Slot"));
        this.safeSlotsBox.setMaxLength(2);
        this.safeSlotsBox.setValue(String.valueOf(cfg.presetAutoFarmSafeEmptySlots));
        this.addRenderableWidget(this.safeSlotsBox);

        ry += 22;

        this.turnDelayBox = new EditBox(this.font, rightX + 58, ry, 48, 17, Component.literal("Jeda"));
        this.turnDelayBox.setMaxLength(4);
        this.turnDelayBox.setValue(String.valueOf(cfg.presetAutoFarmTurnDelayMs));
        this.addRenderableWidget(this.turnDelayBox);

        ry += 23;

        this.sellCmdBox = new EditBox(this.font, rightX, ry + 11, rightW, 17, Component.literal("SellCmd"));
        this.sellCmdBox.setMaxLength(128);
        this.sellCmdBox.setValue(cfg.presetAutoFarmSellCommand);
        this.addRenderableWidget(this.sellCmdBox);

        // CHANGED: Optional Backup Home input for Watchdog 24/7 self-healing if /back fails
        this.backupHomeBox = new EditBox(this.font, leftX, panelTop + 216, leftW, 17, Component.literal("BackupHome"));
        this.backupHomeBox.setMaxLength(64);
        this.backupHomeBox.setValue(cfg.presetAutoFarmBackupHome);
        this.addRenderableWidget(this.backupHomeBox);

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedbackText = "Pengaturan Auto Farm tersimpan!";
                    feedbackColor = 0xFF55FF77;
                }
        ).bounds(rightX, bottomY, rightW, 19).build());
    }

    private void initCalibrationTab(ModConfig cfg, int leftX, int leftW, int rightX, int rightW, int bottomY) {
        int halfL = (leftW - 4) / 2;
        int ly = panelTop + 94;

        this.addRenderableWidget(Button.builder(
                Component.literal("Setup Gold (Ingot/Nugget): " + (cfg.presetAutoFarmSetupIngot ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmSetupIngot = !cfg.presetAutoFarmSetupIngot;
                    ModConfig.save();
                    AutoFarmManager.getInstance().onSetupIngotToggled(cfg.presetAutoFarmSetupIngot);
                    feedbackText = cfg.presetAutoFarmSetupIngot
                            ? "Gold ON: Shift+Kiri=P1, Kanan=P2"
                            : "Mode Setup Gold dimatikan.";
                    feedbackColor = 0xFFFFDD66;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 22;

        this.addRenderableWidget(Button.builder(
                Component.literal("Set P1 (Sini)"),
                b -> {
                    saveFields();
                    AutoFarmManager.getInstance().setPointAtPlayerPosition(this.minecraft, true);
                    feedbackText = "P1 diset di posisi karakter.";
                    feedbackColor = 0xFF55FF77;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, halfL, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Set P2 (Sini)"),
                b -> {
                    saveFields();
                    AutoFarmManager.getInstance().setPointAtPlayerPosition(this.minecraft, false);
                    feedbackText = "P2 diset di posisi karakter.";
                    feedbackColor = 0xFF55FF77;
                    this.rebuildWidgets();
                }
        ).bounds(leftX + halfL + 4, ly, halfL, 19).build());

        ly += 22;

        // CHANGED: Multi-Farm Profile controls (+ Ladang Baru & Hapus Ladang) — selection at runtime is 100% auto-detect!
        this.addRenderableWidget(Button.builder(
                Component.literal("+ Ladang Baru"),
                b -> {
                    saveFields();
                    AutoFarmManager.getInstance().prepareNewFarmProfileSetup();
                    feedbackText = "Setup Gold ON: Shift+Klik P1 & P2 di ladang baru!";
                    feedbackColor = 0xFF55FF77;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, halfL, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Hapus Ladang"),
                b -> {
                    saveFields();
                    if (AutoFarmManager.getInstance().deleteDetectedOrLastFarmProfile(this.minecraft)) {
                        feedbackText = "Profil ladang dihapus.";
                        feedbackColor = 0xFFFFAA55;
                    } else {
                        feedbackText = "Belum ada profil ladang tersimpan.";
                        feedbackColor = 0xFFFF7766;
                    }
                    this.rebuildWidgets();
                }
        ).bounds(leftX + halfL + 4, ly, halfL, 19).build());

        int ry = panelTop + 94;

        this.addRenderableWidget(Button.builder(
                Component.literal("▶ Mulai Kalibrasi Gerak (Walk/Sprint/Fly)"),
                b -> {
                    saveFields();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(null);
                        AutoFarmManager.getInstance().startMotionCalibration(this.minecraft);
                    }
                }
        ).bounds(rightX, ry, rightW, 20).build());

        ry += 24;

        this.addRenderableWidget(Button.builder(
                Component.literal("▶ Tes Radius CE (Panen & Tanam)"),
                b -> {
                    saveFields();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(null);
                        AutoFarmManager.getInstance().startRadiusTest(this.minecraft);
                    }
                }
        ).bounds(rightX, ry, rightW, 20).build());

        // CHANGED: Anti-Stuck Obstacle Break ON/OFF + Block Exclude List EditBox
        ry += 24;
        this.addRenderableWidget(Button.builder(
                Component.literal("Pecah Halangan Stuck: " + (cfg.presetAutoFarmAllowBreakObstacle ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmAllowBreakObstacle = !cfg.presetAutoFarmAllowBreakObstacle;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, rightW, 18).build());

        this.excludeBlocksBox = new EditBox(this.font, rightX, ry + 32, rightW, 17, Component.literal("Exclude"));
        this.excludeBlocksBox.setMaxLength(512);
        this.excludeBlocksBox.setValue(cfg.presetAutoFarmBreakExcludeBlocks);
        this.addRenderableWidget(this.excludeBlocksBox);

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedbackText = "Kalibrasi tersimpan!";
                    feedbackColor = 0xFF55FF77;
                }
        ).bounds(rightX, bottomY, rightW, 19).build());
    }

    private void initStatsTab(int leftX, int leftW, int rightX, int rightW, int bottomY) {
        int halfR = (rightW - 4) / 2;

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Sesi"),
                b -> {
                    AutoFarmManager.getInstance().resetSessionStats();
                    feedbackText = "Statistik sesi ini direset.";
                    feedbackColor = 0xFFFFCC44;
                }
        ).bounds(rightX, bottomY, halfR, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Total"),
                b -> {
                    AutoFarmManager.getInstance().resetLifetimeStats();
                    feedbackText = "Statistik akumulasi total direset.";
                    feedbackColor = 0xFFFF7766;
                }
        ).bounds(rightX + halfR + 4, bottomY, rightW - halfR - 4, 19).build());
    }

    private String formatCropOverride(String code) {
        if (code == null) return "Auto";
        return switch (code) {
            case "CARROT" -> "Carrot";
            case "POTATO" -> "Potato";
            case "WHEAT" -> "Wheat";
            case "BEETROOT" -> "Beetroot";
            case "NETHER_WART" -> "Wart";
            default -> "Auto";
        };
    }

    private String nextCropOverride(String cur) {
        if (cur == null) return "CARROT";
        return switch (cur) {
            case "AUTO" -> "CARROT";
            case "CARROT" -> "POTATO";
            case "POTATO" -> "WHEAT";
            case "WHEAT" -> "BEETROOT";
            case "BEETROOT" -> "NETHER_WART";
            default -> "AUTO";
        };
    }

    private void saveFields() {
        ModConfig cfg = ModConfig.get();
        if (pitchBox != null) cfg.presetAutoFarmPitch = parseIntSafe(pitchBox.getValue(), cfg.presetAutoFarmPitch);
        if (safeSlotsBox != null) cfg.presetAutoFarmSafeEmptySlots = parseIntSafe(safeSlotsBox.getValue(), cfg.presetAutoFarmSafeEmptySlots);
        if (turnDelayBox != null) cfg.presetAutoFarmTurnDelayMs = parseIntSafe(turnDelayBox.getValue(), cfg.presetAutoFarmTurnDelayMs);
        if (sellCmdBox != null && !sellCmdBox.getValue().isBlank()) cfg.presetAutoFarmSellCommand = sellCmdBox.getValue().trim();
        if (loopPctBox != null) cfg.presetAutoFarmLoopMinMaturePct = parseIntSafe(loopPctBox.getValue(), cfg.presetAutoFarmLoopMinMaturePct);
        if (excludeBlocksBox != null && !excludeBlocksBox.getValue().isBlank()) cfg.presetAutoFarmBreakExcludeBlocks = excludeBlocksBox.getValue().trim();
        if (backupHomeBox != null) cfg.presetAutoFarmBackupHome = backupHomeBox.getValue().trim();
        ModConfig.save();
    }

    private int parseIntSafe(String text, int fallback) {
        if (text == null) return fallback;
        String digits = text.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return fallback;
        try {
            return Integer.parseInt(digits);
        } catch (Exception e) {
            return fallback;
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        ModConfig cfg = ModConfig.get();
        int leftX = panelLeft + 10;
        int leftW = 204;
        int dividerX = leftX + leftW + 7;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(panelLeft + 8, panelTop + 43, panelLeft + panelWidth - 8, panelTop + 44, 0x4466EEFF);
        graphics.fill(dividerX, panelTop + 46, dividerX + 1, panelTop + panelHeight - 6, 0x55FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        switch (activeTab) {
            case TAB_CONTROL -> renderControlTab(graphics, cfg, leftX, leftW, rightX, rightW);
            case TAB_CALIBRATION -> renderCalibrationTab(graphics, cfg, leftX, leftW, rightX, rightW);
            case TAB_STATS -> renderStatsTab(graphics, cfg, leftX, leftW, rightX, rightW);
        }

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), rightX, panelTop + panelHeight - 38, feedbackColor);
        }
    }

    private void renderControlTab(GuiGraphicsExtractor graphics, ModConfig cfg, int leftX, int leftW, int rightX, int rightW) {
        if (farmToggleButton != null) {
            boolean on = cfg.presetAutoFarmEnabled || AutoFarmManager.getInstance().isRunning();
            int dotCol = on ? 0xFF44FF66 : 0xFFFF4444;
            int dx = farmToggleButton.getX() + farmToggleButton.getWidth() - 14;
            int dy = farmToggleButton.getY() + 6;
            graphics.fill(dx - 1, dy - 1, dx + 7, dy + 7, 0xCC0D1018);
            graphics.fill(dx, dy, dx + 6, dy + 6, dotCol);
        }

        graphics.text(this.font, Component.literal("Matang%:"), leftX + (leftW - 4) / 2 + 6, panelTop + 159, 0xFFDDDDDD);
        int boxTop = panelTop + 178;
        int boxBot = panelTop + panelHeight - 30;
        if (boxBot - boxTop >= 36) {
            graphics.fill(leftX, boxTop, leftX + leftW, boxBot, 0xCC0E1420);
            int accent = cfg.hasAutoFarmArea() ? 0xFF44FF66 : 0xFFFFAA55;
            graphics.fill(leftX, boxTop, leftX + 3, boxBot, accent);

            if (cfg.hasAutoFarmArea()) {
                int wX = cfg.getAutoFarmWidthX();
                int lZ = cfg.getAutoFarmLengthZ();
                int sec = AutoFarmManager.estimateSectorCount(cfg, AutoFarmManager.countCurrentUsableSlots(this.minecraft));
                int detIdx = AutoFarmManager.getInstance().findDetectedFarmProfileIndex(this.minecraft, cfg);
                String detTag = (detIdx >= 0 && detIdx < cfg.presetAutoFarmProfiles.size())
                        ? cfg.presetAutoFarmProfiles.get(detIdx).name
                        : "Area";
                graphics.text(this.font, Component.literal(detTag + ": " + wX + "×" + lZ + " (~" + sec + " sek) ✓"), leftX + 7, boxTop + 5, 0xFF55FF77);
            } else {
                graphics.text(this.font, Component.literal("Area: Belum diset (tab Area)"), leftX + 7, boxTop + 5, 0xFFFFAA55);
            }

            if ("FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)) {
                String toolPreview = AutoFarmManager.getInstance().getFullMoneyToolPreview(this.minecraft);
                graphics.text(this.font, Component.literal(toolPreview), leftX + 7, boxTop + 17,
                        toolPreview.contains("✓") ? 0xFF66EEFF : 0xFFFFAA55);
            } else {
                String calStr = cfg.presetAutoFarmMotionCalibrated ? "Gerak: Terkalibrasi ✓" : "Gerak: Default";
                graphics.text(this.font, Component.literal(calStr + " | Row-1 Auto"), leftX + 7, boxTop + 17, 0xFF99CCEE);
            }

            if (boxTop + 38 <= boxBot) {
                graphics.text(this.font, Component.literal("Urut baris 1 otomatis (semua mode)."), leftX + 7, boxTop + 29, 0xFF8899AA);
            }
        }

        int ry = panelTop + 96;
        graphics.text(this.font, Component.literal("Pitch (°):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Slot Aman:"), rightX + rightW - 86, ry, 0xFFDDDDDD);

        ry += 22;
        graphics.text(this.font, Component.literal("Jeda Belok:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("ms"), rightX + 110, ry, 0xFFBBBBBB);

        ry += 20;
        graphics.text(this.font, Component.literal("Sell Command (bisa pakai {item}):"), rightX, ry, 0xFFDDDDDD);
        String curSellCmd = (sellCmdBox != null) ? sellCmdBox.getValue() : cfg.presetAutoFarmSellCommand;
        if (AutoFarmManager.isSellCommandItemSafe(curSellCmd)) {
            graphics.text(this.font, Component.literal("Auto isi nama crop/seed (bibit aman)."), rightX, ry + 32, 0xFF8899AA);
        } else {
            graphics.text(this.font, Component.literal("⚠ Tambah {item} agar bibit aman!"), rightX, ry + 32, 0xFFFFAA44);
        }
        String modeTip = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                ? "Full Money: Pick Fort VII + Hoe + CLag AI."
                : "Selesai: Stop + Bel (atau lanjut lantai).";
        graphics.text(this.font, Component.literal(modeTip), rightX, ry + 44,
                "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode) ? 0xFFFFDD66 : 0xFF8899AA);
    }

    private void renderCalibrationTab(GuiGraphicsExtractor graphics, ModConfig cfg, int leftX, int leftW, int rightX, int rightW) {
        graphics.text(this.font, Component.literal("Koordinat Area Lahan (P1–P2)"), leftX, panelTop + 49, 0xFF66EEFF);
        String p1Str = cfg.presetAutoFarmHasP1
                ? "P1: X=" + cfg.presetAutoFarmP1X + ", Z=" + cfg.presetAutoFarmP1Z
                : "P1: Belum diset (Shift+Klik Kiri)";
        String p2Str = cfg.presetAutoFarmHasP2
                ? "P2: X=" + cfg.presetAutoFarmP2X + ", Z=" + cfg.presetAutoFarmP2Z
                : "P2: Belum diset (Shift+Klik Kanan)";
        graphics.text(this.font, Component.literal(p1Str), leftX, panelTop + 62, cfg.presetAutoFarmHasP1 ? 0xFF55FF77 : 0xFFFFAA66);
        graphics.text(this.font, Component.literal(p2Str), leftX, panelTop + 73, cfg.presetAutoFarmHasP2 ? 0xFF55FF77 : 0xFFFFAA66);

        if (cfg.hasAutoFarmArea()) {
            int wX = cfg.getAutoFarmWidthX();
            int lZ = cfg.getAutoFarmLengthZ();
            int secEst = AutoFarmManager.estimateSectorCount(cfg, AutoFarmManager.countCurrentUsableSlots(this.minecraft));
            graphics.text(this.font, Component.literal("Ukuran: " + wX + "×" + lZ + " (" + (wX * lZ) + " blk | ~" + secEst + " sek)"),
                    leftX, panelTop + 165, 0xFF99EEFF);
        } else {
            graphics.text(this.font, Component.literal("Set P1/P2 di pojok FARMLAND (Y otomatis)."), leftX, panelTop + 165, 0xFF99AABB);
        }
        // CHANGED: Live Auto-Detected Multi-Farm Profile badge
        String detSummary = AutoFarmManager.getInstance().getDetectedFarmSummary(this.minecraft);
        graphics.text(this.font, Component.literal(detSummary), leftX, panelTop + 180,
                detSummary.contains("✓") ? 0xFF55FF88 : 0xFFFFCC66);
        graphics.text(this.font, Component.literal("Multi-Farm otomatis pilih ladang di posisimu."), leftX, panelTop + 192, 0xFF8899AA);
        graphics.text(this.font, Component.literal("Home Cadangan (jika /back gagal):"), leftX, panelTop + 205, 0xFF99CCEE);

        graphics.text(this.font, Component.literal("Kalibrasi Gerak & Radius CE"), rightX, panelTop + 49, 0xFF66EEFF);
        String calBadge = cfg.presetAutoFarmMotionCalibrated ? "Status: Terkalibrasi ✓" : "Status: Default (Disarankan Kalibrasi)";
        graphics.text(this.font, Component.literal(calBadge), rightX, panelTop + 62,
                cfg.presetAutoFarmMotionCalibrated ? 0xFF55FF77 : 0xFFFFCC44);
        String speed1 = String.format("Jalan: %.1f | Lari: %.1f b/s", cfg.presetAutoFarmWalkSpeed, cfg.presetAutoFarmSprintSpeed);
        String speed2 = String.format("Fly: %.1f b/s | Rem: %.2f blk", cfg.presetAutoFarmFlySpeed, cfg.presetAutoFarmFlyStopMargin);
        graphics.text(this.font, Component.literal(speed1), rightX, panelTop + 73, 0xFFBBBBBB);

        graphics.text(this.font, Component.literal(speed2), rightX, panelTop + 83, 0xFFBBBBBB);
        graphics.text(this.font, Component.literal("Exclude Block (anti-hancur, koma):"), rightX, panelTop + 162, 0xFF99CCEE);
        graphics.text(this.font, Component.literal("Kaca, froglight, dll selalu dilindungi."), rightX, panelTop + 194, 0xFF8899AA);
    }

    private void renderStatsTab(GuiGraphicsExtractor graphics, ModConfig cfg, int leftX, int leftW, int rightX, int rightW) {
        AutoFarmManager mgr = AutoFarmManager.getInstance();
        AutoFarmStats st = mgr.getStats();

        int cardTop = panelTop + 49;
        int cardBot = panelTop + panelHeight - 44;
        graphics.fill(leftX, cardTop, leftX + leftW, cardBot, 0xCC0E1420);
        graphics.fill(leftX, cardTop, leftX + 3, cardBot, 0xFF44FF88);

        int y = cardTop + 6;
        String statusLbl = mgr.isRunning() ? "AKTIF" : "IDLE";
        int statusCol = mgr.isRunning() ? 0xFF44FF66 : 0xFFFFCC66;
        graphics.text(this.font, Component.literal("STATISTIK SESI (" + statusLbl + ")"), leftX + 8, y, statusCol);
        y += 14;

        String cropStr = mgr.getActiveCrop().displayName;
        String modeStr = switch (cfg.presetAutoFarmCycleMode) {
            case "FULL_MONEY" -> "Full Money";
            case "HARVEST" -> "Panen";
            case "PLANT" -> "Tanam";
            default -> "Penuh";
        };
        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Mode / Crop:", modeStr + " • " + cropStr, 0xFF99EEFF);
        y += 13;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Waktu Sesi:", AutoFarmLogic.formatDuration(st.sessionElapsedMs), 0xFFFFFFFF);
        y += 13;

        double sesBlocksPerHr = AutoFarmLogic.computeRatePerHour(st.sessionHarvestedBlocks, st.sessionElapsedMs);
        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Blok Dipanen:",
                String.format("%,d blk", st.sessionHarvestedBlocks), 0xFF66EEFF);
        y += 13;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Blok Ditanami:",
                String.format("%,d blk", st.sessionPlantedBlocks), 0xFF88EEAA);
        y += 13;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Pendapatan:",
                AutoFarmLogic.formatCompactMoney(st.sessionEarnings), 0xFF44FF66);
        y += 13;

        double sesMoneyPerHr = AutoFarmLogic.computeRatePerHour(st.sessionEarnings, st.sessionElapsedMs);
        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Laju $/Jam:",
                AutoFarmLogic.formatCompactMoney(sesMoneyPerHr) + "/jam", 0xFFFFDD66);
        y += 13;

        String perFloorStr = (st.sessionFloorsCompleted > 0)
                ? AutoFarmLogic.formatCompactMoney(st.sessionEarnings / st.sessionFloorsCompleted)
                : "-";
        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Lantai / Avg:",
                st.sessionFloorsCompleted + " lt (" + perFloorStr + ")", 0xFFDDE6F5);
        y += 13;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Jual / Item:",
                st.sessionSellCount + "× (" + String.format("%,d", st.sessionItemsSold) + ")", 0xFFBBBBCC);
        y += 13;

        drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Sedot / CLag:",
                String.format("%,d | %d×", st.sessionVacuumedItems, st.sessionClearLagSaves), 0xFFFFAA66);
        y += 13;

        if (y + 10 <= cardBot) {
            drawStatRow(graphics, leftX + 8, leftX + leftW - 6, y, "Kecepatan:",
                    String.format("%,.0f blk/jam", sesBlocksPerHr), 0xFF88AACC);
        }

        graphics.fill(rightX, cardTop, rightX + rightW, cardBot, 0xCC0E1420);
        graphics.fill(rightX, cardTop, rightX + 3, cardBot, 0xFF66EEFF);

        int ry = cardTop + 6;
        graphics.text(this.font, Component.literal("TOTAL AKUMULASI (TERSIMPAN)"), rightX + 8, ry, 0xFF66EEFF);
        ry += 14;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Waktu:",
                AutoFarmLogic.formatDuration(st.lifetimeElapsedMs), 0xFFFFFFFF);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Panen:",
                String.format("%,d blk", st.lifetimeHarvestedBlocks), 0xFF66EEFF);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Tanam:",
                String.format("%,d blk", st.lifetimePlantedBlocks), 0xFF88EEAA);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Uang:",
                AutoFarmLogic.formatCompactMoney(st.lifetimeEarnings), 0xFF44FF66);
        ry += 13;

        double lifeMoneyPerHr = AutoFarmLogic.computeRatePerHour(st.lifetimeEarnings, st.lifetimeElapsedMs);
        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Avg $/Jam:",
                AutoFarmLogic.formatCompactMoney(lifeMoneyPerHr) + "/jam", 0xFFFFDD66);
        ry += 13;

        String lifePerFloor = (st.lifetimeFloorsCompleted > 0)
                ? AutoFarmLogic.formatCompactMoney(st.lifetimeEarnings / st.lifetimeFloorsCompleted)
                : "-";
        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Lantai:",
                st.lifetimeFloorsCompleted + " lt (" + lifePerFloor + ")", 0xFFDDE6F5);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Jual:",
                st.lifetimeSellCount + "× (" + String.format("%,d", st.lifetimeItemsSold) + ")", 0xFFBBBBCC);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Total Sedot:",
                String.format("%,d item", st.lifetimeVacuumedItems), 0xFFFFAA66);
        ry += 13;

        drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "ClearLag Save:",
                st.lifetimeClearLagSaves + "× diselamatkan", 0xFFFFCC66);
        ry += 13;

        if (ry + 10 <= cardBot) {
            double lifeBlkHr = AutoFarmLogic.computeRatePerHour(st.lifetimeHarvestedBlocks, st.lifetimeElapsedMs);
            drawStatRow(graphics, rightX + 8, rightX + rightW - 6, ry, "Avg Panen:",
                    String.format("%,.0f blk/jam", lifeBlkHr), 0xFF88AACC);
        }
    }

    private void drawStatRow(GuiGraphicsExtractor g, int xLeft, int xRight, int y, String label, String value, int valColor) {
        g.text(this.font, Component.literal(label), xLeft, y, 0xFF99AABB);
        int vw = this.font.width(value);
        g.text(this.font, Component.literal(value), Math.max(xLeft + 74, xRight - vw), y, valColor);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        saveFields();
        listeningForKeybind = false;
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
