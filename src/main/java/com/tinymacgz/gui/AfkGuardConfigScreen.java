package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.guard.AfkGuardManager;
import com.tinymacgz.macro.MacroStorage;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * Multiplayer AFK Guard configuration screen (2 clean tabs):
 * - Tab 1 (Deteksi & Aksi): Master ON/OFF, 4 selectable triggers, 1 selectable action, auto-resume.
 * - Tab 2 (Whitelist & Titik Aman): Whitelist toggle + ignored gamertags (default "cingkuuuu"),
 *   extra staff list, 1-click Save Safe Spot (X/Y/Z/Yaw/Pitch), /home command, and Safe Macro picker.
 */
public class AfkGuardConfigScreen extends Screen {
    private static final int TAB_TRIGGERS = 0;
    private static final int TAB_SAFE_SPOT = 1;

    private final Screen parent;
    private int activeTab = TAB_TRIGGERS;

    private Button masterToggleBtn;
    private EditBox ignoredPlayersBox;
    private EditBox extraStaffBox;
    private EditBox safeHomeBox;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private String feedbackText = "";
    private int feedbackColor = 0xFF55FF77;

    public AfkGuardConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Multiplayer AFK Guard"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        this.masterToggleBtn = null;
        this.ignoredPlayersBox = null;
        this.extraStaffBox = null;
        this.safeHomeBox = null;

        this.panelWidth = Math.min(458, this.width - 14);
        this.panelHeight = Math.min(276, this.height - 10);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int innerX = panelLeft + 10;
        int innerW = panelWidth - 20;
        int tabY = panelTop + 23;
        int tabW = (innerW - 4) / 2;

        this.addRenderableWidget(Button.builder(
                Component.literal((activeTab == TAB_TRIGGERS ? "» " : "") + "Deteksi & Aksi"),
                b -> { saveFields(); activeTab = TAB_TRIGGERS; feedbackText = ""; this.rebuildWidgets(); }
        ).bounds(innerX, tabY, tabW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeTab == TAB_SAFE_SPOT ? "» " : "") + "Whitelist & Titik Aman"),
                b -> { saveFields(); activeTab = TAB_SAFE_SPOT; feedbackText = ""; this.rebuildWidgets(); }
        ).bounds(innerX + tabW + 4, tabY, innerW - tabW - 4, 18).build());

        int leftX = panelLeft + 10;
        int leftW = 204;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 25;

        if (activeTab == TAB_TRIGGERS) {
            initTriggersTab(cfg, leftX, leftW, rightX, rightW, bottomY);
        } else {
            initSafeSpotTab(cfg, leftX, leftW, rightX, rightW, bottomY);
        }
    }

    private void initTriggersTab(ModConfig cfg, int leftX, int leftW, int rightX, int rightW, int bottomY) {
        int ly = panelTop + 49;

        this.masterToggleBtn = Button.builder(
                Component.literal("AFK Guard: " + (cfg.afkGuardEnabled ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.afkGuardEnabled = !cfg.afkGuardEnabled;
                    ModConfig.save();
                    if (!cfg.afkGuardEnabled) {
                        AfkGuardManager.getInstance().clearAlert(this.minecraft);
                    }
                    feedbackText = cfg.afkGuardEnabled ? "AFK Guard AKTIF di latar belakang." : "AFK Guard dimatikan.";
                    feedbackColor = cfg.afkGuardEnabled ? 0xFF55FF77 : 0xFFFFCC44;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build();
        this.addRenderableWidget(this.masterToggleBtn);

        ly += 24;

        // 4 Individually Selectable Triggers
        this.addRenderableWidget(Button.builder(
                Component.literal((cfg.afkGuardTriggerPlayer ? "✓ " : "✗ ") + "1. Player <= 3 Chunk (48 blk)"),
                b -> {
                    saveFields();
                    cfg.afkGuardTriggerPlayer = !cfg.afkGuardTriggerPlayer;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal((cfg.afkGuardTriggerStaff ? "✓ " : "✗ ") + "2. Staff <= 3 Chunk (48 blk)"),
                b -> {
                    saveFields();
                    cfg.afkGuardTriggerStaff = !cfg.afkGuardTriggerStaff;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal((cfg.afkGuardTriggerAdminAnomaly ? "✓ " : "✗ ") + "3. Anomali Admin/Lahan"),
                b -> {
                    saveFields();
                    cfg.afkGuardTriggerAdminAnomaly = !cfg.afkGuardTriggerAdminAnomaly;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 21;

        this.addRenderableWidget(Button.builder(
                Component.literal((cfg.afkGuardTriggerSuspiciousOther ? "✓ " : "✗ ") + "4. Chat/Captcha/GUI Asing"),
                b -> {
                    saveFields();
                    cfg.afkGuardTriggerSuspiciousOther = !cfg.afkGuardTriggerSuspiciousOther;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        ly += 24;

        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Status Alert Guard"),
                b -> {
                    AfkGuardManager.getInstance().clearAlert(this.minecraft);
                    feedbackText = "Alert AFK Guard direset (siap pantau).";
                    feedbackColor = 0xFF66EEFF;
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 18).build());

        // Right column: Single Action selector + Auto-Resume + Log
        int ry = panelTop + 49;

        this.addRenderableWidget(Button.builder(
                Component.literal("Aksi: " + AfkGuardManager.formatActionName(cfg.afkGuardAction)),
                b -> {
                    saveFields();
                    cfg.afkGuardAction = switch (cfg.afkGuardAction) {
                        case "CLEAN_AND_SECURE" -> "SAFE_AFK_SPOT";
                        case "SAFE_AFK_SPOT" -> "HOVER_IDLE";
                        case "HOVER_IDLE" -> "DISCONNECT";
                        default -> "CLEAN_AND_SECURE";
                    };
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, rightW, 20).build());

        ry += 78;

        int halfR = (rightW - 4) / 2;
        String resumeLbl = (cfg.afkGuardAutoResumeSec <= 0)
                ? "Resume: Manual"
                : ("Resume: " + cfg.afkGuardAutoResumeSec + "s");
        this.addRenderableWidget(Button.builder(
                Component.literal(resumeLbl),
                b -> {
                    saveFields();
                    cfg.afkGuardAutoResumeSec = switch (cfg.afkGuardAutoResumeSec) {
                        case 0 -> 30;
                        case 30 -> 60;
                        case 60 -> 120;
                        default -> 0;
                    };
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, halfR, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Log: " + (cfg.afkGuardDebugLog ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.afkGuardDebugLog = !cfg.afkGuardDebugLog;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX + halfR + 4, ry, rightW - halfR - 4, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedbackText = "Pengaturan AFK Guard tersimpan!";
                    feedbackColor = 0xFF55FF77;
                }
        ).bounds(rightX, bottomY, rightW, 19).build());
    }

    private void initSafeSpotTab(ModConfig cfg, int leftX, int leftW, int rightX, int rightW, int bottomY) {
        int ly = panelTop + 49;

        // Left column: Whitelist Ignored Players & Extra Staff Names
        this.addRenderableWidget(Button.builder(
                Component.literal("Abaikan Whitelist: " + (cfg.afkGuardIgnoreWhitelistEnabled ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.afkGuardIgnoreWhitelistEnabled = !cfg.afkGuardIgnoreWhitelistEnabled;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, ly, leftW, 19).build());

        this.ignoredPlayersBox = new EditBox(this.font, leftX, panelTop + 82, leftW, 18, Component.literal("Ignored"));
        this.ignoredPlayersBox.setMaxLength(256);
        this.ignoredPlayersBox.setValue(cfg.afkGuardIgnoredPlayers);
        this.addRenderableWidget(this.ignoredPlayersBox);

        this.extraStaffBox = new EditBox(this.font, leftX, panelTop + 132, leftW, 18, Component.literal("ExtraStaff"));
        this.extraStaffBox.setMaxLength(256);
        this.extraStaffBox.setValue(cfg.afkGuardExtraStaffNames);
        this.addRenderableWidget(this.extraStaffBox);

        // Right column: Safe AFK Spot (Smart Spawner) + /home + Macro picker
        int ry = panelTop + 49;
        this.addRenderableWidget(Button.builder(
                Component.literal("Set Titik Aman (Posisi + Arah Sini)"),
                b -> {
                    saveFields();
                    AfkGuardManager.getInstance().saveSafeSpotAtPlayer(this.minecraft);
                    feedbackText = "Titik aman & arah spawner tersimpan!";
                    feedbackColor = 0xFF55FF77;
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, rightW, 19).build());

        this.safeHomeBox = new EditBox(this.font, rightX, panelTop + 106, rightW, 18, Component.literal("HomeCmd"));
        this.safeHomeBox.setMaxLength(64);
        this.safeHomeBox.setValue(cfg.afkGuardSafeHome);
        this.addRenderableWidget(this.safeHomeBox);

        List<MacroStorage.MacroEntry> macros = MacroStorage.listMacros();
        String macroLbl = (cfg.afkGuardSafeMacroName == null || cfg.afkGuardSafeMacroName.isBlank())
                ? "Macro Aman: (Tidak Ada)"
                : ("Macro Aman: " + cfg.afkGuardSafeMacroName);
        this.addRenderableWidget(Button.builder(
                Component.literal(macroLbl),
                b -> {
                    saveFields();
                    if (macros.isEmpty()) {
                        cfg.afkGuardSafeMacroName = "";
                    } else if (cfg.afkGuardSafeMacroName == null || cfg.afkGuardSafeMacroName.isBlank()) {
                        cfg.afkGuardSafeMacroName = macros.get(0).name();
                    } else {
                        int cur = -1;
                        for (int i = 0; i < macros.size(); i++) {
                            if (macros.get(i).name().equals(cfg.afkGuardSafeMacroName)) {
                                cur = i;
                                break;
                            }
                        }
                        if (cur < 0 || cur + 1 >= macros.size()) {
                            cfg.afkGuardSafeMacroName = "";
                        } else {
                            cfg.afkGuardSafeMacroName = macros.get(cur + 1).name();
                        }
                    }
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX, panelTop + 132, rightW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedbackText = "Whitelist & Titik Aman tersimpan!";
                    feedbackColor = 0xFF55FF77;
                }
        ).bounds(rightX, bottomY, rightW, 19).build());
    }

    private void saveFields() {
        ModConfig cfg = ModConfig.get();
        if (ignoredPlayersBox != null) cfg.afkGuardIgnoredPlayers = ignoredPlayersBox.getValue().trim();
        if (extraStaffBox != null) cfg.afkGuardExtraStaffNames = extraStaffBox.getValue().trim();
        if (safeHomeBox != null) cfg.afkGuardSafeHome = safeHomeBox.getValue().trim();
        ModConfig.save();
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

        if (activeTab == TAB_TRIGGERS) {
            if (masterToggleBtn != null) {
                int dotCol = cfg.afkGuardEnabled ? 0xFF44FF66 : 0xFFFF4444;
                int dx = masterToggleBtn.getX() + masterToggleBtn.getWidth() - 14;
                int dy = masterToggleBtn.getY() + 6;
                graphics.fill(dx - 1, dy - 1, dx + 7, dy + 7, 0xCC0D1018);
                graphics.fill(dx, dy, dx + 6, dy + 6, dotCol);
            }

            // Action explanation box
            int boxTop = panelTop + 73;
            int boxBot = panelTop + 123;
            graphics.fill(rightX, boxTop, rightX + rightW, boxBot, 0xCC0E1420);
            graphics.fill(rightX, boxTop, rightX + 3, boxBot, 0xFFFFAA44);

            String[] desc = getActionDescription(cfg.afkGuardAction);
            graphics.text(this.font, Component.literal(desc[0]), rightX + 7, boxTop + 5, 0xFFFFDD66);
            graphics.text(this.font, Component.literal(desc[1]), rightX + 7, boxTop + 17, 0xFFCCCCCC);
            graphics.text(this.font, Component.literal(desc[2]), rightX + 7, boxTop + 28, 0xFF99AABB);
            graphics.text(this.font, Component.literal(desc[3]), rightX + 7, boxTop + 39, 0xFF8899AA);

            String lastReason = AfkGuardManager.getInstance().getLastTriggerReason();
            String statusLine = lastReason.isEmpty() ? "Status: Aman (belum ada pemicu)" : ("Terakhir: " + lastReason);
            graphics.text(this.font, Component.literal(statusLine), rightX, panelTop + 154,
                    lastReason.isEmpty() ? 0xFF55FF88 : 0xFFFF8866);
            graphics.text(this.font, Component.literal("Auto-Resume hanya utk player biasa."), rightX, panelTop + 168, 0xFF8899AA);
        } else {
            graphics.text(this.font, Component.literal("Gamertag Diabaikan (pisahkan koma):"), leftX, panelTop + 71, 0xFFDDDDDD);
            graphics.text(this.font, Component.literal("Contoh: cingkuuuu, temanku"), leftX, panelTop + 104, 0xFF8899AA);
            graphics.text(this.font, Component.literal("Nama Staff Tambahan (pisahkan koma):"), leftX, panelTop + 121, 0xFFDDDDDD);
            graphics.text(this.font, Component.literal("Untuk staff dg prefix gambar tanpa"), leftX, panelTop + 154, 0xFF8899AA);
            graphics.text(this.font, Component.literal("kata owner/staff/dev di team TAB."), leftX, panelTop + 165, 0xFF8899AA);

            String posStr = cfg.afkGuardSafeHasPos
                    ? String.format("Koor: %.1f, %.1f, %.1f (Y:%.0f° P:%.0f°)",
                    cfg.afkGuardSafeX, cfg.afkGuardSafeY, cfg.afkGuardSafeZ, cfg.afkGuardSafeYaw, cfg.afkGuardSafePitch)
                    : "Titik Aman: Belum diset.";
            graphics.text(this.font, Component.literal(posStr), rightX, panelTop + 73,
                    cfg.afkGuardSafeHasPos ? 0xFF55FF88 : 0xFFFFAA55);
            graphics.text(this.font, Component.literal("Command /home (opsional, mis: spawner):"), rightX, panelTop + 95, 0xFFDDDDDD);
            graphics.text(this.font, Component.literal("Jika kosong, karakter jalan/fly langsung"), rightX, panelTop + 156, 0xFF8899AA);
            graphics.text(this.font, Component.literal("ke koordinat lalu putar macro pilihan."), rightX, panelTop + 167, 0xFF8899AA);
        }

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), rightX, panelTop + panelHeight - 38, feedbackColor);
        }
    }

    private String[] getActionDescription(String action) {
        return switch (action) {
            case "SAFE_AFK_SPOT" -> new String[]{
                    "Pindah Titik Aman + Macro",
                    "Hentikan farm, /home atau terbang ke",
                    "titik Smart Spawner, hadap target,",
                    "lalu jalankan macro AFK terpilih."
            };
            case "HOVER_IDLE" -> new String[]{
                    "Melayang Diam AFK",
                    "Hentikan semua klik & gerak seketika,",
                    "diam melayang alami seperti AFK.",
                    "Bisa auto-resume jika area aman lagi."
            };
            case "DISCONNECT" -> new String[]{
                    "Auto Disconnect Server",
                    "Putuskan koneksi seketika & catat log",
                    "insiden di config/tinymacgz/afkguard.log.",
                    "Opsi paling ketat saat AFK tanpa jaga."
            };
            default -> new String[]{
                    "Bereskan Loot, Tanam & Jual",
                    "Stop panen total (panen dilarang!).",
                    "Prioritas sedot loot vs tanam kosong",
                    "secara pintar, jual aman, lalu diam."
            };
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
