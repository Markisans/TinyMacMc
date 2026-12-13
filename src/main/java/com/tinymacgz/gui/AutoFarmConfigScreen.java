package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.AutoFarmManager;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class AutoFarmConfigScreen extends Screen {
    private final Screen parent;

    private EditBox pitchBox;
    private EditBox safeSlotsBox;
    private EditBox turnDelayBox;
    private EditBox sellCmdBox;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private String feedbackText = "";

    public AutoFarmConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Auto Farm Setup & Kalibrasi"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();

        this.panelWidth = Math.min(448, this.width - 16);
        this.panelHeight = Math.min(258, this.height - 14);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int leftX = panelLeft + 10;
        int leftW = 196;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        // ================= KOLOM KIRI: KALIBRASI AREA & GERAK =================
        int ly = panelTop + 70;
        int halfL = (leftW - 4) / 2;

        this.addRenderableWidget(Button.builder(
                Component.literal("Setup Gold (Ingot/Nugget): " + (cfg.presetAutoFarmSetupIngot ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmSetupIngot = !cfg.presetAutoFarmSetupIngot;
                    ModConfig.save();
                    AutoFarmManager.getInstance().onSetupIngotToggled(cfg.presetAutoFarmSetupIngot);
                    feedbackText = cfg.presetAutoFarmSetupIngot
                            ? "Gold Ingot/Nugget ON: Shift+Kiri=P1, Kanan=P2"
                            : "Mode Setup Gold dimatikan.";
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal("Set P1 (Sini)"),
                b -> {
                    saveFields();
                    AutoFarmManager.getInstance().setPointAtPlayerPosition(this.minecraft, true);
                    feedbackText = "P1 diset di posisi karakter.";
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, halfL, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Set P2 (Sini)"),
                b -> {
                    saveFields();
                    AutoFarmManager.getInstance().setPointAtPlayerPosition(this.minecraft, false);
                    feedbackText = "P2 diset di posisi karakter.";
                    this.rebuildWidgets();
                }
        ).bounds(leftX + halfL + 4, ly, halfL, 18).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal("Mulai Kalibrasi Gerak"),
                b -> {
                    saveFields();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(null);
                        AutoFarmManager.getInstance().startMotionCalibration(this.minecraft);
                    }
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal("Tes Radius CE"),
                b -> {
                    saveFields();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(null);
                        AutoFarmManager.getInstance().startRadiusTest(this.minecraft);
                    }
                }
        ).bounds(leftX, ly, halfL, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Area"),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmHasP1 = false;
                    cfg.presetAutoFarmHasP2 = false;
                    ModConfig.save();
                    feedbackText = "Koordinat area P1–P2 direset.";
                    this.rebuildWidgets();
                }
        ).bounds(leftX + halfL + 4, ly, halfL, 18).build());

        int bottomY = panelTop + panelHeight - 28;
        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 20).build());

        // ================= KOLOM KANAN: PARAMETER LANJUTAN =================
        int ry = panelTop + 28;
        int halfR = (rightW - 4) / 2;

        // F. Step Panen & Tanam: fleksibel di GUI (1, 3, 5, 7, 9) untuk SEMUA mode termasuk Full Money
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
                    this.rebuildWidgets();
                }
        ).bounds(rightX + halfR + 4, ry, halfR, 19).build());

        ry += 22;

        // G. Pilihan jenis tanaman & Mode Ketinggian Terbang Optimal
        this.addRenderableWidget(Button.builder(
                Component.literal("Crop: " + formatCropOverride(cfg.presetAutoFarmCropOverride)),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmCropOverride = nextCropOverride(cfg.presetAutoFarmCropOverride);
                    ModConfig.save();
                    feedbackText = "Mode tanaman: " + formatCropOverride(cfg.presetAutoFarmCropOverride);
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, halfR, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Fly Y: " + (cfg.presetAutoFarmOptimalFlyHeight ? "Optimal" : "Manual")),
                b -> {
                    saveFields();
                    cfg.presetAutoFarmOptimalFlyHeight = !cfg.presetAutoFarmOptimalFlyHeight;
                    ModConfig.save();
                    feedbackText = cfg.presetAutoFarmOptimalFlyHeight
                            ? "Tinggi Fly: Optimal (+0.42 blk, anti-naik)"
                            : "Tinggi Fly: Mengikuti posisi Y saat Start";
                    this.rebuildWidgets();
                }
        ).bounds(rightX + halfR + 4, ry, halfR, 19).build());

        ry += 24;

        this.pitchBox = new EditBox(this.font, rightX + 64, ry, 32, 18, Component.literal("Pitch"));
        this.pitchBox.setMaxLength(2);
        this.pitchBox.setValue(String.valueOf(cfg.presetAutoFarmPitch));
        this.addRenderableWidget(this.pitchBox);

        this.safeSlotsBox = new EditBox(this.font, rightX + rightW - 28, ry, 28, 18, Component.literal("Slot"));
        this.safeSlotsBox.setMaxLength(2);
        this.safeSlotsBox.setValue(String.valueOf(cfg.presetAutoFarmSafeEmptySlots));
        this.addRenderableWidget(this.safeSlotsBox);

        ry += 23;

        this.turnDelayBox = new EditBox(this.font, rightX + 64, ry, 48, 18, Component.literal("Jeda"));
        this.turnDelayBox.setMaxLength(4);
        this.turnDelayBox.setValue(String.valueOf(cfg.presetAutoFarmTurnDelayMs));
        this.addRenderableWidget(this.turnDelayBox);

        ry += 25;

        this.sellCmdBox = new EditBox(this.font, rightX, ry + 11, rightW, 18, Component.literal("SellCmd"));
        this.sellCmdBox.setMaxLength(128);
        this.sellCmdBox.setValue(cfg.presetAutoFarmSellCommand);
        this.addRenderableWidget(this.sellCmdBox);

        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedbackText = "Pengaturan Auto Farm tersimpan!";
                }
        ).bounds(rightX, bottomY, rightW, 20).build());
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
        int leftW = 196;
        int dividerX = leftX + leftW + 7;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(dividerX, panelTop + 22, dividerX + 1, panelTop + panelHeight - 6, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        // Info Kalibrasi Area di kolom kiri atas
        String p1Str = cfg.presetAutoFarmHasP1
                ? "P1: X=" + cfg.presetAutoFarmP1X + ", Z=" + cfg.presetAutoFarmP1Z
                : "P1: Belum diset (Shift+Klik Kiri)";
        String p2Str = cfg.presetAutoFarmHasP2
                ? "P2: X=" + cfg.presetAutoFarmP2X + ", Z=" + cfg.presetAutoFarmP2Z
                : "P2: Belum diset (Shift+Klik Kanan)";

        graphics.text(this.font, Component.literal(p1Str), leftX, panelTop + 28, cfg.presetAutoFarmHasP1 ? 0xFF55FF77 : 0xFFFFAA66);
        graphics.text(this.font, Component.literal(p2Str), leftX, panelTop + 40, cfg.presetAutoFarmHasP2 ? 0xFF55FF77 : 0xFFFFAA66);

        if (cfg.hasAutoFarmArea()) {
            int wX = cfg.getAutoFarmWidthX();
            int lZ = cfg.getAutoFarmLengthZ();
            int secEst = AutoFarmManager.estimateSectorCount(cfg, AutoFarmManager.countCurrentUsableSlots(this.minecraft));
            graphics.text(this.font, Component.literal("Ukuran: " + wX + "×" + lZ + " (" + (wX * lZ) + " blk | ~" + secEst + " sek)"), leftX, panelTop + 54, 0xFF99EEFF);
        } else {
            graphics.text(this.font, Component.literal("Set P1/P2 di pojok FARMLAND (Y otomatis)."), leftX, panelTop + 54, 0xFF99AABB);
        }

        // Ringkasan Kalibrasi Gerak di kolom kiri bawah
        String speedLine1 = String.format("Jalan: %.1f | Lari: %.1f b/s", cfg.presetAutoFarmWalkSpeed, cfg.presetAutoFarmSprintSpeed);
        String speedLine2 = String.format("Fly: %.1f b/s | Rem Fly: %.2f blk", cfg.presetAutoFarmFlySpeed, cfg.presetAutoFarmFlyStopMargin);
        String calBadge = cfg.presetAutoFarmMotionCalibrated ? "Status Gerak: Terkalibrasi ✓" : "Status Gerak: Default (Disarankan Kalibrasi)";
        graphics.text(this.font, Component.literal(calBadge), leftX, panelTop + 176, cfg.presetAutoFarmMotionCalibrated ? 0xFF55FF77 : 0xFFFFCC44);
        graphics.text(this.font, Component.literal(speedLine1), leftX, panelTop + 189, 0xFFBBBBBB);
        graphics.text(this.font, Component.literal(speedLine2), leftX, panelTop + 201, 0xFFBBBBBB);
        graphics.text(this.font, Component.literal("Start bebas dari 4 sudut mana saja."), leftX, panelTop + 213, 0xFF8899AA);

        // Label kolom kanan
        int ry = panelTop + 79;
        graphics.text(this.font, Component.literal("Pitch (°):"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Slot Aman:"), rightX + rightW - 84, ry, 0xFFDDDDDD);

        ry += 23;
        graphics.text(this.font, Component.literal("Jeda Belok:"), rightX, ry, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("ms"), rightX + 116, ry, 0xFFBBBBBB);

        ry += 20;
        graphics.text(this.font, Component.literal("Sell Command (bisa pakai {item}):"), rightX, ry, 0xFFDDDDDD);
        String curSellCmd = (sellCmdBox != null) ? sellCmdBox.getValue() : cfg.presetAutoFarmSellCommand;
        if (AutoFarmManager.isSellCommandItemSafe(curSellCmd)) {
            graphics.text(this.font, Component.literal("Auto isi nama crop/seed (bibit aman)."), rightX, ry + 33, 0xFF8899AA);
        } else {
            graphics.text(this.font, Component.literal("⚠ Tambah {item} agar bibit tak terjual!"), rightX, ry + 33, 0xFFFFAA44);
        }
        if ("FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)) {
            String toolPreview = AutoFarmManager.getInstance().getFullMoneyToolPreview(this.minecraft);
            graphics.text(this.font, Component.literal(toolPreview), rightX, ry + 45,
                    toolPreview.contains("✓") ? 0xFF55FF88 : 0xFFFFAA55);
        } else {
            graphics.text(this.font, Component.literal("Selesai 1 lantai: Stop + Bel 1 detik."), rightX, ry + 45, 0xFF8899AA);
        }

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), rightX, panelTop + panelHeight - 44, 0xFF55FF77);
        }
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
