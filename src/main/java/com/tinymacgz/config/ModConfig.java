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
    // CHANGED: Dual mode for Auto Trade ("MANUAL" = buka villager sendiri, mod auto-trade; "AUTO" = otonom multi-lantai trading hall)
    public String presetAutoTradeMode = "MANUAL";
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

    // 7. Auto Farm v1.6.0 (Kalibrasi 4 Sudut Gold Ingot, Per-Sektor All Crops, Smart Sell + Sisa Bibit)
    public boolean presetAutoFarmEnabled = false;
    // Siklus: "FULL" (Panen+Jual+Tanam), "HARVEST" (Panen Saja), "PLANT" (Tanam Saja)
    public String presetAutoFarmCycleMode = "FULL";
    // Mode gerak: "FLY", "SPRINT", "WALK"
    public String presetAutoFarmMoveMode = "FLY";
    // Tipe klik: "HOLD" atau "TAP"
    public String presetAutoFarmClickType = "HOLD";
    // Mode Setup Gold Ingot (hanya aktif saat kalibrasi)
    public boolean presetAutoFarmSetupIngot = false;

    // Koordinat area kalibrasi P1 & P2 (X/Z saja; Y dinamis mengikuti tiap lantai)
    public boolean presetAutoFarmHasP1 = false;
    public int presetAutoFarmP1X = 0;
    public int presetAutoFarmP1Z = 0;
    public boolean presetAutoFarmHasP2 = false;
    public int presetAutoFarmP2X = 0;
    public int presetAutoFarmP2Z = 0;

    // Hasil kalibrasi kecepatan (blok/detik) & margin pengereman (blok)
    public boolean presetAutoFarmMotionCalibrated = false;
    public double presetAutoFarmWalkSpeed = 4.3;
    public double presetAutoFarmWalkStopMargin = 0.14;
    public double presetAutoFarmSprintSpeed = 7.2;
    public double presetAutoFarmSprintStopMargin = 0.28;
    public double presetAutoFarmFlySpeed = 21.6;
    public double presetAutoFarmFlyStopMargin = 0.85;

    // Parameter panen, tanam, smart sell & timing
    public int presetAutoFarmConfigRev = 0;
    public int presetAutoFarmHarvestStep = 3;
    public int presetAutoFarmFullMoneyHarvestStep = 1;
    public int presetAutoFarmPlantStep = 5;
    // Override jenis tanaman: "AUTO", "CARROT", "POTATO", "WHEAT", "BEETROOT", "NETHER_WART"
    public String presetAutoFarmCropOverride = "AUTO";
    // Ketinggian terbang optimal otomatis (+0.42 blok di atas farmland, aman di dalam reach 4.5 blok & bawah plafon)
    public boolean presetAutoFarmOptimalFlyHeight = true;
    // CHANGED: Global ON/OFF toggle for dynamic Auto Multi-Floor detection & transition across all farm cycle modes
    public boolean presetAutoFarmMultiFloor = false;
    // CHANGED: 24/7 Smart Auto-Loop (bottom-up regrow wait; user-editable 40..100%, e.g. 98%)
    public boolean presetAutoFarmAutoLoop = false;
    public int presetAutoFarmLoopMinMaturePct = 98;
    // CHANGED: Optional backup home command for 24/7 Watchdog if /back fails after teleport/restart
    public String presetAutoFarmBackupHome = "";
    // CHANGED: Anti-Stuck Obstacle Recovery (detour first; break non-excluded block only as last resort)
    public boolean presetAutoFarmAllowBreakObstacle = true;
    public String presetAutoFarmBreakExcludeBlocks = "glass,stained_glass,glass_pane,froglight,sea_lantern,glowstone,shroomlight,lantern,farmland,soul_sand,water,slab,stair,trapdoor,door,fence,gate,wall,chest,barrel,shulker_box,spawner,sign,bedrock,obsidian,beacon,hopper,piston,dispenser,dropper";
    // CHANGED: Multi-Farm profiles list (auto-detected by player dimension + X/Z position)
    public List<FarmProfile> presetAutoFarmProfiles = new ArrayList<>();

    public static class FarmProfile {
        public String name = "Ladang 1";
        public String dimensionKey = "";
        public int p1X = 0;
        public int p1Z = 0;
        public int p2X = 0;
        public int p2Z = 0;
        public String cropOverride = "AUTO";

        public FarmProfile() {
        }

        public FarmProfile(String name, String dimensionKey, int p1X, int p1Z, int p2X, int p2Z, String cropOverride) {
            this.name = name;
            this.dimensionKey = dimensionKey == null ? "" : dimensionKey;
            this.p1X = p1X;
            this.p1Z = p1Z;
            this.p2X = p2X;
            this.p2Z = p2Z;
            this.cropOverride = (cropOverride == null || cropOverride.isBlank()) ? "AUTO" : cropOverride;
        }

        public int minX() { return Math.min(p1X, p2X); }
        public int maxX() { return Math.max(p1X, p2X); }
        public int minZ() { return Math.min(p1Z, p2Z); }
        public int maxZ() { return Math.max(p1Z, p2Z); }
        public int widthX() { return maxX() - minX() + 1; }
        public int lengthZ() { return maxZ() - minZ() + 1; }
    }

    // CHANGED: 7. Auto Gacha Villager v2 (With/Without Telepathy + Vanilla Max Level + AdvancedEnchantments)
    public boolean presetAutoGachaEnabled = false;
    public String presetAutoGachaProfession = "librarian";
    public String presetAutoGachaTelepathyMode = "WITHOUT_TELEPATHY"; // WITH_TELEPATHY or WITHOUT_TELEPATHY
    public List<String> presetAutoGachaTargetRules = new ArrayList<>(List.of("librarian:mending@1"));
    public String presetAutoGachaCustomTargets = "";
    public int presetAutoGachaMaxEmerald = 0;
    public boolean presetAutoGachaAutoLock = true;
    public int presetAutoGachaDelayMs = 250;
    public boolean presetAutoGachaDebugLog = true;
    public int presetAutoGachaKey = -1;
    public int presetAutoGachaMods = 0;

    // CHANGED: 8. Multiplayer AFK Guard (Global Background Sentinel)
    public boolean afkGuardEnabled = false;
    public boolean afkGuardTriggerPlayer = true;
    public boolean afkGuardTriggerStaff = true;
    public boolean afkGuardTriggerAdminAnomaly = true;
    public boolean afkGuardTriggerSuspiciousOther = true;
    public String afkGuardAction = "CLEAN_AND_SECURE"; // CLEAN_AND_SECURE, SAFE_AFK_SPOT, HOVER_IDLE, DISCONNECT
    public boolean afkGuardIgnoreWhitelistEnabled = true;
    public String afkGuardIgnoredPlayers = "cingkuuuu";
    public String afkGuardExtraStaffNames = "";
    public String afkGuardSafeHome = "";
    public boolean afkGuardSafeHasPos = false;
    public double afkGuardSafeX = 0.0;
    public double afkGuardSafeY = 64.0;
    public double afkGuardSafeZ = 0.0;
    public float afkGuardSafeYaw = 0.0F;
    public float afkGuardSafePitch = 0.0F;
    public String afkGuardSafeDim = "";
    public String afkGuardSafeMacroName = "";
    public int afkGuardAutoResumeSec = 0; // 0 = manual resume
    public boolean afkGuardDebugLog = true;

    public int presetAutoFarmPitch = 74;
    public int presetAutoFarmSafeEmptySlots = 5;
    public int presetAutoFarmTurnDelayMs = 135;
    public String presetAutoFarmSellCommand = "/sellall inventory";
    public int presetAutoFarmKey = -1;
    public int presetAutoFarmMods = 0;

    // ==================== BJ MODE (SINGLE-DECK EV SOLVER & RISK MANAGEMENT) ====================
    // Mode taruhan: "FLAT", "MARTINGALE", "PAROLI"
    public String bjBetMode = "FLAT";
    public long bjBaseBet = 100L;
    public long bjMaxBet = 10000L;
    public long bjStopWin = 0L;
    public long bjStopLoss = 0L;
    // Trailing Stop Win: kunci profit otomatis jika profit pernah >= bjTrailingStart lalu turun >= bjTrailingDrop
    public long bjTrailingStart = 0L;
    public long bjTrailingDrop = 0L;
    public long bjMinBalance = 0L;
    public int bjMaxRounds = 0;
    public int bjClickDelayMinMs = 350;
    public int bjClickDelayMaxMs = 800;
    public int bjRoundDelayMinMs = 800;
    public int bjRoundDelayMaxMs = 1400;
    // Aturan dealer Soft 17: "AUTO", "S17", "H17"
    public String bjDealerRule = "AUTO";
    // Model dek server: "AUTO" (belajar otomatis per server), "INFINITE", atau "SINGLE"
    public String bjDeckModel = "AUTO";
    // Aturan dealer peek Natural BJ: "AUTO", "PEEK", "NO_PEEK"
    public String bjDealerPeekRule = "AUTO";
    // Pembelajaran Bayesian per-server otomatis di latar belakang (default ON)
    public boolean bjAdaptiveLearning = true;
    // Server pertama yang mengimpor log lama (tanpa tag server=) agar tidak mencampur profil server lain
    public String bjLegacyLogClaimedBy = "";
    public boolean bjShowOverlayWhenManual = true;
    // CHANGED: Auto-Loop Blackjack sessions after Stop Win is reached
    public boolean bjAutoLoop = false;
    public int bjLoopDelaySec = 5;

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
                    int revBefore = loaded.presetAutoFarmConfigRev;
                    INSTANCE = loaded;
                    INSTANCE.sanitize();
                    if (revBefore < INSTANCE.presetAutoFarmConfigRev) {
                        save();
                    }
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

        if ("QUICK".equals(presetAutoTradeMode) || "SEMI".equals(presetAutoTradeMode)) {
            presetAutoTradeMode = "MANUAL";
        } else if (!"AUTO".equals(presetAutoTradeMode) && !"MANUAL".equals(presetAutoTradeMode)) {
            presetAutoTradeMode = "MANUAL";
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

        if (!"FULL".equals(presetAutoFarmCycleMode)
                && !"HARVEST".equals(presetAutoFarmCycleMode)
                && !"PLANT".equals(presetAutoFarmCycleMode)
                && !"FULL_MONEY".equals(presetAutoFarmCycleMode)) {
            presetAutoFarmCycleMode = "FULL";
        }
        if (!"FLY".equals(presetAutoFarmMoveMode)
                && !"SPRINT".equals(presetAutoFarmMoveMode)
                && !"WALK".equals(presetAutoFarmMoveMode)) {
            presetAutoFarmMoveMode = "FLY";
        }
        if (!"HOLD".equals(presetAutoFarmClickType) && !"TAP".equals(presetAutoFarmClickType)) {
            presetAutoFarmClickType = "HOLD";
        }
        // Migrasi otomatis 1x dari versi lama (v1.6.0-v1.6.7):
        // Harvest IX di server terbukti 3x3 & pitch optimal 72° agar tidak skip tepi kiri/ujung
        if (presetAutoFarmConfigRev < 2) {
            if (presetAutoFarmHarvestStep == 5) presetAutoFarmHarvestStep = 3;
            if (presetAutoFarmPitch == 64) presetAutoFarmPitch = 72;
            if (presetAutoFarmFlySpeed <= 11.5) presetAutoFarmFlySpeed = 21.6;
            presetAutoFarmConfigRev = 2;
        }
        presetAutoFarmHarvestStep = normalizeOddStep(presetAutoFarmHarvestStep);
        presetAutoFarmFullMoneyHarvestStep = normalizeOddStep(presetAutoFarmFullMoneyHarvestStep);
        presetAutoFarmPlantStep = normalizeOddStep(presetAutoFarmPlantStep);
        if (!"AUTO".equals(presetAutoFarmCropOverride)
                && !"CARROT".equals(presetAutoFarmCropOverride)
                && !"POTATO".equals(presetAutoFarmCropOverride)
                && !"WHEAT".equals(presetAutoFarmCropOverride)
                && !"BEETROOT".equals(presetAutoFarmCropOverride)
                && !"NETHER_WART".equals(presetAutoFarmCropOverride)) {
            presetAutoFarmCropOverride = "AUTO";
        }
        if (presetAutoFarmPitch < 25) presetAutoFarmPitch = 25;
        if (presetAutoFarmPitch > 88) presetAutoFarmPitch = 88;
        if (presetAutoFarmSafeEmptySlots < 1) presetAutoFarmSafeEmptySlots = 1;
        if (presetAutoFarmSafeEmptySlots > 20) presetAutoFarmSafeEmptySlots = 20;
        if (presetAutoFarmTurnDelayMs < 50) presetAutoFarmTurnDelayMs = 50;
        if (presetAutoFarmTurnDelayMs > 2000) presetAutoFarmTurnDelayMs = 2000;
        if (presetAutoFarmSellCommand == null || presetAutoFarmSellCommand.isBlank()) {
            presetAutoFarmSellCommand = "/sellall inventory";
        }
        if (presetAutoFarmWalkSpeed < 1.0 || presetAutoFarmWalkSpeed > 30.0) presetAutoFarmWalkSpeed = 4.3;
        if (presetAutoFarmWalkStopMargin < 0.05 || presetAutoFarmWalkStopMargin > 2.5) presetAutoFarmWalkStopMargin = 0.14;
        if (presetAutoFarmSprintSpeed < 1.0 || presetAutoFarmSprintSpeed > 35.0) presetAutoFarmSprintSpeed = 7.2;
        if (presetAutoFarmSprintStopMargin < 0.05 || presetAutoFarmSprintStopMargin > 3.0) presetAutoFarmSprintStopMargin = 0.28;
        if (presetAutoFarmFlySpeed < 2.0 || presetAutoFarmFlySpeed > 45.0) presetAutoFarmFlySpeed = 21.6;
        if (presetAutoFarmFlyStopMargin < 0.10 || presetAutoFarmFlyStopMargin > 9.0) presetAutoFarmFlyStopMargin = 0.85;
        if (presetAutoFarmKey == 0) presetAutoFarmKey = -1;
        // CHANGED: Sanitize Auto-Loop, Multi-Farm profiles & Auto Gacha Villager config
        if (presetAutoFarmLoopMinMaturePct < 40) presetAutoFarmLoopMinMaturePct = 40;
        if (presetAutoFarmLoopMinMaturePct > 100) presetAutoFarmLoopMinMaturePct = 100;
        if (presetAutoFarmBackupHome == null) presetAutoFarmBackupHome = "";
        if (presetAutoFarmProfiles == null) {
            presetAutoFarmProfiles = new ArrayList<>();
        }
        presetAutoFarmProfiles.removeIf(p -> p == null);
        for (int i = 0; i < presetAutoFarmProfiles.size(); i++) {
            FarmProfile fp = presetAutoFarmProfiles.get(i);
            if (fp.name == null || fp.name.isBlank()) fp.name = "Ladang " + (i + 1);
            if (fp.dimensionKey == null) fp.dimensionKey = "";
            if (fp.cropOverride == null || fp.cropOverride.isBlank()) fp.cropOverride = "AUTO";
        }
        if (presetAutoFarmProfiles.isEmpty() && presetAutoFarmHasP1 && presetAutoFarmHasP2) {
            presetAutoFarmProfiles.add(new FarmProfile(
                    "Ladang 1", "",
                    presetAutoFarmP1X, presetAutoFarmP1Z,
                    presetAutoFarmP2X, presetAutoFarmP2Z,
                    presetAutoFarmCropOverride
            ));
        }

        if (presetAutoGachaProfession == null || presetAutoGachaProfession.isBlank()) {
            presetAutoGachaProfession = "librarian";
        }
        if (presetAutoGachaTargetRules == null) {
            presetAutoGachaTargetRules = new ArrayList<>();
        }
        if (!"WITH_TELEPATHY".equals(presetAutoGachaTelepathyMode)
                && !"WITHOUT_TELEPATHY".equals(presetAutoGachaTelepathyMode)) {
            presetAutoGachaTelepathyMode = "WITHOUT_TELEPATHY";
        }
        if (presetAutoGachaCustomTargets == null) presetAutoGachaCustomTargets = "";
        if (presetAutoGachaMaxEmerald < 0) presetAutoGachaMaxEmerald = 0;
        if (presetAutoGachaMaxEmerald > 64) presetAutoGachaMaxEmerald = 64;
        if (presetAutoGachaDelayMs < 80) presetAutoGachaDelayMs = 80;
        if (presetAutoGachaDelayMs > 3000) presetAutoGachaDelayMs = 3000;
        if (presetAutoGachaKey == 0) presetAutoGachaKey = -1;
        if (presetAutoFarmBreakExcludeBlocks == null || presetAutoFarmBreakExcludeBlocks.isBlank()) {
            presetAutoFarmBreakExcludeBlocks = "glass,stained_glass,glass_pane,froglight,sea_lantern,glowstone,shroomlight,lantern,farmland,soul_sand,water,slab,stair,trapdoor,door,fence,gate,wall,chest,barrel,shulker_box,spawner,sign,bedrock,obsidian,beacon,hopper,piston,dispenser,dropper";
        }
        if (!"CLEAN_AND_SECURE".equals(afkGuardAction)
                && !"SAFE_AFK_SPOT".equals(afkGuardAction)
                && !"HOVER_IDLE".equals(afkGuardAction)
                && !"DISCONNECT".equals(afkGuardAction)) {
            afkGuardAction = "CLEAN_AND_SECURE";
        }
        if (afkGuardIgnoredPlayers == null) afkGuardIgnoredPlayers = "cingkuuuu";
        if (afkGuardExtraStaffNames == null) afkGuardExtraStaffNames = "";
        if (afkGuardSafeHome == null) afkGuardSafeHome = "";
        if (afkGuardSafeDim == null) afkGuardSafeDim = "";
        if (afkGuardSafeMacroName == null) afkGuardSafeMacroName = "";
        if (afkGuardAutoResumeSec < 0) afkGuardAutoResumeSec = 0;
        if (afkGuardAutoResumeSec > 600) afkGuardAutoResumeSec = 600;

        if (!"FLAT".equals(bjBetMode)
                && !"MARTINGALE".equals(bjBetMode)
                && !"PAROLI".equals(bjBetMode)) {
            bjBetMode = "FLAT";
        }
        if (bjBaseBet < 100L) bjBaseBet = 100L;
        if (bjBaseBet > 1_000_000L) bjBaseBet = 1_000_000L;
        if (bjMaxBet < bjBaseBet) bjMaxBet = bjBaseBet;
        if (bjMaxBet > 1_000_000L) bjMaxBet = 1_000_000L;
        if (bjStopWin < 0L) bjStopWin = 0L;
        if (bjStopLoss < 0L) bjStopLoss = 0L;
        if (bjTrailingStart < 0L) bjTrailingStart = 0L;
        if (bjTrailingDrop < 0L) bjTrailingDrop = 0L;
        if (bjMinBalance < 0L) bjMinBalance = 0L;
        if (bjMaxRounds < 0) bjMaxRounds = 0;
        if (bjLoopDelaySec < 2) bjLoopDelaySec = 2;
        if (bjLoopDelaySec > 300) bjLoopDelaySec = 300;
        if (bjClickDelayMinMs < 150) bjClickDelayMinMs = 150;
        if (bjClickDelayMinMs > 4000) bjClickDelayMinMs = 4000;
        if (bjClickDelayMaxMs < bjClickDelayMinMs) bjClickDelayMaxMs = bjClickDelayMinMs;
        if (bjClickDelayMaxMs > 5000) bjClickDelayMaxMs = 5000;
        if (bjRoundDelayMinMs < 250) bjRoundDelayMinMs = 250;
        if (bjRoundDelayMinMs > 6000) bjRoundDelayMinMs = 6000;
        if (bjRoundDelayMaxMs < bjRoundDelayMinMs) bjRoundDelayMaxMs = bjRoundDelayMinMs;
        if (bjRoundDelayMaxMs > 8000) bjRoundDelayMaxMs = 8000;
        if (!"AUTO".equals(bjDealerRule) && !"S17".equals(bjDealerRule) && !"H17".equals(bjDealerRule)) {
            bjDealerRule = "AUTO";
        }
        if (!"AUTO".equals(bjDeckModel) && !"INFINITE".equals(bjDeckModel) && !"SINGLE".equals(bjDeckModel)) {
            bjDeckModel = "AUTO";
        }
        if (!"AUTO".equals(bjDealerPeekRule) && !"PEEK".equals(bjDealerPeekRule) && !"NO_PEEK".equals(bjDealerPeekRule)) {
            bjDealerPeekRule = "AUTO";
        }
        if (bjLegacyLogClaimedBy == null) {
            bjLegacyLogClaimedBy = "";
        }
    }


    public static int normalizeOddStep(int raw) {
        int clamped = Math.max(1, Math.min(9, raw));
        if ((clamped & 1) == 0) {
            clamped = Math.min(9, clamped + 1);
        }
        return clamped;
    }

    public static int nextOddStep(int current) {
        int norm = normalizeOddStep(current);
        return (norm >= 9) ? 1 : (norm + 2);
    }

    public boolean hasAutoFarmArea() {
        return presetAutoFarmHasP1 && presetAutoFarmHasP2;
    }

    public int getAutoFarmMinX() {
        return Math.min(presetAutoFarmP1X, presetAutoFarmP2X);
    }

    public int getAutoFarmMaxX() {
        return Math.max(presetAutoFarmP1X, presetAutoFarmP2X);
    }

    public int getAutoFarmMinZ() {
        return Math.min(presetAutoFarmP1Z, presetAutoFarmP2Z);
    }

    public int getAutoFarmMaxZ() {
        return Math.max(presetAutoFarmP1Z, presetAutoFarmP2Z);
    }

    public int getAutoFarmWidthX() {
        return hasAutoFarmArea() ? (getAutoFarmMaxX() - getAutoFarmMinX() + 1) : 0;
    }

    public int getAutoFarmLengthZ() {
        return hasAutoFarmArea() ? (getAutoFarmMaxZ() - getAutoFarmMinZ() + 1) : 0;
    }

    // CHANGED: Separate standard Preset Macro check from Auto Farm so Main GUI shows independent status dots
    public boolean hasAnyStandardPresetEnabled() {
        return presetAutoSellEnabled
                || presetAutoRepairEnabled
                || presetAutoEatEnabled
                || presetAutoHoldEnabled
                || presetAutoCmdEnabled
                || presetAutoTradeEnabled
                || presetAutoGachaEnabled;
    }

    public boolean hasAnyPresetEnabled() {
        return hasAnyStandardPresetEnabled() || presetAutoFarmEnabled;
    }
}
