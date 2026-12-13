package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.PresetMacroManager;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public class PresetMacroScreen extends Screen {
    private static final int PRESET_SELL = 0;
    private static final int PRESET_REPAIR = 1;
    private static final int PRESET_EAT = 2;
    private static final int PRESET_HOLD = 3;
    private static final int PRESET_CMD = 4;
    private static final int PRESET_TRADE = 5;
    private static final int PRESET_FARM = 6;

    private static final String[] PRESET_NAMES = {
            "Auto Sell",
            "Auto Repair",
            "Auto Eat",
            "Auto Hold Click",
            "Auto Command",
            "Auto Trade",
            "Auto Farm"
    };

    private final Screen parent;
    private int selectedPreset = PRESET_SELL;
    private boolean listeningForKeybind = false;

    private final Button[] presetButtons = new Button[7];
    private final Button[] hungerButtons = new Button[10];
    private int presetHudBoxX;
    private int presetHudBoxY;

    private EditBox commandBox;
    private EditBox param1Box;
    private EditBox param2Box;
    private EditBox param3Box;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

    private String feedbackText = "";

    public PresetMacroScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Preset Macro"));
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

        int mods = keyEvent.modifiers() & PresetMacroManager.RELEVANT_MODS_MASK;
        if (key == GLFW.GLFW_KEY_BACKSPACE || key == GLFW.GLFW_KEY_DELETE) {
            setSelectedKeybind(-1, 0);
            feedbackText = "Keybind dihapus (Not Bound).";
        } else {
            setSelectedKeybind(key, mods);
            feedbackText = "Keybind diset: " + PresetMacroManager.formatKeybind(key, mods);
        }

        listeningForKeybind = false;
        ModConfig.save();
        this.rebuildWidgets();
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        this.commandBox = null;
        this.param1Box = null;
        this.param2Box = null;
        this.param3Box = null;
        for (int i = 0; i < 10; i++) {
            this.hungerButtons[i] = null;
        }

        this.panelWidth = Math.min(448, this.width - 16);
        this.panelHeight = Math.min(258, this.height - 14);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int leftX = panelLeft + 10;
        int leftW = 148;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        // ================= KOLOM KIRI: DAFTAR 7 PRESET =================
        int ly = panelTop + 26;
        for (int i = 0; i < 7; i++) {
            final int idx = i;
            String label = (selectedPreset == idx ? "» " : "  ") + PRESET_NAMES[idx];
            this.presetButtons[i] = Button.builder(
                    Component.literal(label),
                    b -> {
                        saveCurrentFields();
                        listeningForKeybind = false;
                        selectedPreset = idx;
                        feedbackText = "";
                        this.rebuildWidgets();
                    }
            ).bounds(leftX, ly, leftW, 18).build();
            this.addRenderableWidget(this.presetButtons[i]);
            ly += 20;
        }

        // Checkbox terpisah: Show/Hide Preset HUD
        this.presetHudBoxX = leftX;
        this.presetHudBoxY = panelTop + panelHeight - 52;
        this.addRenderableWidget(Button.builder(
                Component.literal(cfg.presetShowHud ? "✓" : ""),
                b -> {
                    saveCurrentFields();
                    cfg.presetShowHud = !cfg.presetShowHud;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(this.presetHudBoxX, this.presetHudBoxY, 16, 16).build());

        // Tombol All OFF & Back di kiri bawah
        int bottomY = panelTop + panelHeight - 28;
        int halfLeftW = (leftW - 4) / 2;
        this.addRenderableWidget(Button.builder(
                Component.literal("All OFF"),
                b -> {
                    saveCurrentFields();
                    listeningForKeybind = false;
                    PresetMacroManager.getInstance().disableAll(this.minecraft);
                    feedbackText = "Semua preset dimatikan.";
                    this.rebuildWidgets();
                }
        ).bounds(leftX, bottomY, halfLeftW, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX + halfLeftW + 4, bottomY, halfLeftW, 20).build());

        // ================= KOLOM KANAN: PENGATURAN PRESET TERPILIH =================
        int ry = panelTop + 26;

        // Toggle Status ON/OFF
        boolean enabled = isSelectedEnabled(cfg);
        this.addRenderableWidget(Button.builder(
                Component.literal("Status: " + (enabled ? "ON" : "OFF")),
                b -> {
                    saveCurrentFields();
                    listeningForKeybind = false;
                    setSelectedEnabled(cfg, !enabled);
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, rightW, 20).build());

        ry += 24;

        // Baris Keybind (Kombinasi Ctrl/Alt/Shift + Tombol)
        int keyBtnX = rightX + 54;
        int clearBtnW = 20;
        int keyBtnW = rightW - 54 - clearBtnW - 3;
        String bindText = listeningForKeybind
                ? "> Press Key... <"
                : PresetMacroManager.formatKeybind(getSelectedKey(cfg), getSelectedMods(cfg));

        this.addRenderableWidget(Button.builder(
                Component.literal(bindText),
                b -> {
                    saveCurrentFields();
                    listeningForKeybind = !listeningForKeybind;
                    this.rebuildWidgets();
                }
        ).bounds(keyBtnX, ry, keyBtnW, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("X"),
                b -> {
                    saveCurrentFields();
                    listeningForKeybind = false;
                    setSelectedKeybind(-1, 0);
                    ModConfig.save();
                    feedbackText = "Keybind direset.";
                    this.rebuildWidgets();
                }
        ).bounds(keyBtnX + keyBtnW + 3, ry, clearBtnW, 20).build());

        ry += 26;

        // Pengaturan khusus masing-masing preset
        switch (selectedPreset) {
            case PRESET_SELL -> {
                this.commandBox = new EditBox(this.font, rightX, ry + 11, rightW, 18, Component.literal("Command"));
                this.commandBox.setMaxLength(128);
                this.commandBox.setValue(cfg.presetAutoSellCommand);
                this.addRenderableWidget(this.commandBox);

                ry += 36;

                this.param1Box = new EditBox(this.font, rightX + 94, ry, 42, 18, Component.literal("Slots"));
                this.param1Box.setMaxLength(2);
                this.param1Box.setValue(String.valueOf(cfg.presetAutoSellFreeSlots));
                this.addRenderableWidget(this.param1Box);

                ry += 24;

                this.param2Box = new EditBox(this.font, rightX + 94, ry, 52, 18, Component.literal("Cooldown"));
                this.param2Box.setMaxLength(4);
                this.param2Box.setValue(String.valueOf(cfg.presetAutoSellCooldownSec));
                this.addRenderableWidget(this.param2Box);
            }
            case PRESET_REPAIR -> {
                this.commandBox = new EditBox(this.font, rightX, ry + 11, rightW, 18, Component.literal("Command"));
                this.commandBox.setMaxLength(128);
                this.commandBox.setValue(cfg.presetAutoRepairCommand);
                this.addRenderableWidget(this.commandBox);

                ry += 36;

                this.param1Box = new EditBox(this.font, rightX + 94, ry, 42, 18, Component.literal("Durability"));
                this.param1Box.setMaxLength(2);
                this.param1Box.setValue(String.valueOf(cfg.presetAutoRepairMinPercent));
                this.addRenderableWidget(this.param1Box);

                ry += 24;

                this.param2Box = new EditBox(this.font, rightX + 94, ry, 52, 18, Component.literal("Cooldown"));
                this.param2Box.setMaxLength(4);
                this.param2Box.setValue(String.valueOf(cfg.presetAutoRepairCooldownSec));
                this.addRenderableWidget(this.param2Box);
            }
            case PRESET_EAT -> {
                boolean isCmdMode = "COMMAND".equals(cfg.presetAutoEatMode);
                this.addRenderableWidget(Button.builder(
                        Component.literal("Mode: " + (isCmdMode ? "Command" : "Food Biasa")),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoEatMode = isCmdMode ? "FOOD" : "COMMAND";
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX, ry, rightW, 20).build());

                ry += 33;

                // 10 tombol ikon Hunger Bar (klik icon 1..10 dari kiri ke kanan)
                int iconSize = 14;
                int iconGap = 2;
                int totalBarW = 10 * iconSize + 9 * iconGap;
                int barStartX = rightX + Math.max(0, (rightW - totalBarW) / 2);

                for (int i = 0; i < 10; i++) {
                    final int idx = i;
                    int hx = barStartX + i * (iconSize + iconGap);
                    this.hungerButtons[i] = Button.builder(
                            Component.empty(),
                            b -> {
                                saveCurrentFields();
                                // Icon ke-1 (idx=0) = 10/10 (20), Icon ke-2 (idx=1) = 9/10 (18), ..., Icon ke-10 (idx=9) = 1/10 (2)
                                cfg.presetAutoEatMinHunger = (10 - idx) * 2;
                                ModConfig.save();
                            }
                    ).bounds(hx, ry, iconSize, iconSize).build();
                    this.addRenderableWidget(this.hungerButtons[i]);
                }

                ry += 30;

                if (isCmdMode) {
                    this.commandBox = new EditBox(this.font, rightX, ry + 10, rightW - 72, 18, Component.literal("Command"));
                    this.commandBox.setMaxLength(128);
                    this.commandBox.setValue(cfg.presetAutoEatCommand);
                    this.addRenderableWidget(this.commandBox);

                    this.param2Box = new EditBox(this.font, rightX + rightW - 66, ry + 10, 48, 18, Component.literal("CD"));
                    this.param2Box.setMaxLength(4);
                    this.param2Box.setValue(String.valueOf(cfg.presetAutoEatCooldownSec));
                    this.addRenderableWidget(this.param2Box);
                }
            }
            case PRESET_HOLD -> {
                boolean isRight = "RIGHT".equals(cfg.presetAutoHoldButton);
                this.addRenderableWidget(Button.builder(
                        Component.literal("Tombol: " + (isRight ? "Right Click" : "Left Click")),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoHoldButton = isRight ? "LEFT" : "RIGHT";
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX, ry, rightW, 20).build());
            }
            case PRESET_CMD -> {
                this.commandBox = new EditBox(this.font, rightX, ry + 11, rightW, 18, Component.literal("Command"));
                this.commandBox.setMaxLength(128);
                this.commandBox.setValue(cfg.presetAutoCmdCommand);
                this.addRenderableWidget(this.commandBox);

                ry += 36;

                this.param1Box = new EditBox(this.font, rightX + 94, ry, 58, 18, Component.literal("Interval"));
                this.param1Box.setMaxLength(5);
                this.param1Box.setValue(String.valueOf(cfg.presetAutoCmdIntervalSec));
                this.addRenderableWidget(this.param1Box);
            }
            case PRESET_TRADE -> {
                int halfR = (rightW - 4) / 2;

                // Mode: Otomatis / Semi-Otomatis
                boolean isSemi = "SEMI".equals(cfg.presetAutoTradeMode);
                String modeLabel = isSemi ? "Semi-Otomatis" : "Mode: Otomatis";
                this.addRenderableWidget(Button.builder(
                        Component.literal(modeLabel),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoTradeMode = isSemi ? "AUTO" : "SEMI";
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX, ry, halfR, 20).build());

                // Auto Close GUI Villager
                this.addRenderableWidget(Button.builder(
                        Component.literal("AutoClose: " + (cfg.presetAutoTradeAutoClose ? "ON" : "OFF")),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoTradeAutoClose = !cfg.presetAutoTradeAutoClose;
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX + halfR + 4, ry, halfR, 20).build());

                ry += 24;

                // Natural Timing terpisah khusus Auto Trade
                this.addRenderableWidget(Button.builder(
                        Component.literal("Trade Natural Timing: " + (cfg.presetAutoTradeNaturalTiming ? "ON" : "OFF")),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoTradeNaturalTiming = !cfg.presetAutoTradeNaturalTiming;
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX, ry, rightW, 20).build());

                ry += 24;

                // Delay (ms) & Jitter (ms) khusus Auto Trade
                this.param1Box = new EditBox(this.font, rightX + 42, ry, 46, 18, Component.literal("Delay ms"));
                this.param1Box.setMaxLength(4);
                this.param1Box.setValue(String.valueOf(cfg.presetAutoTradeDelayMs));
                this.addRenderableWidget(this.param1Box);

                this.param2Box = new EditBox(this.font, rightX + rightW - 58, ry, 42, 18, Component.literal("Jitter ms"));
                this.param2Box.setMaxLength(4);
                this.param2Box.setValue(String.valueOf(cfg.presetAutoTradeJitterMs));
                this.addRenderableWidget(this.param2Box);

                ry += 24;

                // Tombol buka layar pemilihan Villager & Item Trade
                this.addRenderableWidget(Button.builder(
                        Component.literal("Atur Villager & Item (" + cfg.presetAutoTradeRules.size() + ") ›"),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            if (this.minecraft != null) {
                                this.minecraft.setScreen(new AutoTradeConfigScreen(this));
                            }
                        }
                ).bounds(rightX, ry, rightW, 20).build());
            }
            case PRESET_FARM -> {
                int halfR = (rightW - 4) / 2;

                // Baris 1: Siklus (Penuh / Panen / Tanam / Full Money) & Gerak (Fly / Lari / Jalan)
                String cycleLabel = switch (cfg.presetAutoFarmCycleMode) {
                    case "HARVEST" -> "Siklus: Panen";
                    case "PLANT" -> "Siklus: Tanam";
                    case "FULL_MONEY" -> "Siklus: Full Money";
                    default -> "Siklus: Penuh";
                };
                this.addRenderableWidget(Button.builder(
                        Component.literal(cycleLabel),
                        b -> {
                            saveCurrentFields();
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
                ).bounds(rightX, ry, halfR, 20).build());

                String moveLabel = switch (cfg.presetAutoFarmMoveMode) {
                    case "WALK" -> "Gerak: Jalan";
                    case "SPRINT" -> "Gerak: Lari";
                    default -> "Gerak: Fly";
                };
                this.addRenderableWidget(Button.builder(
                        Component.literal(moveLabel),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoFarmMoveMode = switch (cfg.presetAutoFarmMoveMode) {
                                case "FLY" -> "SPRINT";
                                case "SPRINT" -> "WALK";
                                default -> "FLY";
                            };
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX + halfR + 4, ry, halfR, 20).build());

                ry += 24;

                // Baris 2: Tipe Klik (Hold / Tap) & Setup Gold Ingot (ON/OFF)
                boolean isTap = "TAP".equals(cfg.presetAutoFarmClickType);
                this.addRenderableWidget(Button.builder(
                        Component.literal("Klik: " + (isTap ? "Tap" : "Hold")),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoFarmClickType = isTap ? "HOLD" : "TAP";
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX, ry, halfR, 20).build());

                this.addRenderableWidget(Button.builder(
                        Component.literal("Setup Gold: " + (cfg.presetAutoFarmSetupIngot ? "ON" : "OFF")),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            cfg.presetAutoFarmSetupIngot = !cfg.presetAutoFarmSetupIngot;
                            ModConfig.save();
                            AutoFarmManager.getInstance().onSetupIngotToggled(cfg.presetAutoFarmSetupIngot);
                            feedbackText = cfg.presetAutoFarmSetupIngot
                                    ? "Gold Ingot/Nugget: Shift+Kiri=P1, Kanan=P2"
                                    : "Mode Setup Gold OFF.";
                            this.rebuildWidgets();
                        }
                ).bounds(rightX + halfR + 4, ry, halfR, 20).build());

                ry += 24;

                // Baris 3: Buka Sub-Screen Setup & Kalibrasi
                this.addRenderableWidget(Button.builder(
                        Component.literal("Atur & Kalibrasi Area/Gerak ›"),
                        b -> {
                            saveCurrentFields();
                            listeningForKeybind = false;
                            if (this.minecraft != null) {
                                this.minecraft.setScreen(new AutoFarmConfigScreen(this));
                            }
                        }
                ).bounds(rightX, ry, rightW, 20).build());
            }
        }

        // Tombol Save di kanan bawah
        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveCurrentFields();
                    listeningForKeybind = false;
                    feedbackText = "Pengaturan preset tersimpan!";
                }
        ).bounds(rightX, bottomY, rightW, 20).build());
    }

    @Override
    public void tick() {
        super.tick();
        syncCurrentFieldsToMemory();
    }

    private void syncCurrentFieldsToMemory() {
        ModConfig cfg = ModConfig.get();
        switch (selectedPreset) {
            case PRESET_SELL -> {
                if (commandBox != null && !commandBox.getValue().isBlank()) {
                    cfg.presetAutoSellCommand = commandBox.getValue().trim();
                }
                if (param1Box != null) {
                    cfg.presetAutoSellFreeSlots = parseIntSafe(param1Box.getValue(), cfg.presetAutoSellFreeSlots);
                }
                if (param2Box != null) {
                    cfg.presetAutoSellCooldownSec = parseIntSafe(param2Box.getValue(), cfg.presetAutoSellCooldownSec);
                }
            }
            case PRESET_REPAIR -> {
                if (commandBox != null && !commandBox.getValue().isBlank()) {
                    cfg.presetAutoRepairCommand = commandBox.getValue().trim();
                }
                if (param1Box != null) {
                    cfg.presetAutoRepairMinPercent = parseIntSafe(param1Box.getValue(), cfg.presetAutoRepairMinPercent);
                }
                if (param2Box != null) {
                    cfg.presetAutoRepairCooldownSec = parseIntSafe(param2Box.getValue(), cfg.presetAutoRepairCooldownSec);
                }
            }
            case PRESET_EAT -> {
                if ("COMMAND".equals(cfg.presetAutoEatMode)) {
                    if (commandBox != null && !commandBox.getValue().isBlank()) {
                        cfg.presetAutoEatCommand = commandBox.getValue().trim();
                    }
                    if (param2Box != null) {
                        cfg.presetAutoEatCooldownSec = parseIntSafe(param2Box.getValue(), cfg.presetAutoEatCooldownSec);
                    }
                }
            }
            case PRESET_CMD -> {
                if (commandBox != null && !commandBox.getValue().isBlank()) {
                    cfg.presetAutoCmdCommand = commandBox.getValue().trim();
                }
                if (param1Box != null) {
                    cfg.presetAutoCmdIntervalSec = parseIntSafe(param1Box.getValue(), cfg.presetAutoCmdIntervalSec);
                }
            }
            case PRESET_TRADE -> {
                if (param1Box != null) {
                    cfg.presetAutoTradeDelayMs = parseIntSafe(param1Box.getValue(), cfg.presetAutoTradeDelayMs);
                }
                if (param2Box != null) {
                    cfg.presetAutoTradeJitterMs = parseIntSafe(param2Box.getValue(), cfg.presetAutoTradeJitterMs);
                }
            }

        }
        cfg.sanitize();
    }

    private void saveCurrentFields() {
        syncCurrentFieldsToMemory();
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

    private boolean isPresetEnabled(ModConfig cfg, int idx) {
        return switch (idx) {
            case PRESET_SELL -> cfg.presetAutoSellEnabled;
            case PRESET_REPAIR -> cfg.presetAutoRepairEnabled;
            case PRESET_EAT -> cfg.presetAutoEatEnabled;
            case PRESET_HOLD -> cfg.presetAutoHoldEnabled;
            case PRESET_CMD -> cfg.presetAutoCmdEnabled;
            case PRESET_TRADE -> cfg.presetAutoTradeEnabled;
            case PRESET_FARM -> cfg.presetAutoFarmEnabled;
            default -> false;
        };
    }

    private boolean isSelectedEnabled(ModConfig cfg) {
        return isPresetEnabled(cfg, selectedPreset);
    }

    private void setSelectedEnabled(ModConfig cfg, boolean val) {
        switch (selectedPreset) {
            case PRESET_SELL -> cfg.presetAutoSellEnabled = val;
            case PRESET_REPAIR -> cfg.presetAutoRepairEnabled = val;
            case PRESET_EAT -> cfg.presetAutoEatEnabled = val;
            case PRESET_HOLD -> cfg.presetAutoHoldEnabled = val;
            case PRESET_CMD -> cfg.presetAutoCmdEnabled = val;
            case PRESET_TRADE -> cfg.presetAutoTradeEnabled = val;
            case PRESET_FARM -> cfg.presetAutoFarmEnabled = val;
        }
    }

    private int getSelectedKey(ModConfig cfg) {
        return switch (selectedPreset) {
            case PRESET_SELL -> cfg.presetAutoSellKey;
            case PRESET_REPAIR -> cfg.presetAutoRepairKey;
            case PRESET_EAT -> cfg.presetAutoEatKey;
            case PRESET_HOLD -> cfg.presetAutoHoldKey;
            case PRESET_CMD -> cfg.presetAutoCmdKey;
            case PRESET_TRADE -> cfg.presetAutoTradeKey;
            case PRESET_FARM -> cfg.presetAutoFarmKey;
            default -> -1;
        };
    }

    private int getSelectedMods(ModConfig cfg) {
        return switch (selectedPreset) {
            case PRESET_SELL -> cfg.presetAutoSellMods;
            case PRESET_REPAIR -> cfg.presetAutoRepairMods;
            case PRESET_EAT -> cfg.presetAutoEatMods;
            case PRESET_HOLD -> cfg.presetAutoHoldMods;
            case PRESET_CMD -> cfg.presetAutoCmdMods;
            case PRESET_TRADE -> cfg.presetAutoTradeMods;
            case PRESET_FARM -> cfg.presetAutoFarmMods;
            default -> 0;
        };
    }

    private void setSelectedKeybind(int key, int mods) {
        ModConfig cfg = ModConfig.get();
        switch (selectedPreset) {
            case PRESET_SELL -> {
                cfg.presetAutoSellKey = key;
                cfg.presetAutoSellMods = mods;
            }
            case PRESET_REPAIR -> {
                cfg.presetAutoRepairKey = key;
                cfg.presetAutoRepairMods = mods;
            }
            case PRESET_EAT -> {
                cfg.presetAutoEatKey = key;
                cfg.presetAutoEatMods = mods;
            }
            case PRESET_HOLD -> {
                cfg.presetAutoHoldKey = key;
                cfg.presetAutoHoldMods = mods;
            }
            case PRESET_CMD -> {
                cfg.presetAutoCmdKey = key;
                cfg.presetAutoCmdMods = mods;
            }
            case PRESET_TRADE -> {
                cfg.presetAutoTradeKey = key;
                cfg.presetAutoTradeMods = mods;
            }
            case PRESET_FARM -> {
                cfg.presetAutoFarmKey = key;
                cfg.presetAutoFarmMods = mods;
            }
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        ModConfig cfg = ModConfig.get();

        int leftX = panelLeft + 10;
        int leftW = 148;
        int dividerX = leftX + leftW + 7;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(dividerX, panelTop + 22, dividerX + 1, panelTop + panelHeight - 6, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        // Titik indikator hijau (ON) / merah (OFF) di setiap tombol preset di kolom kiri
        for (int i = 0; i < 7; i++) {
            Button btn = presetButtons[i];
            if (btn != null) {
                int dotColor = isPresetEnabled(cfg, i) ? 0xFF44FF66 : 0xFFFF4444;
                int dotX = btn.getX() + btn.getWidth() - 12;
                int dotY = btn.getY() + 6;
                graphics.fill(dotX - 1, dotY - 1, dotX + 7, dotY + 7, 0xCC0D1018);
                graphics.fill(dotX, dotY, dotX + 6, dotY + 6, dotColor);
            }
        }

        // Label checkbox Preset HUD di kiri bawah
        graphics.text(this.font, Component.literal("Preset HUD"), presetHudBoxX + 20, presetHudBoxY + 4, 0xFFDDDDDD);

        // Label Keybind di kolom kanan
        int ry = panelTop + 50;
        graphics.text(this.font, Component.literal("Keybind:"), rightX, ry + 6, 0xFFDDDDDD);

        // Label pengaturan per preset
        int cfgY = panelTop + 76;
        switch (selectedPreset) {
            case PRESET_SELL -> {
                graphics.text(this.font, Component.literal("Command:"), rightX, cfgY, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("Sisa Slot <= :"), rightX, cfgY + 41, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("slot"), rightX + 140, cfgY + 41, 0xFFBBBBBB);
                graphics.text(this.font, Component.literal("Cooldown:"), rightX, cfgY + 65, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("s"), rightX + 150, cfgY + 65, 0xFFBBBBBB);
            }
            case PRESET_REPAIR -> {
                graphics.text(this.font, Component.literal("Command:"), rightX, cfgY, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("Durability <= :"), rightX, cfgY + 41, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("%"), rightX + 140, cfgY + 41, 0xFFBBBBBB);
                graphics.text(this.font, Component.literal("Cooldown:"), rightX, cfgY + 65, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("s"), rightX + 150, cfgY + 65, 0xFFBBBBBB);
            }
            case PRESET_EAT -> {
                int fullIcons = Math.max(1, Math.min(10, (cfg.presetAutoEatMinHunger + 1) / 2));
                int selectedIdx = 10 - fullIcons; // 0 = 10/10 (selalu), 1 = 9/10, ..., 9 = 1/10

                String triggerText = (selectedIdx == 0)
                        ? "Trigger: Selalu (10/10 penuh)"
                        : "Trigger: saat kenyang <= " + fullIcons + "/10";
                graphics.text(this.font, Component.literal(triggerText), rightX, cfgY + 23, 0xFF99EEFF);

                // Gambar 10 ikon Hunger Bar (kosong dari kiri ke kanan sampai selectedIdx - 1)
                for (int i = 0; i < 10; i++) {
                    Button hb = hungerButtons[i];
                    if (hb != null) {
                        boolean isFull = (i >= selectedIdx);
                        boolean isSelected = (i == selectedIdx);
                        GuiIconHelper.drawHungerDrumstick(graphics, hb.getX(), hb.getY(), isFull, isSelected);
                    }
                }

                if ("COMMAND".equals(cfg.presetAutoEatMode)) {
                    graphics.text(this.font, Component.literal("Command:"), rightX, cfgY + 63, 0xFFDDDDDD);
                    graphics.text(this.font, Component.literal("CD:"), rightX + rightW - 66, cfgY + 63, 0xFFDDDDDD);
                    graphics.text(this.font, Component.literal("s"), rightX + rightW - 14, cfgY + 77, 0xFFBBBBBB);
                } else {
                    graphics.text(this.font, Component.literal("Klik ikon lapar di atas untuk atur trigger."), rightX, cfgY + 66, 0xFF99AABB);
                    graphics.text(this.font, Component.literal("Otomatis makan dari hotbar & balik slot."), rightX, cfgY + 78, 0xFF99AABB);
                }
            }
            case PRESET_HOLD -> {
                graphics.text(this.font, Component.literal("Menahan klik otomatis saat in-game."), rightX, cfgY + 30, 0xFF99AABB);
                graphics.text(this.font, Component.literal("Otomatis jeda saat buka menu / makan."), rightX, cfgY + 42, 0xFF99AABB);
            }
            case PRESET_CMD -> {
                graphics.text(this.font, Component.literal("Command:"), rightX, cfgY, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("Interval:"), rightX, cfgY + 41, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("s"), rightX + 156, cfgY + 41, 0xFFBBBBBB);
            }
            case PRESET_TRADE -> {
                int delayY = cfgY + 53;
                graphics.text(this.font, Component.literal("Delay:"), rightX, delayY, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("ms"), rightX + 91, delayY, 0xFFBBBBBB);
                graphics.text(this.font, Component.literal("Jitter:"), rightX + rightW - 96, delayY, 0xFFDDDDDD);
                graphics.text(this.font, Component.literal("ms"), rightX + rightW - 13, delayY, 0xFFBBBBBB);
            }
            case PRESET_FARM -> {
                String areaLine;
                int areaColor;
                if (cfg.hasAutoFarmArea()) {
                    int wX = cfg.getAutoFarmWidthX();
                    int lZ = cfg.getAutoFarmLengthZ();
                    int sec = AutoFarmManager.estimateSectorCount(cfg, AutoFarmManager.countCurrentUsableSlots(this.minecraft));
                    String stepTag = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                            ? (cfg.presetAutoFarmFullMoneyHarvestStep + "/" + cfg.presetAutoFarmPlantStep + " ($)")
                            : (cfg.presetAutoFarmHarvestStep + "/" + cfg.presetAutoFarmPlantStep);
                    areaLine = "Area: " + wX + "×" + lZ + " (~" + sec + " sek) | Step " + stepTag;
                    areaColor = 0xFF55FF77;
                } else {
                    areaLine = "Area: Belum diset (Setup Gold ON -> Shift+Klik)";
                    areaColor = 0xFFFFAA55;
                }
                String calLine = cfg.presetAutoFarmMotionCalibrated
                        ? "Kalibrasi Gerak: OK (Start bebas 4 sudut)"
                        : "Kalibrasi Gerak: Belum (buka Atur & Kalibrasi)";
                graphics.text(this.font, Component.literal(areaLine), rightX, cfgY + 76, areaColor);
                graphics.text(this.font, Component.literal(calLine), rightX, cfgY + 90, 0xFF99AABB);
                String farmFooter = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                        ? "Full Money: Auto Pick Fort VII + Hoe Planter + ClearLag AI."
                        : "All Crops + Smart Sell + Bel 1s saat selesai.";
                graphics.text(this.font, Component.literal(farmFooter), rightX, cfgY + 104,
                        "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode) ? 0xFFFFDD66 : 0xFF8899AA);
            }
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
        saveCurrentFields();
        listeningForKeybind = false;
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
