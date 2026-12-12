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
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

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

    private enum FarmState {
        IDLE,
        MOVE_TO_START_CORNER,
        MOVE_TO_STRIP_START,
        ROTATE_SMOOTH,
        START_EDGE_CLICK,
        SWEEP_STRIP,
        END_EDGE_CLICK,
        WAIT_SELL_SETTLE,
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
    private long moveStateStartMs = 0L;
    private int edgeClickTicks = 0;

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
            String p = (phase == Phase.PLANT) ? "Tanam" : "Panen";
            String axisInfo = "";
            if (currentStripIndex >= 0 && currentStripIndex < stripCenters.size()) {
                String ax = sweepAlongX ? "Z" : "X";
                axisInfo = String.format(" %s=%.1f", ax, stripCenters.get(currentStripIndex));
            }
            return "Farm:S" + (currentSectorIndex + 1) + "/" + sectors.size() + " " + p + axisInfo;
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

        // Jeda aman saat buka GUI (lepas semua tombol termasuk keyUse)
        if (mc.screen != null) {
            releaseKeys(mc, true, false);
            lastMovedMs = now;
            return;
        }
        // Jeda aman saat Auto Eat sedang makan: lepas tombol gerak/fly/attack, JANGAN sentuh keyUse milik Auto Eat!
        if (pausedByEating) {
            releaseKeys(mc, true, true);
            lastMovedMs = now;
            return;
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
            case END_EDGE_CLICK -> tickEdgeClick(mc, cfg, now, false);
            case WAIT_SELL_SETTLE -> tickWaitSellSettle(mc, cfg, now);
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

        if (mc.player.getAbilities().flying) {
            // Ikuti ketinggian nyaman pemain saat Start (di-clamp aman di bawah langit-langit & di atas farmland)
            double curY = mc.player.getY();
            this.lockedFlyY = Math.max(minSafeFlyY, Math.min(this.lockedMaxFlyY, curY));
        } else {
            this.lockedFlyY = Math.min(this.lockedMaxFlyY, this.lockedFloorY + 0.55);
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
        this.activeCrop = detectFloorCrop(mc);

        // Hitung pembagian sektor otomatis sesuai kapasitas tas & kebutuhan bibit
        buildSectors(mc, cfg);
        this.currentSectorIndex = 0;
        this.earlyPlantTriggered = false;
        this.resumeHarvestStripIndex = -1;
        this.resumeHarvestSweepCoord = Double.NaN;
        this.partialPlantSweepBound = Double.NaN;
        this.sectorPlantedUpToShift = Double.NaN;
        this.earlyPlantCountInSector = 0;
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

        // Tentukan fase awal berdasarkan siklus
        this.phase = "PLANT".equals(cfg.presetAutoFarmCycleMode) ? Phase.PLANT : Phase.HARVEST;
        setupSectorPlan(cfg, this.currentSectorIndex, this.phase);

        // Smart Maturity Guard: JANGAN PERNAH memanen strip/lantai yang sudah dipanen / masih bibit muda (<35% matang)!
        int skippedStrips = 0;
        if (this.phase == Phase.HARVEST) {
            int skipResult = findFirstHarvestableStrip(mc, cfg, this.lockedFloorBlockY);
            if (skipResult < 0) {
                // Seluruh lantai tidak punya strip yang matang (>=35%):
                // Jika mode FULL dan masih ada banyak farmland kosong yang belum ditanam, langsung bantu tanam saja!
                if ("FULL".equals(cfg.presetAutoFarmCycleMode)) {
                    int emptyOnFloor = countEmptyFarmlandInBand(mc, shiftMin, shiftMax);
                    if (emptyOnFloor >= 20 && countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) > 0) {
                        this.phase = Phase.PLANT;
                        this.currentSectorIndex = 0;
                        this.sectorPlantedUpToShift = Double.NaN;
                        setupSectorPlan(cfg, 0, Phase.PLANT);
                        if (advanceToNextUnplantedStrip(mc, cfg)) {
                            notifyFarm(mc, "§b✦ Tanaman masih muda — langsung menanam farmland kosong saja!", 0xFF66EEFF, 5000L);
                        } else {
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
                skippedStrips = skipResult;
            }
        } else {
            // Mode PLANT saja: lewati strip yang sudah penuh tanaman
            if (!advanceToNextUnplantedStrip(mc, cfg)) {
                stop(mc, "§a✔ Seluruh lantai ini sudah tertanam penuh!", true);
                return;
            }
        }

        // Selalu mulai dari ujung (X/Z) TERDEKAT dari posisi pemain agar tidak pernah terbang sia-sia ke ujung seberang!
        this.currentSweepDir = chooseNearestSweepDir(mc);
        double startSweep = getStripEdgeCoord(currentSweepDir, true);
        double startShift = stripCenters.get(currentStripIndex);
        setTargetXZFromAxes(startSweep, startShift);
        this.lastNavSweepTarget = startSweep;
        this.navLockedYaw = getSweepYaw(currentSweepDir);

        this.lastMoveCheckX = px;
        this.lastMoveCheckZ = pz;
        this.lastMovedMs = now;
        this.moveStateStartMs = now;
        startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, FarmState.MOVE_TO_START_CORNER, now);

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
        String shiftAx = sweepAlongX ? "Z" : "X";
        int activeStep = (this.phase == Phase.PLANT) ? cfg.presetAutoFarmPlantStep : cfg.presetAutoFarmHarvestStep;
        notifyFarm(mc,
                String.format("§a✦ Farm (%s • %s) | Step=%d | Strip %s=%.1f | FlyY=%.2f%s",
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
     * Menghitung rasio (0.0 .. 1.0) tanaman matang pada 1 strip di lapisan crop lantai ini saja (floorY + 1).
     * Mengembalikan -1.0 jika tidak ada chunk termuat di strip tersebut.
     */
    private double getStripMatureRatio(Minecraft mc, double centerShift, int step, int floorY) {
        if (mc == null || mc.level == null) return -1.0;
        int halfR = step / 2;
        int cShiftBlock = (int) Math.floor(centerShift);
        int sMin = (int) Math.floor(sweepMin);
        int sMax = (int) Math.floor(sweepMax) - 1;
        int sampleStep = Math.max(1, (sMax - sMin + 1) / 28);
        int cropY = floorY + 1;

        int totalFarmSpots = 0;
        int matureCount = 0;

        for (int s = sMin; s <= sMax; s += sampleStep) {
            for (int off = -halfR; off <= halfR; off++) {
                int bx = sweepAlongX ? s : (cShiftBlock + off);
                int bz = sweepAlongX ? (cShiftBlock + off) : s;
                BlockPos floorPos = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(floorPos)) {
                    continue;
                }
                BlockState floorSt = mc.level.getBlockState(floorPos);
                BlockState cropSt = mc.level.getBlockState(new BlockPos(bx, cropY, bz));
                if (isCropState(cropSt)) {
                    totalFarmSpots++;
                    if (isMatureCropState(cropSt)) {
                        matureCount++;
                    }
                } else if (floorSt.is(Blocks.FARMLAND) || floorSt.is(Blocks.SOUL_SAND)) {
                    // Farmland kosong ikut dihitung sebagai belum matang
                    totalFarmSpots++;
                }
            }
        }
        if (totalFarmSpots == 0) {
            return -1.0;
        }
        return matureCount / (double) totalFarmSpots;
    }

    /**
     * Strip dianggap siap panen HANYA jika minimal 35% tanamannya matang (bukan 1 tanaman nyasar!).
     * Jika chunk belum termuat (ratio < 0), dianggap siap panen agar tidak salah skip di lahan super panjang.
     */
    private boolean isStripReadyToHarvest(Minecraft mc, double centerShift, int step, int floorY) {
        double ratio = getStripMatureRatio(mc, centerShift, step, floorY);
        return ratio < 0.0 || ratio >= 0.35;
    }

    /**
     * Mencari strip pertama yang benar-benar siap panen (>=35% matang) sejak sektor 0.
     * Mengembalikan jumlah strip muda/sudah dipanen yang dilewati, atau -1 jika SELURUH lantai belum matang.
     */
    private int findFirstHarvestableStrip(Minecraft mc, ModConfig cfg, int floorY) {
        int step = cfg.presetAutoFarmHarvestStep;
        int firstMatureSec = -1;
        int firstMatureStrip = -1;
        int totalSkipped = 0;

        for (int sIdx = 0; sIdx < sectors.size(); sIdx++) {
            List<Double> plan = computeStripCentersForSector(cfg, sIdx, Phase.HARVEST);
            for (int stIdx = 0; stIdx < plan.size(); stIdx++) {
                if (isStripReadyToHarvest(mc, plan.get(stIdx), step, floorY)) {
                    firstMatureSec = sIdx;
                    firstMatureStrip = stIdx;
                    break;
                }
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

        // Jika sebagian strip awal di sektor ini sudah terpanen & tertanam ulang, catat batasnya agar fase Tanam tidak mengulanginya
        if (this.currentStripIndex > 0) {
            double firstHarvestCenter = stripCenters.get(this.currentStripIndex);
            double skippedBoundary = firstHarvestCenter - (shiftDirection * (step / 2.0));
            int emptyInSkipped = countEmptyFarmlandInBand(mc, sectors.get(firstMatureSec).startShift(), skippedBoundary);
            if (emptyInSkipped >= 0 && emptyInSkipped < 20) {
                this.sectorPlantedUpToShift = skippedBoundary;
            }
        }
        return totalSkipped;
    }

    /**
     * Melewati strip panen yang sudah dipanen / masih bibit muda (<35% matang) di dalam sektor saat ini.
     */
    private boolean advanceToNextMatureStripInSector(Minecraft mc, ModConfig cfg) {
        if (phase != Phase.HARVEST) {
            return currentStripIndex < stripCenters.size();
        }
        int step = cfg.presetAutoFarmHarvestStep;
        while (currentStripIndex < stripCenters.size()) {
            if (isStripReadyToHarvest(mc, stripCenters.get(currentStripIndex), step, this.lockedFloorBlockY)) {
                return true;
            }
            currentStripIndex++;
        }
        return false;
    }

    private void buildSectors(Minecraft mc, ModConfig cfg) {
        sectors.clear();
        int longLen = (int) Math.round(sweepMax - sweepMin);
        int shortLen = (int) Math.round(shiftMax - shiftMin);

        if ("HARVEST".equals(cfg.presetAutoFarmCycleMode) || "PLANT".equals(cfg.presetAutoFarmCycleMode)) {
            // Mode 1 fase saja -> 1 sektor mencakup seluruh lantai
            double start = (shiftDirection > 0) ? shiftMin : shiftMax;
            double end = (shiftDirection > 0) ? shiftMax : shiftMin;
            sectors.add(new SectorRange(start, end, shortLen, shortLen * longLen));
            return;
        }

        int usableSlots = countUsableCropSlots(mc.player.getInventory(), activeCrop);
        int secWidth = computeOptimalSectorWidth(
                shortLen, longLen,
                cfg.presetAutoFarmHarvestStep,
                cfg.presetAutoFarmPlantStep,
                usableSlots
        );

        double cursor = (shiftDirection > 0) ? shiftMin : shiftMax;
        double limit = (shiftDirection > 0) ? shiftMax : shiftMin;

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
     * Menghitung pusat strip presisi mulai tepat dari tepi awal sektor (startEdge) ke tepi akhir (endEdge):
     * - Untuk step=5 (5x5): strip pertama SELALU tepat di tengah blok ke-3 dari tepi (cakupan blok 1,2,[3],4,5 -> 0 skip kiri!)
     * - Untuk step=3 (3x3): strip pertama SELALU tepat di tengah blok ke-2 dari tepi (cakupan blok 1,[2],3 -> 0 skip kiri!)
     */
    private List<Double> buildExactStripCenters(double startEdge, double endEdge, int step) {
        List<Double> centers = new ArrayList<>();
        double span = Math.abs(endEdge - startEdge);
        double dir = (endEdge >= startEdge) ? 1.0 : -1.0;
        double half = step / 2.0;

        if (span <= step + 0.05) {
            centers.add((startEdge + endEdge) / 2.0);
            return centers;
        }

        double covered = 0.0;
        while (covered + step < span - 0.05) {
            double center = startEdge + dir * (covered + half);
            centers.add(center);
            covered += step;
        }

        // Strip terakhir: selalu di-clamp tepat half blok dari endEdge agar tepi ujung juga 100% terjangkau!
        double lastCenter = endEdge - dir * half;
        if (centers.isEmpty() || Math.abs(lastCenter - centers.get(centers.size() - 1)) > 0.4) {
            centers.add(lastCenter);
        }
        return centers;
    }

    private List<Double> computeStripCentersForSector(ModConfig cfg, int sectorIdx, Phase targetPhase) {
        SectorRange sec = sectors.get(sectorIdx);
        int step = (targetPhase == Phase.PLANT) ? cfg.presetAutoFarmPlantStep : cfg.presetAutoFarmHarvestStep;

        double startEdge = sec.startShift();
        if (targetPhase == Phase.PLANT && !Double.isNaN(sectorPlantedUpToShift)) {
            startEdge = sectorPlantedUpToShift;
        }
        double endEdge = sec.endShift();
        if (Math.abs(endEdge - startEdge) < 0.5) {
            return new ArrayList<>();
        }

        // Di siklus FULL fase TANAM, sapu balik dari endEdge ke startEdge agar dekat dari posisi akhir panen
        if (targetPhase == Phase.PLANT && "FULL".equals(cfg.presetAutoFarmCycleMode)) {
            return buildExactStripCenters(endEdge, startEdge, step);
        }
        return buildExactStripCenters(startEdge, endEdge, step);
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
     * Menghitung jumlah blok farmland kosong (tanpa tanaman di atasnya) dalam pita [shiftA .. shiftB].
     * Mengembalikan estimasi total blok kosong di pita tersebut (atau -1 jika chunk tidak termuat).
     */
    private int countEmptyFarmlandInBand(Minecraft mc, double shiftA, double shiftB) {
        if (mc == null || mc.level == null) return -1;
        int floorY = (int) Math.floor(this.lockedFloorY - 0.5);
        int shMin = (int) Math.floor(Math.min(shiftA, shiftB));
        int shMax = (int) Math.ceil(Math.max(shiftA, shiftB)) - 1;
        int swMin = (int) Math.floor(sweepMin);
        int swMax = (int) Math.floor(sweepMax) - 1;
        if (shMax < shMin || swMax < swMin) return 0;

        int swStep = Math.max(1, (swMax - swMin + 1) / 32);
        int sampledTotal = 0;
        int sampledEmpty = 0;

        for (int sh = shMin; sh <= shMax; sh++) {
            for (int sw = swMin; sw <= swMax; sw += swStep) {
                int bx = sweepAlongX ? sw : sh;
                int bz = sweepAlongX ? sh : sw;
                BlockPos base = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(base)) {
                    continue;
                }
                sampledTotal++;
                if (isEmptyFarmlandColumn(mc, bx, bz, floorY)) {
                    sampledEmpty++;
                }
            }
        }

        if (sampledTotal == 0) {
            return -1;
        }
        int totalBandBlocks = (shMax - shMin + 1) * (swMax - swMin + 1);
        return (int) Math.round((sampledEmpty / (double) sampledTotal) * totalBandBlocks);
    }

    /**
     * Cek apakah 1 strip tanam (berpusat di centerShift selebar step) masih memiliki farmland kosong.
     * Jika chunk belum termuat, kembalikan true (aman, jangan skip).
     */
    private boolean stripHasEmptyFarmland(Minecraft mc, double centerShift, int step) {
        if (mc == null || mc.level == null) return true;
        int floorY = (int) Math.floor(this.lockedFloorY - 0.5);
        int halfR = step / 2;
        int cShiftBlock = (int) Math.floor(centerShift);
        int swMin = (int) Math.floor(sweepMin);
        int swMax = (int) Math.floor(sweepMax) - 1;
        int swStep = Math.max(1, (swMax - swMin + 1) / 32);

        boolean anyChunkLoaded = false;
        for (int sw = swMin; sw <= swMax; sw += swStep) {
            for (int off = -halfR; off <= halfR; off++) {
                int bx = sweepAlongX ? sw : (cShiftBlock + off);
                int bz = sweepAlongX ? (cShiftBlock + off) : sw;
                BlockPos p = new BlockPos(bx, floorY, bz);
                if (!mc.level.hasChunkAt(p)) {
                    continue;
                }
                anyChunkLoaded = true;
                if (isEmptyFarmlandColumn(mc, bx, bz, floorY)) {
                    return true;
                }
            }
        }
        return !anyChunkLoaded;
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

        boolean arrived = (Math.abs(errFwd) <= 0.20 && Math.abs(errRight) <= 0.15
                && Math.abs(velFwd) <= 0.11 && Math.abs(velRight) <= 0.11)
                || (mc.player.horizontalCollision && dist <= 0.65 && Math.abs(errRight) <= 0.22 && (now - moveStateStartMs) > 300L)
                || (Math.abs(errFwd) <= 0.32 && Math.abs(errRight) <= 0.20 && (now - moveStateStartMs) > 1400L);

        if (arrived) {
            releaseKeys(mc, true, false);
            this.edgeClickTicks = 0;
            this.lastMoveCheckX = mc.player.getX();
            this.lastMoveCheckZ = mc.player.getZ();
            this.lastMovedMs = now;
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
                && Math.abs(errRight) < 1.2
                && predFwd > sprintLead;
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
            stop(mc, "§e✦ Auto Farm berhenti: Bibit " + activeCrop.displayName + " habis!", true);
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
            double edgeSweep = getStripEdgeCoord(currentSweepDir, false);
            double desiredShift = stripCenters.get(currentStripIndex);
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

        applySafeCropClickKeys(mc, cfg, isFlying, now);
        keysControlled = true;

        // Panen instant-break cukup 3 tick (150ms); Tanam wajib tunggu Shift aktif (guard 550ms anti-double-tap) dulu!
        boolean closeToEdge = Math.abs(errFwd) <= 0.38 && Math.abs(errRight) <= 0.25;
        boolean plantSneakSynced = (phase != Phase.PLANT) || (mc.options.keyShift.isDown() && mc.player.isShiftKeyDown());
        if (plantSneakSynced || edgeClickTicks >= 16) {
            edgeClickTicks++;
        } else {
            // Masih menunggu Space+Shift siap setelah lepas tombol -> tahan diam di tepi tanpa maju dulu
            edgeClickTicks = Math.min(edgeClickTicks, 15);
            if ((now - lastMovedMs) > 900L) {
                edgeClickTicks = 16;
            }
        }
        int neededTicks = (phase == Phase.HARVEST) ? 3 : 5;
        int maxTicks = (phase == Phase.HARVEST) ? 8 : 22;
        boolean minDone = (closeToEdge && plantSneakSynced && edgeClickTicks >= neededTicks) || edgeClickTicks >= maxTicks;

        if (minDone) {
            edgeClickTicks = 0;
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

    private void tickSweepStrip(Minecraft mc, ModConfig cfg, long now) {
        // 1. Cek Smart Sell & Seed Lock sebelum melakukan aksi panen
        if (phase == Phase.HARVEST) {
            if (handleSmartSellCheck(mc, cfg, now)) {
                return;
            }
        } else {
            if (countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) <= 0) {
                stop(mc, "§e✦ Auto Farm berhenti: Bibit " + activeCrop.displayName + " habis!", true);
                return;
            }
        }

        if (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size()) {
            onStripCompleted(mc, cfg, now);
            return;
        }

        double desiredShift = stripCenters.get(currentStripIndex);
        double endSweep = getStripEdgeCoord(currentSweepDir, false);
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
            this.state = FarmState.END_EDGE_CLICK;
            return;
        }

        // Kamera SELALU terkunci lurus sejajar baris (Yaw murni 0/90/180/-90 -> crosshair tidak pernah melenceng!)
        float lockedYaw = getSweepYaw(currentSweepDir);
        float aimPitch = cfg.presetAutoFarmPitch;
        if (distFromStart < 1.6 || remainingSweep < 2.2) {
            // Dekat tepi awal atau tepi akhir -> menunduk curam 82° agar blok ujung pasti kena crosshair
            aimPitch = Math.max(82.0F, cfg.presetAutoFarmPitch);
        } else if (phase == Phase.PLANT && isCrosshairOnWaterCover(mc)) {
            aimPitch = Math.max(40.0F, cfg.presetAutoFarmPitch - 10.0F);
        }
        applySmoothTrackingCamera(mc, lockedYaw, aimPitch, 0.65F);

        // Koreksi rel kiri/kanan pakai tombol strafe (A/D), BUKAN membelokkan kamera!
        double yawRad = Math.toRadians(lockedYaw);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);
        double latDx = sweepAlongX ? 0.0 : (desiredShift - curShift);
        double latDz = sweepAlongX ? (desiredShift - curShift) : 0.0;
        double errRight = latDx * rightX + latDz * rightZ;
        double velRight = vel.x * rightX + vel.z * rightZ;
        double predRight = errRight - velRight * (brakeTicks * 0.82);

        boolean pressUp = predRemaining > 0.12;

        // FULL SPRINT-FLY saat Panen & saat Tanam step>=5; fallback saat /fly OFF otomatis memakai Sprint (Lari)!
        boolean mouseGrabbed = (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed());
        boolean shouldSprint;
        if (isFlying) {
            boolean canSprintPhase = (phase == Phase.HARVEST)
                    ? (mouseGrabbed || cfg.presetAutoFarmHarvestStep >= 5)
                    : (cfg.presetAutoFarmPlantStep >= 5);
            shouldSprint = pressUp
                    && !"WALK".equals(cfg.presetAutoFarmMoveMode)
                    && canSprintPhase
                    && predRemaining > sprintLead;
        } else {
            shouldSprint = pressUp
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
        mc.options.keyRight.setDown(predRight > 0.09);
        mc.options.keyLeft.setDown(predRight < -0.09);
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

        // Cek stuck (misal mentok dinding ujung baris lebih awal -> akhiri strip dengan klik tepi)
        double moved = Math.hypot(mc.player.getX() - lastMoveCheckX, mc.player.getZ() - lastMoveCheckZ);
        if (moved > 0.08) {
            lastMoveCheckX = mc.player.getX();
            lastMoveCheckZ = mc.player.getZ();
            lastMovedMs = now;
        } else if (mc.player.horizontalCollision && (now - lastMovedMs) > 300L && remainingSweep < 2.2) {
            this.edgeClickTicks = 0;
            this.state = FarmState.END_EDGE_CLICK;
        } else if ((now - lastMovedMs) > 3500L) {
            stop(mc, "§c✦ Auto Farm berhenti: Karakter tertahan terlalu lama!", true);
        }
    }

    private void onStripCompleted(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, true, false);
        if (phase == Phase.HARVEST) {
            sectorHarvestedStrips++;
        }

        this.lastYieldTrackSweep = Double.NaN;
        currentStripIndex++;

        // Pada fase TANAM lewati strip yang sudah penuh; pada fase PANEN lewati strip yang masih bibit muda (<35% matang)!
        if (phase == Phase.PLANT) {
            advanceToNextUnplantedStrip(mc, cfg);
        } else {
            advanceToNextMatureStripInSector(mc, cfg);
        }

        // Masih ada strip berikutnya di sektor & fase ini
        if (currentStripIndex < stripCenters.size()) {
            this.currentSweepDir = chooseNearestSweepDir(mc);
            double nextShift = stripCenters.get(currentStripIndex);
            double nextSweep = getStripEdgeCoord(currentSweepDir, true);
            setTargetXZFromAxes(nextSweep, nextShift);
            this.lastNavSweepTarget = nextSweep;
            this.navLockedYaw = getSweepYaw(currentSweepDir);

            // Putar kamera 180° halus sekali saja, lalu geser menyamping (A/D) tanpa muter kamera!
            startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, FarmState.MOVE_TO_STRIP_START, now);
            return;
        }

        // Sektor saat ini selesai pada fase saat ini!
        if ("FULL".equals(cfg.presetAutoFarmCycleMode) && phase == Phase.HARVEST) {
            this.phase = Phase.PLANT;
            this.earlyPlantTriggered = false;
            this.resumeHarvestStripIndex = -1;
            setupSectorPlan(cfg, currentSectorIndex, Phase.PLANT);
            // Lewati strip tanam yang sudah terisi penuh wortel & langsung belok dari ujung tempat pemain berada!
            if (advanceToNextUnplantedStrip(mc, cfg)) {
                this.currentSweepDir = chooseNearestSweepDir(mc);
                double nextShift = stripCenters.get(currentStripIndex);
                double nextSweep = getStripEdgeCoord(currentSweepDir, true);
                setTargetXZFromAxes(nextSweep, nextShift);
                this.navLockedYaw = getSweepYaw(currentSweepDir);

                notifyFarm(mc,
                        "§b✦ Sektor " + (currentSectorIndex + 1) + "/" + sectors.size()
                                + " selesai panen -> Mulai Tanam (" + cfg.presetAutoFarmPlantStep + "×" + cfg.presetAutoFarmPlantStep + ")",
                        0xFF66EEFF, 4000L);

                startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, FarmState.MOVE_TO_STRIP_START, now);
                return;
            }
            // Jika seluruh sektor ternyata sudah tertanam penuh, langsung lanjut ke sektor berikutnya!
        }

        // Jika tadi pindah ke Fase Tanam di tengah panen (karena tas penuh saat kunci bibit),
        // kembali langsung ke titik berhenti terakhir di strip yang sama (tanpa menyapu ulang bibit baru)!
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

            double nextShift = stripCenters.get(currentStripIndex);
            double fallbackSweep = getStripEdgeCoord(currentSweepDir, true);
            double nextSweep = Double.isNaN(savedSweep)
                    ? fallbackSweep
                    : Math.max(sweepMin + 0.42, Math.min(sweepMax - 0.42, savedSweep));
            setTargetXZFromAxes(nextSweep, nextShift);
            this.navLockedYaw = getSweepYaw(currentSweepDir);

            notifyFarm(mc,
                    "§a✦ Lanjut panen sisa Sektor " + (currentSectorIndex + 1)
                            + " (strip " + (currentStripIndex + 1) + "/" + stripCenters.size() + ")",
                    0xFF44FF66, 4000L);

            startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, FarmState.MOVE_TO_STRIP_START, now);

            // Jika setelah tanam tas masih penuh:
            // - Jual otomatis jika sisa panen masih cukup mengganti bibit, ATAU tas kritis (<= 1 slot kosong)!
            int emptyAfterEarly = countEmptySlots(mc.player.getInventory());
            if (emptyAfterEarly <= cfg.presetAutoFarmSafeEmptySlots) {
                int dynNeed = computeDynamicSectorSeedNeeded(cfg);
                int estRem = estimateRemainingSeeds(mc, cfg);
                int offBackup = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
                boolean safeSellNow = (estRem + offBackup) >= dynNeed;
                if (safeSellNow || emptyAfterEarly <= 1) {
                    String sellCmd = pickBestSellCommandForInventory(mc, cfg);
                    if (sellCmd != null) {
                        notifyFarm(mc, "§e✦ Tas penuh setelah tanam — jual dulu sebelum lanjut panen!", 0xFFFFCC44, 3500L);
                        queueSmartSell(mc, sellCmd, emptyAfterEarly, now, FarmState.ROTATE_SMOOTH, true);
                    }
                }
            }
            return;
        }

        // Lanjut ke sektor berikutnya (lewati sektor yang seluruh stripnya sudah dipanen/masih muda!)
        Phase finishedPhase = this.phase;
        while (++currentSectorIndex < sectors.size()) {
            this.earlyPlantCountInSector = 0;
            this.earlyPlantTriggered = false;
            this.resumeHarvestStripIndex = -1;
            this.resumeHarvestSweepCoord = Double.NaN;
            this.partialPlantSweepBound = Double.NaN;
            this.sectorPlantedUpToShift = Double.NaN;
            this.phase = "PLANT".equals(cfg.presetAutoFarmCycleMode) ? Phase.PLANT : Phase.HARVEST;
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
                if (emptyInSkipped >= 0 && emptyInSkipped < 20) {
                    this.sectorPlantedUpToShift = skippedBoundary;
                }
            }

            this.currentSweepDir = chooseNearestSweepDir(mc);
            double nextShift = stripCenters.get(this.currentStripIndex);
            double nextSweep = getStripEdgeCoord(currentSweepDir, true);
            setTargetXZFromAxes(nextSweep, nextShift);
            this.navLockedYaw = getSweepYaw(currentSweepDir);

            notifyFarm(mc,
                    "§a✦ Lanjut Sektor " + (currentSectorIndex + 1) + "/" + sectors.size(),
                    0xFF44FF66, 3500L);

            startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, FarmState.MOVE_TO_STRIP_START, now);

            // Sektor sebelumnya SUDAH SELESAI DITANAM -> JUAL DULU semua sisa hasil panen di tas sebelum panen sektor baru!
            if (this.phase == Phase.HARVEST && (finishedPhase == Phase.PLANT || countEmptySlots(mc.player.getInventory()) <= cfg.presetAutoFarmSafeEmptySlots)) {
                int emptyNow = countEmptySlots(mc.player.getInventory());
                String sellCmd = pickBestSellCommandForInventory(mc, cfg);
                if (sellCmd != null) {
                    notifyFarm(mc, "§e✦ Jual sisa panen dulu sebelum lanjut Sektor " + (currentSectorIndex + 1) + "!", 0xFFFFCC44, 3500L);
                    queueSmartSell(mc, sellCmd, emptyNow, now, FarmState.ROTATE_SMOOTH, true);
                }
            }
            return;
        }

        // SEMUA SEKTOR 1 LANTAI SELESAI -> BERHENTI & BUNYIKAN BEL KENCANG 1 DETIK!
        stop(mc, "§a✔ Auto Farm selesai 1 lantai penuh (" + sectors.size() + " sektor)!", true);
    }

    // ==================== SMART SELL + SEED RETENTION ====================
    /**
     * Memilih command jual paling tepat untuk isi tas saat ini (mengembalikan null jika tidak ada item panen di tas).
     */
    private String pickBestSellCommandForInventory(Minecraft mc, ModConfig cfg) {
        if (mc == null || mc.player == null) return null;
        Inventory inv = mc.player.getInventory();
        if (activeCrop.separateSeed) {
            if (countItemInventoryAndHotbar(inv, activeCrop.cropItem) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
            }
            if (countItemInventoryAndHotbar(inv, activeCrop.seedItem) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.seedSellName);
            }
        } else {
            if (countItemInventoryAndHotbar(inv, activeCrop.cropItem) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
            }
        }
        if (hasAnySellableFarmItem(inv)) {
            return cfg.presetAutoFarmSellCommand;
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
            String cmd = pickBestSellCommandForInventory(mc, cfg);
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
            // Wheat / Beetroot: jual hasil panen utama dulu (/sellall inventory wheat atau beetroot)
            int mainCropCount = countItemInventoryAndHotbar(inv, activeCrop.cropItem);
            if (mainCropCount > 0) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }
            // Jika tas masih penuh oleh kelebihan seed (wheat_seeds / beetroot_seeds)
            int seedCount = countItemInventoryAndHotbar(inv, activeCrop.seedItem);
            int remainingStrips = Math.max(0, stripCenters.size() - currentStripIndex);
            boolean canRegenerateSeeds = estimateRemainingSeeds(remainingStrips) >= sectorSeedNeeded;
            if (seedCount > 0 && (canRegenerateSeeds || emptySlots <= 1)) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.seedSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }
            if (emptySlots <= 1 && hasAnySellableFarmItem(inv)) {
                return triggerSmartSell(mc, cfg.presetAutoFarmSellCommand, emptySlots, now);
            }
        } else {
            // Carrot / Potato / Nether Wart (crop == seed):
            int cropCount = countItemInventoryAndHotbar(inv, activeCrop.cropItem);
            int dynamicSeedNeeded = computeDynamicSectorSeedNeeded(cfg);
            int estFutureYield = estimateRemainingSeeds(mc, cfg);
            int offhandBackup = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;

            // Kunci Bibit dinamis: selama sisa panen sektor cukup menghasilkan bibit, langsung jual begitu <= safeSlots!
            boolean safeToSellAll = (estFutureYield + offhandBackup) >= dynamicSeedNeeded;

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
                if (cropCount >= 64 && currentStripIndex > 0) {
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
                                this.currentSweepDir = chooseNearestSweepDir(mc);
                                double nextShift = stripCenters.get(currentStripIndex);
                                double nextSweep = getStripEdgeCoord(currentSweepDir, true);

                                notifyFarm(mc,
                                        "§e✦ Tas penuh saat kunci bibit — tanam pita kosong dulu, lalu lanjut strip "
                                                + (resumeHarvestStripIndex + 1) + "!",
                                        0xFFFFCC44, 4500L);
                                releaseKeys(mc, true, false);
                                setTargetXZFromAxes(nextSweep, nextShift);
                                this.navLockedYaw = getSweepYaw(currentSweepDir);
                                startSmoothRotate(mc, cfg, this.navLockedYaw, cfg.presetAutoFarmPitch, FarmState.MOVE_TO_STRIP_START, now);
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

                // Opsi 2: Jika di strip terakhir sektor ini dan bibit di tas sudah penuh (>= kebutuhan kosong sektor),
                // prioritaskan langsung masuk TANAM daripada menjual bibit yang sedang dibutuhkan!
                boolean onLastStrip = (currentStripIndex >= stripCenters.size() - 1);
                double curSweepPos = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                double endSweep = getStripEdgeCoord(currentSweepDir, false);
                double remToEnd = (endSweep - curSweepPos) * currentSweepDir;
                if (onLastStrip && cropCount >= 64) {
                    int emptyInSector = countEmptyFarmlandInBand(mc, fromShift, sec.endShift());
                    boolean closeEnoughToFinish = (remToEnd <= 14.0)
                            || (remToEnd <= 32.0 && emptyInSector >= 20 && cropCount >= emptyInSector);
                    if (closeEnoughToFinish && (emptyInSector >= 20 || emptyInSector < 0)) {
                        onStripCompleted(mc, cfg, now);
                        return true;
                    }
                }

                // Opsi 3 (ANTI-STOP): Jika tidak ada pita kosong yg bisa ditanam dulu dan tas penuh hasil panen,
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
        if (sectors.isEmpty() || currentSectorIndex >= sectors.size()) {
            return sectorSeedNeeded;
        }
        SectorRange sec = sectors.get(currentSectorIndex);
        double fromShift = Double.isNaN(sectorPlantedUpToShift) ? sec.startShift() : sectorPlantedUpToShift;
        double unplantedWidth = Math.abs(sec.endShift() - fromShift);
        double longLen = Math.max(1.0, sweepMax - sweepMin);
        return (int) Math.ceil(unplantedWidth * longLen * 1.03);
    }

    private int computeRemainingHarvestBlocksInSector(Minecraft mc, ModConfig cfg) {
        if (sectors.isEmpty() || currentSectorIndex >= sectors.size() || stripCenters.isEmpty()) {
            return 0;
        }
        double longLen = Math.max(1.0, sweepMax - sweepMin);
        double curSweep = (mc != null && mc.player != null)
                ? (sweepAlongX ? mc.player.getX() : mc.player.getZ())
                : getStripEdgeCoord(currentSweepDir, true);
        double endSweep = getStripEdgeCoord(currentSweepDir, false);
        double remCurStrip = Math.max(0.0, Math.min(longLen, (endSweep - curSweep) * currentSweepDir));
        int futureFullStrips = Math.max(0, stripCenters.size() - 1 - currentStripIndex);
        double totalRemLength = remCurStrip + (futureFullStrips * longLen);
        return (int) Math.floor(totalRemLength * cfg.presetAutoFarmHarvestStep);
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
                    ? stripCenters.get(currentStripIndex)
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
                stop(mc, "§c✦ Auto Farm berhenti: Jual gagal 3x berturut-turut (cek command jual / cooldown server)!", true);
                return;
            }

            // Backoff bertahap (2s lalu 4s) — jika tas 0 slot kosong, TETAP tunggu & retry di sini (jangan stop di percobaan 1/3!)
            long backoffMs = 2000L * this.consecutiveFailedSells;
            this.sellBackoffUntilMs = now + backoffMs;
            notifyFarm(mc,
                    "§e✦ Jual kena cooldown/gagal (" + consecutiveFailedSells + "/3), coba lagi dalam "
                            + (backoffMs / 1000L) + " detik...",
                    0xFFFFAA44, 3500L);

            if (emptyNow == 0 && lastAttemptedSellCommand != null) {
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
    private void applySafeCropClickKeys(Minecraft mc, ModConfig cfg, boolean isFlying, long now) {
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
                    }
                } else {
                    mc.options.keyAttack.setDown(pulseOn);
                }
            } else {
                mc.options.keyAttack.setDown(false);
            }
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
                    }
                } else {
                    mc.options.keyUse.setDown(pulseOn);
                }
            } else {
                mc.options.keyUse.setDown(false);
            }
        }
    }

    private BlockPos getCrosshairCropPos(Minecraft mc) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return null;
        }
        BlockPos pos = bhr.getBlockPos();
        return isCropState(mc.level.getBlockState(pos)) ? pos : null;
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
            // Cegah menyentuh tanah (yg bisa membatalkan /fly): lepas Shift sebentar sambil Space TETAP ditahan!
            if (curY < lockedFloorY + 0.16) {
                flyLiftUntilMs = now + 90L;
            }
            if (now < flyLiftUntilMs && curY < lockedFlyY) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
                return;
            }
            // Jangan sampai mentok langit-langit
            if (curY > lockedMaxFlyY + 0.12) {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(true);
                return;
            }
            // Tahan Space + Shift bersamaan HANYA bila Space aman ditekan (bebas double-tap)!
            boolean jumpActive = setJumpKeySafe(mc, true, now);
            mc.options.keyShift.setDown(jumpActive);
        } else {
            // Tidak sedang menanam: manfaatkan zero-gravity /fly — biarkan datar tanpa tekan Space/Shift!
            if (predY < lockedFlyY - 0.30) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
            } else if (predY > lockedFlyY + 0.30 && curY > lockedFloorY + 0.32) {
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
        if (isWaterCoverState(st)) {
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
                    radiusDetectedHarvest = Math.min(9, maxDist * 2 + 1);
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
                    radiusDetectedPlant = Math.min(9, maxDist * 2 + 1);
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
        double speedBps = Math.max(4.0, getActiveSpeedBps(mc, cfg));
        // Klik tiap ~58% lebar AoE agar selalu ada overlap aman di semua kecepatan
        long idealMs = Math.round((step * 0.58 / speedBps) * 1000.0);
        if (isPlant) {
            return Math.max(80L, Math.min(140L, idealMs));
        }
        return Math.max(55L, Math.min(125L, idealMs));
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

    private CropKind detectFloorCrop(Minecraft mc) {
        BlockPos base = mc.player.blockPosition();
        for (int r = 0; r <= 5; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int dy = 1; dy >= -2; dy--) {
                        Block b = mc.level.getBlockState(base.offset(dx, dy, dz)).getBlock();
                        CropKind k = identifyCropBlock(b);
                        if (k != null) {
                            return k;
                        }
                    }
                }
            }
        }
        // Fallback: cek bibit yang dibawa di inventory/offhand
        Inventory inv = mc.player.getInventory();
        for (CropKind k : CropKind.values()) {
            if (countItemAllSlots(inv, k.seedItem) > 0) {
                return k;
            }
        }
        return CropKind.CARROT;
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
