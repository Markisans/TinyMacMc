package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;

public class AutoFarmManager {
    private static final AutoFarmManager INSTANCE = new AutoFarmManager();
    private final Random random = new Random();

    // ==================== CROP CATALOG (ALL CROPS) ====================
    public enum CropKind {
        CARROT("Carrot", Items.CARROT, Items.CARROT, "carrot", "carrot", false),
        POTATO("Potato", Items.POTATO, Items.POTATO, "potato", "potato", false),
        WHEAT("Wheat", Items.WHEAT, Items.WHEAT_SEEDS, "wheat", "wheat_seeds", true),
        BEETROOT("Beetroot", Items.BEETROOT, Items.BEETROOT_SEEDS, "beetroot", "beetroot_seeds", true),
        NETHER_WART("Nether Wart", Items.NETHER_WART, Items.NETHER_WART, "nether_wart", "nether_wart", false);

        public final String displayName;
        public final Item cropItem;
        public final Item seedItem;
        public final String cropSellName;
        public final String seedSellName;
        public final boolean separateSeed;

        CropKind(String displayName, Item cropItem, Item seedItem, String cropSellName, String seedSellName, boolean separateSeed) {
            this.displayName = displayName;
            this.cropItem = cropItem;
            this.seedItem = seedItem;
            this.cropSellName = cropSellName;
            this.seedSellName = seedSellName;
            this.separateSeed = separateSeed;
        }
    }

    private record SectorRange(double startShift, double endShift, int widthBlocks, int estimatedBlocks) {
    }

    private enum StripMaturityStatus {
        READY,
        YOUNG,
        UNKNOWN
    }

    private record StripMatureScan(
            int matureCount,
            int totalFarmSpots,
            int unloadedSpots,
            double maxRowMatureRatio,
            int centerRowMatureCount,
            int bestRowMatureCount,
            double bestRowShift,
            double minMatureSweep,
            double maxMatureSweep
    ) {
        double ratio() {
            return (totalFarmSpots <= 0) ? -1.0 : (matureCount / (double) totalFarmSpots);
        }

        StripMaturityStatus status() {
            // Siap panen jika keseluruhan strip >= 35% matang ATAU minimal 1 baris penuh di dalam strip >= 35% matang
            // (mencegah strip terakhir tiap sektor yg overlap 2/3 baris terpanen — 33.3% total — salah dianggap muda!)
            if (totalFarmSpots > 0 && (ratio() >= 0.35 || maxRowMatureRatio >= 0.35)) {
                return StripMaturityStatus.READY;
            }
            if (unloadedSpots > 0) {
                return StripMaturityStatus.UNKNOWN;
            }
            return StripMaturityStatus.YOUNG;
        }

        /**
         * Menentukan koordinat jalur terbang terbaik:
         * - Jika baris tengah masih punya tanaman matang cukup, tetap terbang di pusat strip.
         * - Jika baris tengah sudah kosong (misal Strip 6/6 Z=778.5 yang sudah terpanen Strip 5/6)
         *   sementara baris sampingnya masih penuh matang (Z=777), langsung geser ke baris matang itu
         *   agar crosshair benar-benar membidik tanaman dan memicu Harvest IX (tidak clicks=0 di farmland kosong!).
         */
        double recommendedFlightShift(double plannedShift) {
            if (matureCount <= 0 || Double.isNaN(bestRowShift)) {
                return plannedShift;
            }
            if (centerRowMatureCount >= 4 && bestRowMatureCount <= centerRowMatureCount * 3) {
                return plannedShift;
            }
            return bestRowShift;
        }
    }

    private record StripEmptyScan(
            int emptyCount,
            int totalFarmSpots,
            int unloadedSpots,
            int centerRowEmptyCount,
            int bestRowEmptyCount,
            double bestRowShift,
            double minEmptySweep,
            double maxEmptySweep
    ) {
        double recommendedFlightShift(double plannedShift) {
            if (emptyCount <= 0 || Double.isNaN(bestRowShift)) {
                return plannedShift;
            }
            if (centerRowEmptyCount >= 2 && bestRowEmptyCount <= centerRowEmptyCount * 3) {
                return plannedShift;
            }
            return bestRowShift;
        }
    }

    private record LayerAuditResult(
            int totalFarmland,
            int matureCrops,
            int youngCrops,
            int emptyFarmland,
            int unloadedBlocks,
            int seedsInInventory
    ) {
    }

    private enum FarmState {
        IDLE,
        MOVE_TO_START_CORNER,
        MOVE_TO_STRIP_START,
        ROTATE_SMOOTH,
        START_EDGE_CLICK,
        SWEEP_STRIP,
        MID_STRIP_RECOVER,
        END_EDGE_CLICK,
        WAIT_SELL_SETTLE,
        FINAL_SELL_COMPLETE,
        CALIBRATING_MOTION,
        TESTING_RADIUS
    }

    private enum Phase {
        HARVEST,
        PLANT
    }

    private enum CalibStage {
        NONE,
        WALK_PREP, WALK_MOVE, WALK_BRAKE,
        SPRINT_PREP, SPRINT_MOVE, SPRINT_BRAKE,
        FLY_PREP, FLY_MOVE, FLY_BRAKE
    }

    private enum RadiusStage {
        NONE,
        HARVEST_CLICK, HARVEST_WAIT,
        PLANT_CLICK, PLANT_WAIT
    }

    // ==================== RUNTIME STATE ====================
    private FarmState state = FarmState.IDLE;
    private FarmState stateAfterRotate = FarmState.SWEEP_STRIP;
    private Phase phase = Phase.HARVEST;

    // Area & axis geometry (sweeps along longest axis, shifts along shorter axis)
    private boolean sweepAlongX = true;
    private double sweepMin = 0.0;
    private double sweepMax = 0.0;
    private double shiftMin = 0.0;
    private double shiftMax = 0.0;
    private int shiftDirection = 1; // +1 = from shiftMin to shiftMax, -1 = reversed
    private int sweepStartDir = 1;  // +1 = from sweepMin to sweepMax, -1 = reversed
    private int currentSweepDir = 1;

    // Floor dynamic Y lock (adapts per floor automatically + ceiling clearance guard)
    private double lockedFloorY = 64.0;
    private int lockedFloorBlockY = 63;
    private double lockedFlyY = 65.0;
    private double lockedMaxFlyY = 66.0;
    private boolean wasJumpDown = false;
    private long lastJumpReleaseMs = 0L;

    // Sectors & strip plan
    private final List<SectorRange> sectors = new ArrayList<>();
    private int currentSectorIndex = 0;
    private final List<Double> stripCenters = new ArrayList<>();
    private int currentStripIndex = 0;
    private double targetX = 0.0;
    private double targetZ = 0.0;
    private double lastNavSweepTarget = 0.0;
    private float navLockedYaw = 0.0F;
    private float navFinalSweepYaw = 0.0F;
    private boolean navIsTransitMode = false;
    private long moveStateStartMs = 0L;
    private int edgeClickTicks = 0;
    private int edgeCloseTicks = 0;
    private int edgeClicksFired = 0;

    // #2. Real-time Mid-Strip Miss Recovery (langsung balik sesaat saat ada 1+ blok terlewat di belakang!)
    private static final int MAX_MID_RECOVERS_PER_STRIP = 5;
    private double midRecoverTargetSweep = Double.NaN;
    private double midRecoverTargetShift = Double.NaN;
    private double midRecoverResumeShift = Double.NaN;
    private int midRecoverTicks = 0;
    private int midRecoverCloseTicks = 0;
    private int midRecoverClicks = 0;
    private int midRecoverCountInStrip = 0;
    private long midRecoverCooldownUntilMs = 0L;
    private int midScanTickCounter = 0;

    // #5. Audit Menyeluruh 1 Layer di akhir sesi + auto-jual sisa panen setelah 100% tertanam
    private boolean layerAuditMode = false;
    private int layerAuditPasses = 0;
    private final List<Double> layerAuditJustHarvestedCenters = new ArrayList<>();
    private boolean pendingFinalSellBeforeStop = false;
    private boolean finalSellSucceeded = false;

    // Peta grid lantai P1-P2: membedakan farmland vs air/slab/stair/trapdoor/obstacle secara eksak O(1)!
    private static final byte CELL_UNKNOWN = 0;
    private static final byte CELL_FARMLAND = 1;
    private static final byte CELL_OBSTACLE = 2;
    private byte[][] floorGrid = null;
    private int floorGridOriginX = 0;
    private int floorGridOriginZ = 0;
    private int floorGridWidthX = 0;
    private int floorGridLengthZ = 0;
    private int mappedFarmlandCount = 0;
    private int mappedObstacleCount = 0;

    // A. Verifikasi hasil panen per-strip & per-sektor (revisit bila masih ada sisa matang)
    private static final int MAX_STRIP_REVISITS = 2;
    private int currentStripRevisits = 0;
    private int sectorVerifyPasses = 0;
    private boolean revisitSlowMode = false;
    private double revisitEndSweep = Double.NaN;
    private double activeFlightShift = Double.NaN;
    private int lastExhaustedStripIndex = -1;

    // B & D & E. Status khusus: fallback tanam FULL, cek ulang strip muda, antrean khusus farmland kosong, & verifikasi chunk UNKNOWN
    private boolean fullModePlantOnlyFallback = false;
    private boolean currentStripNeedsArrivalMaturityCheck = false;
    private final List<Double> deferredYoungStripCenters = new ArrayList<>();
    private final List<Double> deferredJustHarvestedCenters = new ArrayList<>();
    private final List<Double> deferredEmptyStripCenters = new ArrayList<>();
    private boolean deferredRecheckMode = false;
    private int deferredRecheckPasses = 0;
    private boolean deferredEmptyPlantMode = false;
    private int deferredEmptyPlantPasses = 0;

    // D. Pemulihan posisi jeda (Auto Eat / GUI) agar tidak meluncur melewati tanaman tanpa panen/tanam
    private boolean wasPaused = false;
    private double pauseSavedSweep = Double.NaN;
    private double pauseSavedShift = Double.NaN;

    // F. Log diagnostik per-strip (koordinat, sisa matang, alasan klik dilewati)
    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private int stripClicksFired = 0;
    private int stripSkipWater = 0;
    private int stripSkipYoung = 0;
    private int stripSkipNonCrop = 0;
    private int stripSkipCooldown = 0;
    private int stripSkipShiftWait = 0;
    private int stripSkipAlreadyPlanted = 0;
    private int stripPauseCount = 0;

    // Detected crop & seed budget for current sector
    private CropKind activeCrop = CropKind.CARROT;
    private int sectorSeedNeeded = 0;
    private int sectorHarvestedStrips = 0;
    private boolean earlyPlantTriggered = false;
    private int resumeHarvestStripIndex = -1;
    private int resumeHarvestSweepDir = 1;
    private double resumeHarvestSweepCoord = Double.NaN;
    private int earlyPlantCountInSector = 0;
    private double partialPlantSweepBound = Double.NaN;
    private double sectorPlantedUpToShift = Double.NaN;

    // Live observed harvest yield tracking (adaptif terhadap Fortune III / custom enchants)
    private int lastObservedCropInvCount = -1;
    private double lastYieldTrackSweep = Double.NaN;
    private double sessionHarvestedBlocksEst = 0.0;
    private int sessionCropsCollected = 0;

    // Smooth camera interpolation (anti-cheat friendly)
    private float rotStartYaw = 0.0F;
    private float rotStartPitch = 64.0F;
    private float rotTargetYaw = 0.0F;
    private float rotTargetPitch = 64.0F;
    private long rotStartMs = 0L;
    private long rotDurationMs = 135L;

    // Smart sell state (anti-loop gagal jual + backoff)
    private long sellSentMs = 0L;
    private int sellEmptySlotsBefore = 0;
    private int sellCropCountBefore = 0;
    private long lastSellCommandMs = 0L;
    private int consecutiveFailedSells = 0;
    private long sellBackoffUntilMs = 0L;
    private double sellHoldX = Double.NaN;
    private double sellHoldZ = Double.NaN;
    private String pendingSellCommand = null;
    private String lastAttemptedSellCommand = null;
    private FarmState stateAfterSell = FarmState.SWEEP_STRIP;

    // Progress & stuck failsafe
    private double lastMoveCheckX = 0.0;
    private double lastMoveCheckZ = 0.0;
    private long lastMovedMs = 0L;
    private long flyLiftUntilMs = 0L;

    // Real click pulse (bypass vanilla destroyDelay=5 / rightClickDelay=4 saat Sprint-Fly!)
    private int tapTickCounter = 0;
    private boolean keysControlled = false;
    private boolean injectingClick = false;
    private long lastHarvestPulseMs = 0L;
    private BlockPos lastHarvestPulsePos = null;
    private long lastPlantPulseMs = 0L;

    // Motion calibration state
    private CalibStage calibStage = CalibStage.NONE;
    private float calibYaw = 0.0F;
    private double calibStartX = 0.0;
    private double calibStartZ = 0.0;
    private double calibBrakeStartX = 0.0;
    private double calibBrakeStartZ = 0.0;
    private long calibStageStartMs = 0L;
    private double calibMeasuredSpeed = 0.0;
    private double calibPeakSpeedBps = 0.0;

    // Optional CE radius auto-test state
    private RadiusStage radiusStage = RadiusStage.NONE;
    private BlockPos radiusCenterPos = null;
    private final boolean[][] radiusBeforeCrop = new boolean[11][11];
    private long radiusWaitUntilMs = 0L;
    private int radiusDetectedHarvest = -1;
    private int radiusDetectedPlant = -1;

    // Loud 1-second bell alarm state (rings 3 chimes over 1000ms)
    private int bellRingsRemaining = 0;
    private long nextBellRingMs = 0L;

    // Gold Ingot setup session & tick-level backup click detector
    private boolean setupSessionSetP1 = false;
    private boolean setupSessionSetP2 = false;
    private long lastSetupClickMs = 0L;
    private long lastNoShiftHintMs = 0L;
    private long lastWrongItemHintMs = 0L;
    private boolean prevAttackDown = false;
    private boolean prevUseDown = false;

    // HUD Toast anti-tertimpa Action Bar server (bertahan 4.5 detik di pojok kiri atas)
    private String hudToastText = "";
    private int hudToastAccent = 0xFF44FF66;
    private long hudToastUntilMs = 0L;

    public static AutoFarmManager getInstance() {
        return INSTANCE;
    }

    public boolean isRunning() {
        return state != FarmState.IDLE;
    }

    public boolean isInjectingClick() {
        return injectingClick;
    }

    public boolean isManagingSelling() {
        ModConfig cfg = ModConfig.get();
        return cfg.presetAutoFarmEnabled || state != FarmState.IDLE;
    }

    /**
     * Cek apakah command jual aman terhadap bibit (bawaan /sellall inventory atau mengandung placeholder {item}).
     */
    public static boolean isSellCommandItemSafe(String rawCmd) {
        if (rawCmd == null || rawCmd.isBlank()) {
            return true;
        }
        String clean = rawCmd.trim();
        if (clean.startsWith("/")) {
            clean = clean.substring(1).trim();
        }
        return clean.equalsIgnoreCase("sellall inventory")
                || clean.toLowerCase(java.util.Locale.ROOT).contains("{item}");
    }

    /**
     * Menghitung jumlah slot tas aktual pemain saat ini untuk preview jumlah sektor di GUI.
     */
    public static int countCurrentUsableSlots(Minecraft mc) {
        if (mc == null || mc.player == null) {
            return 30;
        }
        Inventory inv = mc.player.getInventory();
        int usable = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                usable++;
            } else {
                Item it = s.getItem();
                if (it == Items.CARROT || it == Items.POTATO || it == Items.POISONOUS_POTATO
                        || it == Items.WHEAT || it == Items.WHEAT_SEEDS
                        || it == Items.BEETROOT || it == Items.BEETROOT_SEEDS
                        || it == Items.NETHER_WART) {
                    usable++;
                }
            }
        }
        return Math.max(6, usable);
    }

    public boolean isCalibrating() {
        return state == FarmState.CALIBRATING_MOTION || state == FarmState.TESTING_RADIUS;
    }

    public boolean isSetupIngotActive() {
        return ModConfig.get().presetAutoFarmSetupIngot;
    }

    public void onSetupIngotToggled(boolean enabled) {
        this.setupSessionSetP1 = false;
        this.setupSessionSetP2 = false;
        this.prevAttackDown = false;
        this.prevUseDown = false;
        if (enabled) {
            showHudToast("Setup Gold (Ingot/Nugget) ON: Shift+Klik Kiri=P1, Kanan=P2", 0xFFFFCC44, 4500L);
        } else {
            showHudToast("Setup Gold (Ingot/Nugget) dimatikan.", 0xFFAAAAAA, 2500L);
        }
    }

    public String getSetupHudBanner() {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoFarmSetupIngot) {
            return "";
        }
        String p1 = cfg.presetAutoFarmHasP1
                ? "P1(" + cfg.presetAutoFarmP1X + "," + cfg.presetAutoFarmP1Z + ")✓"
                : "P1:✗";
        String p2 = cfg.presetAutoFarmHasP2
                ? "P2(" + cfg.presetAutoFarmP2X + "," + cfg.presetAutoFarmP2Z + ")✓"
                : "P2:✗";
        return "✦ SETUP GOLD (Ingot/Nugget): Shift+Kiri=P1, Kanan=P2 | " + p1 + " " + p2;
    }

    public String getActiveHudToast() {
        if (hudToastText == null || hudToastText.isEmpty()) {
            return "";
        }
        if (System.currentTimeMillis() > hudToastUntilMs) {
            hudToastText = "";
            return "";
        }
        return hudToastText;
    }

    public int getActiveHudToastAccent() {
        return hudToastAccent;
    }

    private void showHudToast(String text, int accentColor, long durationMs) {
        this.hudToastText = text;
        this.hudToastAccent = accentColor;
        this.hudToastUntilMs = System.currentTimeMillis() + durationMs;
    }

    /**
     * Menampilkan notifikasi di HUD pojok kiri atas (anti-tertimpa Action Bar server)
     * sekaligus mengirim overlay message standar.
     */
    private void notifyFarm(Minecraft mc, String rawMessage, int accentColor, long durationMs) {
        if (rawMessage == null || rawMessage.isEmpty()) return;
        String plain = rawMessage.replaceAll("§[0-9a-fk-orA-FK-OR]", "");
        showHudToast(plain, accentColor, durationMs);
        if (mc != null && mc.player != null) {
            mc.player.sendOverlayMessage(Component.literal(rawMessage));
        }
    }

    public String getHudLabel() {
        ModConfig cfg = ModConfig.get();
        if (state == FarmState.CALIBRATING_MOTION) {
            return "Farm:Kalibrasi";
        }
        if (state == FarmState.TESTING_RADIUS) {
            return "Farm:TesRadius";
        }
        if (state == FarmState.WAIT_SELL_SETTLE) {
            return "Farm:Jual";
        }
        if (!sectors.isEmpty() && state != FarmState.IDLE) {
            String p = (state == FarmState.MID_STRIP_RECOVER)
                    ? "Tambal"
                    : ((phase == Phase.PLANT) ? (revisitSlowMode ? "UlangT" : "Tanam") : (revisitSlowMode ? "Ulang" : "Panen"));
            String secPrefix = layerAuditMode
                    ? "Audit"
                    : (deferredEmptyPlantMode
                        ? "Isi"
                        : (deferredRecheckMode
                            ? "Cek"
                            : ("S" + (currentSectorIndex + 1) + "/" + sectors.size())));
            String axisInfo = "";
            if (currentStripIndex >= 0 && currentStripIndex < stripCenters.size()) {
                String ax = sweepAlongX ? "Z" : "X";
                axisInfo = String.format(" %s=%.1f", ax, getActiveStripShift());
            }
            return "Farm:" + secPrefix + " " + p + axisInfo;
        }
        String mode = switch (cfg.presetAutoFarmCycleMode) {
            case "PLANT" -> "Tanam";
            case "HARVEST" -> "Panen";
            default -> "Penuh";
        };
        return "Farm:" + mode;
    }

    /**
     * Estimasi jumlah sektor untuk preview di GUI (berdasarkan ukuran lahan P1-P2 & kapasitas tas).
     */
    public static int estimateSectorCount(ModConfig cfg, int usableSlots) {
        if (!cfg.hasAutoFarmArea()) return 0;
        int wX = cfg.getAutoFarmWidthX();
        int lZ = cfg.getAutoFarmLengthZ();
        int longLen = Math.max(wX, lZ);
        int shortLen = Math.min(wX, lZ);
        int secWidth = computeOptimalSectorWidth(shortLen, longLen, cfg.presetAutoFarmHarvestStep, cfg.presetAutoFarmPlantStep, usableSlots);
        return Math.max(1, (int) Math.ceil(shortLen / (double) secWidth));
    }

    private static int computeOptimalSectorWidth(int shortLen, int longLen, int harvestStep, int plantStep, int usableSlots) {
        int safeUsable = Math.max(6, usableSlots);
        // Maksimum bibit 1 sektor <= 70% kapasitas slot kosong/crop di tas
        int maxSeedsBudget = (int) Math.floor(safeUsable * 64.0 * 0.70);
        int maxWidthByInv = Math.max(plantStep, (int) Math.floor(maxSeedsBudget / (longLen * 1.08)));

        if (shortLen <= maxWidthByInv) {
            return shortLen;
        }

        int lcm = lcm(Math.max(1, harvestStep), Math.max(1, plantStep));
        if (lcm <= maxWidthByInv) {
            int mult = Math.max(1, maxWidthByInv / lcm);
            return Math.min(shortLen, mult * lcm);
        }

        int alignedHarvest = Math.max(harvestStep, (maxWidthByInv / Math.max(1, harvestStep)) * Math.max(1, harvestStep));
        return Math.max(Math.min(harvestStep, shortLen), Math.min(shortLen, alignedHarvest));
    }

    private static int gcd(int a, int b) {
        while (b != 0) {
            int t = a % b;
            a = b;
            b = t;
        }
        return Math.max(1, a);
    }

    private static int lcm(int a, int b) {
        return (a / gcd(a, b)) * b;
    }

    // ==================== GOLD INGOT SETUP (SHIFT + CLICK) ====================
    public boolean handleGoldIngotSetupClick(long window, int button, int modifiers) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoFarmSetupIngot) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null || mc.screen != null) {
            return false;
        }
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (!isHoldingGoldIngot(mc)) {
            if (isShiftHeldReliable(mc, window, modifiers) && now - lastWrongItemHintMs > 1800L) {
                lastWrongItemHintMs = now;
                ItemStack held = mc.player.getMainHandItem();
                String heldName = held.isEmpty() ? "Tangan Kosong" : held.getHoverName().getString();
                showHudToast("⚠ Pegang GOLD INGOT / NUGGET untuk set P1/P2! (Sekarang: " + heldName + ")", 0xFFFFAA44, 4000L);
            }
            return false;
        }

        if (!isShiftHeldReliable(mc, window, modifiers)) {
            if (now - lastNoShiftHintMs > 1800L) {
                lastNoShiftHintMs = now;
                showHudToast("⚠ Tahan SHIFT saat klik Gold Ingot/Nugget! (Kiri=P1, Kanan=P2)", 0xFFFFAA44, 3000L);
                mc.player.sendOverlayMessage(Component.literal("§e✦ Tahan SHIFT + Klik Kiri (P1) / Kanan (P2) dengan Gold Ingot/Nugget!"));
            }
            return false;
        }

        if (now - lastSetupClickMs < 200L) {
            return true;
        }
        lastSetupClickMs = now;

        BlockPos pos = resolveSetupTargetPos(mc);
        applySetupCornerPoint(mc, button == GLFW.GLFW_MOUSE_BUTTON_LEFT, pos);
        return true;
    }

    /**
     * Cadangan deteksi di tick (untuk keybind Attack/Use non-standar atau bila event mouse terintersep mod lain).
     */
    private void tickGoldIngotSetupBackup(Minecraft mc, long now) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoFarmSetupIngot || mc == null || mc.player == null || mc.level == null || mc.screen != null) {
            prevAttackDown = false;
            prevUseDown = false;
            return;
        }

        boolean attackDown = mc.options.keyAttack.isDown();
        boolean useDown = mc.options.keyUse.isDown();
        boolean attackPressed = attackDown && !prevAttackDown;
        boolean usePressed = useDown && !prevUseDown;
        prevAttackDown = attackDown;
        prevUseDown = useDown;

        if (!attackPressed && !usePressed) {
            return;
        }
        if (now - lastSetupClickMs < 250L) {
            return;
        }
        if (!isHoldingGoldIngot(mc)) {
            return;
        }
        long handle = (mc.getWindow() != null) ? mc.getWindow().handle() : 0L;
        if (!isShiftHeldReliable(mc, handle, 0)) {
            return;
        }

        lastSetupClickMs = now;
        BlockPos pos = resolveSetupTargetPos(mc);
        applySetupCornerPoint(mc, attackPressed, pos);
    }

    /**
     * Tombol cadangan dari GUI AutoFarmConfigScreen: set P1 atau P2 langsung di koordinat karakter sekarang.
     */
    public void setPointAtPlayerPosition(Minecraft mc, boolean isP1) {
        if (mc == null || mc.player == null) return;
        BlockPos pos = mc.player.blockPosition();
        applySetupCornerPoint(mc, isP1, pos);
    }

    private boolean isHoldingGoldIngot(Minecraft mc) {
        ItemStack main = mc.player.getMainHandItem();
        ItemStack off = mc.player.getOffhandItem();
        return main.is(Items.GOLD_INGOT) || main.is(Items.GOLD_NUGGET)
                || off.is(Items.GOLD_INGOT) || off.is(Items.GOLD_NUGGET);
    }

    private boolean isShiftHeldReliable(Minecraft mc, long window, int modifiers) {
        if ((modifiers & GLFW.GLFW_MOD_SHIFT) != 0) {
            return true;
        }
        if (mc.options.keyShift.isDown() || mc.player.isShiftKeyDown()) {
            return true;
        }
        long handle = (window != 0L) ? window : (mc.getWindow() != null ? mc.getWindow().handle() : 0L);
        if (handle != 0L) {
            if (GLFW.glfwGetKey(handle, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS
                    || GLFW.glfwGetKey(handle, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS) {
                return true;
            }
        }
        return false;
    }

    private BlockPos resolveSetupTargetPos(Minecraft mc) {
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            return bhr.getBlockPos();
        }
        return mc.player.blockPosition();
    }

    private void applySetupCornerPoint(Minecraft mc, boolean isP1, BlockPos pos) {
        ModConfig cfg = ModConfig.get();
        if (isP1) {
            cfg.presetAutoFarmHasP1 = true;
            cfg.presetAutoFarmP1X = pos.getX();
            cfg.presetAutoFarmP1Z = pos.getZ();
            setupSessionSetP1 = true;
        } else {
            cfg.presetAutoFarmHasP2 = true;
            cfg.presetAutoFarmP2X = pos.getX();
            cfg.presetAutoFarmP2Z = pos.getZ();
            setupSessionSetP2 = true;
        }

        // Auto-OFF hanya setelah KEDUA titik selesai diset pada sesi kalibrasi ini (bisa P1->P2 atau P2->P1)
        boolean finishedBothInSession = setupSessionSetP1 && setupSessionSetP2 && cfg.hasAutoFarmArea();
        if (finishedBothInSession && cfg.presetAutoFarmSetupIngot) {
            cfg.presetAutoFarmSetupIngot = false;
            setupSessionSetP1 = false;
            setupSessionSetP2 = false;
        }
        ModConfig.save();

        // Bunyi konfirmasi jelas agar langsung terasa walau Action Bar server ramai
        mc.getSoundManager().play(SimpleSoundInstance.forUI(
                SoundEvents.BELL_BLOCK,
                finishedBothInSession ? 1.35F : (isP1 ? 1.00F : 1.18F),
                1.4F
        ));

        BlockState clickedSt = (mc.level != null) ? mc.level.getBlockState(pos) : null;
        boolean onFarmBlock = clickedSt != null && (clickedSt.is(Blocks.FARMLAND) || clickedSt.is(Blocks.SOUL_SAND) || isCropState(clickedSt));
        if (!onFarmBlock && mc.level != null) {
            BlockState belowSt = mc.level.getBlockState(pos.below());
            onFarmBlock = belowSt.is(Blocks.FARMLAND) || belowSt.is(Blocks.SOUL_SAND) || isCropState(belowSt);
        }
        String warnSuffix = "";
        if (!onFarmBlock && clickedSt != null) {
            warnSuffix = " [⚠ BUKAN Farmland: " + clickedSt.getBlock().getName().getString() + "!]";
        }

        String ptName = isP1 ? "P1" : "P2";
        if (finishedBothInSession) {
            int wX = cfg.getAutoFarmWidthX();
            int lZ = cfg.getAutoFarmLengthZ();
            int area = wX * lZ;
            int secCount = estimateSectorCount(cfg, countCurrentUsableSlots(mc));
            String toast = "✔ " + ptName + " diset (" + pos.getX() + ", " + pos.getZ() + ") | Area "
                    + wX + "×" + lZ + " (" + area + " blk, " + secCount + " sek)" + warnSuffix;
            showHudToast(toast, onFarmBlock ? 0xFF44FF66 : 0xFFFFAA44, 6000L);
            mc.player.sendOverlayMessage(Component.literal((onFarmBlock ? "§a" : "§e") + toast));
        } else if (isP1) {
            String toast = "✦ P1 diset (X=" + pos.getX() + ", Z=" + pos.getZ() + ")" + warnSuffix + " — Shift+Kanan=P2";
            showHudToast(toast, onFarmBlock ? 0xFF66EEFF : 0xFFFFAA44, 5500L);
            mc.player.sendOverlayMessage(Component.literal((onFarmBlock ? "§a" : "§e") + toast));
        } else {
            String toast = "✦ P2 diset (X=" + pos.getX() + ", Z=" + pos.getZ() + ")" + warnSuffix + " — Shift+Kiri=P1";
            showHudToast(toast, onFarmBlock ? 0xFF66EEFF : 0xFFFFAA44, 5500L);
            mc.player.sendOverlayMessage(Component.literal((onFarmBlock ? "§a" : "§e") + toast));
        }
    }

    // ==================== UNIFIED MOTION CALIBRATION ====================
    public void startMotionCalibration(Minecraft mc) {
        if (mc == null || mc.player == null) return;
        releaseKeys(mc);
        ModConfig cfg = ModConfig.get();
        cfg.presetAutoFarmEnabled = false;
        ModConfig.save();

        this.state = FarmState.CALIBRATING_MOTION;
        this.calibStage = CalibStage.WALK_PREP;
        this.calibYaw = snapCardinalYaw(mc.player.getYRot());
        this.calibStageStartMs = System.currentTimeMillis();
        notifyFarm(mc, "§b✦ Kalibrasi Gerak dimulai (Jalan -> Lari -> Fly)...", 0xFF66EEFF, 4000L);
    }

    // ==================== OPTIONAL CE RADIUS TEST ====================
    public void startRadiusTest(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return;
        releaseKeys(mc);
        ModConfig cfg = ModConfig.get();
        cfg.presetAutoFarmEnabled = false;
        ModConfig.save();

        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            notifyFarm(mc, "§c✦ Arahkan crosshair ke blok tanaman/farmland dulu untuk Tes Radius!", 0xFFFF5555, 4500L);
            return;
        }

        BlockPos pos = bhr.getBlockPos();
        BlockState st = mc.level.getBlockState(pos);
        this.radiusCenterPos = pos;
        this.radiusDetectedHarvest = -1;
        this.radiusDetectedPlant = -1;
        snapshotCropGrid(mc, pos);

        this.state = FarmState.TESTING_RADIUS;
        if (isCropState(st)) {
            this.radiusStage = RadiusStage.HARVEST_CLICK;
            notifyFarm(mc, "§b✦ Tes Radius Panen (1x Klik Kiri)...", 0xFF66EEFF, 3000L);
        } else if (st.is(Blocks.FARMLAND) || st.is(Blocks.SOUL_SAND)) {
            this.radiusStage = RadiusStage.PLANT_CLICK;
            notifyFarm(mc, "§b✦ Tes Radius Tanam (1x Shift+Klik Kanan)...", 0xFF66EEFF, 3000L);
        } else {
            this.state = FarmState.IDLE;
            notifyFarm(mc, "§c✦ Bidik tanaman dewasa atau farmland kosong untuk Tes Radius!", 0xFFFF5555, 4500L);
        }
    }

    private void snapshotCropGrid(Minecraft mc, BlockPos center) {
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                BlockPos p = center.offset(dx, 0, dz);
                BlockPos above = p.above();
                boolean hasCrop = isCropState(mc.level.getBlockState(p)) || isCropState(mc.level.getBlockState(above));
                radiusBeforeCrop[dx + 5][dz + 5] = hasCrop;
            }
        }
    }

    public void onDisconnected(Minecraft mc) {
        releaseKeys(mc, true);
        state = FarmState.IDLE;
        calibStage = CalibStage.NONE;
        radiusStage = RadiusStage.NONE;
        consecutiveFailedSells = 0;
        sellBackoffUntilMs = 0L;
        pendingSellCommand = null;
        lastAttemptedSellCommand = null;
        earlyPlantTriggered = false;
        resumeHarvestStripIndex = -1;
        resumeHarvestSweepCoord = Double.NaN;
        partialPlantSweepBound = Double.NaN;
        sectorPlantedUpToShift = Double.NaN;
        earlyPlantCountInSector = 0;
        currentStripRevisits = 0;
        sectorVerifyPasses = 0;
        revisitSlowMode = false;
        revisitEndSweep = Double.NaN;
        activeFlightShift = Double.NaN;
        lastExhaustedStripIndex = -1;
        deferredYoungStripCenters.clear();
        deferredJustHarvestedCenters.clear();
        fullModePlantOnlyFallback = false;
        currentStripNeedsArrivalMaturityCheck = false;
        deferredEmptyStripCenters.clear();
        deferredRecheckMode = false;
        deferredRecheckPasses = 0;
        deferredEmptyPlantMode = false;
        deferredEmptyPlantPasses = 0;
        navIsTransitMode = false;
        midRecoverTargetSweep = Double.NaN;
        midRecoverTargetShift = Double.NaN;
        midRecoverResumeShift = Double.NaN;
        midRecoverCountInStrip = 0;
        midRecoverCooldownUntilMs = 0L;
        layerAuditMode = false;
        layerAuditPasses = 0;
        layerAuditJustHarvestedCenters.clear();
        pendingFinalSellBeforeStop = false;
        finalSellSucceeded = false;
        floorGrid = null;
        edgeCloseTicks = 0;
        edgeClicksFired = 0;
        wasPaused = false;
        pauseSavedSweep = Double.NaN;
        pauseSavedShift = Double.NaN;
        resetStripTelemetry();
        bellRingsRemaining = 0;
    }

    public void stop(Minecraft mc, String reasonMessage, boolean ringBell) {
        releaseKeys(mc, true);
        state = FarmState.IDLE;
        calibStage = CalibStage.NONE;
        radiusStage = RadiusStage.NONE;
        consecutiveFailedSells = 0;
        sellBackoffUntilMs = 0L;
        pendingSellCommand = null;
        lastAttemptedSellCommand = null;
        earlyPlantTriggered = false;
        resumeHarvestStripIndex = -1;
        resumeHarvestSweepCoord = Double.NaN;
        partialPlantSweepBound = Double.NaN;
        sectorPlantedUpToShift = Double.NaN;
        earlyPlantCountInSector = 0;
        currentStripRevisits = 0;
        sectorVerifyPasses = 0;
        revisitSlowMode = false;
        revisitEndSweep = Double.NaN;
        activeFlightShift = Double.NaN;
        lastExhaustedStripIndex = -1;
        deferredYoungStripCenters.clear();
        deferredJustHarvestedCenters.clear();
        fullModePlantOnlyFallback = false;
        currentStripNeedsArrivalMaturityCheck = false;
        deferredEmptyStripCenters.clear();
        deferredRecheckMode = false;
        deferredRecheckPasses = 0;
        deferredEmptyPlantMode = false;
        deferredEmptyPlantPasses = 0;
        navIsTransitMode = false;
        midRecoverTargetSweep = Double.NaN;
        midRecoverTargetShift = Double.NaN;
        midRecoverResumeShift = Double.NaN;
        midRecoverCountInStrip = 0;
        midRecoverCooldownUntilMs = 0L;
        layerAuditMode = false;
        layerAuditPasses = 0;
        layerAuditJustHarvestedCenters.clear();
        pendingFinalSellBeforeStop = false;
        finalSellSucceeded = false;
        floorGrid = null;
        edgeCloseTicks = 0;
        edgeClicksFired = 0;
        wasPaused = false;
        pauseSavedSweep = Double.NaN;
        pauseSavedShift = Double.NaN;
        resetStripTelemetry();

        ModConfig cfg = ModConfig.get();
        if (cfg.presetAutoFarmEnabled) {
            cfg.presetAutoFarmEnabled = false;
            ModConfig.save();
        }
        if (reasonMessage != null && !reasonMessage.isEmpty()) {
            int accent = reasonMessage.startsWith("§a") ? 0xFF44FF66
                    : (reasonMessage.startsWith("§c") ? 0xFFFF5555 : 0xFFFFCC44);
            notifyFarm(mc, reasonMessage, accent, 5500L);
        }
        if (ringBell) {
            triggerCompletionBell();
        }
    }

    private void triggerCompletionBell() {
        this.bellRingsRemaining = 3;
        this.nextBellRingMs = System.currentTimeMillis();
    }

    private void tickBellAlarm(Minecraft mc, long now) {
        if (bellRingsRemaining <= 0 || mc == null || mc.player == null) {
            return;
        }
        if (now >= nextBellRingMs) {
            float pitch = switch (bellRingsRemaining) {
                case 3 -> 1.00F;
                case 2 -> 1.12F;
                default -> 1.25F;
            };
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BELL_BLOCK, pitch, 2.0F));
            bellRingsRemaining--;
            nextBellRingMs = now + 330L;
        }
    }

    // ==================== MAIN CLIENT TICK ====================
    public void tick(Minecraft mc, boolean pausedByEating) {
        try {
            tickInternal(mc, pausedByEating);
        } catch (Throwable t) {
            System.err.println("[TinyMacGz] AutoFarm tick error: " + t);
            t.printStackTrace();
            stop(mc, "§c✦ Auto Farm error (" + t.getClass().getSimpleName() + ") — dihentikan aman!", true);
        }
    }

    private void tickInternal(Minecraft mc, boolean pausedByEating) {
        long now = System.currentTimeMillis();
        tickBellAlarm(mc, now);

        if (mc == null || mc.player == null || mc.level == null) {
            onDisconnected(mc);
            return;
        }

        // Cadangan deteksi Shift+Klik Gold Ingot bila event mouse tidak tertangkap
        tickGoldIngotSetupBackup(mc, now);

        // Jalankan mode kalibrasi / tes radius terlebih dahulu jika aktif
        if (state == FarmState.CALIBRATING_MOTION) {
            if (mc.screen != null) {
                releaseKeys(mc, true, false);
                return;
            }
            if (pausedByEating) {
                releaseKeys(mc, true, true);
                return;
            }
            tickMotionCalibration(mc, now);
            return;
        }
        if (state == FarmState.TESTING_RADIUS) {
            if (mc.screen != null) {
                releaseKeys(mc, true, false);
                return;
            }
            if (pausedByEating) {
                releaseKeys(mc, true, true);
                return;
            }
            tickRadiusTest(mc, now);
            return;
        }

        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoFarmEnabled) {
            if (state != FarmState.IDLE || keysControlled) {
                releaseKeys(mc, true);
                state = FarmState.IDLE;
            }
            return;
        }

        // D. Jeda aman saat buka GUI atau Auto Eat: simpan titik sweep terakhir agar tidak meluncur melewati tanaman!
        if (mc.screen != null || pausedByEating) {
            if (!wasPaused) {
                wasPaused = true;
                if (state == FarmState.SWEEP_STRIP
                        || state == FarmState.START_EDGE_CLICK
                        || state == FarmState.END_EDGE_CLICK) {
                    double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                    // Mundurkan 1.0 blok berlawanan arah sapu agar tick awal jeda ikut tersapu ulang bersih
                    double pulledSw = curSw - (currentSweepDir * 1.0);
                    this.pauseSavedSweep = Math.max(sweepMin + 0.50, Math.min(sweepMax - 0.50, pulledSw));
                    this.pauseSavedShift = (!stripCenters.isEmpty() && currentStripIndex >= 0 && currentStripIndex < stripCenters.size())
                            ? getActiveStripShift()
                            : (sweepAlongX ? mc.player.getZ() : mc.player.getX());
                    this.stripPauseCount++;
                }
            }
            releaseKeys(mc, true, pausedByEating && mc.screen == null);
            lastMovedMs = now;
            return;
        }

        // Pulihkan posisi jika karakter sempat meluncur saat jeda Auto Eat / GUI
        if (wasPaused) {
            wasPaused = false;
            if (!Double.isNaN(pauseSavedSweep) && !Double.isNaN(pauseSavedShift)
                    && (state == FarmState.SWEEP_STRIP
                        || state == FarmState.START_EDGE_CLICK
                        || state == FarmState.END_EDGE_CLICK)) {
                double savedX = sweepAlongX ? pauseSavedSweep : pauseSavedShift;
                double savedZ = sweepAlongX ? pauseSavedShift : pauseSavedSweep;
                double coasted = Math.hypot(mc.player.getX() - savedX, mc.player.getZ() - savedZ);
                this.pauseSavedSweep = Double.NaN;
                this.pauseSavedShift = Double.NaN;
                if (coasted > 0.45) {
                    setTargetXZFromAxes(sweepAlongX ? savedX : savedZ, sweepAlongX ? savedZ : savedX);                    notifyFarm(mc,
                            "§e✦ Kembali ke titik sebelum jeda (meluncur " + String.format("%.1f", coasted) + " blk)...",
                            0xFFFFCC44, 3000L);

                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }
            } else {
                this.pauseSavedSweep = Double.NaN;
                this.pauseSavedShift = Double.NaN;
            }
        }

        // Inisialisasi sesi saat baru dinyalakan
        if (state == FarmState.IDLE) {
            startFarmSession(mc, cfg, now);
            return;
        }

        // Failsafe durability Hoe kritis (< 3%)
        ItemStack held = mc.player.getMainHandItem();
        if (!held.isEmpty() && held.isDamageableItem() && held.getMaxDamage() > 0) {
            int rem = Math.max(0, held.getMaxDamage() - held.getDamageValue());
            double pct = (rem * 100.0) / held.getMaxDamage();
            if (pct <= 3.0 && !cfg.presetAutoRepairEnabled) {
                stop(mc, "§c✦ Auto Farm berhenti: Durability Hoe kritis (<3%)!", true);
                return;
            }
        }

        // Failsafe keluar area kalibrasi jauh (misal kena teleport server)
        double marginOut = 4.5;
        if (mc.player.getX() < cfg.getAutoFarmMinX() - marginOut
                || mc.player.getX() > cfg.getAutoFarmMaxX() + 1.0 + marginOut
                || mc.player.getZ() < cfg.getAutoFarmMinZ() - marginOut
                || mc.player.getZ() > cfg.getAutoFarmMaxZ() + 1.0 + marginOut) {
            stop(mc, "§c✦ Auto Farm berhenti: Karakter keluar dari area ladang!", true);
            return;
        }

        switch (state) {
            case MOVE_TO_START_CORNER -> tickMoveToTarget(mc, cfg, now, true);
            case MOVE_TO_STRIP_START -> tickMoveToTarget(mc, cfg, now, false);
            case ROTATE_SMOOTH -> tickSmoothRotate(mc, cfg, now);
            case START_EDGE_CLICK -> tickEdgeClick(mc, cfg, now, true);
            case SWEEP_STRIP -> tickSweepStrip(mc, cfg, now);
            case MID_STRIP_RECOVER -> tickMidStripRecover(mc, cfg, now);
            case END_EDGE_CLICK -> tickEdgeClick(mc, cfg, now, false);
            case WAIT_SELL_SETTLE -> tickWaitSellSettle(mc, cfg, now);
            case FINAL_SELL_COMPLETE -> finishWithLayerAuditSummary(mc, cfg, now);
            default -> {
            }
        }
    }

    // ==================== SESSION INITIALIZATION ====================
    private void startFarmSession(Minecraft mc, ModConfig cfg, long now) {
        if (!cfg.hasAutoFarmArea()) {
            stop(mc, "§c✦ Area belum dikalibrasi! Aktifkan Setup Gold & Shift+Klik P1/P2.", false);
            return;
        }

        // Gunakan koordinat P1–P2 persis tanpa auto-trim diam-diam agar tidak pernah menggeser tepi 1 blok!
        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();

        double minX = rawMinX;
        double maxX = rawMaxX + 1.0;
        double minZ = rawMinZ;
        double maxZ = rawMaxZ + 1.0;

        double px = mc.player.getX();
        double pz = mc.player.getZ();

        // Validasi apakah pemain berada di dalam (atau tepat di tepi) kotak ladang
        if (px < minX - 2.5 || px > maxX + 2.5 || pz < minZ - 2.5 || pz > maxZ + 2.5) {
            stop(mc, "§c✦ Masuk ke area kebun P1–P2 dulu sebelum menyalakan Auto Farm!", false);
            return;
        }

        // Deteksi Y permukaan farmland akurat di dalam area P1-P2 (tetap akurat meski Start dari pinggiran stone brick!)
        this.lockedFloorY = findFloorSurfaceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ);
        this.lockedFloorBlockY = (int) Math.floor(this.lockedFloorY - 0.5);

        // Pemetaan awal 1 layer penuh: bedakan farmland vs blok air/slab/stair/trapdoor/obstacle agar tidak pernah salah hit air!
        buildFloorObstacleMap(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);

        // Deteksi tinggi langit-langit lantai ini (misal sea lantern / lantai atas) agar tidak mentok & memantul naik-turun!
        double ceilingY = findCeilingClearanceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);
        double minSafeFlyY = this.lockedFloorY + 0.22;
        this.lockedMaxFlyY = Math.max(minSafeFlyY + 0.15, Math.min(this.lockedFloorY + 1.45, ceilingY - 1.92));

        // Mode Fly: pastikan player sedang terbang jika memilih mode FLY
        if ("FLY".equals(cfg.presetAutoFarmMoveMode) && !mc.player.getAbilities().flying) {
            if (!mc.player.getAbilities().mayfly) {
                notifyFarm(mc, "§e✦ /fly belum aktif — berjalan otomatis dengan mode Lari.", 0xFFFFCC44, 4500L);
            }
        }

        double optimalFlyY = Math.max(minSafeFlyY, Math.min(this.lockedMaxFlyY, this.lockedFloorY + 0.42));
        if (mc.player.getAbilities().flying) {
            if (cfg.presetAutoFarmOptimalFlyHeight) {
                // #4. Ketinggian terbang optimal (+0.42 blok di atas farmland): bebas sentuh tanah & aman di dalam reach 4.5 blok!
                this.lockedFlyY = optimalFlyY;
            } else {
                double curY = mc.player.getY();
                this.lockedFlyY = Math.max(minSafeFlyY, Math.min(this.lockedMaxFlyY, curY));
            }
        } else {
            this.lockedFlyY = optimalFlyY;
        }
        this.wasJumpDown = mc.options.keyJump.isDown();
        this.lastJumpReleaseMs = 0L;
        this.flyLiftUntilMs = 0L;

        // Tentukan sumbu sapu utama = sisi terpanjang kotak (jumlah belokan paling sedikit)
        double lenX = maxX - minX;
        double lenZ = maxZ - minZ;
        this.sweepAlongX = (lenX >= lenZ);

        if (sweepAlongX) {
            this.sweepMin = minX;
            this.sweepMax = maxX;
            this.shiftMin = minZ;
            this.shiftMax = maxZ;
        } else {
            this.sweepMin = minZ;
            this.sweepMax = maxZ;
            this.shiftMin = minX;
            this.shiftMax = maxX;
        }

        // Deteksi sudut terdekat dari 4 sudut kotak (bebas mulai dari sudut mana saja!)
        double pSweep = sweepAlongX ? px : pz;
        double pShift = sweepAlongX ? pz : px;
        this.sweepStartDir = (Math.abs(pSweep - sweepMin) <= Math.abs(pSweep - sweepMax)) ? 1 : -1;
        this.shiftDirection = (Math.abs(pShift - shiftMin) <= Math.abs(pShift - shiftMax)) ? 1 : -1;
        this.currentSweepDir = this.sweepStartDir;

        // Deteksi jenis tanaman di lantai ini (All Crops)
        this.activeCrop = detectFloorCrop(mc, cfg, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);

        // Tentukan fase awal & rapikan batas sektor agar jika lantai sudah terpanen sebagian di pinggir,
        // sektor langsung sejajar tepat di baris matang pertama (Strip 1 selalu di tengah 3 baris penuh!)
        this.phase = "PLANT".equals(cfg.presetAutoFarmCycleMode) ? Phase.PLANT : Phase.HARVEST;
        double alignedHarvestStart = (shiftDirection > 0) ? shiftMin : shiftMax;
        int alignedSkippedLeadRows = 0;
        if (this.phase == Phase.HARVEST) {
            alignedSkippedLeadRows = findAlignedLeadingYoungRowCount(mc, this.lockedFloorBlockY);
            if (alignedSkippedLeadRows > 0 && alignedSkippedLeadRows < (int) Math.round(shiftMax - shiftMin)) {
                alignedHarvestStart = (shiftDirection > 0)
                        ? (shiftMin + alignedSkippedLeadRows)
                        : (shiftMax - alignedSkippedLeadRows);
            } else {
                alignedSkippedLeadRows = 0;
            }
        }

        // Hitung pembagian sektor otomatis sesuai kapasitas tas & kebutuhan bibit
        buildSectors(mc, cfg, alignedHarvestStart);
        this.currentSectorIndex = 0;
        this.earlyPlantTriggered = false;
        this.resumeHarvestStripIndex = -1;
        this.resumeHarvestSweepCoord = Double.NaN;
        this.partialPlantSweepBound = Double.NaN;
        this.sectorPlantedUpToShift = Double.NaN;
        this.earlyPlantCountInSector = 0;
        this.currentStripRevisits = 0;
        this.sectorVerifyPasses = 0;
        this.lastExhaustedStripIndex = -1;
        this.revisitSlowMode = false;
        this.revisitEndSweep = Double.NaN;
        this.activeFlightShift = Double.NaN;
        this.deferredYoungStripCenters.clear();
        this.deferredJustHarvestedCenters.clear();
        this.fullModePlantOnlyFallback = false;
        this.currentStripNeedsArrivalMaturityCheck = false;
        this.deferredEmptyStripCenters.clear();
        this.deferredRecheckMode = false;
        this.deferredRecheckPasses = 0;
        this.deferredEmptyPlantMode = false;
        this.deferredEmptyPlantPasses = 0;
        this.navIsTransitMode = false;
        this.midRecoverTargetSweep = Double.NaN;
        this.midRecoverTargetShift = Double.NaN;
        this.midRecoverResumeShift = Double.NaN;
        this.midRecoverCountInStrip = 0;
        this.midRecoverCooldownUntilMs = 0L;
        this.layerAuditMode = false;
        this.layerAuditPasses = 0;
        this.layerAuditJustHarvestedCenters.clear();
        this.pendingFinalSellBeforeStop = false;
        this.finalSellSucceeded = false;
        this.edgeCloseTicks = 0;
        this.edgeClicksFired = 0;
        this.wasPaused = false;
        this.pauseSavedSweep = Double.NaN;
        this.pauseSavedShift = Double.NaN;
        resetStripTelemetry();
        this.consecutiveFailedSells = 0;
        this.sellBackoffUntilMs = 0L;
        this.pendingSellCommand = null;
        this.lastAttemptedSellCommand = null;
        this.lastHarvestPulseMs = 0L;
        this.lastHarvestPulsePos = null;
        this.lastPlantPulseMs = 0L;
        this.lastObservedCropInvCount = countItemInventoryAndHotbar(mc.player.getInventory(), this.activeCrop.cropItem);
        this.lastYieldTrackSweep = Double.NaN;
        this.sessionHarvestedBlocksEst = 0.0;
        this.sessionCropsCollected = 0;

        // Catat baris muda di depan (jika start di lantai setengah terpanen) ke antrean cek-ulang & isi-kosong
        if (alignedSkippedLeadRows > 0) {
            double rawStartEdge = (shiftDirection > 0) ? shiftMin : shiftMax;
            List<Double> leadStrips = buildExactStripCenters(rawStartEdge, alignedHarvestStart, cfg.presetAutoFarmHarvestStep);
            for (double lc : leadStrips) {
                recordSkippedYoungStrip(mc, cfg, lc);
            }
        }

        setupSectorPlan(cfg, this.currentSectorIndex, this.phase);

        // Smart Maturity Guard: JANGAN PERNAH memanen strip/lantai yang sudah dipanen / masih bibit muda (<35% matang)!
        int skippedStrips = (alignedSkippedLeadRows > 0)
                ? Math.max(1, (int) Math.ceil(alignedSkippedLeadRows / (double) Math.max(1, cfg.presetAutoFarmHarvestStep)))
                : 0;
        if (this.phase == Phase.HARVEST) {
            int skipResult = findFirstHarvestableStrip(mc, cfg, this.lockedFloorBlockY);
            if (skipResult < 0) {
                // B. Seluruh lantai tidak punya strip yang matang (>=35%):
                // Jika mode FULL dan masih ada farmland kosong yang belum ditanam, jalankan mode fallback TANAM untuk SEMUA sektor!
                if ("FULL".equals(cfg.presetAutoFarmCycleMode)) {
                    int emptyOnFloor = countEmptyFarmlandInBand(mc, shiftMin, shiftMax);
                    if ((emptyOnFloor >= 1 || emptyOnFloor < 0) && countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) > 0) {
                        this.fullModePlantOnlyFallback = true;
                        this.phase = Phase.PLANT;
                        this.sectorPlantedUpToShift = Double.NaN;
                        buildSectors(mc, cfg, (shiftDirection > 0) ? shiftMin : shiftMax);
                        boolean foundPlantSector = false;
                        for (int sIdx = 0; sIdx < sectors.size(); sIdx++) {
                            this.currentSectorIndex = sIdx;
                            setupSectorPlan(cfg, sIdx, Phase.PLANT);
                            if (advanceToNextUnplantedStrip(mc, cfg)) {
                                foundPlantSector = true;
                                break;
                            }
                        }
                        if (foundPlantSector) {
                            notifyFarm(mc, "§b✦ Tanaman masih muda — langsung menanam farmland kosong di semua sektor!", 0xFF66EEFF, 5000L);
                        } else {
                            this.fullModePlantOnlyFallback = false;
                            stop(mc, "§e✦ Lantai ini sudah dipanen & belum matang — tidak ada yang perlu dipanen!", true);
                            return;
                        }
                    } else {
                        stop(mc, "§e✦ Lantai ini sudah dipanen / masih bibit muda — tidak ada strip siap panen!", true);
                        return;
                    }
                } else {
                    stop(mc, "§e✦ Lantai ini sudah dipanen / masih bibit muda — tidak ada strip siap panen!", true);
                    return;
                }
            } else {
                skippedStrips += skipResult;
            }
        } else {
            // Mode PLANT saja: lewati strip yang sudah penuh tanaman
            if (!advanceToNextUnplantedStrip(mc, cfg)) {
                stop(mc, "§a✔ Seluruh lantai ini sudah tertanam penuh!", true);
                return;
            }
        }

        // #5. Audit menyeluruh 1 layer saat Start untuk laporan awal & cek kecukupan bibit
        LayerAuditResult startAudit = auditFullLayer(mc);

        // Selalu mulai dari ujung (X/Z) TERDEKAT dari posisi pemain + transit maju Sprint-Fly bila jauh!
        this.currentSweepDir = chooseNearestSweepDir(mc);
        double startSweep = getStripEdgeCoord(currentSweepDir, true);
        double startShift = resolveFlightShiftForCurrentStrip(mc, cfg);
        setTargetXZFromAxes(startSweep, startShift);
        this.lastNavSweepTarget = startSweep;

        this.lastMoveCheckX = px;
        this.lastMoveCheckZ = pz;
        this.lastMovedMs = now;
        this.moveStateStartMs = now;
        beginMoveToStripTarget(mc, cfg, now, true);

        boolean queuedPreSell = false;
        // Jika saat mulai panen tas sudah penuh / hampir penuh dengan hasil panen, JUAL DULU sebelum mulai panen!
        if (this.phase == Phase.HARVEST) {
            int emptyNow = countEmptySlots(mc.player.getInventory());
            if (emptyNow <= cfg.presetAutoFarmSafeEmptySlots) {
                String preSellCmd = pickBestSellCommandForInventory(mc, cfg);
                if (preSellCmd != null) {
                    queuedPreSell = queueSmartSell(mc, preSellCmd, emptyNow, now, FarmState.ROTATE_SMOOTH, true);
                }
            }
        }

        String modeDesc = switch (cfg.presetAutoFarmCycleMode) {
            case "PLANT" -> "Tanam";
            case "HARVEST" -> "Panen";
            default -> "Siklus Penuh";
        };
        String extra = "";
        if (skippedStrips > 0) extra += " [Skip " + skippedStrips + " strip muda]";
        if (queuedPreSell) extra += " [Jual dulu]";
        if (this.phase == Phase.PLANT && startAudit.emptyFarmland() > 0 && startAudit.seedsInInventory() < startAudit.emptyFarmland()) {
            extra += " [⚠ Bibit " + startAudit.seedsInInventory() + "/" + startAudit.emptyFarmland() + "]";
        }
        String shiftAx = sweepAlongX ? "Z" : "X";
        int activeStep = (this.phase == Phase.PLANT) ? cfg.presetAutoFarmPlantStep : cfg.presetAutoFarmHarvestStep;
        appendFarmLog(String.format(
                "=== SESSION START | mode=%s crop=%s P1=(%d,%d) P2=(%d,%d) stepH=%d stepP=%d sectors=%d skippedYoung=%d flyY=%.2f(%s) | Map(farm=%d waterObs=%d) | Layer(farmland=%d mature=%d young=%d empty=%d seeds=%d unloaded=%d) ===",
                cfg.presetAutoFarmCycleMode, activeCrop.displayName,
                cfg.presetAutoFarmP1X, cfg.presetAutoFarmP1Z,
                cfg.presetAutoFarmP2X, cfg.presetAutoFarmP2Z,
                cfg.presetAutoFarmHarvestStep, cfg.presetAutoFarmPlantStep,
                sectors.size(), skippedStrips, this.lockedFlyY,
                cfg.presetAutoFarmOptimalFlyHeight ? "OPT" : "MAN",
                mappedFarmlandCount, mappedObstacleCount,
                startAudit.totalFarmland(), startAudit.matureCrops(), startAudit.youngCrops(),
                startAudit.emptyFarmland(), startAudit.seedsInInventory(), startAudit.unloadedBlocks()
        ), true);
        notifyFarm(mc,
                String.format("§a✦ Farm (%s • %s) | Step=%d | %s=%.1f | FlyY=%.2f%s",
                        modeDesc, activeCrop.displayName, activeStep, shiftAx, startShift,
                        this.lockedFlyY, extra),
                0xFF44FF66, 6000L);
    }

    private double getStripEdgeCoord(int sweepDir, boolean isStartEdge) {
        // Tepat di tengah blok pertama / terakhir sepanjang sumbu sapu (0.50 dari tepi luar blok)
        double edgeInset = 0.50;
        if (isStartEdge) {
            return (sweepDir > 0) ? (sweepMin + edgeInset) : (sweepMax - edgeInset);
        } else {
            return (sweepDir > 0) ? (sweepMax - edgeInset) : (sweepMin + edgeInset);
        }
    }

    /**
     * Memilih arah sapu (+1 atau -1) sehingga titik awal strip SELALU berada di ujung
     * yang paling dekat dengan posisi pemain sekarang (0 blok terbang balik sia-sia ke ujung seberang!).
     */
    private int chooseNearestSweepDir(Minecraft mc) {
        if (mc == null || mc.player == null) {
            return currentSweepDir;
        }
        double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        double distToMin = Math.abs(curSweep - (sweepMin + 0.50));
        double distToMax = Math.abs(curSweep - (sweepMax - 0.50));
        return (distToMin <= distToMax) ? 1 : -1;
    }

    private boolean isMatureCropState(BlockState st) {
        if (st == null) return false;
        Block b = st.getBlock();
        if (b instanceof CropBlock crop) {
            return crop.isMaxAge(st);
        }
        if (b instanceof NetherWartBlock) {
            return st.getValue(NetherWartBlock.AGE) >= 3;
        }
        return false;
    }

    /**
     * A & D. Memindai SELURUH blok di lapisan crop (floorY + 1) sepanjang 1 strip secara eksak,
     * sekaligus menghitung blok di chunk yang belum dimuat (unloadedSpots) agar tidak salah menilai kematangan!
     */
    private StripMatureScan scanStripMatureExact(Minecraft mc, double centerShift, int step, int floorY) {
        if (mc == null || mc.level == null) {
            return new StripMatureScan(0, 0, 1, 0.0, 0, 0, centerShift, Double.NaN, Double.NaN);
        }
        int halfR = step / 2;
        int rowCount = halfR * 2 + 1;
        int[] rowFarmSpots = new int[rowCount];
        int[] rowMatureSpots = new int[rowCount];

        int cShiftBlock = (int) Math.floor(centerShift);
        int sMin = (int) Math.floor(sweepMin);
        int sMax = (int) Math.floor(sweepMax) - 1;
        int cropY = floorY + 1;

        int totalFarmSpots = 0;
        int matureCount = 0;
        int unloadedSpots = 0;
        double minMatSw = Double.POSITIVE_INFINITY;
        double maxMatSw = Double.NEGATIVE_INFINITY;

        for (int s = sMin; s <= sMax; s++) {
            for (int off = -halfR; off <= halfR; off++) {
                int rIdx = off + halfR;
                int bx = sweepAlongX ? s : (cShiftBlock + off);
                int bz = sweepAlongX ? (cShiftBlock + off) : s;
                BlockPos floorPos = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(floorPos)) {
                    unloadedSpots++;
                    continue;
                }
                BlockState floorSt = mc.level.getBlockState(floorPos);
                BlockState cropSt = mc.level.getBlockState(new BlockPos(bx, cropY, bz));
                if (isCropState(cropSt)) {
                    totalFarmSpots++;
                    rowFarmSpots[rIdx]++;
                    if (isMatureCropState(cropSt)) {
                        matureCount++;
                        rowMatureSpots[rIdx]++;
                        double swCenter = s + 0.5;
                        if (swCenter < minMatSw) minMatSw = swCenter;
                        if (swCenter > maxMatSw) maxMatSw = swCenter;
                    }
                } else if (floorSt.is(Blocks.FARMLAND) || floorSt.is(Blocks.SOUL_SAND)) {
                    totalFarmSpots++;
                    rowFarmSpots[rIdx]++;
                }
            }
        }

        double maxRowRatio = 0.0;
        int centerRowMature = rowMatureSpots[halfR];
        int bestRowMature = centerRowMature;
        int bestOff = 0;

        for (int i = 0; i < rowCount; i++) {
            if (rowFarmSpots[i] > 0) {
                double rRatio = rowMatureSpots[i] / (double) rowFarmSpots[i];
                if (rRatio > maxRowRatio) {
                    maxRowRatio = rRatio;
                }
            }
            int off = i - halfR;
            int cnt = rowMatureSpots[i];
            if (cnt > bestRowMature || (cnt == bestRowMature && Math.abs(off) < Math.abs(bestOff))) {
                bestRowMature = cnt;
                bestOff = off;
            }
        }
        double bestRowShift = (cShiftBlock + bestOff) + 0.5;

        if (matureCount == 0) {
            return new StripMatureScan(0, totalFarmSpots, unloadedSpots, 0.0, 0, 0, centerShift, Double.NaN, Double.NaN);
        }
        return new StripMatureScan(
                matureCount, totalFarmSpots, unloadedSpots,
                maxRowRatio, centerRowMature, bestRowMature, bestRowShift,
                minMatSw, maxMatSw
        );
    }

    private double getActiveStripShift() {
        if (!Double.isNaN(activeFlightShift)) {
            return activeFlightShift;
        }
        if (!stripCenters.isEmpty() && currentStripIndex >= 0 && currentStripIndex < stripCenters.size()) {
            return stripCenters.get(currentStripIndex);
        }
        return 0.0;
    }

    /**
     * Menentukan jalur terbang efektif untuk strip aktif sekarang:
     * saat HARVEST, bila baris tengah sudah kosong sementara baris pinggir strip masih matang,
     * langsung geser jalur ke baris matang agar crosshair menyentuh tanaman dan memicu Harvest IX!
     */
    private double resolveFlightShiftForCurrentStrip(Minecraft mc, ModConfig cfg) {
        if (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size()) {
            this.activeFlightShift = Double.NaN;
            return 0.0;
        }
        double planned = stripCenters.get(currentStripIndex);
        if (phase == Phase.HARVEST) {
            StripMatureScan sc = scanStripMatureExact(mc, planned, cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY);
            this.activeFlightShift = sc.recommendedFlightShift(planned);
        } else {
            this.activeFlightShift = planned;
        }
        return this.activeFlightShift;
    }

    private void recordDeferredYoungStrip(double centerShift) {
        for (double existing : deferredYoungStripCenters) {
            if (Math.abs(existing - centerShift) < 0.25) {
                return;
            }
        }
        deferredYoungStripCenters.add(centerShift);
    }

    private void recordDeferredEmptyStrip(double centerShift) {
        for (double existing : deferredEmptyStripCenters) {
            if (Math.abs(existing - centerShift) < 0.25) {
                return;
            }
        }
        deferredEmptyStripCenters.add(centerShift);
    }

    private boolean isDeferredYoungStrip(double centerShift) {
        for (double existing : deferredYoungStripCenters) {
            if (Math.abs(existing - centerShift) < 0.25) {
                return true;
            }
        }
        return false;
    }

    /**
     * E. Mencatat strip muda yang dilewati ke antrean strip muda, DAN jika masih punya farmland kosong
     * pada mode FULL, ikut mencatat ke antrean terpisah deferredEmptyStripCenters agar pasti ditanami!
     */
    private void recordSkippedYoungStrip(Minecraft mc, ModConfig cfg, double centerShift) {
        recordDeferredYoungStrip(centerShift);
        if ("FULL".equals(cfg.presetAutoFarmCycleMode)
                && stripHasEmptyFarmland(mc, centerShift, cfg.presetAutoFarmHarvestStep)) {
            recordDeferredEmptyStrip(centerShift);
        }
    }

    /**
     * B, D, E. Mencari strip pertama yang siap panen (READY) atau belum termuat (UNKNOWN — akan diverifikasi saat tiba).
     * Strip muda yang dilewati dicatat ke deferredYoungStripCenters (+ deferredEmptyStripCenters bila ada farmland kosong).
     */
    private int findFirstHarvestableStrip(Minecraft mc, ModConfig cfg, int floorY) {
        int step = cfg.presetAutoFarmHarvestStep;
        int firstMatureSec = -1;
        int firstMatureStrip = -1;
        boolean pickedUnknown = false;
        int totalSkipped = 0;

        for (int sIdx = 0; sIdx < sectors.size(); sIdx++) {
            List<Double> plan = computeStripCentersForSector(cfg, sIdx, Phase.HARVEST);
            for (int stIdx = 0; stIdx < plan.size(); stIdx++) {
                double c = plan.get(stIdx);
                StripMaturityStatus st = scanStripMatureExact(mc, c, step, floorY).status();
                if (st == StripMaturityStatus.READY || st == StripMaturityStatus.UNKNOWN) {
                    firstMatureSec = sIdx;
                    firstMatureStrip = stIdx;
                    pickedUnknown = (st == StripMaturityStatus.UNKNOWN);
                    break;
                }
                recordSkippedYoungStrip(mc, cfg, c);
                totalSkipped++;
            }
            if (firstMatureSec >= 0) {
                break;
            }
        }

        if (firstMatureSec < 0) {
            return -1;
        }

        this.currentSectorIndex = firstMatureSec;
        setupSectorPlan(cfg, this.currentSectorIndex, Phase.HARVEST);
        this.currentStripIndex = Math.min(firstMatureStrip, Math.max(0, stripCenters.size() - 1));
        this.currentStripNeedsArrivalMaturityCheck = pickedUnknown;

        // Jika sebagian strip awal di sektor ini sudah terpanen & tertanam penuh (0 farmland kosong), catat batasnya
        if (this.currentStripIndex > 0) {
            double firstHarvestCenter = stripCenters.get(this.currentStripIndex);
            double skippedBoundary = firstHarvestCenter - (shiftDirection * (step / 2.0));
            int emptyInSkipped = countEmptyFarmlandInBand(mc, sectors.get(firstMatureSec).startShift(), skippedBoundary);
            if (emptyInSkipped == 0) {
                this.sectorPlantedUpToShift = skippedBoundary;
            }
        }
        return totalSkipped;
    }

    /**
     * B, D, E. Melewati strip muda (YOUNG) di sektor saat ini sambil mencatatnya (+ mencatat farmland kosong terpisah).
     * Strip UNKNOWN (chunk belum dimuat) didekati dulu lalu diverifikasi ulang saat tiba sebelum dipanen.
     */
    private boolean advanceToNextMatureStripInSector(Minecraft mc, ModConfig cfg) {
        if (phase != Phase.HARVEST) {
            this.currentStripNeedsArrivalMaturityCheck = false;
            return currentStripIndex < stripCenters.size();
        }
        int step = cfg.presetAutoFarmHarvestStep;
        while (currentStripIndex < stripCenters.size()) {
            double c = stripCenters.get(currentStripIndex);
            StripMaturityStatus st = scanStripMatureExact(mc, c, step, this.lockedFloorBlockY).status();
            if (st == StripMaturityStatus.READY) {
                this.currentStripNeedsArrivalMaturityCheck = false;
                return true;
            }
            if (st == StripMaturityStatus.UNKNOWN) {
                this.currentStripNeedsArrivalMaturityCheck = true;
                return true;
            }
            if (!deferredRecheckMode) {
                recordSkippedYoungStrip(mc, cfg, c);
            }
            currentStripIndex++;
        }
        this.currentStripNeedsArrivalMaturityCheck = false;
        return false;
    }

    /**
     * Menghitung berapa baris paling depan (searah shiftDirection) yang sudah terpanen / masih muda (<35% matang)
     * agar sektor panen dimulai sejajar tepat di baris matang pertama (selalu tengah 3 baris penuh!).
     */
    private int findAlignedLeadingYoungRowCount(Minecraft mc, int floorY) {
        if (mc == null || mc.level == null) return 0;
        int totalRows = (int) Math.round(shiftMax - shiftMin);
        int sMin = (int) Math.floor(sweepMin);
        int sMax = (int) Math.floor(sweepMax) - 1;
        int cropY = floorY + 1;
        int firstRowBlk = (shiftDirection > 0) ? (int) Math.floor(shiftMin) : ((int) Math.ceil(shiftMax) - 1);

        int youngLead = 0;
        for (int i = 0; i < totalRows; i++) {
            int rowBlk = firstRowBlk + (shiftDirection * i);
            int farmSpots = 0;
            int matureSpots = 0;
            int unloaded = 0;
            for (int s = sMin; s <= sMax; s++) {
                int bx = sweepAlongX ? s : rowBlk;
                int bz = sweepAlongX ? rowBlk : s;
                BlockPos fp = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(fp)) {
                    unloaded++;
                    continue;
                }
                BlockState fst = mc.level.getBlockState(fp);
                BlockState cst = mc.level.getBlockState(new BlockPos(bx, cropY, bz));
                if (isCropState(cst)) {
                    farmSpots++;
                    if (isMatureCropState(cst)) {
                        matureSpots++;
                    }
                } else if (fst.is(Blocks.FARMLAND) || fst.is(Blocks.SOUL_SAND)) {
                    farmSpots++;
                }
            }
            // Berhenti begitu ketemu baris matang (>=35%) atau chunk belum dimuat (UNKNOWN)
            if (unloaded > 0 || (farmSpots > 0 && (matureSpots / (double) farmSpots) >= 0.35)) {
                break;
            }
            youngLead++;
        }
        return youngLead;
    }

    private void buildSectors(Minecraft mc, ModConfig cfg, double startShiftCursor) {
        sectors.clear();
        int longLen = (int) Math.round(sweepMax - sweepMin);
        double limit = (shiftDirection > 0) ? shiftMax : shiftMin;
        double cursor = Math.max(shiftMin, Math.min(shiftMax, startShiftCursor));
        int shortLen = Math.max(1, (int) Math.round(Math.abs(limit - cursor)));

        if ("HARVEST".equals(cfg.presetAutoFarmCycleMode) || "PLANT".equals(cfg.presetAutoFarmCycleMode)) {
            // Mode 1 fase saja -> 1 sektor mencakup seluruh area aktif
            sectors.add(new SectorRange(cursor, limit, shortLen, shortLen * longLen));
            return;
        }

        int usableSlots = countUsableCropSlots(mc.player.getInventory(), activeCrop);
        int secWidth = computeOptimalSectorWidth(
                shortLen, longLen,
                cfg.presetAutoFarmHarvestStep,
                cfg.presetAutoFarmPlantStep,
                usableSlots
        );

        while (Math.abs(limit - cursor) > 0.5) {
            double rem = Math.abs(limit - cursor);
            double w = Math.min(rem, secWidth);
            // Jika sisa terlalu tipis (< plantStep), gabungkan ke sektor ini selama tidak melampaui budget ekstrem
            if (rem - w > 0.1 && rem - w < cfg.presetAutoFarmPlantStep) {
                w = rem;
            }
            double next = cursor + shiftDirection * w;
            int wInt = (int) Math.round(w);
            sectors.add(new SectorRange(cursor, next, wInt, wInt * longLen));
            cursor = next;
        }
    }

    /**
     * Menghitung pusat strip presisi tepat selebar AoE (stride = step) dan SELALU tepat di tengah blok (x.5),
     * sehingga tiap strip selalu berada di tengah 3 baris penuh (3x3) atau 5 baris penuh (5x5) tanpa menumpuk baris kosong!
     * - Step 3 (3x3): jarak antar strip = 3 blok (misal 787.5, 784.5, 781.5, 778.5)
     * - Step 5 (5x5): jarak antar strip = 5 blok (misal 779.5, 784.5, 786.5)
     */
    private List<Double> buildExactStripCenters(double startEdge, double endEdge, int step) {
        return buildExactStripCenters(startEdge, endEdge, step, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    private List<Double> buildExactStripCenters(double startEdge, double endEdge, int step, int clampMinBlk, int clampMaxBlk) {
        List<Double> centers = new ArrayList<>();
        double span = Math.abs(endEdge - startEdge);
        if (span < 0.5) {
            return centers;
        }
        int radius = Math.max(0, step / 2);
        int stride = Math.max(1, step);

        if (endEdge >= startEdge) {
            int startBlk = (int) Math.floor(startEdge);
            int endBlk = (int) Math.ceil(endEdge) - 1;
            if (endBlk < startBlk) {
                return centers;
            }
            // Jika lebar pita <= lebar AoE (misal sisa 3 baris utk Planter 5x5): taruh tepat di tengah & clamp di dalam sektor!
            if ((endBlk - startBlk + 1) <= step) {
                int midBlk = (startBlk + endBlk) / 2;
                if (clampMinBlk <= clampMaxBlk) {
                    midBlk = Math.max(clampMinBlk, Math.min(clampMaxBlk, midBlk));
                }
                centers.add(midBlk + 0.5);
                return centers;
            }
            int firstBlk = Math.min(endBlk, startBlk + radius);
            int lastBlk = Math.max(startBlk, endBlk - radius);
            int b = firstBlk;
            while (b < lastBlk) {
                centers.add(b + 0.5);
                b += stride;
            }
            if (centers.isEmpty() || Math.abs((lastBlk + 0.5) - centers.get(centers.size() - 1)) > 0.1) {
                centers.add(lastBlk + 0.5);
            }
        } else {
            int startBlk = (int) Math.ceil(startEdge) - 1;
            int endBlk = (int) Math.floor(endEdge);
            if (startBlk < endBlk) {
                return centers;
            }
            if ((startBlk - endBlk + 1) <= step) {
                int midBlk = (startBlk + endBlk) / 2;
                if (clampMinBlk <= clampMaxBlk) {
                    midBlk = Math.max(clampMinBlk, Math.min(clampMaxBlk, midBlk));
                }
                centers.add(midBlk + 0.5);
                return centers;
            }
            int firstBlk = Math.max(endBlk, startBlk - radius);
            int lastBlk = Math.min(startBlk, endBlk + radius);
            int b = firstBlk;
            while (b > lastBlk) {
                centers.add(b + 0.5);
                b -= stride;
            }
            if (centers.isEmpty() || Math.abs((lastBlk + 0.5) - centers.get(centers.size() - 1)) > 0.1) {
                centers.add(lastBlk + 0.5);
            }
        }
        return centers;
    }

    private List<Double> computeStripCentersForSector(ModConfig cfg, int sectorIdx, Phase targetPhase) {
        SectorRange sec = sectors.get(sectorIdx);
        int step = (targetPhase == Phase.PLANT) ? cfg.presetAutoFarmPlantStep : cfg.presetAutoFarmHarvestStep;
        int radius = Math.max(0, step / 2);

        double startEdge = sec.startShift();
        if (targetPhase == Phase.PLANT && !Double.isNaN(sectorPlantedUpToShift)) {
            startEdge = sectorPlantedUpToShift;
        }
        double endEdge = sec.endShift();
        if (Math.abs(endEdge - startEdge) < 0.5) {
            return new ArrayList<>();
        }

        // Clamp strip di dalam batas sektor agar Planter 5x5 tidak meluber keluar ke sektor sebelah!
        int secLowBlk = (int) Math.floor(Math.min(sec.startShift(), sec.endShift()));
        int secHighBlk = (int) Math.ceil(Math.max(sec.startShift(), sec.endShift())) - 1;
        int clampMin = (secHighBlk - secLowBlk + 1 >= step) ? (secLowBlk + radius) : secLowBlk;
        int clampMax = (secHighBlk - secLowBlk + 1 >= step) ? (secHighBlk - radius) : secHighBlk;

        // Di siklus FULL fase TANAM, sapu balik dari endEdge ke startEdge agar dekat dari posisi akhir panen
        if (targetPhase == Phase.PLANT && "FULL".equals(cfg.presetAutoFarmCycleMode)) {
            return buildExactStripCenters(endEdge, startEdge, step, clampMin, clampMax);
        }
        return buildExactStripCenters(startEdge, endEdge, step, clampMin, clampMax);
    }

    private void setupSectorPlan(ModConfig cfg, int sectorIdx, Phase targetPhase) {
        SectorRange sec = sectors.get(sectorIdx);
        stripCenters.clear();
        stripCenters.addAll(computeStripCentersForSector(cfg, sectorIdx, targetPhase));

        this.currentStripIndex = 0;
        this.sectorHarvestedStrips = 0;
        this.sectorSeedNeeded = (int) Math.ceil(sec.estimatedBlocks() * 1.05);
    }

    /**
     * Membuat daftar strip tanam HANYA untuk pita [fromShift .. toShift] yang BELUM PERNAH ditanam,
     * menyapu balik dari toShift menuju fromShift (tidak pernah mengulang pita yang sudah ada tanamannya).
     */
    private void setupPartialPlantPlan(ModConfig cfg, int sectorIdx, double fromShift, double toShift) {
        SectorRange sec = sectors.get(sectorIdx);
        int step = cfg.presetAutoFarmPlantStep;
        stripCenters.clear();

        double secLow = Math.min(sec.startShift(), sec.endShift());
        double secHigh = Math.max(sec.startShift(), sec.endShift());
        double clampedFrom = Math.max(secLow, Math.min(secHigh, fromShift));
        double clampedTo = Math.max(secLow, Math.min(secHigh, toShift));

        stripCenters.addAll(buildExactStripCenters(clampedTo, clampedFrom, step));
        this.currentStripIndex = 0;
    }

    /**
     * A. Menghitung jumlah blok farmland kosong secara MENYELURUH (setiap blok, tanpa sampling!) dalam pita [shiftA .. shiftB].
     * Mengembalikan jumlah eksak bila seluruh chunk termuat, estimasi proporsional bila sebagian belum dimuat, atau -1 bila 0 chunk termuat.
     */
    private int countEmptyFarmlandInBand(Minecraft mc, double shiftA, double shiftB) {
        if (mc == null || mc.level == null) return -1;
        int floorY = this.lockedFloorBlockY;
        int shMin = (int) Math.floor(Math.min(shiftA, shiftB));
        int shMax = (int) Math.ceil(Math.max(shiftA, shiftB)) - 1;
        int swMin = (int) Math.floor(sweepMin);
        int swMax = (int) Math.floor(sweepMax) - 1;
        if (shMax < shMin || swMax < swMin) return 0;

        int loadedTotal = 0;
        int unloadedTotal = 0;
        int emptyCount = 0;

        for (int sh = shMin; sh <= shMax; sh++) {
            for (int sw = swMin; sw <= swMax; sw++) {
                int bx = sweepAlongX ? sw : sh;
                int bz = sweepAlongX ? sh : sw;
                BlockPos base = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(base)) {
                    unloadedTotal++;
                    continue;
                }
                loadedTotal++;
                if (isEmptyFarmlandColumn(mc, bx, bz, floorY)) {
                    emptyCount++;
                }
            }
        }

        if (loadedTotal == 0) {
            return -1;
        }
        if (unloadedTotal == 0) {
            return emptyCount;
        }
        return (int) Math.round((emptyCount / (double) loadedTotal) * (loadedTotal + unloadedTotal));
    }

    /**
     * A. Pemeriksaan MENYELURUH (setiap blok, tanpa sampling!) apakah 1 strip tanam masih memiliki farmland kosong.
     * Jika masih ada 1 blok kosong saja atau ada chunk yang belum dimuat, mengembalikan true agar strip TIDAK pernah salah dilewati!
     */
    private boolean stripHasEmptyFarmland(Minecraft mc, double centerShift, int step) {
        if (mc == null || mc.level == null) return true;
        int floorY = this.lockedFloorBlockY;
        int halfR = step / 2;
        int cShiftBlock = (int) Math.floor(centerShift);
        int swMin = (int) Math.floor(sweepMin);
        int swMax = (int) Math.floor(sweepMax) - 1;

        boolean anyUnloaded = false;
        for (int sw = swMin; sw <= swMax; sw++) {
            for (int off = -halfR; off <= halfR; off++) {
                int bx = sweepAlongX ? sw : (cShiftBlock + off);
                int bz = sweepAlongX ? (cShiftBlock + off) : sw;
                BlockPos p = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(p)) {
                    anyUnloaded = true;
                    continue;
                }
                if (isEmptyFarmlandColumn(mc, bx, bz, floorY)) {
                    return true;
                }
            }
        }
        return anyUnloaded;
    }

    /**
     * #2 & #3. Memindai SELURUH blok sepanjang 1 strip TANAM secara eksak (tanpa sampling)
     * untuk mendeteksi setiap blok farmland kosong yang terlewat + baris & rentang sweep terbaik untuk revisit!
     */
    private StripEmptyScan scanStripEmptyExact(Minecraft mc, double centerShift, int step, int floorY) {
        if (mc == null || mc.level == null) {
            return new StripEmptyScan(0, 0, 1, 0, 0, centerShift, Double.NaN, Double.NaN);
        }
        int halfR = step / 2;
        int rowCount = halfR * 2 + 1;
        int[] rowEmptySpots = new int[rowCount];

        int cShiftBlock = (int) Math.floor(centerShift);
        int shBoundMin = (int) Math.floor(shiftMin);
        int shBoundMax = (int) Math.ceil(shiftMax) - 1;
        // Jika berada di sektor reguler (bukan layerAudit/deferred), batasi scan di dalam batas sektor agar tidak meluber!
        if (!layerAuditMode && !deferredRecheckMode && !deferredEmptyPlantMode
                && !sectors.isEmpty() && currentSectorIndex >= 0 && currentSectorIndex < sectors.size()) {
            SectorRange sec = sectors.get(currentSectorIndex);
            shBoundMin = Math.max(shBoundMin, (int) Math.floor(Math.min(sec.startShift(), sec.endShift())));
            shBoundMax = Math.min(shBoundMax, (int) Math.ceil(Math.max(sec.startShift(), sec.endShift())) - 1);
        }

        int sMin = (int) Math.floor(sweepMin);
        int sMax = (int) Math.floor(sweepMax) - 1;

        int totalFarmSpots = 0;
        int emptyCount = 0;
        int unloadedSpots = 0;
        double minEmpSw = Double.POSITIVE_INFINITY;
        double maxEmpSw = Double.NEGATIVE_INFINITY;

        for (int s = sMin; s <= sMax; s++) {
            for (int off = -halfR; off <= halfR; off++) {
                int shBlk = cShiftBlock + off;
                if (shBlk < shBoundMin || shBlk > shBoundMax) {
                    continue;
                }
                int bx = sweepAlongX ? s : shBlk;
                int bz = sweepAlongX ? shBlk : s;
                BlockPos floorPos = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(floorPos)) {
                    unloadedSpots++;
                    continue;
                }
                BlockState floorSt = mc.level.getBlockState(floorPos);
                if (floorSt.is(Blocks.FARMLAND) || floorSt.is(Blocks.SOUL_SAND)) {
                    totalFarmSpots++;
                    BlockState above = mc.level.getBlockState(floorPos.above());
                    if (above.isAir() && !isCropState(above)) {
                        emptyCount++;
                        rowEmptySpots[off + halfR]++;
                        double swCenter = s + 0.5;
                        if (swCenter < minEmpSw) minEmpSw = swCenter;
                        if (swCenter > maxEmpSw) maxEmpSw = swCenter;
                    }
                }
            }
        }

        int centerEmpty = rowEmptySpots[halfR];
        int bestEmpty = centerEmpty;
        int bestOff = 0;
        for (int i = 0; i < rowCount; i++) {
            int off = i - halfR;
            int cnt = rowEmptySpots[i];
            if (cnt > bestEmpty || (cnt == bestEmpty && Math.abs(off) < Math.abs(bestOff))) {
                bestEmpty = cnt;
                bestOff = off;
            }
        }
        double bestRowShift = (cShiftBlock + bestOff) + 0.5;
        if (emptyCount == 0) {
            return new StripEmptyScan(0, totalFarmSpots, unloadedSpots, 0, 0, centerShift, Double.NaN, Double.NaN);
        }
        return new StripEmptyScan(
                emptyCount, totalFarmSpots, unloadedSpots,
                centerEmpty, bestEmpty, bestRowShift,
                minEmpSw, maxEmpSw
        );
    }

    /**
     * #5. Audit menyeluruh 1 layer penuh (setiap blok P1-P2 pada lantai aktif):
     * menghitung total farmland, tanaman matang, tanaman muda, farmland kosong, chunk belum dimuat, dan stok bibit.
     */
    private LayerAuditResult auditFullLayer(Minecraft mc) {
        if (mc == null || mc.level == null || mc.player == null) {
            return new LayerAuditResult(0, 0, 0, 0, 0, 0);
        }
        int floorY = this.lockedFloorBlockY;
        int cropY = floorY + 1;
        int xMin = (int) Math.floor(sweepAlongX ? sweepMin : shiftMin);
        int xMax = (int) Math.floor(sweepAlongX ? sweepMax : shiftMax) - 1;
        int zMin = (int) Math.floor(sweepAlongX ? shiftMin : sweepMin);
        int zMax = (int) Math.floor(sweepAlongX ? shiftMax : sweepMax) - 1;

        int totalFarmland = 0;
        int mature = 0;
        int young = 0;
        int empty = 0;
        int unloaded = 0;

        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                BlockPos fp = new BlockPos(x, floorY, z);
                if (!mc.level.hasChunkAt(fp)) {
                    unloaded++;
                    continue;
                }
                BlockState fst = mc.level.getBlockState(fp);
                if (!fst.is(Blocks.FARMLAND) && !fst.is(Blocks.SOUL_SAND)) {
                    continue;
                }
                totalFarmland++;
                BlockState cst = mc.level.getBlockState(new BlockPos(x, cropY, z));
                if (isCropState(cst)) {
                    if (isMatureCropState(cst)) {
                        mature++;
                    } else {
                        young++;
                    }
                } else if (cst.isAir()) {
                    empty++;
                }
            }
        }
        int seeds = countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem);
        return new LayerAuditResult(totalFarmland, mature, young, empty, unloaded, seeds);
    }

    /**
     * #6. Memulai navigasi cerdas menuju (targetX, targetZ):
     * - Jarak dekat (<= 4.5 blok & tidak di belakang) -> langsung kunci Yaw sapu dan strafe A/D (tanpa putaran ekstra).
     * - Jarak jauh (> 4.5 blok) atau target di belakang -> hitung transitYaw SEKALI saja (anti-muter!),
     *   hadap tujuan, lalu TERBANG MAJU + SPRINT-FLY (21.6 b/s, 2x lebih cepat dari mundur/strafe!).
     */
    private void beginMoveToStripTarget(Minecraft mc, ModConfig cfg, long now, boolean isInitialCorner) {
        this.navFinalSweepYaw = getSweepYaw(currentSweepDir);
        double dx = targetX - mc.player.getX();
        double dz = targetZ - mc.player.getZ();
        double dist = Math.hypot(dx, dz);

        double finalRad = Math.toRadians(navFinalSweepYaw);
        double finalFwdX = -Math.sin(finalRad);
        double finalFwdZ = Math.cos(finalRad);
        double errAlongFinalFwd = dx * finalFwdX + dz * finalFwdZ;

        // Gunakan mode Transit Maju Sprint-Fly jika jarak > 4.5 blok ATAU target ada di belakang karakter (> 1.8 blok)
        boolean useForwardTransit = (dist > 4.5) || (errAlongFinalFwd < -1.8 && dist > 2.2);
        if (useForwardTransit) {
            this.navIsTransitMode = true;
            this.navLockedYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        } else {
            this.navIsTransitMode = false;
            this.navLockedYaw = this.navFinalSweepYaw;
        }
        FarmState moveState = isInitialCorner ? FarmState.MOVE_TO_START_CORNER : FarmState.MOVE_TO_STRIP_START;
        startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, moveState, now);
    }

    /**
     * Memetakan seluruh kotak P1-P2 pada lantai aktif (floorY) untuk memisahkan blok farmland valid
     * vs blok air / waterlogged / slab / stair / trapdoor / carpet / obstacle lainnya secara eksak.
     */
    private void buildFloorObstacleMap(Minecraft mc, int minX, int maxX, int minZ, int maxZ, int floorY) {
        this.floorGridOriginX = minX;
        this.floorGridOriginZ = minZ;
        this.floorGridWidthX = Math.max(1, maxX - minX + 1);
        this.floorGridLengthZ = Math.max(1, maxZ - minZ + 1);
        this.floorGrid = new byte[floorGridWidthX][floorGridLengthZ];
        this.mappedFarmlandCount = 0;
        this.mappedObstacleCount = 0;

        if (mc == null || mc.level == null) {
            return;
        }
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                byte cell = classifyFloorCell(mc, x, z, floorY);
                floorGrid[x - minX][z - minZ] = cell;
                if (cell == CELL_FARMLAND) {
                    mappedFarmlandCount++;
                } else if (cell == CELL_OBSTACLE) {
                    mappedObstacleCount++;
                }
            }
        }
    }

    private byte classifyFloorCell(Minecraft mc, int bx, int bz, int floorY) {
        BlockPos fp = new BlockPos(bx, floorY, bz);
        if (mc == null || mc.level == null || !mc.level.hasChunkAt(fp)) {
            return CELL_UNKNOWN;
        }
        BlockState floorSt = mc.level.getBlockState(fp);
        BlockState aboveSt = mc.level.getBlockState(fp.above());
        if (isWaterCoverState(floorSt) || isWaterCoverState(aboveSt)) {
            return CELL_OBSTACLE;
        }
        if (floorSt.is(Blocks.FARMLAND) || floorSt.is(Blocks.SOUL_SAND)) {
            return CELL_FARMLAND;
        }
        return CELL_OBSTACLE;
    }

    /**
     * Lookup O(1) tipe tile di (bx, bz) dari peta lantai (otomatis resolve jika chunk baru saja dimuat).
     */
    private byte getFloorCell(Minecraft mc, int bx, int bz) {
        if (floorGrid == null) {
            return classifyFloorCell(mc, bx, bz, this.lockedFloorBlockY);
        }
        int ix = bx - floorGridOriginX;
        int iz = bz - floorGridOriginZ;
        if (ix < 0 || ix >= floorGridWidthX || iz < 0 || iz >= floorGridLengthZ) {
            return CELL_OBSTACLE;
        }
        byte cell = floorGrid[ix][iz];
        if (cell == CELL_UNKNOWN) {
            cell = classifyFloorCell(mc, bx, bz, this.lockedFloorBlockY);
            floorGrid[ix][iz] = cell;
        }
        return cell;
    }

    private boolean isObstacleTile(Minecraft mc, int bx, int bz) {
        return getFloorCell(mc, bx, bz) == CELL_OBSTACLE;
    }

    /**
     * Mengecek apakah ada blok air/slab/stair/obstacle pada baris tengah jalur terbang
     * dalam jarak [minAhead .. maxAhead] blok di depan karakter.
     */
    private boolean hasObstacleAheadOnCenterRow(Minecraft mc, double curSweep, double centerShift, double minAhead, double maxAhead) {
        int cShiftBlk = (int) Math.floor(centerShift);
        int sFrom = (int) Math.floor(curSweep + currentSweepDir * minAhead);
        int sTo = (int) Math.floor(curSweep + currentSweepDir * maxAhead);
        int sLow = Math.max((int) Math.floor(sweepMin), Math.min(sFrom, sTo));
        int sHigh = Math.min((int) Math.floor(sweepMax) - 1, Math.max(sFrom, sTo));
        for (int s = sLow; s <= sHigh; s++) {
            int bx = sweepAlongX ? s : cShiftBlk;
            int bz = sweepAlongX ? cShiftBlk : s;
            if (isObstacleTile(mc, bx, bz)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Jika crosshair sedang mengarah ke blok air/slab/stair (atau di atas obstacle),
     * cari blok tanaman MATANG terdekat yang masih berada di depan karakter di strip ini agar kamera
     * menoleh halus langsung ke tanaman matang (bukan memukul air/slab sia-sia!).
     */
    private BlockPos findNearbyMatureBypassForObstacle(Minecraft mc, ModConfig cfg, double curSweep, double plannedShift) {
        if (mc == null || mc.level == null) return null;
        int halfR = cfg.presetAutoFarmHarvestStep / 2;
        int cShiftBlk = (int) Math.floor(plannedShift);
        int cropY = this.lockedFloorBlockY + 1;

        double eyeX = mc.player.getX();
        double eyeY = mc.player.getEyeY();
        double eyeZ = mc.player.getZ();

        int sNear = (int) Math.floor(curSweep + currentSweepDir * 0.5);
        int sFar = (int) Math.floor(curSweep + currentSweepDir * 3.6);
        int sLow = Math.max((int) Math.floor(sweepMin), Math.min(sNear, sFar));
        int sHigh = Math.min((int) Math.floor(sweepMax) - 1, Math.max(sNear, sFar));

        BlockPos best = null;
        double bestDistSq = Double.POSITIVE_INFINITY;
        for (int s = sLow; s <= sHigh; s++) {
            for (int off = -halfR; off <= halfR; off++) {
                int shBlk = cShiftBlk + off;
                int bx = sweepAlongX ? s : shBlk;
                int bz = sweepAlongX ? shBlk : s;
                if (isObstacleTile(mc, bx, bz)) continue;
                BlockPos cp = new BlockPos(bx, cropY, bz);
                if (!mc.level.hasChunkAt(cp)) continue;
                if (!isMatureCropState(mc.level.getBlockState(cp))) continue;
                double ddx = (bx + 0.5) - eyeX;
                double ddy = (cropY + 0.25) - eyeY;
                double ddz = (bz + 0.5) - eyeZ;
                double dSq = ddx * ddx + ddy * ddy + ddz * ddz;
                if (dSq <= 3.8 * 3.8 && dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = cp;
                }
            }
        }
        return best;
    }

    private boolean isEmptyFarmlandColumn(Minecraft mc, int bx, int bz, int floorY) {
        for (int dy = -1; dy <= 1; dy++) {
            BlockPos fp = new BlockPos(bx, floorY + dy, bz);
            BlockState st = mc.level.getBlockState(fp);
            if (st.is(Blocks.FARMLAND) || st.is(Blocks.SOUL_SAND)) {
                BlockState above = mc.level.getBlockState(fp.above());
                return above.isAir() && !isCropState(above);
            }
        }
        return false;
    }

    /**
     * Melewati strip-strip tanam yang 100% sudah terisi tanaman (0 farmland kosong)
     * agar mod tidak pernah bolak-balik terbang menanam di atas wortel yang sudah ada!
     */
    private boolean advanceToNextUnplantedStrip(Minecraft mc, ModConfig cfg) {
        if (phase != Phase.PLANT) {
            return currentStripIndex < stripCenters.size();
        }
        int step = cfg.presetAutoFarmPlantStep;
        while (currentStripIndex < stripCenters.size()) {
            if (stripHasEmptyFarmland(mc, stripCenters.get(currentStripIndex), step)) {
                return true;
            }
            currentStripIndex++;
        }
        return false;
    }

    // ==================== NAVIGATION & SWEEPING (LOCKED-YAW, ZERO SPIN) ====================
    /**
     * Navigasi presisi ke (targetX, targetZ) menggunakan tombol W/S/A/D dengan Yaw terkunci lurus
     * + pengereman prediktif berbasis kecepatan aktual -> 100% bebas kamera muter & bebas kebablasan!
     */
    private void tickMoveToTarget(Minecraft mc, ModConfig cfg, long now, boolean isInitialCorner) {
        applySmoothTrackingCamera(mc, navLockedYaw, cfg.presetAutoFarmPitch, 0.55F);

        double dx = targetX - mc.player.getX();
        double dz = targetZ - mc.player.getZ();
        double dist = Math.hypot(dx, dz);

        double yawRad = Math.toRadians(navLockedYaw);
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        double errFwd = dx * fwdX + dz * fwdZ;
        double errRight = dx * rightX + dz * rightZ;

        Vec3 vel = mc.player.getDeltaMovement();
        double velFwd = vel.x * fwdX + vel.z * fwdZ;
        double velRight = vel.x * rightX + vel.z * rightZ;

        boolean isFlying = mc.player.getAbilities().flying;
        double brakeTicks = getCalibratedBrakeTicks(mc, cfg);
        double sprintLead = getCalibratedSprintLead(mc, cfg);

        double fwdTol = navIsTransitMode ? 0.28 : 0.20;
        double rightTol = navIsTransitMode ? 0.22 : 0.12;
        double velTol = navIsTransitMode ? 0.14 : 0.11;

        boolean arrived = (Math.abs(errFwd) <= fwdTol && Math.abs(errRight) <= rightTol
                && Math.abs(velFwd) <= velTol && Math.abs(velRight) <= velTol)
                || (mc.player.horizontalCollision && dist <= 0.65 && Math.abs(errRight) <= 0.24 && (now - moveStateStartMs) > 300L)
                || (Math.abs(errFwd) <= 0.34 && Math.abs(errRight) <= 0.22 && (now - moveStateStartMs) > 1400L);

        if (arrived) {
            releaseKeys(mc, true, false);
            // D. Jika strip ini sebelumnya berstatus UNKNOWN (chunk belum termuat saat jauh),
            // verifikasi ulang sekarang setelah karakter tiba & chunk termuat sebelum mulai mengklik!
            if (phase == Phase.HARVEST && currentStripNeedsArrivalMaturityCheck
                    && !stripCenters.isEmpty() && currentStripIndex >= 0 && currentStripIndex < stripCenters.size()) {
                this.currentStripNeedsArrivalMaturityCheck = false;
                double curShiftC = stripCenters.get(currentStripIndex);
                StripMatureScan arrivalScan = scanStripMatureExact(mc, curShiftC, cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY);
                if (arrivalScan.status() == StripMaturityStatus.YOUNG) {
                    this.navIsTransitMode = false;
                    appendFarmLog(String.format(
                            "[ARRIVAL_SKIP_YOUNG] Strip %d (%s=%.1f) terkonfirmasi muda (%.1f%%) setelah chunk dimuat",
                            currentStripIndex + 1, sweepAlongX ? "Z" : "X", curShiftC,
                            arrivalScan.totalFarmSpots() > 0 ? arrivalScan.ratio() * 100.0 : 0.0
                    ), false);
                    if (!deferredRecheckMode) {
                        recordSkippedYoungStrip(mc, cfg, curShiftC);
                    }
                    skipConfirmedYoungStripOnArrival(mc, cfg, now);
                    return;
                }
            }
            this.edgeClickTicks = 0;
            this.edgeCloseTicks = 0;
            this.edgeClicksFired = 0;
            this.midRecoverCountInStrip = 0;
            this.midRecoverCooldownUntilMs = now + 250L;
            this.lastMoveCheckX = mc.player.getX();
            this.lastMoveCheckZ = mc.player.getZ();
            this.lastMovedMs = now;

            // #6. Jika barusan selesai transit maju Sprint-Fly, putar halus sekali ke arah sapu lalu langsung mulai panen/tanam!
            if (navIsTransitMode) {
                this.navIsTransitMode = false;
                this.navLockedYaw = this.navFinalSweepYaw;
                startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, FarmState.START_EDGE_CLICK, now);
                return;
            }
            this.state = FarmState.START_EDGE_CLICK;
            return;
        }

        double predFwd = errFwd - velFwd * brakeTicks;
        double predRight = errRight - velRight * brakeTicks;

        boolean pressUp = predFwd > 0.10;
        mc.options.keyUp.setDown(pressUp);
        mc.options.keyDown.setDown(predFwd < -0.10);
        mc.options.keyRight.setDown(predRight > 0.08);
        mc.options.keyLeft.setDown(predRight < -0.08);

        // Aktifkan Sprint-Fly saat terbang, maupun Sprint saat mode SPRINT atau fallback dari FLY (tidak pakai /fly)!
        boolean allowSprint = pressUp
                && !"WALK".equals(cfg.presetAutoFarmMoveMode)
                && Math.abs(errRight) < (navIsTransitMode ? 1.6 : 1.2)
                && predFwd > (navIsTransitMode ? Math.max(2.0, sprintLead * 0.85) : sprintLead);
        mc.options.keySprint.setDown(allowSprint);
        if (allowSprint) {
            mc.player.setSprinting(true);
        }
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        applyFlyAltitudeControl(mc, cfg, false, now);
        keysControlled = true;

        checkStuck(mc, now, isInitialCorner ? 4500L : 3200L);
    }

    private void tickSmoothRotate(Minecraft mc, ModConfig cfg, long now) {
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        applyFlyAltitudeControl(mc, cfg, false, now);

        double progress = (rotDurationMs <= 0L) ? 1.0 : Math.min(1.0, (now - rotStartMs) / (double) rotDurationMs);
        double eased = progress * progress * (3.0 - 2.0 * progress);

        float deltaYaw = wrapDegrees180(rotTargetYaw - rotStartYaw);
        float curYaw = rotStartYaw + (float) (deltaYaw * eased);
        float curPitch = rotStartPitch + (float) ((rotTargetPitch - rotStartPitch) * eased);
        mc.player.setYRot(curYaw);
        mc.player.setXRot(curPitch);

        if (progress >= 1.0) {
            if (stateAfterRotate == FarmState.START_EDGE_CLICK) {
                this.edgeClickTicks = 0;
                this.edgeCloseTicks = 0;
                this.edgeClicksFired = 0;
            }
            this.state = stateAfterRotate;
            this.moveStateStartMs = now;
            this.lastMoveCheckX = mc.player.getX();
            this.lastMoveCheckZ = mc.player.getZ();
            this.lastMovedMs = now;
        }
    }

    /**
     * Berhenti tepat di blok tepi awal/akhir strip dengan pitch curam 84° (langsung ke bawah kaki)
     * selama maksimal 6 tick (300 ms) agar blok #1 dan blok terakhir di tiap belokan 100% terpanen/tertanam!
     */
    private void tickEdgeClick(Minecraft mc, ModConfig cfg, long now, boolean isStartEdge) {
        if (phase == Phase.HARVEST) {
            if (handleSmartSellCheck(mc, cfg, now)) {
                return;
            }
        } else if (countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) <= 0) {
            handleOutOfSeedsDuringPlant(mc, cfg, now);
            return;
        }

        float lockedYaw = getSweepYaw(currentSweepDir);
        float steepPitch = 84.0F;
        // Langsung arahkan ke blok di bawah kaki agar tidak meleset ke depan saat /fly
        mc.player.setYRot(lockedYaw);
        mc.player.setXRot(steepPitch);

        // Pada START_EDGE_CLICK gunakan targetX/targetZ (mendukung resume di tengah strip tanpa tertarik mundur!)
        double edgeTargetX;
        double edgeTargetZ;
        if (isStartEdge) {
            edgeTargetX = this.targetX;
            edgeTargetZ = this.targetZ;
        } else {
            if (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size()) {
                onStripCompleted(mc, cfg, now);
                return;
            }
            double edgeSweep = Double.isNaN(revisitEndSweep)
                    ? getStripEdgeCoord(currentSweepDir, false)
                    : revisitEndSweep;
            double desiredShift = getActiveStripShift();
            edgeTargetX = sweepAlongX ? edgeSweep : desiredShift;
            edgeTargetZ = sweepAlongX ? desiredShift : edgeSweep;
        }
        double dx = edgeTargetX - mc.player.getX();
        double dz = edgeTargetZ - mc.player.getZ();

        double yawRad = Math.toRadians(lockedYaw);
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);
        double errFwd = dx * fwdX + dz * fwdZ;
        double errRight = dx * rightX + dz * rightZ;

        Vec3 vel = mc.player.getDeltaMovement();
        boolean isFlying = mc.player.getAbilities().flying;
        double brake = getCalibratedBrakeTicks(mc, cfg) * 0.85;
        double predFwd = errFwd - (vel.x * fwdX + vel.z * fwdZ) * brake;
        double predRight = errRight - (vel.x * rightX + vel.z * rightZ) * brake;

        mc.options.keyUp.setDown(predFwd > 0.14);
        mc.options.keyDown.setDown(predFwd < -0.14);
        mc.options.keyRight.setDown(predRight > 0.12);
        mc.options.keyLeft.setDown(predRight < -0.12);
        mc.options.keySprint.setDown(false);

        boolean clickedThisTick = applySafeCropClickKeys(mc, cfg, isFlying, now);
        keysControlled = true;

        // #8. Validasi penyelesaian klik di tepi strip:
        // Hitung edgeCloseTicks hanya saat posisi sudah dekat tepi & Shift sinkron, dan pastikan minimal 1 klik nyata
        // benar-benar terpicu (atau blok tepi terkonfirmasi sudah bersih/tertanam di world) sebelum keluar dari tepi!
        boolean closeToEdge = Math.abs(errFwd) <= 0.38 && Math.abs(errRight) <= 0.25;
        boolean plantSneakSynced = (phase != Phase.PLANT) || (mc.options.keyShift.isDown() && mc.player.isShiftKeyDown());
        edgeClickTicks++;
        if (closeToEdge && plantSneakSynced) {
            edgeCloseTicks++;
            if (clickedThisTick) {
                edgeClicksFired++;
            }
        }

        boolean edgeVerifiedDone;
        if (phase == Phase.HARVEST) {
            boolean worldClear = (edgeCloseTicks >= 2)
                    && !edgeAreaHasMatureCrop(mc, edgeTargetX, edgeTargetZ, cfg.presetAutoFarmHarvestStep);
            edgeVerifiedDone = (closeToEdge && edgeCloseTicks >= 2 && (edgeClicksFired >= 1 || worldClear))
                    || edgeClickTicks >= 12;
        } else {
            boolean worldPlanted = (edgeCloseTicks >= 2)
                    && !edgeAreaHasEmptyFarmland(mc, edgeTargetX, edgeTargetZ, cfg.presetAutoFarmPlantStep);
            edgeVerifiedDone = (closeToEdge && plantSneakSynced && edgeCloseTicks >= 2 && (edgeClicksFired >= 1 || worldPlanted))
                    || edgeClickTicks >= 24;
        }

        if (edgeVerifiedDone) {
            edgeClickTicks = 0;
            edgeCloseTicks = 0;
            edgeClicksFired = 0;
            if (isStartEdge) {
                this.state = FarmState.SWEEP_STRIP;
                this.lastMoveCheckX = mc.player.getX();
                this.lastMoveCheckZ = mc.player.getZ();
                this.lastMovedMs = now;
            } else {
                onStripCompleted(mc, cfg, now);
            }
        }
    }

    private boolean edgeAreaHasMatureCrop(Minecraft mc, double cx, double cz, int step) {
        if (mc == null || mc.level == null) return false;
        int r = Math.min(2, Math.max(1, step / 2));
        int cbx = (int) Math.floor(cx);
        int cbz = (int) Math.floor(cz);
        int cropY = this.lockedFloorBlockY + 1;
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                BlockPos p = new BlockPos(cbx + dx, cropY, cbz + dz);
                if (mc.level.hasChunkAt(p) && isMatureCropState(mc.level.getBlockState(p))) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean edgeAreaHasEmptyFarmland(Minecraft mc, double cx, double cz, int step) {
        if (mc == null || mc.level == null) return false;
        int r = Math.min(2, Math.max(1, step / 2));
        int cbx = (int) Math.floor(cx);
        int cbz = (int) Math.floor(cz);
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                BlockPos p = new BlockPos(cbx + dx, this.lockedFloorBlockY, cbz + dz);
                if (mc.level.hasChunkAt(p) && isEmptyFarmlandColumn(mc, cbx + dx, cbz + dz, this.lockedFloorBlockY)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * D. Dipanggil saat strip UNKNOWN ternyata terkonfirmasi YOUNG setelah karakter mendekat & chunk termuat:
     * langsung lewati strip ini tanpa mengklik tanaman muda.
     */
    private void skipConfirmedYoungStripOnArrival(Minecraft mc, ModConfig cfg, long now) {
        this.currentStripRevisits = 0;
        this.revisitSlowMode = false;
        this.revisitEndSweep = Double.NaN;
        this.activeFlightShift = Double.NaN;
        resetStripTelemetry();
        currentStripIndex++;

        if (advanceToNextMatureStripInSector(mc, cfg) && currentStripIndex < stripCenters.size()) {
            this.currentSweepDir = chooseNearestSweepDir(mc);
            double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
            double nextSweep = getStripEdgeCoord(currentSweepDir, true);
            setTargetXZFromAxes(nextSweep, nextShift);
            this.lastNavSweepTarget = nextSweep;
            beginMoveToStripTarget(mc, cfg, now, false);
            return;
        }
        // Tidak ada strip matang tersisa di sektor ini -> lanjut transisi sektor/fase normal
        onStripCompleted(mc, cfg, now);
    }

    private void tickSweepStrip(Minecraft mc, ModConfig cfg, long now) {
        // 1. Cek Smart Sell & Seed Lock sebelum melakukan aksi panen
        if (phase == Phase.HARVEST) {
            if (handleSmartSellCheck(mc, cfg, now)) {
                return;
            }
        } else {
            if (countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) <= 0) {
                handleOutOfSeedsDuringPlant(mc, cfg, now);
                return;
            }
        }

        if (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size()) {
            onStripCompleted(mc, cfg, now);
            return;
        }

        double desiredShift = getActiveStripShift();
        double endSweep = (!Double.isNaN(revisitEndSweep))
                ? revisitEndSweep
                : getStripEdgeCoord(currentSweepDir, false);
        if (phase == Phase.PLANT && !Double.isNaN(partialPlantSweepBound)) {
            if (currentSweepDir > 0) {
                endSweep = Math.min(endSweep, partialPlantSweepBound);
            } else {
                endSweep = Math.max(endSweep, partialPlantSweepBound);
            }
        }

        double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        double curShift = sweepAlongX ? mc.player.getZ() : mc.player.getX();
        double remainingSweep = (endSweep - curSweep) * currentSweepDir;

        double startSweep = getStripEdgeCoord(currentSweepDir, true);
        double distFromStart = Math.abs(curSweep - startSweep);

        boolean isFlying = mc.player.getAbilities().flying;
        Vec3 vel = mc.player.getDeltaMovement();
        double velSweep = (sweepAlongX ? vel.x : vel.z) * currentSweepDir;
        double brakeTicks = getCalibratedBrakeTicks(mc, cfg);
        double sprintLead = getCalibratedSprintLead(mc, cfg);
        double predRemaining = remainingSweep - velSweep * brakeTicks;

        // Masuk END_EDGE_CLICK hanya ketika sudah benar-benar dekat blok ujung & kecepatan sudah teredam
        if (remainingSweep <= 0.40 && Math.abs(velSweep) <= 0.35) {
            this.edgeClickTicks = 0;
            this.edgeCloseTicks = 0;
            this.edgeClicksFired = 0;
            this.state = FarmState.END_EDGE_CLICK;
            return;
        }

        // Kamera terkunci sejajar baris + sadari peta air/slab/stair agar tidak memukul air & pasti kena wortel di samping air!
        float lockedYaw = getSweepYaw(currentSweepDir);
        float aimYaw = lockedYaw;
        float aimPitch = computeSmoothEdgePitch(mc, cfg, distFromStart, remainingSweep);
        boolean obstacleAheadOnCenter = hasObstacleAheadOnCenterRow(mc, curSweep, desiredShift, 0.8, 4.2);

        if (phase == Phase.HARVEST && (isCrosshairOnWaterCover(mc) || isCrosshairOnMappedObstacle(mc))) {
            // Crosshair menyentuh air/slab/stair -> arahkan langsung ke wortel matang di sebelah/depannya!
            BlockPos bypassCrop = findNearbyMatureBypassForObstacle(mc, cfg, curSweep, stripCenters.get(currentStripIndex));
            if (bypassCrop != null) {
                double bdx = (bypassCrop.getX() + 0.5) - mc.player.getX();
                double bdy = (bypassCrop.getY() + 0.25) - mc.player.getEyeY();
                double bdz = (bypassCrop.getZ() + 0.5) - mc.player.getZ();
                aimYaw = (float) Math.toDegrees(Math.atan2(-bdx, bdz));
                aimPitch = (float) Math.max(25.0, Math.min(84.0, Math.toDegrees(-Math.atan2(bdy, Math.max(0.05, Math.hypot(bdx, bdz))))));
            }
        } else if (phase == Phase.PLANT && distFromStart >= 2.2 && remainingSweep >= 2.5
                && (isCrosshairOnWaterCover(mc) || isCrosshairOnMappedObstacle(mc))) {
            aimPitch = (cfg.presetAutoFarmPitch < 48)
                    ? Math.min(68.0F, aimPitch + 12.0F)
                    : Math.max(38.0F, aimPitch - 10.0F);
        }
        applySmoothTrackingCamera(mc, aimYaw, aimPitch, 0.78F);

        // Koreksi rel kiri/kanan pakai tombol strafe (A/D) diproyeksikan pada lockedYaw agar lintasan tetap lurus!
        double yawRad = Math.toRadians(lockedYaw);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);
        double latDx = sweepAlongX ? 0.0 : (desiredShift - curShift);
        double latDz = sweepAlongX ? (desiredShift - curShift) : 0.0;
        double errRight = latDx * rightX + latDz * rightZ;
        double velRight = vel.x * rightX + vel.z * rightZ;
        double predRight = errRight - velRight * (brakeTicks * 0.82);

        boolean pressUp = predRemaining > 0.12;

        // FULL SPRINT-FLY saat Panen & saat Tanam step>=5; perlambat sebentar tepat sebelum blok air/slab/stair
        // agar klik pasti mendarat di blok tepat sebelum & sesudah air (langsung menyapu wortel kiri & kanan air!)
        boolean mouseGrabbed = (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed());
        boolean shouldSprint;
        if (isFlying) {
            boolean canSprintPhase = !revisitSlowMode
                    && !(phase == Phase.HARVEST && obstacleAheadOnCenter)
                    && ((phase == Phase.HARVEST)
                        ? (mouseGrabbed || cfg.presetAutoFarmHarvestStep >= 5)
                        : (cfg.presetAutoFarmPlantStep >= 5));
            shouldSprint = pressUp
                    && !"WALK".equals(cfg.presetAutoFarmMoveMode)
                    && canSprintPhase
                    && predRemaining > sprintLead;
        } else {
            shouldSprint = pressUp
                    && !revisitSlowMode
                    && !"WALK".equals(cfg.presetAutoFarmMoveMode)
                    && phase == Phase.HARVEST
                    && predRemaining > sprintLead;
        }

        // Jalankan kontrol ketinggian & klik dulu agar status Shift/Space terbaru langsung diketahui
        applySafeCropClickKeys(mc, cfg, isFlying, now);

        // Khusus fase TANAM sambil /fly: jika Shift belum siap (sedang tunggu guard 550ms atau sedang naik),
        // tahan maju sejenak supaya tidak pernah terbang melewati farmland kosong tanpa menanam!
        boolean holdForPlantShift = (phase == Phase.PLANT && isFlying
                && (!mc.options.keyShift.isDown() || !mc.player.isShiftKeyDown()));
        if (holdForPlantShift) {
            pressUp = false;
            shouldSprint = false;
        }

        // Pengereman halus menjelang ujung strip supaya berhenti pas di blok terakhir tanpa kebablasan
        mc.options.keyUp.setDown(pressUp);
        mc.options.keyDown.setDown(!holdForPlantShift && predRemaining < -0.15);
        mc.options.keyRight.setDown(predRight > 0.06);
        mc.options.keyLeft.setDown(predRight < -0.06);
        mc.options.keySprint.setDown(shouldSprint);
        if (shouldSprint) {
            mc.player.setSprinting(true);
        }
        keysControlled = true;

        // Perbarui deteksi jenis crop & ukur rata-rata hasil drop asli (Fortune III / CE) secara live
        if (phase == Phase.HARVEST) {
            if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                CropKind hitKind = identifyCropBlock(mc.level.getBlockState(bhr.getBlockPos()).getBlock());
                if (hitKind != null) {
                    activeCrop = hitKind;
                }
            }
            updateLiveHarvestYieldStats(mc, cfg, curSweep);
        }

        // #2. Deteksi real-time blok terlewat di belakang karakter (2.4..5.6 blok di belakang -> aman dari ping!)
        // Begitu terdeteksi ada tanaman matang (HARVEST) atau farmland kosong (PLANT) terlewat, LANGSUNG tambal tanpa tunggu ujung!
        midScanTickCounter++;
        if ((midScanTickCounter & 1) == 0
                && !revisitSlowMode
                && distFromStart >= 3.2
                && remainingSweep >= 1.6
                && now >= midRecoverCooldownUntilMs
                && midRecoverCountInStrip < MAX_MID_RECOVERS_PER_STRIP) {
            if (checkAndTriggerMidStripRecovery(mc, cfg, curSweep, now)) {
                return;
            }
        }

        // Cek stuck (misal mentok dinding ujung baris lebih awal -> akhiri strip dengan klik tepi)
        double moved = Math.hypot(mc.player.getX() - lastMoveCheckX, mc.player.getZ() - lastMoveCheckZ);
        if (moved > 0.08) {
            lastMoveCheckX = mc.player.getX();
            lastMoveCheckZ = mc.player.getZ();
            lastMovedMs = now;
        } else if (mc.player.horizontalCollision && (now - lastMovedMs) > 300L && remainingSweep < 2.2) {
            this.edgeClickTicks = 0;
            this.edgeCloseTicks = 0;
            this.edgeClicksFired = 0;
            this.state = FarmState.END_EDGE_CLICK;
        } else if ((now - lastMovedMs) > 3500L) {
            stop(mc, "§c✦ Auto Farm berhenti: Karakter tertahan terlalu lama!", true);
        }
    }

    /**
     * Menghitung sudut Pitch adaptif di sepanjang strip:
     * - Di tengah strip: persis cfg.presetAutoFarmPitch (misal 30°).
     * - Di awal & akhir strip: melandai/menunduk mulus berdasarkan tinggi mata terhadap tanaman
     *   sehingga crosshair menyusuri setiap blok 0, 1, 2, 3... secara kontinu tanpa lompatan (0 wortel tersisa di ujung!).
     */
    private float computeSmoothEdgePitch(Minecraft mc, ModConfig cfg, double distFromStart, double remainingSweep) {
        double basePitch = Math.max(25.0, Math.min(84.0, cfg.presetAutoFarmPitch));
        double eyeY = mc.player.getEyeY();
        double targetSurfaceY = (phase == Phase.PLANT) ? (this.lockedFloorY - 0.06) : (this.lockedFloorY + 0.35);
        double eyeH = Math.max(0.85, Math.min(3.5, eyeY - targetSurfaceY));

        // #4. Auto-Reach Pitch Safety Floor: jaga jarak 3D ray SELALU <= 4.15 blok (di dalam reach 4.5 Survival)
        // sehingga walau Pitch=30° atau sempat naik sebentar, crosshair TIDAK pernah menjadi MISS!
        double minReachPitch = Math.toDegrees(Math.asin(Math.min(0.95, eyeH / 4.15)));
        double effectiveBasePitch = Math.max(basePitch, minReachPitch);

        double cruiseAhead = eyeH / Math.tan(Math.toRadians(effectiveBasePitch));
        double maxAhead = cruiseAhead;
        if (distFromStart < cruiseAhead + 0.8) {
            double startAhead = Math.max(0.25, distFromStart + 0.35);
            maxAhead = Math.min(maxAhead, startAhead);
        }
        if (remainingSweep < cruiseAhead + 0.6) {
            double endAhead = Math.max(0.20, remainingSweep - 0.10);
            maxAhead = Math.min(maxAhead, endAhead);
        }
        double computed = Math.toDegrees(Math.atan2(eyeH, Math.max(0.18, maxAhead)));
        return (float) Math.max(effectiveBasePitch, Math.min(84.0, computed));
    }

    /**
     * #2. Memindai jendela pendek 2.4–5.6 blok tepat di belakang pemain selama SWEEP_STRIP.
     * Jika ditemukan tanaman matang (HARVEST) atau farmland kosong (PLANT) yang terlewat, langsung masuk MID_STRIP_RECOVER!
     */
    private boolean checkAndTriggerMidStripRecovery(Minecraft mc, ModConfig cfg, double curSweep, long now) {
        if (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size()) {
            return false;
        }
        if (phase == Phase.PLANT && countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) <= 0) {
            return false;
        }

        double plannedShift = stripCenters.get(currentStripIndex);
        int step = (phase == Phase.PLANT) ? cfg.presetAutoFarmPlantStep : cfg.presetAutoFarmHarvestStep;
        int halfR = step / 2;
        int cShiftBlk = (int) Math.floor(plannedShift);

        int shBoundMin = (int) Math.floor(shiftMin);
        int shBoundMax = (int) Math.ceil(shiftMax) - 1;
        if (!layerAuditMode && !deferredRecheckMode && !deferredEmptyPlantMode
                && !sectors.isEmpty() && currentSectorIndex >= 0 && currentSectorIndex < sectors.size()) {
            SectorRange sec = sectors.get(currentSectorIndex);
            shBoundMin = Math.max(shBoundMin, (int) Math.floor(Math.min(sec.startShift(), sec.endShift())));
            shBoundMax = Math.min(shBoundMax, (int) Math.ceil(Math.max(sec.startShift(), sec.endShift())) - 1);
        }

        // Jendela 3.5..7.5 blok di belakang -> cukup jauh untuk bebas false-positive ping/MSPT (~250-350ms)!
        double nearSw = curSweep - (currentSweepDir * 3.5);
        double farSw = curSweep - (currentSweepDir * 7.5);
        int sLow = Math.max((int) Math.floor(sweepMin), (int) Math.floor(Math.min(nearSw, farSw)));
        int sHigh = Math.min((int) Math.floor(sweepMax) - 1, (int) Math.floor(Math.max(nearSw, farSw)));
        if (sHigh < sLow) {
            return false;
        }

        int floorY = this.lockedFloorBlockY;
        int cropY = floorY + 1;
        double foundSweep = Double.NaN;
        double foundShift = Double.NaN;
        double bestDist = Double.POSITIVE_INFINITY;

        for (int s = sLow; s <= sHigh; s++) {
            for (int off = -halfR; off <= halfR; off++) {
                int shBlk = cShiftBlk + off;
                if (shBlk < shBoundMin || shBlk > shBoundMax) {
                    continue;
                }
                int bx = sweepAlongX ? s : shBlk;
                int bz = sweepAlongX ? shBlk : s;
                if (isObstacleTile(mc, bx, bz)) {
                    continue;
                }
                BlockPos fp = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(fp)) {
                    continue;
                }
                boolean missed = false;
                if (phase == Phase.HARVEST) {
                    missed = isMatureCropState(mc.level.getBlockState(new BlockPos(bx, cropY, bz)));
                } else {
                    BlockState fst = mc.level.getBlockState(fp);
                    if (fst.is(Blocks.FARMLAND) || fst.is(Blocks.SOUL_SAND)) {
                        BlockState above = mc.level.getBlockState(fp.above());
                        missed = above.isAir() && !isCropState(above);
                    }
                }
                if (missed) {
                    double swC = s + 0.5;
                    double shC = shBlk + 0.5;
                    double d = Math.abs(swC - curSweep) + Math.abs(off) * 0.25;
                    if (d < bestDist) {
                        bestDist = d;
                        foundSweep = swC;
                        foundShift = shC;
                    }
                }
            }
        }

        if (Double.isNaN(foundSweep)) {
            return false;
        }

        this.midRecoverResumeShift = getActiveStripShift();
        this.midRecoverTargetSweep = foundSweep;
        this.midRecoverTargetShift = foundShift;
        this.midRecoverTicks = 0;
        this.midRecoverCloseTicks = 0;
        this.midRecoverClicks = 0;
        this.midRecoverCountInStrip++;
        this.state = FarmState.MID_STRIP_RECOVER;
        this.lastMoveCheckX = mc.player.getX();
        this.lastMoveCheckZ = mc.player.getZ();
        this.lastMovedMs = now;
        return true;
    }

    /**
     * #2. Menambal blok yang baru saja terlewat di belakang secara instan (mundur cepat ~3 blok, pitch curam 82°,
     * verifikasi langsung di world, lalu lanjut menyapu maju tanpa perlu menunggu sampai ujung 96 blok!).
     */
    private void tickMidStripRecover(Minecraft mc, ModConfig cfg, long now) {
        if (phase == Phase.HARVEST) {
            if (handleSmartSellCheck(mc, cfg, now)) {
                return;
            }
        } else if (countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) <= 0) {
            handleOutOfSeedsDuringPlant(mc, cfg, now);
            return;
        }

        double tgtX = sweepAlongX ? midRecoverTargetSweep : midRecoverTargetShift;
        double tgtZ = sweepAlongX ? midRecoverTargetShift : midRecoverTargetSweep;
        int tbx = (int) Math.floor(tgtX);
        int tbz = (int) Math.floor(tgtZ);
        double tgtY = (phase == Phase.HARVEST) ? (this.lockedFloorBlockY + 1.25) : (this.lockedFloorBlockY + 0.94);

        // Cek langsung di world apakah blok target sudah terpanen / tertanam (atau ternyata obstacle)
        boolean stillMissed;
        if (isObstacleTile(mc, tbx, tbz)) {
            stillMissed = false;
        } else if (phase == Phase.HARVEST) {
            stillMissed = isMatureCropState(mc.level.getBlockState(new BlockPos(tbx, this.lockedFloorBlockY + 1, tbz)));
        } else {
            stillMissed = isEmptyFarmlandColumn(mc, tbx, tbz, this.lockedFloorBlockY);
        }

        if (!stillMissed) {
            // Sebelum lanjut maju, cek apakah ada blok terlewat lain tepat di dekat sini (<= 3.8 blok)
            // agar semua sisa di sekitar blok air dibereskan dalam 1 kali berhenti (anti bolak-balik!)
            if (midRecoverTicks < 34 && retargetNextNearbyMissedBlock(mc, cfg)) {
                this.midRecoverCloseTicks = 0;
                this.midRecoverClicks = 0;
                return;
            }
            exitMidStripRecover(mc, now);
            return;
        }

        // Bidik 3D tepat ke pusat blok target (tbx+0.5, tgtY, tbz+0.5) -> tidak meleset ke air atau bibit Replanter I!
        double dx = (tbx + 0.5) - mc.player.getX();
        double dy = tgtY - mc.player.getEyeY();
        double dz = (tbz + 0.5) - mc.player.getZ();
        double horizDist = Math.hypot(dx, dz);
        double dist3D = Math.hypot(horizDist, dy);

        float aimYaw = (horizDist > 0.08)
                ? (float) Math.toDegrees(Math.atan2(-dx, dz))
                : getSweepYaw(currentSweepDir);
        float aimPitch = (float) Math.max(25.0, Math.min(86.0, Math.toDegrees(-Math.atan2(dy, Math.max(0.05, horizDist)))));
        mc.player.setYRot(aimYaw);
        mc.player.setXRot(aimPitch);

        boolean isFlying = mc.player.getAbilities().flying;
        boolean crosshairOnValidTarget = (phase == Phase.HARVEST)
                ? (getCrosshairCropPos(mc) != null)
                : isCrosshairSafeForPlanting(mc);

        // Jika target sudah dalam jangkauan & crosshair tepat mengunci target -> rem diam & klik langsung!
        // Jika belum (terlalu jauh atau terhalang sudut) -> dekati tepat ke atas target menggunakan aimYaw!
        double yawRad = Math.toRadians(aimYaw);
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        Vec3 vel = mc.player.getDeltaMovement();
        double velFwd = vel.x * fwdX + vel.z * fwdZ;
        double velRight = vel.x * rightX + vel.z * rightZ;
        double brake = getCalibratedBrakeTicks(mc, cfg) * 0.85;

        boolean canClickHere = (dist3D <= 3.7 && crosshairOnValidTarget);
        if (canClickHere) {
            // Sudah masuk jangkauan & crosshair tepat di target -> redam kecepatan saja agar tidak kebablasan
            mc.options.keyUp.setDown(velFwd < -0.14);
            mc.options.keyDown.setDown(velFwd > 0.14);
            mc.options.keyRight.setDown(velRight < -0.12);
            mc.options.keyLeft.setDown(velRight > 0.12);
        } else {
            double errFwd = dx * fwdX + dz * fwdZ;
            double errRight = dx * rightX + dz * rightZ;
            double predFwd = errFwd - velFwd * brake;
            double predRight = errRight - velRight * brake;
            mc.options.keyUp.setDown(predFwd > 0.15);
            mc.options.keyDown.setDown(predFwd < -0.15);
            mc.options.keyRight.setDown(predRight > 0.10);
            mc.options.keyLeft.setDown(predRight < -0.10);
        }
        mc.options.keySprint.setDown(false);

        boolean clicked = applySafeCropClickKeys(mc, cfg, isFlying, now);
        boolean plantShiftReady = (phase != Phase.PLANT) || (mc.options.keyShift.isDown() && mc.player.isShiftKeyDown());
        keysControlled = true;

        midRecoverTicks++;
        if (canClickHere && plantShiftReady) {
            midRecoverCloseTicks++;
            if (clicked) {
                midRecoverClicks++;
            }
        }

        // Batas failsafe agar mustahil macet di 1 blok (maks 26 tick / 1.3 detik)
        if ((canClickHere && midRecoverClicks >= 2 && midRecoverCloseTicks >= 4) || midRecoverTicks >= 26) {
            exitMidStripRecover(mc, now);
        }
    }

    private boolean retargetNextNearbyMissedBlock(Minecraft mc, ModConfig cfg) {
        if (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size()) {
            return false;
        }
        double plannedShift = stripCenters.get(currentStripIndex);
        int step = (phase == Phase.PLANT) ? cfg.presetAutoFarmPlantStep : cfg.presetAutoFarmHarvestStep;
        int halfR = step / 2;
        int cShiftBlk = (int) Math.floor(plannedShift);

        int shBoundMin = (int) Math.floor(shiftMin);
        int shBoundMax = (int) Math.ceil(shiftMax) - 1;
        if (!layerAuditMode && !deferredRecheckMode && !deferredEmptyPlantMode
                && !sectors.isEmpty() && currentSectorIndex >= 0 && currentSectorIndex < sectors.size()) {
            SectorRange sec = sectors.get(currentSectorIndex);
            shBoundMin = Math.max(shBoundMin, (int) Math.floor(Math.min(sec.startShift(), sec.endShift())));
            shBoundMax = Math.min(shBoundMax, (int) Math.ceil(Math.max(sec.startShift(), sec.endShift())) - 1);
        }

        double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        int sLow = Math.max((int) Math.floor(sweepMin), (int) Math.floor(curSweep - 3.6));
        int sHigh = Math.min((int) Math.floor(sweepMax) - 1, (int) Math.floor(curSweep + 3.6));
        int floorY = this.lockedFloorBlockY;
        int cropY = floorY + 1;

        double bestSweep = Double.NaN;
        double bestShift = Double.NaN;
        double bestDist = Double.POSITIVE_INFINITY;

        for (int s = sLow; s <= sHigh; s++) {
            for (int off = -halfR; off <= halfR; off++) {
                int shBlk = cShiftBlk + off;
                if (shBlk < shBoundMin || shBlk > shBoundMax) continue;
                int bx = sweepAlongX ? s : shBlk;
                int bz = sweepAlongX ? shBlk : s;
                if (isObstacleTile(mc, bx, bz)) continue;
                BlockPos fp = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(fp)) continue;

                boolean missed = (phase == Phase.HARVEST)
                        ? isMatureCropState(mc.level.getBlockState(new BlockPos(bx, cropY, bz)))
                        : isEmptyFarmlandColumn(mc, bx, bz, floorY);
                if (missed) {
                    double d = Math.hypot((bx + 0.5) - mc.player.getX(), (bz + 0.5) - mc.player.getZ());
                    if (d <= 3.8 && d < bestDist) {
                        bestDist = d;
                        bestSweep = s + 0.5;
                        bestShift = shBlk + 0.5;
                    }
                }
            }
        }
        if (Double.isNaN(bestSweep)) {
            return false;
        }
        this.midRecoverTargetSweep = bestSweep;
        this.midRecoverTargetShift = bestShift;
        return true;
    }

    private void exitMidStripRecover(Minecraft mc, long now) {
        this.activeFlightShift = this.midRecoverResumeShift;
        this.midRecoverTargetSweep = Double.NaN;
        this.midRecoverTargetShift = Double.NaN;
        this.midRecoverCooldownUntilMs = now + 450L;
        this.state = FarmState.SWEEP_STRIP;
        this.lastMoveCheckX = mc.player.getX();
        this.lastMoveCheckZ = mc.player.getZ();
        this.lastMovedMs = now;
    }

    private void onStripCompleted(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, true, false);
        // Baca prevFlightShift SEBELUM direset agar log & cek anti-loop 0-klik akurat!
        double prevFlightShift = getActiveStripShift();
        this.lastYieldTrackSweep = Double.NaN;
        this.revisitEndSweep = Double.NaN;
        this.activeFlightShift = Double.NaN;

        // ==================== A & F: VERIFIKASI HASIL PANEN + LOG PER-STRIP ====================
        if (!stripCenters.isEmpty() && currentStripIndex >= 0 && currentStripIndex < stripCenters.size()) {
            double finishedShift = stripCenters.get(currentStripIndex);
            if (phase == Phase.HARVEST) {
                StripMatureScan verify = scanStripMatureExact(mc, finishedShift, cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY);
                double revisitShift = verify.recommendedFlightShift(finishedShift);
                boolean shiftedToNewRow = Math.abs(revisitShift - prevFlightShift) > 0.25;
                // Anti-loop 0 klik: bila revisit sebelumnya sudah 0 klik di baris yang sama persis, jangan ulangi sia-sia
                boolean zeroClickStall = (currentStripRevisits > 0 && stripClicksFired == 0 && !shiftedToNewRow);
                // Sisa >= 1 tanaman matang langsung dibersihkan di tempat agar 0 wortel tertinggal!
                boolean needRevisit = verify.matureCount() >= 1 && currentStripRevisits < MAX_STRIP_REVISITS && !zeroClickStall;
                logCompletedStrip(cfg, finishedShift, prevFlightShift, verify, needRevisit ? "REVISIT" : "NEXT");

                if (needRevisit) {
                    this.currentStripRevisits++;
                    this.revisitSlowMode = true;
                    this.activeFlightShift = revisitShift;
                    resetStripTelemetry();

                    // Terbang langsung ke baris yang masih punya tanaman matang & rentang blok matang saja!
                    double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                    double patchLow = Math.max(sweepMin + 0.50, verify.minMatureSweep() - 1.5);
                    double patchHigh = Math.min(sweepMax - 0.50, verify.maxMatureSweep() + 1.5);
                    if (Math.abs(curSw - patchLow) <= Math.abs(curSw - patchHigh)) {
                        this.currentSweepDir = 1;
                        setTargetXZFromAxes(patchLow, revisitShift);
                        this.revisitEndSweep = patchHigh;
                    } else {
                        this.currentSweepDir = -1;
                        setTargetXZFromAxes(patchHigh, revisitShift);
                        this.revisitEndSweep = patchLow;
                    }                    notifyFarm(mc,
                            "§e✦ Verifikasi Strip " + (currentStripIndex + 1) + ": sisa "
                                    + verify.matureCount() + " matang — ulangi sapu (" + currentStripRevisits + "/" + MAX_STRIP_REVISITS + ")",
                            0xFFFFCC44, 3500L);

                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }
                if (verify.matureCount() >= 1 && (currentStripRevisits >= MAX_STRIP_REVISITS || zeroClickStall)) {
                    this.lastExhaustedStripIndex = currentStripIndex;
                }
                sectorHarvestedStrips++;
            } else {
                // #2 & #3. Verifikasi hasil TANAM per-strip: pindai farmland kosong tersisa & langsung tambal bila ada!
                StripEmptyScan empVerify = scanStripEmptyExact(mc, finishedShift, cfg.presetAutoFarmPlantStep, this.lockedFloorBlockY);
                double revisitShift = empVerify.recommendedFlightShift(finishedShift);
                boolean shiftedToNewRow = Math.abs(revisitShift - prevFlightShift) > 0.25;
                boolean zeroClickStall = (currentStripRevisits > 0 && stripClicksFired == 0 && !shiftedToNewRow);
                boolean hasSeeds = countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) > 0;
                boolean needPlantRevisit = hasSeeds && empVerify.emptyCount() >= 1
                        && currentStripRevisits < MAX_STRIP_REVISITS && !zeroClickStall;
                logCompletedPlantStrip(cfg, finishedShift, prevFlightShift, empVerify, needPlantRevisit ? "REVISIT" : "NEXT");

                if (needPlantRevisit) {
                    this.currentStripRevisits++;
                    this.revisitSlowMode = true;
                    this.activeFlightShift = revisitShift;
                    resetStripTelemetry();

                    double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                    double patchLow = Math.max(sweepMin + 0.50, empVerify.minEmptySweep() - 1.5);
                    double patchHigh = Math.min(sweepMax - 0.50, empVerify.maxEmptySweep() + 1.5);
                    if (Math.abs(curSw - patchLow) <= Math.abs(curSw - patchHigh)) {
                        this.currentSweepDir = 1;
                        setTargetXZFromAxes(patchLow, revisitShift);
                        this.revisitEndSweep = patchHigh;
                    } else {
                        this.currentSweepDir = -1;
                        setTargetXZFromAxes(patchHigh, revisitShift);
                        this.revisitEndSweep = patchLow;
                    }
                    notifyFarm(mc,
                            "§b✦ Verifikasi Tanam Strip " + (currentStripIndex + 1) + ": sisa "
                                    + empVerify.emptyCount() + " kosong — tambal sekarang (" + currentStripRevisits + "/" + MAX_STRIP_REVISITS + ")",
                            0xFF66EEFF, 3500L);
                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }
            }
        }

        // Bersih / cap revisit tercapai -> reset counter revisit & lanjut strip berikutnya
        this.currentStripRevisits = 0;
        this.revisitSlowMode = false;
        this.activeFlightShift = Double.NaN;
        resetStripTelemetry();
        currentStripIndex++;

        // Pada fase TANAM lewati strip yang sudah penuh; pada fase PANEN lewati strip muda & catat untuk dicek ulang!
        if (phase == Phase.PLANT) {
            advanceToNextUnplantedStrip(mc, cfg);
        } else {
            advanceToNextMatureStripInSector(mc, cfg);
        }

        // Masih ada strip berikutnya di sektor & fase ini
        if (currentStripIndex < stripCenters.size()) {
            this.currentSweepDir = chooseNearestSweepDir(mc);
            double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
            double nextSweep = getStripEdgeCoord(currentSweepDir, true);
            setTargetXZFromAxes(nextSweep, nextShift);
            this.lastNavSweepTarget = nextSweep;
            beginMoveToStripTarget(mc, cfg, now, false);
            return;
        }

        // ==================== A. VERIFIKASI AKHIR SEKTOR SEBELUM PINDAH FASE TANAM ====================
        if (!deferredRecheckMode && phase == Phase.HARVEST && sectorVerifyPasses < 1) {
            int dirtyIdx = -1;
            StripMatureScan dirtyScan = null;
            for (int i = 0; i < stripCenters.size(); i++) {
                if (i == lastExhaustedStripIndex) {
                    continue;
                }
                double c = stripCenters.get(i);
                StripMatureScan sc = scanStripMatureExact(mc, c, cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY);
                if (sc.matureCount() >= 6 && (!isDeferredYoungStrip(c) || sc.status() == StripMaturityStatus.READY)) {
                    dirtyIdx = i;
                    dirtyScan = sc;
                    break;
                }
            }
            if (dirtyIdx >= 0 && dirtyScan != null) {
                this.sectorVerifyPasses++;
                this.currentStripIndex = dirtyIdx;
                // Batasi SECTOR_VERIFY maksimal 1 pass bersih langsung di baris matang agar tidak pernah loop!
                this.currentStripRevisits = MAX_STRIP_REVISITS;
                this.revisitSlowMode = true;
                resetStripTelemetry();

                double plannedShift = stripCenters.get(dirtyIdx);
                double targetShift = dirtyScan.recommendedFlightShift(plannedShift);
                this.activeFlightShift = targetShift;
                double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                double patchLow = Math.max(sweepMin + 0.50, dirtyScan.minMatureSweep() - 1.5);
                double patchHigh = Math.min(sweepMax - 0.50, dirtyScan.maxMatureSweep() + 1.5);
                if (Math.abs(curSw - patchLow) <= Math.abs(curSw - patchHigh)) {
                    this.currentSweepDir = 1;
                    setTargetXZFromAxes(patchLow, targetShift);
                    this.revisitEndSweep = patchHigh;
                } else {
                    this.currentSweepDir = -1;
                    setTargetXZFromAxes(patchHigh, targetShift);
                    this.revisitEndSweep = patchLow;
                }                appendFarmLog(String.format(
                        "[SECTOR_VERIFY] S%d/%d revisit strip %d (%s=%.1f->%.1f) remainingMature=%d",
                        currentSectorIndex + 1, sectors.size(), dirtyIdx + 1,
                        sweepAlongX ? "Z" : "X", plannedShift, targetShift, dirtyScan.matureCount()
                ), false);
                notifyFarm(mc,
                        "§e✦ Verifikasi Sektor " + (currentSectorIndex + 1) + ": bersihkan "
                                + dirtyScan.matureCount() + " sisa matang di strip " + (dirtyIdx + 1),
                        0xFFFFCC44, 4000L);

                beginMoveToStripTarget(mc, cfg, now, false);
                return;
            }
        }

        // ==================== #5. TRANSISI FASE KHUSUS AUDIT MENYELURUH 1 LAYER ====================
        if (layerAuditMode) {
            if ("FULL".equals(cfg.presetAutoFarmCycleMode) && phase == Phase.HARVEST && !layerAuditJustHarvestedCenters.isEmpty()) {
                this.phase = Phase.PLANT;
                this.stripCenters.clear();
                this.stripCenters.addAll(layerAuditJustHarvestedCenters);
                this.currentStripIndex = 0;
                this.currentStripRevisits = 0;
                this.revisitSlowMode = false;
                resetStripTelemetry();
                if (advanceToNextUnplantedStrip(mc, cfg)) {
                    this.currentSweepDir = chooseNearestSweepDir(mc);
                    double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
                    double nextSweep = getStripEdgeCoord(currentSweepDir, true);
                    setTargetXZFromAxes(nextSweep, nextShift);
                    notifyFarm(mc, "§b✦ Audit Layer: tanam " + stripCenters.size() + " strip yang baru dipanen...", 0xFF66EEFF, 3500L);
                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }
            }
            this.layerAuditMode = false;
            this.layerAuditJustHarvestedCenters.clear();
            if (tryRunFullLayerFinalAuditAndAction(mc, cfg, now)) {
                return;
            }
            finishWithLayerAuditSummary(mc, cfg, now);
            return;
        }

        // ==================== E. SELESAI PASS TANAM FARMLAND KOSONG DARI SEKTOR YANG DILEWATI ====================
        if (deferredEmptyPlantMode) {
            this.deferredEmptyPlantMode = false;
            if (tryRunFullLayerFinalAuditAndAction(mc, cfg, now)) {
                return;
            }
            finishWithLayerAuditSummary(mc, cfg, now);
            return;
        }

        // ==================== B. TRANSISI FASE KHUSUS PASS CEK-ULANG STRIP MUDA ====================
        if (deferredRecheckMode) {
            if ("FULL".equals(cfg.presetAutoFarmCycleMode) && phase == Phase.HARVEST && !deferredJustHarvestedCenters.isEmpty()) {
                this.phase = Phase.PLANT;
                this.stripCenters.clear();
                this.stripCenters.addAll(deferredJustHarvestedCenters);
                this.currentStripIndex = 0;
                if (advanceToNextUnplantedStrip(mc, cfg)) {
                    this.currentSweepDir = chooseNearestSweepDir(mc);
                    double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
                    double nextSweep = getStripEdgeCoord(currentSweepDir, true);
                    setTargetXZFromAxes(nextSweep, nextShift);                    notifyFarm(mc, "§b✦ Tanam ulang " + deferredJustHarvestedCenters.size() + " strip cek-ulang...", 0xFF66EEFF, 3500L);

                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }
            }
            this.deferredRecheckMode = false;
            this.deferredJustHarvestedCenters.clear();
            // Cek apakah masih ada strip muda lain yang ikut matang sambil tadi memanen
            if (tryStartDeferredRecheckPass(mc, cfg, now)) {
                return;
            }
            // E. Setelah cek ulang strip muda selesai, tanam semua farmland kosong dari sektor awal yang sempat dilewati!
            if (tryStartDeferredEmptyPlantPass(mc, cfg, now)) {
                return;
            }
            if (tryRunFullLayerFinalAuditAndAction(mc, cfg, now)) {
                return;
            }
            finishWithLayerAuditSummary(mc, cfg, now);
            return;
        }

        // Sektor saat ini selesai pada fase saat ini -> masuk fase TANAM sektor ini
        if ("FULL".equals(cfg.presetAutoFarmCycleMode) && phase == Phase.HARVEST) {
            this.phase = Phase.PLANT;
            this.earlyPlantTriggered = false;
            this.resumeHarvestStripIndex = -1;
            setupSectorPlan(cfg, currentSectorIndex, Phase.PLANT);
            if (advanceToNextUnplantedStrip(mc, cfg)) {
                this.currentSweepDir = chooseNearestSweepDir(mc);
                double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
                double nextSweep = getStripEdgeCoord(currentSweepDir, true);
                setTargetXZFromAxes(nextSweep, nextShift);
                resetStripTelemetry();
                appendFarmLog(String.format(
                        "[PHASE_CHANGE] S%d/%d HARVEST -> PLANT | strips=%d stepP=%d firstShift=%.1f",
                        currentSectorIndex + 1, sectors.size(), stripCenters.size(),
                        cfg.presetAutoFarmPlantStep, nextShift
                ), false);
                notifyFarm(mc,
                        "§b✦ Sektor " + (currentSectorIndex + 1) + "/" + sectors.size()
                                + " selesai panen -> Mulai Tanam (" + cfg.presetAutoFarmPlantStep + "×" + cfg.presetAutoFarmPlantStep + ")",
                        0xFF66EEFF, 4000L);

                beginMoveToStripTarget(mc, cfg, now, false);
                return;
            }
        }

        // Jika tadi pindah ke Fase Tanam di tengah panen (early plant), kembali tepat ke titik berhenti terakhir!
        if ("FULL".equals(cfg.presetAutoFarmCycleMode) && phase == Phase.PLANT && earlyPlantTriggered && resumeHarvestStripIndex >= 0) {
            this.earlyPlantTriggered = false;
            this.partialPlantSweepBound = Double.NaN;
            this.phase = Phase.HARVEST;
            this.lastObservedCropInvCount = countItemInventoryAndHotbar(mc.player.getInventory(), this.activeCrop.cropItem);
            this.lastYieldTrackSweep = Double.NaN;
            setupSectorPlan(cfg, currentSectorIndex, Phase.HARVEST);
            this.currentStripIndex = Math.min(resumeHarvestStripIndex, Math.max(0, stripCenters.size() - 1));
            this.currentSweepDir = resumeHarvestSweepDir;
            double savedSweep = this.resumeHarvestSweepCoord;
            this.resumeHarvestStripIndex = -1;
            this.resumeHarvestSweepCoord = Double.NaN;

            double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
            double fallbackSweep = getStripEdgeCoord(currentSweepDir, true);
            double nextSweep = Double.isNaN(savedSweep)
                    ? fallbackSweep
                    : Math.max(sweepMin + 0.50, Math.min(sweepMax - 0.50, savedSweep));
            setTargetXZFromAxes(nextSweep, nextShift);
            notifyFarm(mc,
                    "§a✦ Lanjut panen sisa Sektor " + (currentSectorIndex + 1)
                            + " (strip " + (currentStripIndex + 1) + "/" + stripCenters.size() + ")",
                    0xFF44FF66, 4000L);

            beginMoveToStripTarget(mc, cfg, now, false);

            int emptyAfterEarly = countEmptySlots(mc.player.getInventory());
            if (emptyAfterEarly <= cfg.presetAutoFarmSafeEmptySlots) {
                int dynNeed = computeDynamicSectorSeedNeeded(cfg);
                int estRem = estimateRemainingSeeds(mc, cfg);
                int offBackup = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
                int safeThreshold = (int) Math.ceil(dynNeed * 1.45) + 96;
                boolean safeSellNow = (estRem + offBackup) >= safeThreshold;
                if (safeSellNow || emptyAfterEarly == 0) {
                    String sellCmd = pickBestSellCommandForInventory(mc, cfg, safeSellNow);
                    if (sellCmd != null) {
                        notifyFarm(mc, "§e✦ Tas penuh setelah tanam — jual dulu sebelum lanjut panen!", 0xFFFFCC44, 3500L);
                        queueSmartSell(mc, sellCmd, emptyAfterEarly, now, FarmState.ROTATE_SMOOTH, true);
                    }
                }
            }
            return;
        }

        // Lanjut ke sektor berikutnya (lewati sektor yang seluruh stripnya muda — sambil catat ke deferredYoungStripCenters!)
        Phase finishedPhase = this.phase;
        while (++currentSectorIndex < sectors.size()) {
            this.earlyPlantCountInSector = 0;
            this.earlyPlantTriggered = false;
            this.resumeHarvestStripIndex = -1;
            this.resumeHarvestSweepCoord = Double.NaN;
            this.partialPlantSweepBound = Double.NaN;
            this.sectorPlantedUpToShift = Double.NaN;
            this.sectorVerifyPasses = 0;
            this.currentStripRevisits = 0;
            this.revisitSlowMode = false;
            this.currentStripNeedsArrivalMaturityCheck = false;
            // B. Pertahankan fase PLANT untuk SEMUA sektor jika sedang dalam fallback penanaman mode FULL!
            boolean stayPlantPhase = "PLANT".equals(cfg.presetAutoFarmCycleMode) || fullModePlantOnlyFallback;
            this.phase = stayPlantPhase ? Phase.PLANT : Phase.HARVEST;
            setupSectorPlan(cfg, currentSectorIndex, this.phase);

            boolean hasWork = (this.phase == Phase.PLANT)
                    ? advanceToNextUnplantedStrip(mc, cfg)
                    : advanceToNextMatureStripInSector(mc, cfg);
            if (!hasWork) {
                continue;
            }

            if (this.phase == Phase.HARVEST && this.currentStripIndex > 0) {
                double firstHarvestCenter = stripCenters.get(this.currentStripIndex);
                double skippedBoundary = firstHarvestCenter - (shiftDirection * (cfg.presetAutoFarmHarvestStep / 2.0));
                int emptyInSkipped = countEmptyFarmlandInBand(mc, sectors.get(currentSectorIndex).startShift(), skippedBoundary);
                if (emptyInSkipped == 0) {
                    this.sectorPlantedUpToShift = skippedBoundary;
                }
            }

            this.currentSweepDir = chooseNearestSweepDir(mc);
            double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
            double nextSweep = getStripEdgeCoord(currentSweepDir, true);
            setTargetXZFromAxes(nextSweep, nextShift);
            notifyFarm(mc,
                    "§a✦ Lanjut Sektor " + (currentSectorIndex + 1) + "/" + sectors.size()
                            + (fullModePlantOnlyFallback ? " (Tanam)" : ""),
                    0xFF44FF66, 3500L);

            beginMoveToStripTarget(mc, cfg, now, false);

            // Sektor sebelumnya sudah selesai ditanam -> jual dulu sisa hasil panen sebelum panen sektor baru!
            if (this.phase == Phase.HARVEST && (finishedPhase == Phase.PLANT || countEmptySlots(mc.player.getInventory()) <= cfg.presetAutoFarmSafeEmptySlots)) {
                int emptyNow = countEmptySlots(mc.player.getInventory());
                String sellCmd = pickBestSellCommandForInventory(mc, cfg, !activeCrop.separateSeed);
                if (sellCmd != null) {
                    notifyFarm(mc, "§e✦ Jual sisa panen dulu sebelum lanjut Sektor " + (currentSectorIndex + 1) + "!", 0xFFFFCC44, 3500L);
                    queueSmartSell(mc, sellCmd, emptyNow, now, FarmState.ROTATE_SMOOTH, true);
                }
            }
            return;
        }

        // ==================== B. CEK ULANG STRIP MUDA YANG DITUNDA DI AKHIR SESI ====================
        if (!"PLANT".equals(cfg.presetAutoFarmCycleMode) && !fullModePlantOnlyFallback
                && tryStartDeferredRecheckPass(mc, cfg, now)) {
            return;
        }

        // ==================== E. TANAM FARMLAND KOSONG DARI SEKTOR AWAL YANG SEMPAT DILEWATI ====================
        if ("FULL".equals(cfg.presetAutoFarmCycleMode) && !fullModePlantOnlyFallback
                && tryStartDeferredEmptyPlantPass(mc, cfg, now)) {
            return;
        }

        // #5. AUDIT MENYELURUH 1 LAYER SEBELUM BERHENTI (pastikan 0 sisa matang & 0 farmland kosong!)
        if (tryRunFullLayerFinalAuditAndAction(mc, cfg, now)) {
            return;
        }

        // SEMUA SEKTOR 1 LANTAI SELESAI & TERVERIFIKASI -> BERHENTI & BUNYIKAN BEL KENCANG 1 DETIK!
        finishWithLayerAuditSummary(mc, cfg, now);
    }

    /**
     * #5. Audit menyeluruh 1 layer penuh di akhir sesi & eksekusi aksi otomatis sesuai temuan:
     * 1. Jika masih ada strip siap panen / sisa panen tertinggal -> panen (+ tanam di mode FULL).
     * 2. Jika masih ada farmland kosong & bibit cukup -> langsung terbang maju Sprint-Fly & tanam tepat di petaknya!
     * 3. Jika bibit habis tapi masih ada tanaman matang -> restock otomatis.
     */
    private boolean tryRunFullLayerFinalAuditAndAction(Minecraft mc, ModConfig cfg, long now) {
        if (layerAuditPasses >= 2) {
            return false;
        }
        LayerAuditResult audit = auditFullLayer(mc);
        appendFarmLog(String.format(
                "[LAYER_AUDIT_CHECK] pass=%d farmland=%d mature=%d young=%d empty=%d seeds=%d unloaded=%d",
                layerAuditPasses + 1, audit.totalFarmland(), audit.matureCrops(),
                audit.youngCrops(), audit.emptyFarmland(), audit.seedsInInventory(), audit.unloadedBlocks()
        ), false);

        double fullStart = (shiftDirection > 0) ? shiftMin : shiftMax;
        double fullEnd = (shiftDirection > 0) ? shiftMax : shiftMin;

        // Aksi 1: Cek apakah masih ada strip matang yang layak dipanen (non-PLANT mode)
        if (!"PLANT".equals(cfg.presetAutoFarmCycleMode) && audit.matureCrops() >= 1) {
            List<Double> allH = buildExactStripCenters(fullStart, fullEnd, cfg.presetAutoFarmHarvestStep);
            List<Double> matureCleanup = new ArrayList<>();
            for (double c : allH) {
                StripMatureScan sc = scanStripMatureExact(mc, c, cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY);
                if (sc.status() == StripMaturityStatus.READY
                        || (sc.matureCount() >= 2 && !isDeferredYoungStrip(c))) {
                    matureCleanup.add(c);
                }
            }
            if (!matureCleanup.isEmpty()) {
                this.layerAuditMode = true;
                this.layerAuditPasses++;
                this.phase = Phase.HARVEST;
                this.stripCenters.clear();
                this.stripCenters.addAll(matureCleanup);
                this.layerAuditJustHarvestedCenters.clear();
                this.layerAuditJustHarvestedCenters.addAll(matureCleanup);
                this.currentStripIndex = 0;
                this.currentStripRevisits = 0;
                this.revisitSlowMode = true;
                this.activeFlightShift = Double.NaN;
                resetStripTelemetry();

                double firstShift = resolveFlightShiftForCurrentStrip(mc, cfg);
                StripMatureScan firstSc = scanStripMatureExact(mc, stripCenters.get(0), cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY);
                double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                double pLow = Double.isNaN(firstSc.minMatureSweep()) ? (sweepMin + 0.50) : Math.max(sweepMin + 0.50, firstSc.minMatureSweep() - 1.5);
                double pHigh = Double.isNaN(firstSc.maxMatureSweep()) ? (sweepMax - 0.50) : Math.min(sweepMax - 0.50, firstSc.maxMatureSweep() + 1.5);
                if (Math.abs(curSw - pLow) <= Math.abs(curSw - pHigh)) {
                    this.currentSweepDir = 1;
                    setTargetXZFromAxes(pLow, firstShift);
                    this.revisitEndSweep = pHigh;
                } else {
                    this.currentSweepDir = -1;
                    setTargetXZFromAxes(pHigh, firstShift);
                    this.revisitEndSweep = pLow;
                }
                appendFarmLog("[LAYER_AUDIT_ACTION] HARVEST cleanup strips=" + matureCleanup.size() + " mature=" + audit.matureCrops(), false);
                notifyFarm(mc,
                        "§e✦ Audit 1 Layer: ditemukan " + audit.matureCrops() + " tanaman matang tersisa — bersihkan sekarang!",
                        0xFFFFCC44, 4500L);
                beginMoveToStripTarget(mc, cfg, now, false);

                int emptyNow = countEmptySlots(mc.player.getInventory());
                if (emptyNow <= cfg.presetAutoFarmSafeEmptySlots) {
                    String sellCmd = pickBestSellCommandForInventory(mc, cfg, !activeCrop.separateSeed);
                    if (sellCmd != null) {
                        queueSmartSell(mc, sellCmd, emptyNow, now, FarmState.ROTATE_SMOOTH, true);
                    }
                }
                return true;
            }
        }

        // Aksi 2: Cek apakah masih ada farmland kosong di seluruh layer (mode FULL atau PLANT)
        if (("FULL".equals(cfg.presetAutoFarmCycleMode) || "PLANT".equals(cfg.presetAutoFarmCycleMode))
                && audit.emptyFarmland() >= 1) {
            if (audit.seedsInInventory() > 0) {
                List<Double> allP = buildExactStripCenters(fullStart, fullEnd, cfg.presetAutoFarmPlantStep);
                List<Double> emptyCleanup = new ArrayList<>();
                for (double c : allP) {
                    StripEmptyScan esc = scanStripEmptyExact(mc, c, cfg.presetAutoFarmPlantStep, this.lockedFloorBlockY);
                    if (esc.emptyCount() >= 1) {
                        emptyCleanup.add(c);
                    }
                }
                if (!emptyCleanup.isEmpty()) {
                    this.layerAuditMode = true;
                    this.layerAuditPasses++;
                    this.phase = Phase.PLANT;
                    this.stripCenters.clear();
                    this.stripCenters.addAll(emptyCleanup);
                    this.layerAuditJustHarvestedCenters.clear();
                    this.currentStripIndex = 0;
                    this.currentStripRevisits = 0;
                    this.revisitSlowMode = true;
                    this.activeFlightShift = Double.NaN;
                    resetStripTelemetry();

                    StripEmptyScan firstEmp = scanStripEmptyExact(mc, stripCenters.get(0), cfg.presetAutoFarmPlantStep, this.lockedFloorBlockY);
                    double firstShift = firstEmp.recommendedFlightShift(stripCenters.get(0));
                    this.activeFlightShift = firstShift;
                    double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                    double pLow = Double.isNaN(firstEmp.minEmptySweep()) ? (sweepMin + 0.50) : Math.max(sweepMin + 0.50, firstEmp.minEmptySweep() - 1.5);
                    double pHigh = Double.isNaN(firstEmp.maxEmptySweep()) ? (sweepMax - 0.50) : Math.min(sweepMax - 0.50, firstEmp.maxEmptySweep() + 1.5);
                    if (Math.abs(curSw - pLow) <= Math.abs(curSw - pHigh)) {
                        this.currentSweepDir = 1;
                        setTargetXZFromAxes(pLow, firstShift);
                        this.revisitEndSweep = pHigh;
                    } else {
                        this.currentSweepDir = -1;
                        setTargetXZFromAxes(pHigh, firstShift);
                        this.revisitEndSweep = pLow;
                    }
                    appendFarmLog("[LAYER_AUDIT_ACTION] PLANT cleanup strips=" + emptyCleanup.size()
                            + " empty=" + audit.emptyFarmland() + " seeds=" + audit.seedsInInventory(), false);
                    notifyFarm(mc,
                            "§b✦ Audit 1 Layer: ditemukan " + audit.emptyFarmland() + " farmland kosong — menanam sekarang!",
                            0xFF66EEFF, 4500L);
                    beginMoveToStripTarget(mc, cfg, now, false);
                    return true;
                }
            } else {
                appendFarmLog("[LAYER_AUDIT_WARN] Sisa " + audit.emptyFarmland() + " farmland kosong tapi bibit di tas habis!", false);
            }
        }
        return false;
    }

    private void finishWithLayerAuditSummary(Minecraft mc, ModConfig cfg, long now) {
        LayerAuditResult finalAudit = auditFullLayer(mc);

        // #3. Setelah 100% farmland terverifikasi sudah ditanami ulang (empty == 0), langsung jual sisa hasil panen di tas!
        if (!pendingFinalSellBeforeStop
                && finalAudit.emptyFarmland() == 0
                && !"PLANT".equals(cfg.presetAutoFarmCycleMode)) {
            String finalSellCmd = pickBestSellCommandForInventory(mc, cfg, !activeCrop.separateSeed);
            if (finalSellCmd != null) {
                this.pendingFinalSellBeforeStop = true;
                this.finalSellSucceeded = false;
                int emptyNow = countEmptySlots(mc.player.getInventory());
                appendFarmLog(String.format(
                        "[FINAL_LAYER_SELL] empty=0 -> jual sisa hasil panen (%d item) via /%s",
                        finalAudit.seedsInInventory(), finalSellCmd
                ), false);
                notifyFarm(mc,
                        "§e✦ Semua farmland 100% tertanam — menjual sisa hasil panen di tas...",
                        0xFFFFCC44, 3500L);
                queueSmartSell(mc, finalSellCmd, emptyNow, now, FarmState.FINAL_SELL_COMPLETE, true);
                return;
            }
        }

        StringBuilder note = new StringBuilder();
        if (finalSellSucceeded) {
            note.append(" + sisa panen terjual");
        }
        if (finalAudit.emptyFarmland() > 0 && finalAudit.seedsInInventory() <= 0) {
            note.append(" (sisa ").append(finalAudit.emptyFarmland()).append(" kosong: bibit habis)");
        } else if (finalAudit.emptyFarmland() > 0) {
            note.append(" (sisa ").append(finalAudit.emptyFarmland()).append(" kosong)");
        }
        if (!deferredYoungStripCenters.isEmpty()) {
            note.append(" (").append(deferredYoungStripCenters.size()).append(" strip muda)");
        }
        appendFarmLog(String.format(
                "=== SESSION COMPLETE | LayerFinal(farmland=%d mature=%d young=%d empty=%d seeds=%d)%s ===",
                finalAudit.totalFarmland(), finalAudit.matureCrops(), finalAudit.youngCrops(),
                finalAudit.emptyFarmland(), finalAudit.seedsInInventory(), note
        ), false);
        stop(mc, "§a✔ Auto Farm selesai 1 lantai terverifikasi!" + note, true);
    }

    /**
     * B. Mengecek ulang strip-strip yang sebelumnya dilewati karena muda (<35% matang).
     * Jika selama sesi berjalan ada yang sudah matang (>=35%), langsung dipanen (& ditanam ulang di mode FULL)!
     */
    private boolean tryStartDeferredRecheckPass(Minecraft mc, ModConfig cfg, long now) {
        if (deferredRecheckPasses >= 2 || deferredYoungStripCenters.isEmpty()) {
            return false;
        }
        List<Double> newlyReady = new ArrayList<>();
        for (double c : deferredYoungStripCenters) {
            StripMatureScan sc = scanStripMatureExact(mc, c, cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY);
            if (sc.status() == StripMaturityStatus.READY) {
                newlyReady.add(c);
            }
        }
        if (newlyReady.isEmpty()) {
            return false;
        }

        deferredYoungStripCenters.removeAll(newlyReady);
        this.deferredRecheckMode = true;
        this.deferredRecheckPasses++;
        this.phase = Phase.HARVEST;
        this.stripCenters.clear();
        this.stripCenters.addAll(newlyReady);
        this.deferredJustHarvestedCenters.clear();
        this.deferredJustHarvestedCenters.addAll(newlyReady);
        this.currentStripIndex = 0;
        this.currentStripRevisits = 0;
        this.revisitSlowMode = false;
        this.revisitEndSweep = Double.NaN;
        this.activeFlightShift = Double.NaN;
        resetStripTelemetry();

        this.currentSweepDir = chooseNearestSweepDir(mc);
        double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
        double nextSweep = getStripEdgeCoord(currentSweepDir, true);
        setTargetXZFromAxes(nextSweep, nextShift);
        appendFarmLog("[DEFERRED_RECHECK] pass=" + deferredRecheckPasses + " readyStrips=" + newlyReady.size(), false);
        notifyFarm(mc,
                "§b✦ Cek ulang akhir sesi: " + newlyReady.size() + " strip muda kini matang — panen sekarang!",
                0xFF66EEFF, 4500L);

        beginMoveToStripTarget(mc, cfg, now, false);

        int emptyNow = countEmptySlots(mc.player.getInventory());
        if (emptyNow <= cfg.presetAutoFarmSafeEmptySlots) {
            String sellCmd = pickBestSellCommandForInventory(mc, cfg);
            if (sellCmd != null) {
                queueSmartSell(mc, sellCmd, emptyNow, now, FarmState.ROTATE_SMOOTH, true);
            }
        }
        return true;
    }

    /**
     * E. Menanam semua farmland kosong dari sektor/strip muda yang sempat dilewati di awal sesi FULL.
     */
    private boolean tryStartDeferredEmptyPlantPass(Minecraft mc, ModConfig cfg, long now) {
        if (deferredEmptyPlantPasses >= 1 || deferredEmptyStripCenters.isEmpty()) {
            return false;
        }
        if (countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) <= 0) {
            return false;
        }

        int pStep = cfg.presetAutoFarmPlantStep;
        int minSpacing = Math.max(1, pStep);
        List<Double> centersToPlant = new ArrayList<>();
        for (double c : deferredEmptyStripCenters) {
            if (!stripHasEmptyFarmland(mc, c, pStep)) {
                continue;
            }
            boolean alreadyCovered = false;
            for (double chosen : centersToPlant) {
                if (Math.abs(chosen - c) < (minSpacing - 0.1)) {
                    alreadyCovered = true;
                    break;
                }
            }
            if (!alreadyCovered) {
                centersToPlant.add(c);
            }
        }
        deferredEmptyStripCenters.clear();
        if (centersToPlant.isEmpty()) {
            return false;
        }

        this.deferredEmptyPlantMode = true;
        this.deferredEmptyPlantPasses++;
        this.phase = Phase.PLANT;
        this.stripCenters.clear();
        this.stripCenters.addAll(centersToPlant);
        this.currentStripIndex = 0;
        this.currentStripRevisits = 0;
        this.revisitSlowMode = false;
        this.revisitEndSweep = Double.NaN;
        this.activeFlightShift = Double.NaN;
        resetStripTelemetry();

        if (!advanceToNextUnplantedStrip(mc, cfg)) {
            this.deferredEmptyPlantMode = false;
            return false;
        }

        this.currentSweepDir = chooseNearestSweepDir(mc);
        double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
        double nextSweep = getStripEdgeCoord(currentSweepDir, true);
        setTargetXZFromAxes(nextSweep, nextShift);
        appendFarmLog("[DEFERRED_EMPTY_PLANT] strips=" + centersToPlant.size(), false);
        notifyFarm(mc,
                "§b✦ Menanam " + centersToPlant.size() + " strip farmland kosong dari sektor yang dilewati...",
                0xFF66EEFF, 4500L);

        beginMoveToStripTarget(mc, cfg, now, false);
        return true;
    }

    private void resetStripTelemetry() {
        this.stripClicksFired = 0;
        this.stripSkipWater = 0;
        this.stripSkipYoung = 0;
        this.stripSkipNonCrop = 0;
        this.stripSkipCooldown = 0;
        this.stripSkipShiftWait = 0;
        this.stripSkipAlreadyPlanted = 0;
        this.stripPauseCount = 0;
    }

    private void logCompletedStrip(ModConfig cfg, double plannedShift, double flightShift, StripMatureScan verify, String action) {
        String ax = sweepAlongX ? "Z" : "X";
        String shiftStr = (Math.abs(flightShift - plannedShift) > 0.1)
                ? String.format("%s=%.1f->%.1f", ax, plannedShift, flightShift)
                : String.format("%s=%.1f", ax, plannedShift);
        String secTag = deferredRecheckMode
                ? ("Recheck#" + deferredRecheckPasses)
                : (deferredEmptyPlantMode ? "FillEmpty" : ("S" + (currentSectorIndex + 1) + "/" + sectors.size()));
        String remPart = (verify != null)
                ? String.format("remainingMature=%d/%d (%.1f%%)",
                    verify.matureCount(), verify.totalFarmSpots(),
                    verify.totalFarmSpots() > 0 ? (verify.ratio() * 100.0) : 0.0)
                : "phase=PLANT";
        String line = String.format(
                "%s Strip %d/%d %s %s dir=%+d rev=%d -> %s | %s | clicks=%d | midFix=%d | skips(water=%d, young=%d, nonCrop=%d, cd=%d, shift=%d, planted=%d, pause=%d)",
                secTag, currentStripIndex + 1, stripCenters.size(), phase.name(),
                shiftStr, currentSweepDir, currentStripRevisits, action, remPart,
                stripClicksFired, midRecoverCountInStrip, stripSkipWater, stripSkipYoung, stripSkipNonCrop, stripSkipCooldown,
                stripSkipShiftWait, stripSkipAlreadyPlanted, stripPauseCount
        );
        appendFarmLog(line, false);
    }

    private void logCompletedPlantStrip(ModConfig cfg, double plannedShift, double flightShift, StripEmptyScan emp, String action) {
        String ax = sweepAlongX ? "Z" : "X";
        String shiftStr = (Math.abs(flightShift - plannedShift) > 0.1)
                ? String.format("%s=%.1f->%.1f", ax, plannedShift, flightShift)
                : String.format("%s=%.1f", ax, plannedShift);
        String secTag = layerAuditMode
                ? ("Audit#" + layerAuditPasses)
                : (deferredRecheckMode
                    ? ("Recheck#" + deferredRecheckPasses)
                    : (deferredEmptyPlantMode ? "FillEmpty" : ("S" + (currentSectorIndex + 1) + "/" + sectors.size())));
        String remPart = (emp != null)
                ? String.format("remainingEmpty=%d/%d", emp.emptyCount(), emp.totalFarmSpots())
                : "phase=PLANT";
        String line = String.format(
                "%s Strip %d/%d PLANT %s dir=%+d rev=%d -> %s | %s | clicks=%d | midFix=%d | skips(water=%d, cd=%d, shift=%d, planted=%d, pause=%d)",
                secTag, currentStripIndex + 1, stripCenters.size(),
                shiftStr, currentSweepDir, currentStripRevisits, action, remPart,
                stripClicksFired, midRecoverCountInStrip, stripSkipWater, stripSkipCooldown,
                stripSkipShiftWait, stripSkipAlreadyPlanted, stripPauseCount
        );
        appendFarmLog(line, false);
    }

    private void appendFarmLog(String message, boolean isSessionStart) {
        String ts = LocalTime.now().format(LOG_TIME_FMT);
        String formatted = "[" + ts + "] " + message;
        System.out.println("[TinyMacGz][AutoFarm] " + formatted);
        try {
            Path logFile = ModConfig.getConfigDir().resolve("autofarm.log");
            Files.createDirectories(logFile.getParent());
            if (isSessionStart && Files.exists(logFile) && Files.size(logFile) > 262144L) {
                Files.writeString(logFile, formatted + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } else {
                Files.writeString(logFile, formatted + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Auto-Restock saat bibit habis di tengah fase TANAM pada mode FULL:
     * Jangan langsung berhenti bila di sektor/strip berikutnya masih ada tanaman matang!
     * Simpan strip tanam yang belum selesai ke deferredEmptyStripCenters, panen sektor sebelah untuk isi bibit,
     * lalu otomatis kembali menanam farmland kosong tersebut!
     */
    private void handleOutOfSeedsDuringPlant(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, true, false);
        if (!"FULL".equals(cfg.presetAutoFarmCycleMode)) {
            stop(mc, "§e✦ Auto Farm berhenti: Bibit " + activeCrop.displayName + " habis!", true);
            return;
        }

        // Catat semua strip tanam saat ini yang belum selesai ke antrean deferredEmptyStripCenters
        for (int i = Math.max(0, currentStripIndex); i < stripCenters.size(); i++) {
            recordDeferredEmptyStrip(stripCenters.get(i));
        }
        // Izinkan pass tanam farmland kosong berjalan lagi setelah bibit terisi ulang
        this.deferredEmptyPlantPasses = 0;

        // 1. Jika sedang early-plant dan masih ada sisa strip panen di sektor ini, langsung kembali panen!
        if (earlyPlantTriggered && resumeHarvestStripIndex >= 0) {
            this.earlyPlantTriggered = false;
            this.partialPlantSweepBound = Double.NaN;
            this.phase = Phase.HARVEST;
            this.lastObservedCropInvCount = countItemInventoryAndHotbar(mc.player.getInventory(), this.activeCrop.cropItem);
            this.lastYieldTrackSweep = Double.NaN;
            setupSectorPlan(cfg, currentSectorIndex, Phase.HARVEST);
            this.currentStripIndex = Math.min(resumeHarvestStripIndex, Math.max(0, stripCenters.size() - 1));
            this.currentSweepDir = resumeHarvestSweepDir;
            double savedSweep = this.resumeHarvestSweepCoord;
            this.resumeHarvestStripIndex = -1;
            this.resumeHarvestSweepCoord = Double.NaN;

            double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
            double fallbackSweep = getStripEdgeCoord(currentSweepDir, true);
            double nextSweep = Double.isNaN(savedSweep)
                    ? fallbackSweep
                    : Math.max(sweepMin + 0.50, Math.min(sweepMax - 0.50, savedSweep));
            setTargetXZFromAxes(nextSweep, nextShift);
            appendFarmLog("[AUTO_RESTOCK] Bibit habis saat early-plant -> lanjut panen sisa S" + (currentSectorIndex + 1), false);
            notifyFarm(mc, "§e✦ Bibit habis saat tanam — lanjut panen sisa sektor dulu untuk isi bibit!", 0xFFFFCC44, 4500L);

            beginMoveToStripTarget(mc, cfg, now, false);
            return;
        }

        // 2. Cari sektor berikutnya yang masih memiliki strip matang untuk dipanen (isi ulang bibit!)
        int searchStart = deferredEmptyPlantMode ? 0 : (currentSectorIndex + 1);
        for (int sIdx = searchStart; sIdx < sectors.size(); sIdx++) {
            List<Double> hPlan = computeStripCentersForSector(cfg, sIdx, Phase.HARVEST);
            for (int stIdx = 0; stIdx < hPlan.size(); stIdx++) {
                StripMaturityStatus st = scanStripMatureExact(mc, hPlan.get(stIdx), cfg.presetAutoFarmHarvestStep, this.lockedFloorBlockY).status();
                if (st == StripMaturityStatus.READY || st == StripMaturityStatus.UNKNOWN) {
                    this.deferredEmptyPlantMode = false;
                    this.deferredRecheckMode = false;
                    this.fullModePlantOnlyFallback = false;
                    this.earlyPlantTriggered = false;
                    this.earlyPlantCountInSector = 0;
                    this.resumeHarvestStripIndex = -1;
                    this.resumeHarvestSweepCoord = Double.NaN;
                    this.partialPlantSweepBound = Double.NaN;
                    this.sectorPlantedUpToShift = Double.NaN;
                    this.sectorVerifyPasses = 0;
                    this.currentStripRevisits = 0;
                    this.revisitSlowMode = false;
                    this.currentSectorIndex = sIdx;
                    this.phase = Phase.HARVEST;
                    setupSectorPlan(cfg, sIdx, Phase.HARVEST);
                    this.currentStripIndex = Math.min(stIdx, Math.max(0, stripCenters.size() - 1));
                    this.currentStripNeedsArrivalMaturityCheck = (st == StripMaturityStatus.UNKNOWN);

                    this.currentSweepDir = chooseNearestSweepDir(mc);
                    double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
                    double nextSweep = getStripEdgeCoord(currentSweepDir, true);
                    setTargetXZFromAxes(nextSweep, nextShift);
                    appendFarmLog("[AUTO_RESTOCK] Bibit habis saat tanam -> pindah panen S" + (sIdx + 1) + " strip " + (currentStripIndex + 1), false);
                    notifyFarm(mc,
                            "§e✦ Bibit habis — panen Sektor " + (sIdx + 1) + "/" + sectors.size()
                                    + " dulu untuk isi bibit, lalu balik tanam!",
                            0xFFFFCC44, 4800L);

                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }
            }
        }

        // 3. Cek daftar strip muda tertunda barangkali sudah ada yang matang
        if (tryStartDeferredRecheckPass(mc, cfg, now)) {
            return;
        }

        // Memang sudah tidak ada tanaman matang tersisa di seluruh lantai untuk isi ulang bibit
        stop(mc, "§e✦ Auto Farm berhenti: Bibit " + activeCrop.displayName + " habis & tidak ada tanaman matang tersisa!", true);
    }

    // ==================== SMART SELL + SEED RETENTION ====================
    /**
     * Memilih command jual paling tepat untuk isi tas saat ini (mengembalikan null jika tidak ada item panen di tas).
     */
    private String pickBestSellCommandForInventory(Minecraft mc, ModConfig cfg) {
        return pickBestSellCommandForInventory(mc, cfg, true);
    }

    private String pickBestSellCommandForInventory(Minecraft mc, ModConfig cfg, boolean allowSellingSeeds) {
        if (mc == null || mc.player == null) return null;
        Inventory inv = mc.player.getInventory();
        if (activeCrop.separateSeed) {
            if (!isSellCommandItemSafe(cfg.presetAutoFarmSellCommand)) {
                return null;
            }
            if (countItemInventoryAndHotbar(inv, activeCrop.cropItem) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
            }
            String otherNonSeed = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
            if (otherNonSeed != null) {
                return otherNonSeed;
            }
            if (allowSellingSeeds && countItemInventoryAndHotbar(inv, activeCrop.seedItem) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.seedSellName);
            }
            return null;
        }
        if (countItemInventoryAndHotbar(inv, activeCrop.cropItem) > 0) {
            return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
        }
        String otherNonSeed = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
        if (otherNonSeed != null) {
            return otherNonSeed;
        }
        if (allowSellingSeeds && hasAnySellableFarmItem(inv)) {
            return cfg.presetAutoFarmSellCommand;
        }
        return null;
    }

    /**
     * C. Mencari item hasil panen lain (BUKAN cadangan bibit aktif!) yang bisa dijual spesifik
     * agar tidak pernah mengirim command jual kosong yang menyapu bersih cadangan bibit.
     */
    private String pickOtherNonSeedFarmSellCommand(Inventory inv, ModConfig cfg, Item protectedSeed) {
        if (!isSellCommandItemSafe(cfg.presetAutoFarmSellCommand)) {
            return null;
        }
        Item[] candidates = {
                Items.POISONOUS_POTATO, Items.WHEAT, Items.BEETROOT,
                Items.CARROT, Items.POTATO, Items.NETHER_WART,
                Items.WHEAT_SEEDS, Items.BEETROOT_SEEDS
        };
        String[] tokens = {
                "poisonous_potato", "wheat", "beetroot",
                "carrot", "potato", "nether_wart",
                "wheat_seeds", "beetroot_seeds"
        };
        for (int i = 0; i < candidates.length; i++) {
            if (candidates[i] == protectedSeed) continue;
            if (countItemInventoryAndHotbar(inv, candidates[i]) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, tokens[i]);
            }
        }
        return null;
    }

    private boolean handleSmartSellCheck(Minecraft mc, ModConfig cfg, long now) {
        Inventory inv = mc.player.getInventory();
        int emptySlots = countEmptySlots(inv);
        int safeSlots = cfg.presetAutoFarmSafeEmptySlots;

        if (emptySlots > safeSlots) {
            return false;
        }

        // Mode HARVEST saja: langsung jual otomatis begitu slot kosong <= safeSlots (tanpa wajib nyalakan Auto Sell terpisah!)
        if ("HARVEST".equals(cfg.presetAutoFarmCycleMode)) {
            String cmd = pickBestSellCommandForInventory(mc, cfg, true);
            if (cmd != null) {
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }
            if (emptySlots == 0) {
                stop(mc, "§e✦ Auto Farm berhenti: Tas penuh oleh item non-farm!", true);
                return true;
            }
            return false;
        }

        // Mode FULL (Panen + Jual + Sisa Bibit + Tanam):
        if (activeCrop.separateSeed) {
            // Pengaman keras: untuk Wheat/Beetroot, command kustom tanpa {item} akan ikut menjual seeds!
            if (!isSellCommandItemSafe(cfg.presetAutoFarmSellCommand)) {
                if (emptySlots == 0) {
                    stop(mc, "§c✦ Auto Farm berhenti: Tambahkan {item} di Sell Command agar bibit tidak ikut terjual!", true);
                    return true;
                }
                return false;
            }
            // 1. Selalu jual hasil panen utama dulu (/sellall inventory wheat atau beetroot) — seeds 100% aman!
            int mainCropCount = countItemInventoryAndHotbar(inv, activeCrop.cropItem);
            if (mainCropCount > 0) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }
            // 2. Jual item farm sampingan lain (bukan bibit aktif) jika ada
            String otherNonSeedCmd = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
            if (otherNonSeedCmd != null) {
                return triggerSmartSell(mc, otherNonSeedCmd, emptySlots, now);
            }

            // 3. C. Lindungi cadangan bibit Wheat/Beetroot!
            // HANYA jual bibit jika estimasi hasil panen sisa sektor + offhand BENAR-BENAR cukup mengganti seluruh kebutuhan tanam!
            int seedCount = countItemInventoryAndHotbar(inv, activeCrop.seedItem);
            int dynamicSeedNeeded = computeDynamicSectorSeedNeeded(cfg);
            int estFutureSeeds = estimateRemainingSeeds(mc, cfg);
            int offhandBackup = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
            boolean safeToSellSeeds = (estFutureSeeds + offhandBackup) >= dynamicSeedNeeded;

            if (seedCount > 0 && safeToSellSeeds) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.seedSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }

            // Jika tas kritis (<=1 slot kosong) dan bibit TIDAK boleh dijual -> tanam pita kosong di belakang dulu untuk mengosongkan tas!
            if (emptySlots <= 1 && !safeToSellSeeds && seedCount >= 64) {
                if (tryTriggerEarlyPlantBehind(mc, cfg, now)) {
                    return true;
                }
            }

            // Jangan pernah jual cadangan bibit wajib! Jika tas benar-benar 0 slot kosong, berhenti aman dengan pesan jelas.
            if (emptySlots == 0) {
                stop(mc, "§e✦ Auto Farm berhenti: Tas penuh bibit " + activeCrop.displayName
                        + " (ditahan agar cadangan bibit tidak terjual)!", true);
                return true;
            }
            return false;
        } else {
            // Carrot / Potato / Nether Wart (crop == seed):
            int cropCount = countItemInventoryAndHotbar(inv, activeCrop.cropItem);
            int dynamicSeedNeeded = computeDynamicSectorSeedNeeded(cfg);
            int estFutureYield = estimateRemainingSeeds(mc, cfg);
            int offhandBackup = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;

            // Kunci Bibit dinamis dengan margin pengaman 1.45x + 96 bibit (dan jangan jual di 30 blok terakhir strip terakhir!)
            boolean onLastStripEnd = (currentStripIndex >= stripCenters.size() - 1)
                    && computeRemainingHarvestBlocksInSector(mc, cfg) < Math.max(90, cfg.presetAutoFarmHarvestStep * 30);
            int safeSeedThreshold = (int) Math.ceil(dynamicSeedNeeded * 1.45) + 96;
            boolean safeToSellAll = !onLastStripEnd && ((estFutureYield + offhandBackup) >= safeSeedThreshold);

            if (cropCount > 0 && safeToSellAll) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }

            // Jika sudah masuk fase Kunci Bibit dan tas benar-benar hampir penuh (0-1 slot kosong):
            if (emptySlots <= 1 && !safeToSellAll) {
                if (sectors.isEmpty() || currentSectorIndex < 0 || currentSectorIndex >= sectors.size() || stripCenters.isEmpty()) {
                    if (cropCount > 0) {
                        String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                        return triggerSmartSell(mc, cmd, emptySlots, now);
                    }
                    return false;
                }
                SectorRange sec = sectors.get(currentSectorIndex);
                double fromShift = Double.isNaN(sectorPlantedUpToShift) ? sec.startShift() : sectorPlantedUpToShift;
                int safeIdx = Math.max(0, Math.min(currentStripIndex, stripCenters.size() - 1));
                double curStripCenter = stripCenters.get(safeIdx);
                double halfH = cfg.presetAutoFarmHarvestStep / 2.0;

                // Opsi 1: Jika ada pita BARU di belakang yang belum ditanam & punya farmland kosong, tanam dulu utk kosongkan tas
                if (!deferredRecheckMode && cropCount >= 64 && currentStripIndex > 0) {
                    double completedBoundary = curStripCenter - (shiftDirection * halfH);
                    double newUnplantedWidth = (completedBoundary - fromShift) * shiftDirection;

                    if (newUnplantedWidth >= 2.5) {
                        int actualEmptyInBand = countEmptyFarmlandInBand(mc, fromShift, completedBoundary);
                        if (actualEmptyInBand >= 24 || actualEmptyInBand < 0) {
                            double curSweepPos = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                            this.resumeHarvestStripIndex = currentStripIndex;
                            this.resumeHarvestSweepDir = currentSweepDir;
                            this.resumeHarvestSweepCoord = curSweepPos;
                            this.earlyPlantTriggered = true;
                            this.earlyPlantCountInSector++;
                            this.sectorPlantedUpToShift = completedBoundary;
                            this.partialPlantSweepBound = Double.NaN;

                            this.phase = Phase.PLANT;
                            setupPartialPlantPlan(cfg, currentSectorIndex, fromShift, completedBoundary);
                            if (advanceToNextUnplantedStrip(mc, cfg)) {
                                resetStripTelemetry();
                                this.currentSweepDir = chooseNearestSweepDir(mc);
                                double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
                                double nextSweep = getStripEdgeCoord(currentSweepDir, true);

                                notifyFarm(mc,
                                        "§e✦ Tas penuh saat kunci bibit — tanam pita kosong dulu, lalu lanjut strip "
                                                + (resumeHarvestStripIndex + 1) + "!",
                                        0xFFFFCC44, 4500L);
                                releaseKeys(mc, true, false);
                                setTargetXZFromAxes(nextSweep, nextShift);
                                beginMoveToStripTarget(mc, cfg, now, false);
                                return true;
                            } else {
                                this.earlyPlantTriggered = false;
                                this.resumeHarvestStripIndex = -1;
                                this.phase = Phase.HARVEST;
                                setupSectorPlan(cfg, currentSectorIndex, Phase.HARVEST);
                                this.currentStripIndex = Math.min(currentStripIndex, Math.max(0, stripCenters.size() - 1));
                            }
                        } else {
                            // Pita belakang sudah ada wortel -> majukan batas tertanam & cek ulang apakah sudah aman jual!
                            this.sectorPlantedUpToShift = completedBoundary;
                            int refreshedNeed = computeDynamicSectorSeedNeeded(cfg);
                            if (cropCount > 0 && (estFutureYield + offhandBackup) >= refreshedNeed) {
                                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                                return triggerSmartSell(mc, cmd, emptySlots, now);
                            }
                        }
                    }
                }

                // E. Jangan pernah loncat ke fase Tanam sebelum strip terakhir selesai 100%!
                // Opsi 2 (ANTI-STOP): Jika tidak ada pita kosong yg bisa ditanam dulu dan tas penuh hasil panen,
                // jual dulu agar slot terbuka dan panen tidak berhenti (cadangan bibit di Offhand tetap aman!).
                if (cropCount > 0) {
                    String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                    return triggerSmartSell(mc, cmd, emptySlots, now);
                }
                if (hasAnySellableFarmItem(inv)) {
                    return triggerSmartSell(mc, cfg.presetAutoFarmSellCommand, emptySlots, now);
                }
            }
        }

        // Hanya berhenti jika tas benar-benar 0 slot kosong DAN tidak ada 1 pun item farm yang bisa dijual
        if (emptySlots == 0) {
            stop(mc, "§e✦ Auto Farm berhenti: Tas penuh oleh item non-farm!", true);
            return true;
        }
        return false;
    }

    /**
     * C. Memicu tanam awal pada pita baru [fromShift .. completedBoundary] di belakang karakter
     * untuk mengosongkan slot tas yang penuh bibit tanpa menjual cadangan bibit wajib.
     */
    private boolean tryTriggerEarlyPlantBehind(Minecraft mc, ModConfig cfg, long now) {
        if (deferredRecheckMode || sectors.isEmpty() || currentSectorIndex < 0
                || currentSectorIndex >= sectors.size() || stripCenters.isEmpty() || currentStripIndex <= 0) {
            return false;
        }
        SectorRange sec = sectors.get(currentSectorIndex);
        double fromShift = Double.isNaN(sectorPlantedUpToShift) ? sec.startShift() : sectorPlantedUpToShift;
        int safeIdx = Math.max(0, Math.min(currentStripIndex, stripCenters.size() - 1));
        double curStripCenter = stripCenters.get(safeIdx);
        double halfH = cfg.presetAutoFarmHarvestStep / 2.0;
        double completedBoundary = curStripCenter - (shiftDirection * halfH);
        double newUnplantedWidth = (completedBoundary - fromShift) * shiftDirection;
        if (newUnplantedWidth < 2.5) {
            return false;
        }
        int actualEmptyInBand = countEmptyFarmlandInBand(mc, fromShift, completedBoundary);
        if (actualEmptyInBand >= 0 && actualEmptyInBand < 24) {
            this.sectorPlantedUpToShift = completedBoundary;
            return false;
        }

        double curSweepPos = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        this.resumeHarvestStripIndex = currentStripIndex;
        this.resumeHarvestSweepDir = currentSweepDir;
        this.resumeHarvestSweepCoord = curSweepPos;
        this.earlyPlantTriggered = true;
        this.earlyPlantCountInSector++;
        this.sectorPlantedUpToShift = completedBoundary;
        this.partialPlantSweepBound = Double.NaN;

        this.phase = Phase.PLANT;
        setupPartialPlantPlan(cfg, currentSectorIndex, fromShift, completedBoundary);
        if (advanceToNextUnplantedStrip(mc, cfg)) {
            resetStripTelemetry();
            this.currentSweepDir = chooseNearestSweepDir(mc);
            double nextShift = resolveFlightShiftForCurrentStrip(mc, cfg);
            double nextSweep = getStripEdgeCoord(currentSweepDir, true);

            notifyFarm(mc,
                    "§e✦ Tas penuh bibit — tanam pita kosong dulu, lalu lanjut strip "
                            + (resumeHarvestStripIndex + 1) + "!",
                    0xFFFFCC44, 4500L);
            releaseKeys(mc, true, false);
            setTargetXZFromAxes(nextSweep, nextShift);
            beginMoveToStripTarget(mc, cfg, now, false);
            return true;
        }

        this.earlyPlantTriggered = false;
        this.resumeHarvestStripIndex = -1;
        this.phase = Phase.HARVEST;
        setupSectorPlan(cfg, currentSectorIndex, Phase.HARVEST);
        this.currentStripIndex = Math.min(safeIdx, Math.max(0, stripCenters.size() - 1));
        return false;
    }

    private void updateLiveHarvestYieldStats(Minecraft mc, ModConfig cfg, double curSweep) {
        int nowCount = countItemInventoryAndHotbar(mc.player.getInventory(), activeCrop.cropItem);
        if (lastObservedCropInvCount >= 0 && nowCount > lastObservedCropInvCount) {
            sessionCropsCollected += (nowCount - lastObservedCropInvCount);
        }
        lastObservedCropInvCount = nowCount;

        if (!Double.isNaN(lastYieldTrackSweep)) {
            double ds = Math.abs(curSweep - lastYieldTrackSweep);
            if (ds > 0.05 && ds < 4.0) {
                sessionHarvestedBlocksEst += ds * cfg.presetAutoFarmHarvestStep;
            }
        }
        lastYieldTrackSweep = curSweep;
    }

    private double getConservativeYieldPerBlock(Minecraft mc) {
        ItemStack held = (mc != null && mc.player != null) ? mc.player.getMainHandItem() : ItemStack.EMPTY;
        double fallback = (!held.isEmpty() && held.isEnchanted()) ? 2.2 : 1.35;
        if (sessionHarvestedBlocksEst >= 60.0 && sessionCropsCollected >= 60) {
            double measured = sessionCropsCollected / sessionHarvestedBlocksEst;
            // Diskon 20% sebagai margin pengaman agar bibit tidak pernah kurang
            return Math.max(1.25, Math.min(3.8, measured * 0.80));
        }
        return fallback;
    }

    private int computeDynamicSectorSeedNeeded(ModConfig cfg) {
        double longLen = Math.max(1.0, sweepMax - sweepMin);
        if (deferredRecheckMode) {
            int effStride = Math.max(1, cfg.presetAutoFarmHarvestStep);
            return (int) Math.ceil(Math.max(1, deferredJustHarvestedCenters.size()) * effStride * longLen * 1.05);
        }
        if (sectors.isEmpty() || currentSectorIndex < 0 || currentSectorIndex >= sectors.size()) {
            return sectorSeedNeeded;
        }
        SectorRange sec = sectors.get(currentSectorIndex);
        double fromShift = Double.isNaN(sectorPlantedUpToShift) ? sec.startShift() : sectorPlantedUpToShift;
        double unplantedWidth = Math.abs(sec.endShift() - fromShift);
        return (int) Math.ceil(unplantedWidth * longLen * 1.03);
    }

    private int computeRemainingHarvestBlocksInSector(Minecraft mc, ModConfig cfg) {
        if (stripCenters.isEmpty()) {
            return 0;
        }
        double longLen = Math.max(1.0, sweepMax - sweepMin);
        double curSweep = (mc != null && mc.player != null)
                ? (sweepAlongX ? mc.player.getX() : mc.player.getZ())
                : getStripEdgeCoord(currentSweepDir, true);
        double endSweep = Double.isNaN(revisitEndSweep) ? getStripEdgeCoord(currentSweepDir, false) : revisitEndSweep;
        double remCurStrip = Math.max(0.0, Math.min(longLen, (endSweep - curSweep) * currentSweepDir));
        int futureFullStrips = Math.max(0, stripCenters.size() - 1 - currentStripIndex);
        // Tiap strip berjarak tepat selebar AoE (stride = step) tanpa menumpuk baris kosong
        int effectiveNewWidth = Math.max(1, cfg.presetAutoFarmHarvestStep);
        double totalRemLength = remCurStrip + (futureFullStrips * longLen);
        return (int) Math.floor(totalRemLength * effectiveNewWidth);
    }

    private int estimateRemainingSeeds(Minecraft mc, ModConfig cfg) {
        int remBlocks = computeRemainingHarvestBlocksInSector(mc, cfg);
        return (int) Math.floor(remBlocks * getConservativeYieldPerBlock(mc));
    }

    private int estimateRemainingSeeds(int remainingStrips) {
        if (sectors.isEmpty() || currentSectorIndex >= sectors.size() || stripCenters.isEmpty()) {
            return 0;
        }
        SectorRange sec = sectors.get(currentSectorIndex);
        double frac = remainingStrips / (double) Math.max(1, stripCenters.size());
        return (int) Math.floor(sec.estimatedBlocks() * frac * 1.35);
    }

    private String buildSpecificSellCommand(String baseCmd, String itemToken) {
        String clean = (baseCmd == null || baseCmd.isBlank()) ? "/sellall inventory" : baseCmd.trim();
        if (clean.startsWith("/")) {
            clean = clean.substring(1).trim();
        }
        // Dukung placeholder {item} untuk command jual kustom (misal "/sell inventory {item}")
        if (clean.toLowerCase(java.util.Locale.ROOT).contains("{item}")) {
            String replacement = (itemToken != null) ? itemToken : "";
            return clean.replaceAll("(?i)\\{item\\}", Matcher.quoteReplacement(replacement)).replaceAll("\\s+", " ").trim();
        }
        // Jika user memakai default "/sellall inventory", otomatis tambahkan nama item spesifik
        if (clean.equalsIgnoreCase("sellall inventory") && itemToken != null && !itemToken.isBlank()) {
            return clean + " " + itemToken;
        }
        return clean;
    }

    private boolean triggerSmartSell(Minecraft mc, String rawCmd, int emptySlotsBefore, long now) {
        return queueSmartSell(mc, rawCmd, emptySlotsBefore, now, this.state, false);
    }

    /**
     * Mengirim perintah jual secara aman (mendukung antrean bila sedang dalam cooldown 1.5s agar jual TIDAK pernah terlewati
     * saat transisi dari Tanam -> lanjut Panen atau saat pindah sektor!).
     */
    private boolean queueSmartSell(
            Minecraft mc,
            String rawCmd,
            int emptySlotsBefore,
            long now,
            FarmState nextStateAfterSell,
            boolean holdCurrentPos
    ) {
        if (consecutiveFailedSells >= 3) {
            stop(mc, "§c✦ Auto Farm berhenti: Jual gagal 3x berturut-turut (cek command jual / cooldown)!", true);
            return true;
        }
        if (mc == null || mc.player == null || mc.player.connection == null || rawCmd == null) {
            return false;
        }
        String cmd = rawCmd.trim();
        if (cmd.startsWith("/")) {
            cmd = cmd.substring(1).trim();
        }
        if (cmd.isEmpty()) {
            return false;
        }

        if (holdCurrentPos) {
            this.sellHoldX = mc.player.getX();
            this.sellHoldZ = mc.player.getZ();
        } else {
            // Simpan titik exact sebelum jual agar inersia Sprint-Fly tidak meluncur melewati tanaman yang belum dipanen!
            double holdShift = (!stripCenters.isEmpty() && currentStripIndex >= 0 && currentStripIndex < stripCenters.size())
                    ? getActiveStripShift()
                    : (sweepAlongX ? mc.player.getZ() : mc.player.getX());
            double holdSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
            this.sellHoldX = sweepAlongX ? holdSweep : holdShift;
            this.sellHoldZ = sweepAlongX ? holdShift : holdSweep;
        }

        releaseKeys(mc, true, false);
        this.sellEmptySlotsBefore = emptySlotsBefore;
        this.sellCropCountBefore = countAllFarmItemsInventory(mc.player.getInventory());
        this.lastAttemptedSellCommand = cmd;
        this.stateAfterSell = nextStateAfterSell;

        if (now < sellBackoffUntilMs || now - lastSellCommandMs < 1500L) {
            // Tahan posisi di WAIT_SELL_SETTLE sampai cooldown selesai, lalu langsung kirim command jual!
            this.pendingSellCommand = cmd;
            this.sellSentMs = 0L;
        } else {
            this.pendingSellCommand = null;
            mc.player.connection.sendCommand(cmd);
            this.lastSellCommandMs = now;
            this.sellSentMs = now;
        }
        this.state = FarmState.WAIT_SELL_SETTLE;
        return true;
    }

    private void tickWaitSellSettle(Minecraft mc, ModConfig cfg, long now) {
        // Rem aktif & tahan posisi tepat di koordinat sebelum jual agar 0 tanaman terlewat saat Sprint-Fly!
        float lockedYaw = getSweepYaw(currentSweepDir);
        applySmoothTrackingCamera(mc, lockedYaw, cfg.presetAutoFarmPitch, 0.65F);

        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keySprint.setDown(false);

        if (!Double.isNaN(sellHoldX) && !Double.isNaN(sellHoldZ)) {
            double dx = sellHoldX - mc.player.getX();
            double dz = sellHoldZ - mc.player.getZ();
            double yawRad = Math.toRadians(lockedYaw);
            double fwdX = -Math.sin(yawRad);
            double fwdZ = Math.cos(yawRad);
            double rightX = -Math.cos(yawRad);
            double rightZ = -Math.sin(yawRad);

            double errFwd = dx * fwdX + dz * fwdZ;
            double errRight = dx * rightX + dz * rightZ;
            Vec3 vel = mc.player.getDeltaMovement();
            double brake = getCalibratedBrakeTicks(mc, cfg) * 0.92;
            double predFwd = errFwd - (vel.x * fwdX + vel.z * fwdZ) * brake;
            double predRight = errRight - (vel.x * rightX + vel.z * rightZ) * brake;

            mc.options.keyUp.setDown(predFwd > 0.14);
            mc.options.keyDown.setDown(predFwd < -0.14);
            mc.options.keyRight.setDown(predRight > 0.12);
            mc.options.keyLeft.setDown(predRight < -0.12);
            keysControlled = true;
        } else {
            releaseKeys(mc, true, false);
        }
        applyFlyAltitudeControl(mc, cfg, false, now);

        // Jika command jual sedang antre cooldown 1.5s / backoff, kirim begitu waktunya tiba!
        if (pendingSellCommand != null) {
            if (now >= sellBackoffUntilMs && (now - lastSellCommandMs) >= 1500L) {
                if (mc.player.connection != null) {
                    this.sellEmptySlotsBefore = countEmptySlots(mc.player.getInventory());
                    this.sellCropCountBefore = countAllFarmItemsInventory(mc.player.getInventory());
                    this.lastAttemptedSellCommand = pendingSellCommand;
                    mc.player.connection.sendCommand(pendingSellCommand);
                    this.lastSellCommandMs = now;
                    this.sellSentMs = now;
                    this.pendingSellCommand = null;
                }
            }
            return;
        }

        int emptyNow = countEmptySlots(mc.player.getInventory());
        int cropCountNow = countAllFarmItemsInventory(mc.player.getInventory());
        // Berhasil jika slot kosong bertambah ATAU total item hasil panen di tas berkurang
        if (emptyNow > sellEmptySlotsBefore || cropCountNow < sellCropCountBefore) {
            this.consecutiveFailedSells = 0;
            this.sellBackoffUntilMs = 0L;
            this.sellHoldX = Double.NaN;
            this.sellHoldZ = Double.NaN;
            this.lastObservedCropInvCount = countItemInventoryAndHotbar(mc.player.getInventory(), this.activeCrop.cropItem);
            this.lastYieldTrackSweep = Double.NaN;
            if (stateAfterSell == FarmState.FINAL_SELL_COMPLETE) {
                this.finalSellSucceeded = true;
            }
            if (stateAfterSell == FarmState.ROTATE_SMOOTH) {
                this.rotStartYaw = mc.player.getYRot();
                this.rotStartPitch = mc.player.getXRot();
                this.rotStartMs = now;
            }
            this.state = stateAfterSell;
            this.lastMoveCheckX = mc.player.getX();
            this.lastMoveCheckZ = mc.player.getZ();
            this.lastMovedMs = now;
            return;
        }

        if (now - sellSentMs > 2200L) {
            this.consecutiveFailedSells++;
            if (this.consecutiveFailedSells >= 3) {
                if (stateAfterSell == FarmState.FINAL_SELL_COMPLETE) {
                    // Jika jual akhir gagal 3x (misal cooldown/item tidak bisa dijual), tetap akhiri sesi dengan bersih
                    this.state = FarmState.FINAL_SELL_COMPLETE;
                    return;
                }
                stop(mc, "§c✦ Auto Farm berhenti: Jual gagal 3x berturut-turut (cek command jual / cooldown server)!", true);
                return;
            }

            // Backoff bertahap (2s lalu 4s) — saat tas 0 slot ATAU jual akhir, tetap tunggu & retry di sini!
            long backoffMs = 2000L * this.consecutiveFailedSells;
            this.sellBackoffUntilMs = now + backoffMs;
            notifyFarm(mc,
                    "§e✦ Jual kena cooldown/gagal (" + consecutiveFailedSells + "/3), coba lagi dalam "
                            + (backoffMs / 1000L) + " detik...",
                    0xFFFFAA44, 3500L);

            if ((emptyNow == 0 || stateAfterSell == FarmState.FINAL_SELL_COMPLETE) && lastAttemptedSellCommand != null) {
                // Tas penuh total: tahan posisi & antrekan ulang command jual sampai cooldown selesai!
                this.pendingSellCommand = lastAttemptedSellCommand;
                this.sellSentMs = 0L;
            } else {
                if (stateAfterSell == FarmState.ROTATE_SMOOTH) {
                    this.rotStartYaw = mc.player.getYRot();
                    this.rotStartPitch = mc.player.getXRot();
                    this.rotStartMs = now;
                }
                this.state = stateAfterSell;
                this.lastMovedMs = now;
            }
        }
    }

    // ==================== SAFE CLICKING & WATER-COVER PROTECTION ====================
    private boolean applySafeCropClickKeys(Minecraft mc, ModConfig cfg, boolean isFlying, long now) {
        boolean isTap = "TAP".equals(cfg.presetAutoFarmClickType);
        boolean pulseOn = true;
        if (isTap) {
            tapTickCounter = (tapTickCounter + 1) % 4;
            pulseOn = tapTickCounter < 2;
        }
        boolean mouseGrabbed = (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed());

        if (phase == Phase.HARVEST) {
            // HARVEST IX: Klik Kiri biasa (TANPA Shift), HANYA jika crosshair membidik blok tanaman!
            // Gunakan real click pulse (MouseHandlerInvoker) agar menembus destroyDelay=5 tick vanilla saat Sprint-Fly!
            applyFlyAltitudeControl(mc, cfg, false, now);
            mc.options.keyUse.setDown(false);
            BlockPos cropPos = getCrosshairCropPos(mc);
            if (cropPos != null) {
                if (mouseGrabbed) {
                    mc.options.keyAttack.setDown(false);
                    boolean newBlock = !cropPos.equals(lastHarvestPulsePos);
                    long elapsed = now - lastHarvestPulseMs;
                    long harvestIntervalMs = getCalibratedClickIntervalMs(mc, cfg, false);
                    if ((newBlock && elapsed >= harvestIntervalMs) || elapsed >= (harvestIntervalMs + 65L)) {
                        pulseRealMouseClick(mc, GLFW.GLFW_MOUSE_BUTTON_LEFT, 0);
                        lastHarvestPulseMs = now;
                        lastHarvestPulsePos = cropPos;
                        stripClicksFired++;
                        return true;
                    } else {
                        stripSkipCooldown++;
                    }
                } else {
                    mc.options.keyAttack.setDown(pulseOn);
                    if (pulseOn) {
                        stripClicksFired++;
                        return true;
                    }
                }
            } else {
                mc.options.keyAttack.setDown(false);
                if (isCrosshairOnWaterCover(mc) || isCrosshairOnMappedObstacle(mc)) {
                    stripSkipWater++;
                } else if (isCrosshairOnImmatureCrop(mc)) {
                    stripSkipYoung++;
                } else {
                    stripSkipNonCrop++;
                }
            }
            return false;
        } else {
            // PLANTER III: Shift + Klik Kanan, HANYA jika crosshair di farmland/tanaman yg masih punya blok kosong
            // DAN keyShift benar-benar aktif (tidak sedang menaikkan ketinggian / menunggu guard anti-double-tap Space)
            applyFlyAltitudeControl(mc, cfg, true, now);
            mc.options.keyAttack.setDown(false);
            boolean safePlantTarget = isCrosshairSafeForPlanting(mc);
            boolean shiftReady = mc.options.keyShift.isDown() && mc.player.isShiftKeyDown();

            if (safePlantTarget && shiftReady) {
                if (mouseGrabbed) {
                    mc.options.keyUse.setDown(false);
                    long plantIntervalMs = getCalibratedClickIntervalMs(mc, cfg, true);
                    if (now - lastPlantPulseMs >= plantIntervalMs) {
                        pulseRealMouseClick(mc, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_MOD_SHIFT);
                        lastPlantPulseMs = now;
                        stripClicksFired++;
                        return true;
                    } else {
                        stripSkipCooldown++;
                    }
                } else {
                    mc.options.keyUse.setDown(pulseOn);
                    if (pulseOn) {
                        stripClicksFired++;
                        return true;
                    }
                }
            } else {
                mc.options.keyUse.setDown(false);
                if (!shiftReady) {
                    stripSkipShiftWait++;
                } else if (isCrosshairOnWaterCover(mc)) {
                    stripSkipWater++;
                } else {
                    stripSkipAlreadyPlanted++;
                }
            }
            return false;
        }
    }

    /**
     * #1. Mengembalikan posisi crop di crosshair HANYA jika:
     * - Bukan air / waterlogged / slab / stair / trapdoor / obstacle di floorGrid, DAN
     * - Benar-benar tanaman MATANG (isMatureCropState == true)!
     * Otomatis melewatkan 100% bibit muda hasil CE Replanter I maupun air/slab!
     */
    private BlockPos getCrosshairCropPos(Minecraft mc) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return null;
        }
        BlockPos pos = bhr.getBlockPos();
        BlockState st = mc.level.getBlockState(pos);
        if (isWaterCoverState(st) || isObstacleTile(mc, pos.getX(), pos.getZ())) {
            return null;
        }
        return isMatureCropState(st) ? pos : null;
    }

    private boolean isCrosshairOnImmatureCrop(Minecraft mc) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockState st = mc.level.getBlockState(bhr.getBlockPos());
        return isCropState(st) && !isMatureCropState(st);
    }

    private boolean isCrosshairOnMappedObstacle(Minecraft mc) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos pos = bhr.getBlockPos();
        return isObstacleTile(mc, pos.getX(), pos.getZ());
    }

    private void pulseRealMouseClick(Minecraft mc, int glfwButton, int modifiers) {
        if (mc == null || mc.getWindow() == null || mc.mouseHandler == null || !mc.mouseHandler.isMouseGrabbed()) {
            return;
        }
        long handle = mc.getWindow().handle();
        MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
        injectingClick = true;
        try {
            invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(glfwButton, modifiers), GLFW.GLFW_PRESS);
            invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(glfwButton, modifiers), GLFW.GLFW_RELEASE);
        } finally {
            injectingClick = false;
        }
    }

    /**
     * Kontrol tombol Space dengan pelindung ANTI-DOUBLE-TAP (minimal jeda 550ms setelah dilepas)
     * agar Minecraft tidak pernah salah mengira double-tap Space dan mematikan /fly di udara!
     */
    private boolean setJumpKeySafe(Minecraft mc, boolean wantDown, long now) {
        if (wantDown) {
            if (!wasJumpDown && (now - lastJumpReleaseMs) < 550L) {
                // Masih di dalam jendela 7-tick double-tap vanilla -> tahan jangan tekan Space dulu!
                mc.options.keyJump.setDown(false);
                return false;
            }
            mc.options.keyJump.setDown(true);
            wasJumpDown = true;
            return true;
        } else {
            if (wasJumpDown) {
                lastJumpReleaseMs = now;
                wasJumpDown = false;
            }
            mc.options.keyJump.setDown(false);
            return false;
        }
    }

    /**
     * Kontrol ketinggian /fly bebas osilasi naik-turun:
     * - Terbang di MC punya gravitasi 0, jadi saat tidak menanam tombol Space/Shift dibiarkan LEPAS dalam deadband lebar.
     * - Koreksi memakai prediksi kecepatan vertikal (curY + velY * 1.5) & batas langit-langit agar tidak pernah memantul.
     * - Saat menanam: Space + Shift ditahan bersamaan secara kontinu (akselerasi vertikal = 0, bebas double-tap).
     */
    private void applyFlyAltitudeControl(Minecraft mc, ModConfig cfg, boolean needSneakForPlant, long now) {
        boolean isFlying = mc.player.getAbilities().flying;
        if (needSneakForPlant || isFlying) {
            keysControlled = true;
        }
        if (!isFlying) {
            mc.options.keyShift.setDown(needSneakForPlant);
            setJumpKeySafe(mc, false, now);
            return;
        }

        double curY = mc.player.getY();
        double velY = mc.player.getDeltaMovement().y;
        double predY = curY + velY * 1.5;

        if (needSneakForPlant) {
            // #4. Pengunci ketinggian presisi saat TANAM (anti-naik!):
            // 1. Jika terlalu dekat tanah (< +0.14), beri dorongan singkat 1-tick ke atas agar /fly tidak batal
            if (curY < lockedFloorY + 0.14) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
                return;
            }
            // 2. Jika karakter terdeteksi naik di atas ketinggian optimal lockedFlyY (+0.18),
            //    turunkan halus dengan menahan Shift SAJA (Space lepas -> tetap sneak utk Planter III sambil turun pas ke lockedFlyY!)
            if (predY > lockedFlyY + 0.18 || curY > lockedMaxFlyY + 0.08) {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(true);
                return;
            }
            // 3. Ketinggian pas di lockedFlyY: tekan Space + Shift SERENTAK di tick yg sama (akselerasi Y = 0.00!)
            boolean jumpActive = setJumpKeySafe(mc, true, now);
            mc.options.keyShift.setDown(jumpActive);
        } else {
            // #4. Kunci rapat di sekitar lockedFlyY optimal (±0.16) agar sebelum masuk TANAM ketinggian sudah datar sempurna!
            if (predY < lockedFlyY - 0.16) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
            } else if (predY > lockedFlyY + 0.16 && curY > lockedFloorY + 0.20) {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(true);
            } else {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(false);
            }
        }
    }

    private boolean isCrosshairOnCrop(Minecraft mc) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockState st = mc.level.getBlockState(bhr.getBlockPos());
        return isCropState(st);
    }

    private boolean isCrosshairOnWaterCover(Minecraft mc) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockState st = mc.level.getBlockState(bhr.getBlockPos());
        return isWaterCoverState(st);
    }

    private boolean isCrosshairSafeForPlanting(Minecraft mc) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos pos = bhr.getBlockPos();
        BlockState st = mc.level.getBlockState(pos);
        if (isWaterCoverState(st) || isObstacleTile(mc, pos.getX(), pos.getZ())) {
            return false;
        }
        int plantRadius = Math.max(1, ModConfig.get().presetAutoFarmPlantStep / 2);

        if (st.is(Blocks.FARMLAND) || st.is(Blocks.SOUL_SAND)) {
            // Langsung klik jika blok ini kosong, atau masih ada farmland kosong dalam jangkauan AoE Planter
            if (mc.level.getBlockState(pos.above()).isAir()) {
                return true;
            }
            return hasEmptyFarmlandNear(mc, pos, plantRadius);
        }
        if (isCropState(st)) {
            BlockPos belowPos = pos.below();
            BlockState below = mc.level.getBlockState(belowPos);
            if (below.is(Blocks.FARMLAND) || below.is(Blocks.SOUL_SAND)) {
                // Izinkan klik pada 1 blok tanaman (misal bekas Replanter I) HANYA jika di sekitar AoE Planter
                // benar-benar masih ada farmland kosong! Jika semua sudah penuh wortel, jangan klik sia-sia!
                return hasEmptyFarmlandNear(mc, belowPos, plantRadius);
            }
        }
        return false;
    }

    private boolean hasEmptyFarmlandNear(Minecraft mc, BlockPos farmlandCenter, int radius) {
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                BlockPos fp = farmlandCenter.offset(dx, 0, dz);
                BlockState fs = mc.level.getBlockState(fp);
                if ((fs.is(Blocks.FARMLAND) || fs.is(Blocks.SOUL_SAND))
                        && mc.level.getBlockState(fp.above()).isAir()) {
                    return true;
                }
            }
        }
        return false;
    }

    private boolean isCropState(BlockState st) {
        if (st == null) return false;
        Block b = st.getBlock();
        return b instanceof CropBlock || b instanceof NetherWartBlock;
    }

    private boolean isWaterCoverState(BlockState st) {
        if (st == null) return false;
        Block b = st.getBlock();
        return b instanceof TrapDoorBlock
                || b instanceof SlabBlock
                || b instanceof StairBlock
                || b instanceof CarpetBlock
                || st.is(Blocks.LILY_PAD)
                || !st.getFluidState().isEmpty()
                || st.is(Blocks.WATER);
    }

    // ==================== UNIFIED MOTION CALIBRATION EXECUTION ====================
    private void tickMotionCalibration(Minecraft mc, long now) {
        ModConfig cfg = ModConfig.get();
        mc.player.setYRot(calibYaw);
        mc.player.setXRot(20.0F);

        switch (calibStage) {
            case WALK_PREP -> {
                releaseKeys(mc, true, false);
                if (mc.player.getAbilities().flying) {
                    calibStage = CalibStage.FLY_PREP;
                    calibStageStartMs = now;
                    return;
                }
                calibStartX = mc.player.getX();
                calibStartZ = mc.player.getZ();
                calibPeakSpeedBps = 0.0;
                calibStageStartMs = now;
                calibStage = CalibStage.WALK_MOVE;
                notifyFarm(mc, "§b[1/3] Mengukur kecepatan JALAN...", 0xFF66EEFF, 3000L);
            }
            case WALK_MOVE -> {
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(false);
                keysControlled = true;
                Vec3 v = mc.player.getDeltaMovement();
                calibPeakSpeedBps = Math.max(calibPeakSpeedBps, Math.hypot(v.x, v.z) * 20.0);
                double d = Math.hypot(mc.player.getX() - calibStartX, mc.player.getZ() - calibStartZ);
                long elapsed = now - calibStageStartMs;
                if (d >= 3.5 || elapsed >= 1500L || mc.player.horizontalCollision) {
                    double avgSpeed = (elapsed > 100L) ? (d / (elapsed / 1000.0)) : 4.3;
                    calibMeasuredSpeed = Math.max(avgSpeed, calibPeakSpeedBps);
                    releaseKeys(mc, true, false);
                    calibBrakeStartX = mc.player.getX();
                    calibBrakeStartZ = mc.player.getZ();
                    calibStageStartMs = now;
                    calibStage = CalibStage.WALK_BRAKE;
                }
            }
            case WALK_BRAKE -> {
                if (now - calibStageStartMs >= 320L) {
                    double drift = Math.hypot(mc.player.getX() - calibBrakeStartX, mc.player.getZ() - calibBrakeStartZ);
                    cfg.presetAutoFarmWalkSpeed = Math.max(1.5, Math.min(25.0, calibMeasuredSpeed));
                    cfg.presetAutoFarmWalkStopMargin = Math.max(0.08, Math.min(2.5, drift + 0.08));
                    calibStage = CalibStage.SPRINT_PREP;
                    calibStageStartMs = now;
                }
            }
            case SPRINT_PREP -> {
                // Balik arah 180 derajat supaya kembali ke posisi semula (hemat ruang!)
                calibYaw = wrapDegrees360(calibYaw + 180.0F);
                mc.player.setYRot(calibYaw);
                calibStartX = mc.player.getX();
                calibStartZ = mc.player.getZ();
                calibPeakSpeedBps = 0.0;
                calibStageStartMs = now;
                calibStage = CalibStage.SPRINT_MOVE;
                notifyFarm(mc, "§b[2/3] Mengukur kecepatan LARI (Gears/Speed)...", 0xFF66EEFF, 3000L);
            }
            case SPRINT_MOVE -> {
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(true);
                mc.player.setSprinting(true);
                keysControlled = true;
                Vec3 v = mc.player.getDeltaMovement();
                calibPeakSpeedBps = Math.max(calibPeakSpeedBps, Math.hypot(v.x, v.z) * 20.0);
                double d = Math.hypot(mc.player.getX() - calibStartX, mc.player.getZ() - calibStartZ);
                long elapsed = now - calibStageStartMs;
                if (d >= 4.8 || elapsed >= 1400L || mc.player.horizontalCollision) {
                    double avgSpeed = (elapsed > 100L) ? (d / (elapsed / 1000.0)) : 7.2;
                    calibMeasuredSpeed = Math.max(avgSpeed, calibPeakSpeedBps);
                    releaseKeys(mc, true, false);
                    calibBrakeStartX = mc.player.getX();
                    calibBrakeStartZ = mc.player.getZ();
                    calibStageStartMs = now;
                    calibStage = CalibStage.SPRINT_BRAKE;
                }
            }
            case SPRINT_BRAKE -> {
                if (now - calibStageStartMs >= 360L) {
                    double drift = Math.hypot(mc.player.getX() - calibBrakeStartX, mc.player.getZ() - calibBrakeStartZ);
                    cfg.presetAutoFarmSprintSpeed = Math.max(2.0, Math.min(35.0, calibMeasuredSpeed));
                    cfg.presetAutoFarmSprintStopMargin = Math.max(0.14, Math.min(3.0, drift + 0.12));

                    if (mc.player.getAbilities().flying) {
                        calibStage = CalibStage.FLY_PREP;
                        calibStageStartMs = now;
                    } else {
                        finishMotionCalibration(mc, cfg, false);
                    }
                }
            }
            case FLY_PREP -> {
                calibYaw = wrapDegrees360(calibYaw + 180.0F);
                mc.player.setYRot(calibYaw);
                calibStartX = mc.player.getX();
                calibStartZ = mc.player.getZ();
                calibPeakSpeedBps = 0.0;
                calibStageStartMs = now;
                calibStage = CalibStage.FLY_MOVE;
                notifyFarm(mc, "§b[3/3] Mengukur kecepatan & inersia /FLY...", 0xFF66EEFF, 3000L);
            }
            case FLY_MOVE -> {
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(true);
                mc.player.setSprinting(true);
                keysControlled = true;
                Vec3 v = mc.player.getDeltaMovement();
                calibPeakSpeedBps = Math.max(calibPeakSpeedBps, Math.hypot(v.x, v.z) * 20.0);
                double d = Math.hypot(mc.player.getX() - calibStartX, mc.player.getZ() - calibStartZ);
                long elapsed = now - calibStageStartMs;
                if (d >= 7.5 || elapsed >= 1100L || mc.player.horizontalCollision) {
                    double avgSpeed = (elapsed > 100L) ? (d / (elapsed / 1000.0)) : 21.6;
                    calibMeasuredSpeed = Math.max(avgSpeed, calibPeakSpeedBps);
                    releaseKeys(mc, true, false);
                    calibBrakeStartX = mc.player.getX();
                    calibBrakeStartZ = mc.player.getZ();
                    calibStageStartMs = now;
                    calibStage = CalibStage.FLY_BRAKE;
                }
            }
            case FLY_BRAKE -> {
                if (now - calibStageStartMs >= 550L) {
                    double drift = Math.hypot(mc.player.getX() - calibBrakeStartX, mc.player.getZ() - calibBrakeStartZ);
                    cfg.presetAutoFarmFlySpeed = Math.max(4.0, Math.min(45.0, calibMeasuredSpeed));
                    cfg.presetAutoFarmFlyStopMargin = Math.max(0.25, Math.min(9.0, drift + 0.15));
                    finishMotionCalibration(mc, cfg, true);
                }
            }
            default -> {
                releaseKeys(mc);
                state = FarmState.IDLE;
                calibStage = CalibStage.NONE;
            }
        }
    }

    private void finishMotionCalibration(Minecraft mc, ModConfig cfg, boolean includedFly) {
        releaseKeys(mc);
        cfg.presetAutoFarmMotionCalibrated = true;
        ModConfig.save();
        this.state = FarmState.IDLE;
        this.calibStage = CalibStage.NONE;

        String msg = includedFly
                ? String.format("§a✔ Kalibrasi Fly OK! Speed=%.1f b/s, Rem=%.2f blk", cfg.presetAutoFarmFlySpeed, cfg.presetAutoFarmFlyStopMargin)
                : String.format("§a✔ Kalibrasi Jalan/Lari OK! Lari=%.1f b/s (Terbang lalu klik ulang untuk kalibrasi Fly)", cfg.presetAutoFarmSprintSpeed);
        notifyFarm(mc, msg, 0xFF44FF66, 6500L);
        mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BELL_BLOCK, 1.2F, 1.2F));
    }

    // ==================== OPTIONAL CE RADIUS AUTO-DETECT ====================
    private long getDynamicRadiusWaitMs(Minecraft mc, long baseExtraMs) {
        long pingMs = 100L;
        if (mc != null && mc.player != null && mc.player.connection != null) {
            PlayerInfo info = mc.player.connection.getPlayerInfo(mc.player.getUUID());
            if (info != null) {
                pingMs = Math.max(0L, Math.min(2000L, info.getLatency()));
            }
        }
        return Math.max(650L, pingMs + baseExtraMs);
    }

    private void tickRadiusTest(Minecraft mc, long now) {
        ModConfig cfg = ModConfig.get();
        switch (radiusStage) {
            case HARVEST_CLICK -> {
                mc.options.keyAttack.setDown(true);
                keysControlled = true;
                radiusWaitUntilMs = now + getDynamicRadiusWaitMs(mc, 550L);
                radiusStage = RadiusStage.HARVEST_WAIT;
            }
            case HARVEST_WAIT -> {
                releaseKeys(mc, true);
                if (now < radiusWaitUntilMs) return;
                int maxDist = 0;
                int changedCount = 0;
                for (int dx = -5; dx <= 5; dx++) {
                    for (int dz = -5; dz <= 5; dz++) {
                        if (!radiusBeforeCrop[dx + 5][dz + 5]) continue;
                        BlockPos p = radiusCenterPos.offset(dx, 0, dz);
                        boolean stillCrop = isCropState(mc.level.getBlockState(p)) || isCropState(mc.level.getBlockState(p.above()));
                        if (!stillCrop) {
                            changedCount++;
                            maxDist = Math.max(maxDist, Math.max(Math.abs(dx), Math.abs(dz)));
                        }
                    }
                }
                if (changedCount == 0 || maxDist == 0) {
                    notifyFarm(mc,
                            "§e✦ Tes Radius Panen terbaca 1×1 (lag / belum ada AoE CE) — setelan lama ("
                                    + cfg.presetAutoFarmHarvestStep + "×" + cfg.presetAutoFarmHarvestStep + ") dipertahankan!",
                            0xFFFFAA44, 5500L);
                } else {
                    radiusDetectedHarvest = ModConfig.normalizeOddStep(maxDist * 2 + 1);
                    cfg.presetAutoFarmHarvestStep = radiusDetectedHarvest;
                    ModConfig.save();
                    notifyFarm(mc,
                            "§a✔ Radius Panen terdeteksi: " + radiusDetectedHarvest + "×" + radiusDetectedHarvest + " (tersimpan!)",
                            0xFF44FF66, 5500L);
                }
                state = FarmState.IDLE;
                radiusStage = RadiusStage.NONE;
            }
            case PLANT_CLICK -> {
                mc.options.keyShift.setDown(true);
                mc.options.keyUse.setDown(true);
                keysControlled = true;
                radiusWaitUntilMs = now + getDynamicRadiusWaitMs(mc, 600L);
                radiusStage = RadiusStage.PLANT_WAIT;
            }
            case PLANT_WAIT -> {
                releaseKeys(mc, true);
                if (now < radiusWaitUntilMs) return;
                int maxDist = 0;
                int changedCount = 0;
                for (int dx = -5; dx <= 5; dx++) {
                    for (int dz = -5; dz <= 5; dz++) {
                        if (radiusBeforeCrop[dx + 5][dz + 5]) continue;
                        BlockPos p = radiusCenterPos.offset(dx, 0, dz);
                        boolean nowCrop = isCropState(mc.level.getBlockState(p)) || isCropState(mc.level.getBlockState(p.above()));
                        if (nowCrop) {
                            changedCount++;
                            maxDist = Math.max(maxDist, Math.max(Math.abs(dx), Math.abs(dz)));
                        }
                    }
                }
                if (changedCount == 0 || maxDist == 0) {
                    notifyFarm(mc,
                            "§e✦ Tes Radius Tanam terbaca 1×1 (lag / belum ada AoE CE) — setelan lama ("
                                    + cfg.presetAutoFarmPlantStep + "×" + cfg.presetAutoFarmPlantStep + ") dipertahankan!",
                            0xFFFFAA44, 5500L);
                } else {
                    radiusDetectedPlant = ModConfig.normalizeOddStep(maxDist * 2 + 1);
                    cfg.presetAutoFarmPlantStep = radiusDetectedPlant;
                    ModConfig.save();
                    notifyFarm(mc,
                            "§a✔ Radius Tanam terdeteksi: " + radiusDetectedPlant + "×" + radiusDetectedPlant + " (tersimpan!)",
                            0xFF44FF66, 5500L);
                }
                state = FarmState.IDLE;
                radiusStage = RadiusStage.NONE;
            }
            default -> {
                releaseKeys(mc, true);
                state = FarmState.IDLE;
                radiusStage = RadiusStage.NONE;
            }
        }
    }

    // ==================== HELPERS ====================
    private void startSmoothRotate(Minecraft mc, ModConfig cfg, float targetYaw, float targetPitch, FarmState nextState, long now) {
        this.rotStartYaw = mc.player.getYRot();
        this.rotStartPitch = mc.player.getXRot();
        this.rotTargetYaw = targetYaw;
        this.rotTargetPitch = targetPitch;
        this.rotStartMs = now;
        int jitter = Math.max(15, cfg.presetAutoFarmTurnDelayMs / 5);
        this.rotDurationMs = Math.max(70L, cfg.presetAutoFarmTurnDelayMs + random.nextInt(jitter * 2 + 1) - jitter);
        this.stateAfterRotate = nextState;
        this.state = FarmState.ROTATE_SMOOTH;
    }

    private void applySmoothTrackingCamera(Minecraft mc, float targetYaw, float targetPitch, float factor) {
        float curYaw = mc.player.getYRot();
        float curPitch = mc.player.getXRot();
        float dYaw = wrapDegrees180(targetYaw - curYaw);
        float dPitch = targetPitch - curPitch;
        mc.player.setYRot(curYaw + dYaw * factor);
        mc.player.setXRot(curPitch + dPitch * factor);
    }

    private float getSweepYaw(int dir) {
        if (sweepAlongX) {
            // +X = -90 (270), -X = 90
            return (dir > 0) ? -90.0F : 90.0F;
        }
        // +Z = 0, -Z = 180
        return (dir > 0) ? 0.0F : 180.0F;
    }

    private void setTargetXZFromAxes(double sweepVal, double shiftVal) {
        if (sweepAlongX) {
            this.targetX = sweepVal;
            this.targetZ = shiftVal;
        } else {
            this.targetX = shiftVal;
            this.targetZ = sweepVal;
        }
    }

    private double getActiveStopMargin(Minecraft mc, ModConfig cfg) {
        if (mc.player.getAbilities().flying) {
            return cfg.presetAutoFarmFlyStopMargin;
        }
        if (!"WALK".equals(cfg.presetAutoFarmMoveMode)) {
            return cfg.presetAutoFarmSprintStopMargin;
        }
        return cfg.presetAutoFarmWalkStopMargin;
    }

    private double getActiveSpeedBps(Minecraft mc, ModConfig cfg) {
        if (mc.player.getAbilities().flying) {
            return cfg.presetAutoFarmFlySpeed;
        }
        if (!"WALK".equals(cfg.presetAutoFarmMoveMode)) {
            return cfg.presetAutoFarmSprintSpeed;
        }
        return cfg.presetAutoFarmWalkSpeed;
    }

    /**
     * Menghitung jumlah tick pengereman prediktif LANGSUNG dari hasil kalibrasi kecepatan & margin rem.
     * Makin licin / makin tinggi inersia hasil kalibrasi -> rem aktif otomatis dimulai lebih awal!
     */
    private double getCalibratedBrakeTicks(Minecraft mc, ModConfig cfg) {
        boolean isFlying = mc.player.getAbilities().flying;
        if (!cfg.presetAutoFarmMotionCalibrated) {
            return isFlying ? 4.8 : 1.25;
        }
        double speedBps = Math.max(1.5, getActiveSpeedBps(mc, cfg));
        double stopMargin = getActiveStopMargin(mc, cfg);
        double vTick = Math.max(0.15, speedBps / 20.0);
        double coastTicks = stopMargin / vTick;
        if (isFlying) {
            return Math.max(2.6, Math.min(8.5, coastTicks * 0.78 + 1.2));
        }
        return Math.max(0.85, Math.min(3.5, coastTicks * 0.75 + 0.65));
    }

    /**
     * Jarak aman sebelum target/ujung strip untuk melepas Sprint berdasarkan hasil kalibrasi rem.
     */
    private double getCalibratedSprintLead(Minecraft mc, ModConfig cfg) {
        boolean isFlying = mc.player.getAbilities().flying;
        double stopMargin = getActiveStopMargin(mc, cfg);
        if (isFlying) {
            return cfg.presetAutoFarmMotionCalibrated
                    ? Math.max(2.2, Math.min(8.5, stopMargin * 0.95 + 1.2))
                    : 2.8;
        }
        return cfg.presetAutoFarmMotionCalibrated
                ? Math.max(1.4, Math.min(4.5, stopMargin * 1.4 + 0.9))
                : 1.8;
    }

    /**
     * Menghitung interval real-click pulse adaptif berdasarkan kecepatan aktual (hasil kalibrasi) dan ukuran Step CE,
     * agar saat terbang cepat tidak pernah belang/bolong dan saat pelan tidak spam klik berlebih.
     */
    private long getCalibratedClickIntervalMs(Minecraft mc, ModConfig cfg, boolean isPlant) {
        int step = isPlant ? cfg.presetAutoFarmPlantStep : cfg.presetAutoFarmHarvestStep;
        double calSpeed = getActiveSpeedBps(mc, cfg);
        double liveSpeed = 0.0;
        if (mc != null && mc.player != null) {
            Vec3 v = mc.player.getDeltaMovement();
            liveSpeed = Math.hypot(v.x, v.z) * 20.0;
        }
        double speedBps = Math.max(4.0, Math.max(calSpeed, liveSpeed));
        if (isPlant) {
            // #3. Tanam 5x5: klik tiap ~36% lebar AoE (55–110 ms) agar overlap rapat meski melintasi blok air saat Sprint-Fly!
            long idealPlantMs = Math.round((step * 0.36 / speedBps) * 1000.0);
            return Math.max(55L, Math.min(110L, idealPlantMs));
        }
        // Panen 3x3: klik tiap ~38% lebar AoE (min 45 ms) agar 1 tick tidak pernah gagal karena cd saat Sprint-Fly!
        long idealHarvestMs = Math.round((step * 0.38 / speedBps) * 1000.0);
        return Math.max(45L, Math.min(105L, idealHarvestMs));
    }

    private double findFloorSurfaceY(Minecraft mc, int minX, int maxX, int minZ, int maxZ) {
        int px = mc.player.getBlockX();
        int py = mc.player.getBlockY();
        int pz = mc.player.getBlockZ();
        // Clamp titik cari ke dalam kotak P1-P2 agar tetap akurat meski Start dari pinggiran stone brick!
        int cx = Math.max(minX, Math.min(maxX, px));
        int cz = Math.max(minZ, Math.min(maxZ, pz));

        for (int r = 0; r <= 5; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (r > 0 && Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int x = cx + dx;
                    int z = cz + dz;
                    if (x < minX || x > maxX || z < minZ || z > maxZ) continue;
                    for (int dy = 0; dy >= -4; dy--) {
                        BlockPos p = new BlockPos(x, py + dy, z);
                        BlockState st = mc.level.getBlockState(p);
                        if (st.is(Blocks.FARMLAND) || st.is(Blocks.SOUL_SAND)) {
                            return p.getY() + 1.0;
                        }
                    }
                }
            }
        }
        return Math.floor(mc.player.getY());
    }

    /**
     * Memindai tinggi langit-langit terendah (sea lantern / lantai atas) di atas kebun
     * agar lockedFlyY tidak pernah menyuruh karakter terbang mentok langit-langit.
     */
    private double findCeilingClearanceY(Minecraft mc, int minX, int maxX, int minZ, int maxZ, int floorBlockY) {
        int cx = Math.max(minX, Math.min(maxX, mc.player.getBlockX()));
        int cz = Math.max(minZ, Math.min(maxZ, mc.player.getBlockZ()));
        double lowestCeiling = floorBlockY + 5.0;

        for (int dx = -4; dx <= 4; dx += 2) {
            for (int dz = -4; dz <= 4; dz += 2) {
                int x = Math.max(minX, Math.min(maxX, cx + dx));
                int z = Math.max(minZ, Math.min(maxZ, cz + dz));
                for (int dy = 2; dy <= 5; dy++) {
                    BlockPos p = new BlockPos(x, floorBlockY + dy, z);
                    BlockState st = mc.level.getBlockState(p);
                    if (!st.isAir() && !isCropState(st) && st.blocksMotion()) {
                        lowestCeiling = Math.min(lowestCeiling, p.getY());
                        break;
                    }
                }
            }
        }
        return lowestCeiling;
    }

    /**
     * G. Menentukan jenis tanaman berdasarkan:
     * 1. Pilihan manual pengguna di GUI (jika tidak diset ke AUTO),
     * 2. Mayoritas blok tanaman di seluruh area P1–P2 pada lapisan lantai aktif (floorBlockY + 1),
     * 3. Fallback bila lahan 100% kosong: bibit di Offhand -> Hotbar -> jumlah bibit terbanyak di tas.
     */
    private CropKind detectFloorCrop(Minecraft mc, ModConfig cfg, int minX, int maxX, int minZ, int maxZ, int floorBlockY) {
        if (cfg != null && cfg.presetAutoFarmCropOverride != null && !"AUTO".equals(cfg.presetAutoFarmCropOverride)) {
            for (CropKind k : CropKind.values()) {
                if (k.name().equals(cfg.presetAutoFarmCropOverride)) {
                    return k;
                }
            }
        }

        CropKind[] kinds = CropKind.values();
        int[] counts = new int[kinds.length];
        int stepX = Math.max(1, (maxX - minX + 1) / 24);
        int stepZ = Math.max(1, (maxZ - minZ + 1) / 24);
        int cropY = floorBlockY + 1;

        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                BlockPos p = new BlockPos(x, cropY, z);
                if (!mc.level.hasChunkAt(p)) {
                    continue;
                }
                CropKind k = identifyCropBlock(mc.level.getBlockState(p).getBlock());
                if (k != null) {
                    counts[k.ordinal()]++;
                }
            }
        }

        CropKind majorityKind = null;
        int bestCount = 0;
        for (int i = 0; i < kinds.length; i++) {
            if (counts[i] > bestCount) {
                bestCount = counts[i];
                majorityKind = kinds[i];
            }
        }
        if (majorityKind != null) {
            return majorityKind;
        }

        // Fallback bila 100% farmland kosong: cek Offhand dulu, lalu Hotbar, lalu total bibit terbanyak di tas
        ItemStack off = mc.player.getOffhandItem();
        if (!off.isEmpty()) {
            for (CropKind k : kinds) {
                if (off.is(k.seedItem)) {
                    return k;
                }
            }
        }
        Inventory inv = mc.player.getInventory();
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            for (CropKind k : kinds) {
                if (st.is(k.seedItem)) {
                    return k;
                }
            }
        }
        CropKind bestSeedKind = CropKind.CARROT;
        int bestSeedQty = 0;
        for (CropKind k : kinds) {
            int qty = countItemAllSlots(inv, k.seedItem);
            if (qty > bestSeedQty) {
                bestSeedQty = qty;
                bestSeedKind = k;
            }
        }
        return bestSeedKind;
    }

    private CropKind identifyCropBlock(Block b) {
        if (b == Blocks.CARROTS) return CropKind.CARROT;
        if (b == Blocks.POTATOES) return CropKind.POTATO;
        if (b == Blocks.WHEAT) return CropKind.WHEAT;
        if (b == Blocks.BEETROOTS) return CropKind.BEETROOT;
        if (b == Blocks.NETHER_WART) return CropKind.NETHER_WART;
        return null;
    }

    private int countEmptySlots(Inventory inv) {
        int empty = 0;
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).isEmpty()) {
                empty++;
            }
        }
        return empty;
    }

    private int countUsableCropSlots(Inventory inv, CropKind kind) {
        int usable = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) {
                usable++;
            } else if (kind != null && (s.is(kind.cropItem) || s.is(kind.seedItem))) {
                usable++;
            }
        }
        return usable;
    }

    private int countItemInventoryAndHotbar(Inventory inv, Item target) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(target)) {
                total += s.getCount();
            }
        }
        return total;
    }

    private int countItemAllSlots(Inventory inv, Item target) {
        int total = countItemInventoryAndHotbar(inv, target);
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.player != null) {
            ItemStack off = mc.player.getOffhandItem();
            if (!off.isEmpty() && off.is(target)) {
                total += off.getCount();
            }
        }
        return total;
    }

    private int countAllFarmItemsInventory(Inventory inv) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (s.isEmpty()) continue;
            Item it = s.getItem();
            if (it == Items.CARROT || it == Items.POTATO || it == Items.POISONOUS_POTATO
                    || it == Items.WHEAT || it == Items.WHEAT_SEEDS
                    || it == Items.BEETROOT || it == Items.BEETROOT_SEEDS
                    || it == Items.NETHER_WART) {
                total += s.getCount();
            }
        }
        return total;
    }

    private boolean hasAnySellableFarmItem(Inventory inv) {
        return countAllFarmItemsInventory(inv) > 0;
    }

    private void checkStuck(Minecraft mc, long now, long timeoutMs) {
        double moved = Math.hypot(mc.player.getX() - lastMoveCheckX, mc.player.getZ() - lastMoveCheckZ);
        if (moved > 0.08) {
            lastMoveCheckX = mc.player.getX();
            lastMoveCheckZ = mc.player.getZ();
            lastMovedMs = now;
        } else if (now - lastMovedMs > timeoutMs) {
            stop(mc, "§c✦ Auto Farm berhenti: Terhalang / tidak bisa bergerak!", true);
        }
    }

    private void releaseKeys(Minecraft mc) {
        releaseKeys(mc, false, false);
    }

    private void releaseKeys(Minecraft mc, boolean force) {
        releaseKeys(mc, force, false);
    }

    private void releaseKeys(Minecraft mc, boolean force, boolean preserveUseKey) {
        if (!force && !keysControlled) return;
        keysControlled = false;
        if (mc != null && mc.options != null) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(false);
            setJumpKeySafe(mc, false, System.currentTimeMillis());
            mc.options.keyAttack.setDown(false);
            if (!preserveUseKey) {
                mc.options.keyUse.setDown(false);
            }
        }
    }

    private float snapCardinalYaw(float yaw) {
        float w = wrapDegrees360(yaw);
        return (Math.round(w / 90.0F) & 3) * 90.0F;
    }

    private float wrapDegrees360(float deg) {
        float res = deg % 360.0F;
        if (res < 0.0F) res += 360.0F;
        return res;
    }

    private float wrapDegrees180(float deg) {
        float res = deg % 360.0F;
        if (res >= 180.0F) res -= 360.0F;
        if (res < -180.0F) res += 360.0F;
        return res;
    }
}
