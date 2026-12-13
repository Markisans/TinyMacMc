package com.tinymacgz.gui;

import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.guard.AfkGuardManager;
import com.tinymacgz.config.ModConfig;
import com.tinymacgz.macro.MacroData;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.macro.MacroStorage;
import com.tinymacgz.preset.AutoFarmManager;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

public class TinyMacGzScreen extends Screen {
    private static final int PAGE_SIZE = 6;

    private final Screen parent;
    private List<MacroStorage.MacroEntry> macroFiles = new ArrayList<>();
    private String selectedFileName = null;
    private int currentPage = 0;

    private EditBox fileNameBox;
    private EditBox loopCountBox;
    private EditBox loopDelayBox;
    private EditBox jitterMsBox;
    private EditBox pixelJitterBox;

    private Button autoLoginButton;
    // CHANGED: Dedicated Multiplayer AFK Guard button in main GUI
    private Button afkGuardButton;
    private Button presetMacroButton;
    // CHANGED: Dedicated Auto Farm main menu button placed below Preset Macro and above BJ Mode
    private Button autoFarmButton;
    private Button bjModeButton;
    private int checkRowY;
    private int moveBoxX;
    private int keysBoxX;
    private int hudBoxX;

    private String feedbackText = "";
    private String feedbackSubText = "";
    private int feedbackColor = 0xFFCCCCCC;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

    public TinyMacGzScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Universal Macro Studio"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        this.macroFiles = MacroStorage.listMacros();

        ModConfig cfg = ModConfig.get();
        MacroManager mgr = MacroManager.getInstance();
        boolean inWorld = this.minecraft != null && this.minecraft.player != null;

        if (selectedFileName == null && !macroFiles.isEmpty()) {
            selectedFileName = macroFiles.stream()
                    .map(MacroStorage.MacroEntry::name)
                    .filter(n -> n.equals(cfg.lastMacroName))
                    .findFirst()
                    .orElse(macroFiles.get(0).name());
        }

        this.panelWidth = Math.min(440, this.width - 20);
        // CHANGED: +10px height so AutoLogin, Preset Macro, Auto Farm, & BJ Mode fit comfortably
        this.panelHeight = Math.min(296, this.height - 8);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int leftColX = panelLeft + 10;
        int leftColW = (panelWidth / 2) - 16;
        int rightColX = panelLeft + (panelWidth / 2) + 6;
        int rightColW = (panelWidth / 2) - 16;

        // ================= KOLOM KIRI: KONTROL & PENGATURAN =================
        int y = panelTop + 24;

        // Tombol Rec, Play, Stop (tanpa label shortcut keybind)
        int btnW3 = (leftColW - 6) / 3;
        Button recBtn = Button.builder(
                Component.literal(mgr.isRecording() ? "■ Stop" : "● Rec"),
                b -> {
                    applyTextFieldsToConfig();
                    this.onClose();
                    mgr.toggleRecording();
                }
        ).bounds(leftColX, y, btnW3, 19).build();
        recBtn.active = inWorld;
        this.addRenderableWidget(recBtn);

        Button playBtn = Button.builder(
                Component.literal(mgr.isPlaying() ? "■ Stop" : "▶ Play"),
                b -> {
                    applyTextFieldsToConfig();
                    this.onClose();
                    mgr.togglePlayback();
                }
        ).bounds(leftColX + btnW3 + 3, y, btnW3, 19).build();
        playBtn.active = inWorld;
        this.addRenderableWidget(playBtn);

        Button stopBtn = Button.builder(
                Component.literal("Stop All"),
                b -> {
                    applyTextFieldsToConfig();
                    mgr.emergencyStop(true);
                    AutoFarmManager.getInstance().stop(this.minecraft, "✦ Auto Farm dihentikan.", false);
                    AfkGuardManager.getInstance().clearAlert(this.minecraft);
                    BlackjackManager.getInstance().stopSession(this.minecraft, "✦ BJ Mode dihentikan.", 0xFFFFCC44);
                    setFeedback("Dihentikan.", "", 0xFFFFCC44);
                    this.rebuildWidgets();
                }
        ).bounds(leftColX + (btnW3 + 3) * 2, y, btnW3, 19).build();
        stopBtn.active = inWorld;
        this.addRenderableWidget(stopBtn);

        y += 21;

        // Mode Infinity / Custom Count
        this.addRenderableWidget(Button.builder(
                Component.literal("Mode: " + (cfg.infiniteLoop ? "∞ Infinity" : "Custom Count")),
                b -> {
                    applyTextFieldsToConfig();
                    cfg.infiniteLoop = !cfg.infiniteLoop;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftColX, y, leftColW - 62, 19).build());

        this.loopCountBox = new EditBox(this.font, leftColX + leftColW - 58, y + 1, 58, 17, Component.literal("Loops"));
        this.loopCountBox.setValue(String.valueOf(cfg.loopCount));
        this.loopCountBox.setMaxLength(7);
        this.loopCountBox.setEditable(!cfg.infiniteLoop);
        this.addRenderableWidget(this.loopCountBox);

        y += 21;

        // Loop Delay (ms) & Speed
        this.loopDelayBox = new EditBox(this.font, leftColX + 36, y + 1, 68, 17, Component.literal("Delay ms"));
        this.loopDelayBox.setMaxLength(9);
        this.loopDelayBox.setValue(String.valueOf(cfg.loopDelayMs));
        this.addRenderableWidget(this.loopDelayBox);

        this.addRenderableWidget(Button.builder(
                Component.literal("Spd:" + cfg.playbackSpeed + "x"),
                b -> {
                    applyTextFieldsToConfig();
                    if (cfg.playbackSpeed < 0.75) cfg.playbackSpeed = 1.0;
                    else if (cfg.playbackSpeed < 1.25) cfg.playbackSpeed = 1.5;
                    else if (cfg.playbackSpeed < 1.75) cfg.playbackSpeed = 2.0;
                    else cfg.playbackSpeed = 0.5;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftColX + 126, y, leftColW - 126, 19).build());

        y += 21;

        // Natural Timing Toggle
        this.addRenderableWidget(Button.builder(
                Component.literal("Natural Timing: " + (cfg.humanize ? "ON" : "OFF")),
                b -> {
                    applyTextFieldsToConfig();
                    cfg.humanize = !cfg.humanize;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftColX, y, leftColW, 19).build());

        y += 21;

        // Timing Jitter (ms) & Pixel Jitter (px)
        this.jitterMsBox = new EditBox(this.font, leftColX + 58, y + 1, 42, 17, Component.literal("Jitter ms"));
        this.jitterMsBox.setValue(String.valueOf(cfg.timingJitterMs));
        this.jitterMsBox.setMaxLength(4);
        this.addRenderableWidget(this.jitterMsBox);

        this.pixelJitterBox = new EditBox(this.font, leftColX + leftColW - 36, y + 1, 36, 17, Component.literal("Px"));
        this.pixelJitterBox.setValue(String.valueOf(cfg.pixelJitterPx));
        this.pixelJitterBox.setMaxLength(2);
        this.addRenderableWidget(this.pixelJitterBox);

        y += 21;

        // Baris Kotak Centang Sebaris ala Litematica: Move | Keys | HUD
        this.checkRowY = y;
        int colStep = leftColW / 3;
        this.moveBoxX = leftColX;
        this.keysBoxX = leftColX + colStep;
        this.hudBoxX = leftColX + colStep * 2;

        this.addRenderableWidget(Button.builder(
                Component.literal(cfg.recordMouseMove ? "✓" : ""),
                b -> {
                    applyTextFieldsToConfig();
                    cfg.recordMouseMove = !cfg.recordMouseMove;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(this.moveBoxX, y, 16, 16).build());

        this.addRenderableWidget(Button.builder(
                Component.literal(cfg.recordKeyboard ? "✓" : ""),
                b -> {
                    applyTextFieldsToConfig();
                    cfg.recordKeyboard = !cfg.recordKeyboard;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(this.keysBoxX, y, 16, 16).build());

        this.addRenderableWidget(Button.builder(
                Component.literal(cfg.showHud ? "✓" : ""),
                b -> {
                    applyTextFieldsToConfig();
                    cfg.showHud = !cfg.showHud;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(this.hudBoxX, y, 16, 16).build());

        y += 19;

        // CHANGED: Top row splits cleanly into [AutoLogin •] and [AFK Guard •]
        int halfBtnW = (leftColW - 4) / 2;
        this.autoLoginButton = Button.builder(
                Component.literal("AutoLogin"),
                b -> {
                    applyTextFieldsToConfig();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new AutoLoginScreen(this));
                    }
                }
        ).bounds(leftColX, y, halfBtnW, 18).build();
        this.addRenderableWidget(this.autoLoginButton);

        this.afkGuardButton = Button.builder(
                Component.literal("AFK Guard"),
                b -> {
                    applyTextFieldsToConfig();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new AfkGuardConfigScreen(this));
                    }
                }
        ).bounds(leftColX + halfBtnW + 4, y, leftColW - halfBtnW - 4, 18).build();
        this.addRenderableWidget(this.afkGuardButton);

        y += 20;

        this.presetMacroButton = Button.builder(
                Component.literal("Preset Macro"),
                b -> {
                    applyTextFieldsToConfig();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new PresetMacroScreen(this));
                    }
                }
        ).bounds(leftColX, y, leftColW, 18).build();
        this.addRenderableWidget(this.presetMacroButton);

        y += 20;

        // CHANGED: Standalone Auto Farm button below Preset Macro and above BJ Mode
        this.autoFarmButton = Button.builder(
                Component.literal("Auto Farm"),
                b -> {
                    applyTextFieldsToConfig();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new AutoFarmConfigScreen(this));
                    }
                }
        ).bounds(leftColX, y, leftColW, 18).build();
        this.addRenderableWidget(this.autoFarmButton);

        y += 20;

        this.bjModeButton = Button.builder(
                Component.literal("BJ Mode"),
                b -> {
                    applyTextFieldsToConfig();
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new BlackjackConfigScreen(this));
                    }
                }
        ).bounds(leftColX, y, leftColW, 18).build();
        this.addRenderableWidget(this.bjModeButton);

        // ================= KOLOM KANAN: MACRO FILE BROWSER =================
        int ry = panelTop + 26;

        this.fileNameBox = new EditBox(this.font, rightColX, ry + 1, rightColW - 50, 18, Component.literal("Macro Name"));
        this.fileNameBox.setValue(selectedFileName != null ? selectedFileName : cfg.lastMacroName);
        this.fileNameBox.setMaxLength(32);
        this.addRenderableWidget(this.fileNameBox);

        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    applyTextFieldsToConfig();
                    String name = MacroStorage.sanitizeFileName(fileNameBox.getValue());
                    if (MacroStorage.saveMacro(mgr.getCurrentMacro(), name)) {
                        selectedFileName = name;
                        cfg.lastMacroName = name;
                        ModConfig.save();
                        setFeedback(
                                "Tersimpan: " + name + ".json",
                                "Folder: config/tinymacgz/macros",
                                0xFF55FF77
                        );
                        this.rebuildWidgets();
                    } else {
                        setFeedback("Gagal simpan (rekaman kosong!)", "", 0xFFFF5555);
                    }
                }
        ).bounds(rightColX + rightColW - 46, ry, 46, 20).build());

        ry += 25;

        int maxPages = Math.max(1, (int) Math.ceil(macroFiles.size() / (double) PAGE_SIZE));
        if (currentPage >= maxPages) currentPage = maxPages - 1;
        if (currentPage < 0) currentPage = 0;

        int startIdx = currentPage * PAGE_SIZE;
        int endIdx = Math.min(macroFiles.size(), startIdx + PAGE_SIZE);

        for (int i = startIdx; i < endIdx; i++) {
            MacroStorage.MacroEntry entry = macroFiles.get(i);
            boolean isSelected = entry.name().equals(selectedFileName);
            String label = (isSelected ? "» " : "  ") + entry.name() + " (" + entry.clickCount() + "clk, "
                    + String.format("%.1fs", entry.durationMs() / 1000.0) + ")";

            this.addRenderableWidget(Button.builder(
                    Component.literal(label),
                    b -> {
                        applyTextFieldsToConfig();
                        selectedFileName = entry.name();
                        fileNameBox.setValue(entry.name());
                        MacroData loaded = MacroStorage.loadMacro(entry.name());
                        if (loaded != null) {
                            mgr.setCurrentMacro(loaded);
                            cfg.lastMacroName = entry.name();
                            ModConfig.save();
                            setFeedback("Dimuat: " + entry.name() + " (" + loaded.events.size() + " ev)", "", 0xFF55DDFF);
                        }
                        this.rebuildWidgets();
                    }
            ).bounds(rightColX, ry, rightColW, 18).build());
            ry += 20;
        }

        int bottomRightY = panelTop + panelHeight - 48;
        int navW = (rightColW - 6) / 3;

        this.addRenderableWidget(Button.builder(
                Component.literal("< Prev"),
                b -> {
                    applyTextFieldsToConfig();
                    if (currentPage > 0) {
                        currentPage--;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(rightColX, bottomRightY, navW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Refresh"),
                b -> {
                    applyTextFieldsToConfig();
                    setFeedback("Daftar makro dimuat ulang.", "", 0xFFCCCCCC);
                    this.rebuildWidgets();
                }
        ).bounds(rightColX + navW + 3, bottomRightY, navW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Next >"),
                b -> {
                    applyTextFieldsToConfig();
                    if ((currentPage + 1) * PAGE_SIZE < macroFiles.size()) {
                        currentPage++;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(rightColX + (navW + 3) * 2, bottomRightY, navW, 18).build());

        int actionY = panelTop + panelHeight - 26;
        int actW = (rightColW - 6) / 3;

        this.addRenderableWidget(Button.builder(
                Component.literal("Load"),
                b -> {
                    applyTextFieldsToConfig();
                    if (selectedFileName != null) {
                        MacroData loaded = MacroStorage.loadMacro(selectedFileName);
                        if (loaded != null) {
                            mgr.setCurrentMacro(loaded);
                            cfg.lastMacroName = selectedFileName;
                            ModConfig.save();
                            setFeedback("Dimuat: " + selectedFileName, "", 0xFF55FF77);
                        }
                    }
                }
        ).bounds(rightColX, actionY, actW, 18).build());

        // Tombol Delete dengan Popup Konfirmasi
        this.addRenderableWidget(Button.builder(
                Component.literal("Delete"),
                b -> {
                    applyTextFieldsToConfig();
                    if (selectedFileName != null && this.minecraft != null) {
                        String target = selectedFileName;
                        this.minecraft.setScreen(new ConfirmDeleteScreen(this, target, () -> {
                            if (MacroStorage.deleteMacro(target)) {
                                setFeedback("Dihapus: " + target, "", 0xFFFF6666);
                                selectedFileName = null;
                            }
                        }));
                    }
                }
        ).bounds(rightColX + actW + 3, actionY, actW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Close"),
                b -> {
                    applyTextFieldsToConfig();
                    this.onClose();
                }
        ).bounds(rightColX + (actW + 3) * 2, actionY, actW, 18).build());
    }

    @Override
    public void tick() {
        super.tick();
        syncTextFieldsToMemory();
    }

    private void syncTextFieldsToMemory() {
        ModConfig cfg = ModConfig.get();
        int oldDelay = cfg.loopDelayMs;
        cfg.loopCount = parseIntSafe(loopCountBox != null ? loopCountBox.getValue() : "", cfg.loopCount);
        cfg.loopDelayMs = parseIntSafe(loopDelayBox != null ? loopDelayBox.getValue() : "", cfg.loopDelayMs);
        cfg.timingJitterMs = parseIntSafe(jitterMsBox != null ? jitterMsBox.getValue() : "", cfg.timingJitterMs);
        cfg.pixelJitterPx = parseIntSafe(pixelJitterBox != null ? pixelJitterBox.getValue() : "", cfg.pixelJitterPx);
        cfg.sanitize();
        if (oldDelay != cfg.loopDelayMs) {
            MacroManager.getInstance().onLoopDelayUpdated(oldDelay, cfg.loopDelayMs);
        }
    }

    private void applyTextFieldsToConfig() {
        syncTextFieldsToMemory();
        ModConfig.save();
    }

    private int parseIntSafe(String text, int fallback) {
        if (text == null) return fallback;
        String digits = text.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return fallback;
        try {
            long val = Long.parseLong(digits);
            if (val > Integer.MAX_VALUE) return Integer.MAX_VALUE;
            return (int) val;
        } catch (Exception e) {
            return fallback;
        }
    }

    private void setFeedback(String msg, String subMsg, int color) {
        this.feedbackText = msg;
        this.feedbackSubText = subMsg;
        this.feedbackColor = color;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(panelLeft + panelWidth / 2, panelTop + 22, panelLeft + panelWidth / 2 + 1, panelTop + panelHeight - 6, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        int leftColX = panelLeft + 10;
        int leftColW = (panelWidth / 2) - 16;

        // CHANGED: Sync label Y coordinates with compact left-column spacing (y=66 & y=108 -> label y=71 & y=113)
        graphics.text(this.font, Component.literal("Delay:"), leftColX, panelTop + 71, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("ms"), leftColX + 108, panelTop + 71, 0xFFBBBBBB);
        graphics.text(this.font, Component.literal("Jitter ms:"), leftColX, panelTop + 113, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Px:"), leftColX + leftColW - 54, panelTop + 113, 0xFFDDDDDD);

        // Label di samping kotak centang sebaris (Move | Keys | HUD)
        graphics.text(this.font, Component.literal("Move"), moveBoxX + 20, checkRowY + 4, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Keys"), keysBoxX + 20, checkRowY + 4, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("HUD"), hudBoxX + 20, checkRowY + 4, 0xFFDDDDDD);

        // Indikator status kecil (hijau = ON, merah = OFF) di dalam tombol AutoLogin & AFK Guard
        if (autoLoginButton != null) {
            int dotColor = ModConfig.get().autoLoginEnabled ? 0xFF44FF66 : 0xFFFF4444;
            int dotX = autoLoginButton.getX() + autoLoginButton.getWidth() - 10;
            int dotY = autoLoginButton.getY() + 6;
            graphics.fill(dotX - 1, dotY - 1, dotX + 6, dotY + 6, 0xCC0D1018);
            graphics.fill(dotX, dotY, dotX + 5, dotY + 5, dotColor);
        }
        if (afkGuardButton != null) {
            int dotColor = AfkGuardManager.getInstance().isAlertActive()
                    ? 0xFFFFAA22
                    : (ModConfig.get().afkGuardEnabled ? 0xFF44FF66 : 0xFFFF4444);
            int dotX = afkGuardButton.getX() + afkGuardButton.getWidth() - 10;
            int dotY = afkGuardButton.getY() + 6;
            graphics.fill(dotX - 1, dotY - 1, dotX + 6, dotY + 6, 0xCC0D1018);
            graphics.fill(dotX, dotY, dotX + 5, dotY + 5, dotColor);
        }

        // CHANGED: Preset Macro status dot checks only standard presets (excluding standalone Auto Farm)
        if (presetMacroButton != null) {
            int dotColor = ModConfig.get().hasAnyStandardPresetEnabled() ? 0xFF44FF66 : 0xFFFF4444;
            int dotX = presetMacroButton.getX() + presetMacroButton.getWidth() - 14;
            int dotY = presetMacroButton.getY() + 6;
            graphics.fill(dotX - 1, dotY - 1, dotX + 7, dotY + 7, 0xCC0D1018);
            graphics.fill(dotX, dotY, dotX + 6, dotY + 6, dotColor);
        }

        // CHANGED: Live status dot for standalone Auto Farm button
        if (autoFarmButton != null) {
            boolean farmOn = ModConfig.get().presetAutoFarmEnabled
                    || AutoFarmManager.getInstance().isRunning()
                    || AutoFarmManager.getInstance().isCalibrating();
            int dotColor = farmOn ? 0xFF44FF66 : 0xFFFF4444;
            int dotX = autoFarmButton.getX() + autoFarmButton.getWidth() - 14;
            int dotY = autoFarmButton.getY() + 6;
            graphics.fill(dotX - 1, dotY - 1, dotX + 7, dotY + 7, 0xCC0D1018);
            graphics.fill(dotX, dotY, dotX + 6, dotY + 6, dotColor);
        }

        // Indikator status kecil (hijau = aktif, merah = idle) di dalam tombol BJ Mode
        if (bjModeButton != null) {
            int dotColor = BlackjackManager.getInstance().isSessionActive() ? 0xFF44FF66 : 0xFFFF4444;
            int dotX = bjModeButton.getX() + bjModeButton.getWidth() - 14;
            int dotY = bjModeButton.getY() + 6;
            graphics.fill(dotX - 1, dotY - 1, dotX + 7, dotY + 7, 0xCC0D1018);
            graphics.fill(dotX, dotY, dotX + 6, dotY + 6, dotColor);
        }

        // Info makro aktif & notifikasi (selalu aman di bawah tombol BJ Mode)
        MacroData active = MacroManager.getInstance().getCurrentMacro();
        int infoY = Math.max(panelTop + 232, panelTop + panelHeight - 44);
        graphics.text(this.font, Component.literal("Active: " + active.name + " (" + active.clickCount + " clicks)"), leftColX, infoY, 0xFF99EEFF);

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), leftColX, infoY + 12, feedbackColor);
            if (!feedbackSubText.isEmpty()) {
                graphics.text(this.font, Component.literal(feedbackSubText), leftColX, infoY + 24, 0xFF8899AA);
            }
        }

        if (macroFiles.isEmpty()) {
            int rightColX = panelLeft + (panelWidth / 2) + 12;
            graphics.text(this.font, Component.literal("Belum ada makro tersimpan."), rightColX, panelTop + 66, 0xFF888899);
            graphics.text(this.font, Component.literal("Klik Rec untuk mulai merekam."), rightColX, panelTop + 78, 0xFF888899);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        applyTextFieldsToConfig();
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
