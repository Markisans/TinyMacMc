package com.tinymacgz.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class ModConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static ModConfig INSTANCE = new ModConfig();

    public boolean infiniteLoop = false;
    public int loopCount = 1;
    public int loopDelayMs = 1000;
    public double playbackSpeed = 1.0;

    public boolean humanize = true;
    public int timingJitterMs = 25;
    public int pixelJitterPx = 2;

    public boolean recordMouseMove = true;
    public boolean recordKeyboard = true;
    public boolean showHud = true;

    public String lastMacroName = "macro_1";

    // Pengaturan Auto-Login Dialog Server
    public boolean autoLoginEnabled = false;
    public String autoLoginPassword = "";
    public int autoLoginDelayMs = 600;

    // ====================== PRESET MACRO CONFIG ======================
    public boolean presetShowHud = true;

    // 1. Auto Sell Inventory
    public boolean presetAutoSellEnabled = false;
    public String presetAutoSellCommand = "/sellall inventory";
    public int presetAutoSellFreeSlots = 2;
    public int presetAutoSellCooldownSec = 5;
    public int presetAutoSellKey = -1;
    public int presetAutoSellMods = 0;

    // 2. Auto Repair / Fix
    public boolean presetAutoRepairEnabled = false;
    public String presetAutoRepairCommand = "/fix";
    public int presetAutoRepairMinPercent = 15;
    public int presetAutoRepairCooldownSec = 10;
    public int presetAutoRepairKey = -1;
    public int presetAutoRepairMods = 0;

    // 3. Auto Eat (mode: "FOOD" atau "COMMAND", minHunger 2..20 genap sesuai 10 ikon hunger bar)
    public boolean presetAutoEatEnabled = false;
    public String presetAutoEatMode = "FOOD";
    public int presetAutoEatMinHunger = 14;
    public String presetAutoEatCommand = "/feed";
    public int presetAutoEatCooldownSec = 5;
    public int presetAutoEatKey = -1;
    public int presetAutoEatMods = 0;

    // 4. Auto Hold Click (button: "LEFT" atau "RIGHT")
    public boolean presetAutoHoldEnabled = false;
    public String presetAutoHoldButton = "LEFT";
    public int presetAutoHoldKey = -1;
    public int presetAutoHoldMods = 0;

    // 5. Auto Command Berkala
    public boolean presetAutoCmdEnabled = false;
    public String presetAutoCmdCommand = "/condense";
    public int presetAutoCmdIntervalSec = 60;
    public int presetAutoCmdKey = -1;
    public int presetAutoCmdMods = 0;

    // 6. Auto Trade Villager Vanilla
    public boolean presetAutoTradeEnabled = false;
    // Mode: "AUTO" (Otomatis) atau "SEMI" (Semi-Otomatis)
    public String presetAutoTradeMode = "AUTO";
    // false = Single Profesi, true = Multi Profesi
    public boolean presetAutoTradeMultiProf = true;
    public String presetAutoTradeSingleProf = "fletcher";
    public boolean presetAutoTradeAutoClose = true;
    // Natural Timing terpisah khusus Auto Trade
    public boolean presetAutoTradeNaturalTiming = true;
    public int presetAutoTradeDelayMs = 120;
    public int presetAutoTradeJitterMs = 45;
    public List<String> presetAutoTradeRules = new ArrayList<>();
    public int presetAutoTradeKey = -1;
    public int presetAutoTradeMods = 0;

    public static ModConfig get() {
        return INSTANCE;
    }

    public static Path getConfigDir() {
        return FabricLoader.getInstance().getConfigDir().resolve("tinymacgz");
    }

    public static Path getMacrosDir() {
        return getConfigDir().resolve("macros");
    }

    private static Path getConfigFile() {
        return getConfigDir().resolve("settings.json");
    }

    public static void load() {
        try {
            Files.createDirectories(getMacrosDir());
            Path file = getConfigFile();
            if (Files.exists(file)) {
                String json = Files.readString(file);
                ModConfig loaded = GSON.fromJson(json, ModConfig.class);
                if (loaded != null) {
                    INSTANCE = loaded;
                    INSTANCE.sanitize();
                }
            } else {
                save();
            }
        } catch (IOException ignored) {
        }
    }

    public static void save() {
        try {
            INSTANCE.sanitize();
            Files.createDirectories(getMacrosDir());
            Files.writeString(getConfigFile(), GSON.toJson(INSTANCE));
        } catch (IOException ignored) {
        }
    }

    public void sanitize() {
        if (loopCount < 1) loopCount = 1;
        if (loopDelayMs < 0) loopDelayMs = 0;
        if (playbackSpeed < 0.1) playbackSpeed = 0.1;
        if (playbackSpeed > 5.0) playbackSpeed = 5.0;
        if (timingJitterMs < 0) timingJitterMs = 0;
        if (timingJitterMs > 500) timingJitterMs = 500;
        if (pixelJitterPx < 0) pixelJitterPx = 0;
        if (pixelJitterPx > 6) pixelJitterPx = 6;
        if (lastMacroName == null || lastMacroName.isBlank()) lastMacroName = "macro_1";
        if (autoLoginPassword == null) autoLoginPassword = "";
        if (autoLoginDelayMs < 100) autoLoginDelayMs = 100;
        if (autoLoginDelayMs > 10000) autoLoginDelayMs = 10000;

        if (presetAutoSellCommand == null || presetAutoSellCommand.isBlank()) presetAutoSellCommand = "/sellall inventory";
        if (presetAutoSellFreeSlots < 0) presetAutoSellFreeSlots = 0;
        if (presetAutoSellFreeSlots > 35) presetAutoSellFreeSlots = 35;
        if (presetAutoSellCooldownSec < 1) presetAutoSellCooldownSec = 1;
        if (presetAutoSellCooldownSec > 3600) presetAutoSellCooldownSec = 3600;
        if (presetAutoSellKey == 0) presetAutoSellKey = -1;

        if (presetAutoRepairCommand == null || presetAutoRepairCommand.isBlank()) presetAutoRepairCommand = "/fix";
        if (presetAutoRepairMinPercent < 1) presetAutoRepairMinPercent = 1;
        if (presetAutoRepairMinPercent > 99) presetAutoRepairMinPercent = 99;
        if (presetAutoRepairCooldownSec < 1) presetAutoRepairCooldownSec = 1;
        if (presetAutoRepairCooldownSec > 3600) presetAutoRepairCooldownSec = 3600;
        if (presetAutoRepairKey == 0) presetAutoRepairKey = -1;

        if (presetAutoEatMode == null || (!presetAutoEatMode.equals("FOOD") && !presetAutoEatMode.equals("COMMAND"))) {
            presetAutoEatMode = "FOOD";
        }
        if (presetAutoEatMinHunger < 2) presetAutoEatMinHunger = 2;
        if (presetAutoEatMinHunger > 20) presetAutoEatMinHunger = 20;
        if (presetAutoEatCommand == null || presetAutoEatCommand.isBlank()) presetAutoEatCommand = "/feed";
        if (presetAutoEatCooldownSec < 1) presetAutoEatCooldownSec = 1;
        if (presetAutoEatCooldownSec > 3600) presetAutoEatCooldownSec = 3600;
        if (presetAutoEatKey == 0) presetAutoEatKey = -1;

        if (presetAutoHoldButton == null || (!presetAutoHoldButton.equals("LEFT") && !presetAutoHoldButton.equals("RIGHT"))) {
            presetAutoHoldButton = "LEFT";
        }
        if (presetAutoHoldKey == 0) presetAutoHoldKey = -1;

        if (presetAutoCmdCommand == null || presetAutoCmdCommand.isBlank()) presetAutoCmdCommand = "/condense";
        if (presetAutoCmdIntervalSec < 1) presetAutoCmdIntervalSec = 1;
        if (presetAutoCmdIntervalSec > 86400) presetAutoCmdIntervalSec = 86400;
        if (presetAutoCmdKey == 0) presetAutoCmdKey = -1;

        if ("QUICK".equals(presetAutoTradeMode)) {
            presetAutoTradeMode = "SEMI";
        } else if (!"AUTO".equals(presetAutoTradeMode) && !"SEMI".equals(presetAutoTradeMode)) {
            presetAutoTradeMode = "AUTO";
        }
        if (presetAutoTradeSingleProf == null || presetAutoTradeSingleProf.isBlank()) {
            presetAutoTradeSingleProf = "fletcher";
        }
        if (presetAutoTradeDelayMs < 20) presetAutoTradeDelayMs = 20;
        if (presetAutoTradeDelayMs > 3000) presetAutoTradeDelayMs = 3000;
        if (presetAutoTradeJitterMs < 0) presetAutoTradeJitterMs = 0;
        if (presetAutoTradeJitterMs > 1000) presetAutoTradeJitterMs = 1000;
        if (presetAutoTradeRules == null) {
            presetAutoTradeRules = new ArrayList<>();
        }
        if (presetAutoTradeKey == 0) presetAutoTradeKey = -1;
    }

    public boolean hasAnyPresetEnabled() {
        return presetAutoSellEnabled
                || presetAutoRepairEnabled
                || presetAutoEatEnabled
                || presetAutoHoldEnabled
                || presetAutoCmdEnabled
                || presetAutoTradeEnabled;
    }
}
