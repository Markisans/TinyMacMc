package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.guard.AfkGuardLogic;
import com.tinymacgz.guard.AfkGuardManager;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
// CHANGED: Support auto-opening doors, trapdoors, & fence gates during multi-floor transit
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    /**
     * Profil kondisi nyata 1 baris lahan (sepanjang sumbu sapu) dari world:
     * menyimpan jumlah mature/young/empty/unloaded beserta rentang koordinat sweep [min..max] untuk Segment Clamping.
     */
    private record RowProfile(
            int rowBlk,
            int farmSpots,
            int matureCount,
            int youngCount,
            int emptyCount,
            int unloadedSpots,
            double minMatureSweep,
            double maxMatureSweep,
            double minEmptySweep,
            double maxEmptySweep,
            int floorMinMaturePct
    ) {
        double matureRatio() {
            return (farmSpots <= 0) ? 0.0 : (matureCount / (double) farmSpots);
        }

        // CHANGED: Delegates to pure AutoFarmLogic honoring UI Matang% threshold (no hardcoded 1-carrot/12-carrot backtracking)
        boolean isHarvestReady() {
            return AutoFarmLogic.isRowReadyForHarvest(farmSpots, matureCount, youngCount, emptyCount, floorMinMaturePct);
        }

        boolean isUnknownMaturity() {
            return !isHarvestReady() && unloadedSpots > 0;
        }
    }

    /**
     * Unit kerja dinamis berbasis kondisi world (panen 3x3 atau tanam 5x5) dengan rentang baris eksak
     * dan rentang sapu terpotong (Segment Clamping).
     */
    private record WorkTask(
            Phase phase,
            int rowLowBlk,
            int rowHighBlk,
            double plannedShift,
            double segLow,
            double segHigh,
            int estimatedBlocks,
            boolean needsArrivalCheck,
            boolean isFullBand
    ) {
        double nearestEndpointDist(double curSweep, double curShift) {
            double dShift = plannedShift - curShift;
            double dLow = Math.hypot(segLow - curSweep, dShift);
            double dHigh = Math.hypot(segHigh - curSweep, dShift);
            return Math.min(dLow, dHigh);
        }
    }

    private record LootDrop(int entityId, double x, double y, double z, int count, boolean isSeed) {
    }

    private record LootScan(int entityCount, int totalItems, int seedItems, int estimatedStacks, List<LootDrop> drops) {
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
        VACUUM_LOOT,
        // CHANGED: Explicit multi-floor transition states (global for all farm cycle modes)
        FLOOR_TRANSIT_TO_SHAFT,
        FLOOR_TRANSIT_VERTICAL,
        FLOOR_TRANSIT_ENTER_FARM,
        WAIT_SELL_SETTLE,
        FINAL_SELL_COMPLETE,
        // CHANGED: 24/7 Smart Auto-Loop regrow wait state
        WAITING_REGROW,
        // CHANGED: Explicit anti-stuck detour/break recovery & AFK Guard clean-and-secure states
        UNSTUCK_RECOVER,
        GUARD_CLEAN_AND_SECURE,
        // CHANGED: Explicit move-mode enforcement (/fly + takeoff or land) & approach-through-door entry state
        ENSURE_MOVE_MODE,
        APPROACH_FARM_ENTRY,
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

    // World-Driven Planner + Rolling Planter state (unified dynamic scheduler)
    private final List<SectorRange> sectors = new ArrayList<>();
    private int currentSectorIndex = 0;
    private final List<Double> stripCenters = new ArrayList<>();
    private int currentStripIndex = 0;
    private WorkTask activeTask = null;
    private WorkTask forcedNextTask = null;
    private double activeStartSweep = Double.NaN;
    private double activeEndSweep = Double.NaN;
    private final Set<Integer> exhaustedHarvestRows = new HashSet<>();
    // CHANGED: Locks rows already harvested/planted during this floor pass so early regrowth never causes backtracking!
    private final Set<Integer> completedHarvestRowsThisFloor = new HashSet<>();
    private final Set<Integer> exhaustedPlantRows = new HashSet<>();
    private int completedHarvestTasks = 0;
    private int completedPlantTasks = 0;
    private int consecutivePlannerDispatches = 0;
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
    private int finalAuditRecoveryPasses = 0;
    // CHANGED: Separate audit counters so empty farmland & floating loot are NEVER skipped when mature audit runs!
    private int finalAuditPlantPasses = 0;
    private int finalAuditVacuumPasses = 0;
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

    // ==================== FULL MONEY: DUAL-TOOL, PICKUP VACUUM & CLEARLAG RADAR ====================
    private static final int FULL_MONEY_MIN_FORTUNE = 7;
    private static final int CLEARLAG_EMERGENCY_SEC = 22;
    private static final int CLEARLAG_CAUTION_SEC = 38;

    private static final Pattern STRIP_COLOR_PATTERN = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");
    private static final Pattern FORTUNE_LORE_PATTERN = Pattern.compile("(?i)fortune\\s+([ivxlcdm]+|\\d+)\\b");
    private static final Pattern PLANTER_WORD_PATTERN = Pattern.compile("(?i)(?<![a-z])planter\\b");
    private static final Pattern PLANTER_LEVEL_PATTERN = Pattern.compile("(?i)(?<![a-z])planter\\s+([ivxlcdm]+|\\d+)\\b");
    private static final Pattern CLEARLAG_TIME_PATTERN = Pattern.compile(
            "(?i)(?:clear\\s*lag|clearlag|clag|rlag|entity\\s*clear|hapus\\s*item|pembersihan)[^0-9]{0,28}(?:(\\d+)\\s*m(?:in|enit)?\\s*)?(\\d+)\\s*(?:s|sec|detik|dtk)?\\b"
    );
    private static final Pattern CLEARLAG_CHAT_WARN_PATTERN = Pattern.compile(
            "(?i)(?:ground\\s*items?|dropped\\s*items?|entit(?:y|ies)|item\\s*di\\s*lantai|semua\\s*item).{0,40}?(?:will\\s*be\\s*removed|removed|cleared|akan\\s*dihapus|dihapus|dibersihkan).{0,25}?(?:(\\d+)\\s*m(?:in|enit)?\\s*)?(\\d+)\\s*(?:s|sec|second|detik|dtk)"
    );
    private static final Pattern CLEARLAG_CLEARED_PATTERN = Pattern.compile(
            "(?i)(?:clear\\s*lag|clearlag|clag|rlag|ground\\s*items?|entit(?:y|ies)|item\\s*di\\s*lantai).{0,35}?(?:removed\\s+\\d+|cleared\\s+\\d+|berhasil\\s+dihapus|telah\\s+dihapus|dibersihkan)"
    );
    // CHANGED: Regex patterns for live Auto Farm shop earnings tracking
    private static final Pattern SHOP_SELL_FULL_PATTERN = Pattern.compile(
            "(?i)(?:sold|terjual|menjual)\\s+([0-9,]+)\\s+(?:items?|buah|pcs|blok)?\\s*(?:for|seharga|senilai|untuk)?\\s*\\$?\\s*([0-9,]+(?:\\.[0-9]+)?)"
    );
    private static final Pattern SHOP_SELL_MONEY_PATTERN = Pattern.compile(
            "(?i)(?:sold|terjual|menjual).{0,45}?\\$\\s*([0-9,]+(?:\\.[0-9]+)?)"
    );

    // CHANGED: Persistent + live session Auto Farm statistics tracker
    private final AutoFarmStats farmStats = AutoFarmStats.load();
    private long lastStatsTickMs = 0L;
    private int taskStartMatureCount = 0;
    private int taskStartEmptyCount = 0;
    private int vacuumLastTotalItems = -1;
    private long lastShopChatSaleMs = 0L;
    private double lastShopChatSaleAmount = -1.0;

    private int fullMoneyPickaxeSlot = -1;
    private int fullMoneyHoeSlot = -1;
    private String fullMoneyPickaxeName = "";
    private String fullMoneyHoeName = "";
    private volatile int clearLagLastSec = -1;
    private volatile long clearLagUpdatedMs = 0L;
    // CHANGED: Scoreboard freshness timestamp + anti-ping-pong override lock between ClearLag Vacuum & Rolling Plant
    private volatile long lastScoreboardClearLagMs = 0L;
    private long clearLagPlantOverrideUntilMs = 0L;
    private long lastClearLagPollMs = 0L;
    private volatile boolean clearLagPanicMode = false;
    private boolean vacuumFullFarm = false;
    private int vacuumRowLowBlk = Integer.MIN_VALUE;
    private int vacuumRowHighBlk = Integer.MAX_VALUE;
    private int vacuumTargetEntityId = -1;
    private double vacuumBestTargetDist = Double.POSITIVE_INFINITY;
    private long vacuumLastProgressMs = 0L;
    private long vacuumLastPickupMs = 0L;
    private int vacuumLastEntityCount = -1;
    // CHANGED: Throttle timestamps + 1x1 hysteresis sprint flag + reusable MutableBlockPos for 0-alloc row assist
    private long lastSmartSellRowScanMs = 0L;
    private long lastVacuumRowScanMs = 0L;
    private boolean harvest1x1Sprinting = false;
    private final BlockPos.MutableBlockPos rowAssistMutPos = new BlockPos.MutableBlockPos();

    // CHANGED: Dynamic Multi-Floor Auto-Detect & BFS Vertical Navigation state
    private static final int MULTI_FLOOR_SCAN_RANGE_Y = 64;
    // CHANGED: Wider shaft margin (+-10 blk) + render-thread time budget & door-open cooldown fields
    private static final int MULTI_FLOOR_SHAFT_MARGIN = 10;
    private static final long MULTI_FLOOR_BFS_BUDGET_NS = 20_000_000L; // max 20ms per BFS so render thread NEVER freezes
    private final Map<Integer, Long> unreachableFloorBackoffUntil = new HashMap<>();
    private int consecutiveNoShaftFailures = 0;
    private long lastDoorOpenClickMs = 0L;
    // CHANGED: Multi-offset crosshair-verified door opening + ENSURE_MOVE_MODE + APPROACH_FARM_ENTRY state
    private int doorAimOffsetIdx = 0;
    private int doorAimTargetX = Integer.MIN_VALUE;
    private int doorAimTargetY = Integer.MIN_VALUE;
    private int doorAimTargetZ = Integer.MIN_VALUE;
    // CHANGED: Track failed door opens (e.g. claim-locked doors) + emergency repair throttle + mayfly transition
    private int doorClickAttempts = 0;
    private final Map<Long, Long> doorSkipUntilMs = new HashMap<>();
    private boolean waitedForMayfly = false;
    private long lastEmergencyRepairCmdMs = 0L;
    private FarmState stateAfterEnsureMoveMode = FarmState.IDLE;
    private boolean dispatchAfterEnsureMoveMode = false;
    private boolean dispatchInitialAfterEnsure = false;
    private long ensureMoveStartMs = 0L;
    private long lastFlyCmdSentMs = 0L;
    private int flyCmdAttempts = 0;
    private int flyLiftoffTicks = 0;
    private final List<AutoFarmLogic.FloorWaypoint> approachWaypoints = new ArrayList<>();
    private int approachWpIdx = 0;
    private long approachStartMs = 0L;
    private long approachLastProgressMs = 0L;
    private double approachBestDist = Double.POSITIVE_INFINITY;
    private final Set<Integer> visitedFloorYs = new HashSet<>();
    private int completedFloorsCount = 0;
    private int totalMultiFloorHarvestTasks = 0;
    private int totalMultiFloorPlantTasks = 0;
    private int multiFloorVerticalDir = 1; // +1 = UP first, automatically flips to -1 = DOWN
    private int targetFloorBlockY = Integer.MIN_VALUE;
    private double floorTargetFlyY = 0.0;
    private int floorShaftX = 0;
    private int floorShaftZ = 0;
    private final List<AutoFarmLogic.FloorWaypoint> floorWaypoints = new ArrayList<>();
    private final List<AutoFarmLogic.FloorWaypoint> floorExitWaypoints = new ArrayList<>();
    private int floorWaypointIdx = 0;
    private long floorTransitStartMs = 0L;
    private long floorLastProgressMs = 0L;
    private double floorBestProgressMetric = Double.POSITIVE_INFINITY;
    private int floorFlyToggleTick = 0;
    private final BlockPos.MutableBlockPos floorScanMutPos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos floorScanMutPos2 = new BlockPos.MutableBlockPos();

    // CHANGED: Multi-Farm active profile tracking & 24/7 Smart Auto-Loop regrow wait state
    private String activeFarmProfileName = "";
    private int activeFarmProfileIndex = -1;
    private int loopCyclesCompleted = 0;
    private long lastRegrowCheckMs = 0L;
    private int lastRegrowPct = 0;

    // CHANGED: Anti-Stuck 2-Stage Obstacle Recovery state
    private FarmState stateBeforeUnstuck = FarmState.SWEEP_STRIP;
    private final List<AutoFarmLogic.FloorWaypoint> unstuckWaypoints = new ArrayList<>();
    private int unstuckWpIdx = 0;
    private BlockPos unstuckBreakPos = null;
    private long unstuckStartMs = 0L;
    private int unstuckAttemptsInTask = 0;

    // CHANGED: Cross-Floor Seed Rescue state (prevents 100% of out-of-seeds stops on last floor!)
    private boolean seedRescueActive = false;
    private int seedRescueOriginFloorY = Integer.MIN_VALUE;
    private int seedRescueTargetSeeds = 0;
    private boolean seedRescueHarvestedDonor = false;
    // CHANGED: Tracks active seed-restock cycle after running out of seeds during PLANT -> FORBIDS selling harvested/vacuumed seeds!
    private boolean restockingSeedsForPlant = false;

    // CHANGED: AFK Guard CLEAN_AND_SECURE flag (harvesting strictly forbidden!) + click counter for anomaly guard
    private boolean afkGuardCleanMode = false;
    private int totalStripClicksCounter = 0;
    private final Map<Integer, Long> vacuumIgnoredEntities = new HashMap<>();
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

    // CHANGED: Expose AutoFarmStats & live floor/crop status for the Statistik tab
    public AutoFarmStats getStats() {
        return farmStats;
    }

    public CropKind getActiveCrop() {
        return activeCrop;
    }

    public int getLockedFloorBlockY() {
        return lockedFloorBlockY;
    }

    public int getCompletedFloorsCount() {
        return completedFloorsCount;
    }

    public void resetSessionStats() {
        farmStats.resetSession();
    }

    public void resetLifetimeStats() {
        farmStats.resetLifetime();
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
        boolean fullMoney = isFullMoneyMode(cfg);
        int clSec = fullMoney ? getEffectiveClearLagSec(System.currentTimeMillis()) : -1;
        String clTag = (clSec >= 0) ? (" CL:" + clSec + "s") : "";
        if (state == FarmState.WAIT_SELL_SETTLE) {
            return "Farm:Jual" + (fullMoney ? "$" : "") + clTag;
        }
        if (state == FarmState.VACUUM_LOOT) {
            if (clearLagPanicMode && clSec >= 0 && clSec <= CLEARLAG_EMERGENCY_SEC && vacuumTargetEntityId < 0) {
                return "Farm:TungguCLag " + clSec + "s";
            }
            return (clearLagPanicMode ? "Farm:PanicSedot" : "Farm:Sedot") + clTag;
        }
        // CHANGED: HUD indicators for dynamic multi-floor transitions
        if (state == FarmState.FLOOR_TRANSIT_TO_SHAFT) {
            return "Farm:Jalur Y=" + targetFloorBlockY;
        }
        if (state == FarmState.FLOOR_TRANSIT_VERTICAL) {
            String dirLbl = (targetFloorBlockY > lockedFloorBlockY) ? "Naik" : "Turun";
            return "Farm:" + dirLbl + " Y=" + targetFloorBlockY;
        }
        if (state == FarmState.FLOOR_TRANSIT_ENTER_FARM) {
            return "Farm:Masuk Y=" + targetFloorBlockY;
        }
        // CHANGED: Live HUD indicator for 24/7 Smart Auto-Loop, Unstuck, Seed Rescue & Guard Clean
        if (state == FarmState.WAITING_REGROW) {
            return "Farm:Loop#" + (loopCyclesCompleted + 1) + " " + lastRegrowPct + "%/" + cfg.presetAutoFarmLoopMinMaturePct + "%";
        }
        if (state == FarmState.UNSTUCK_RECOVER) {
            return "Farm:BypassStuck";
        }
        if (state == FarmState.GUARD_CLEAN_AND_SECURE || afkGuardCleanMode) {
            return "Farm:GuardClean";
        }
        if (state == FarmState.ENSURE_MOVE_MODE) {
            return "FLY".equals(cfg.presetAutoFarmMoveMode) ? "Farm:AktifkanFly" : "Farm:Mendarat";
        }
        if (state == FarmState.APPROACH_FARM_ENTRY) {
            return "Farm:MasukLadang";
        }
        if (state != FarmState.IDLE) {
            String p = (state == FarmState.MID_STRIP_RECOVER)
                    ? "Tambal"
                    : ((phase == Phase.PLANT)
                        ? (revisitSlowMode ? "UlangT" : (fullMoney ? "Tanam$" : "Tanam"))
                        : (revisitSlowMode ? "Ulang" : (fullMoney ? "Panen$" : "Panen")));
            int taskNum = (phase == Phase.PLANT) ? (completedPlantTasks + 1) : (completedHarvestTasks + 1);
            String axisInfo = "";
            if (activeTask != null || (currentStripIndex >= 0 && currentStripIndex < stripCenters.size())) {
                String ax = sweepAlongX ? "Z" : "X";
                axisInfo = String.format(" %s=%.1f", ax, getActiveStripShift());
            }
            // CHANGED: Display active floor counter badge (L1/L2/...) when Auto Multi-Floor is ON
            String flTag = cfg.presetAutoFarmMultiFloor ? (" L" + (completedFloorsCount + 1)) : "";
            return "Farm:" + p + flTag + " #" + taskNum + axisInfo + clTag;
        }
        String mode = switch (cfg.presetAutoFarmCycleMode) {
            case "PLANT" -> "Tanam";
            case "HARVEST" -> "Panen";
            case "FULL_MONEY" -> "FullMoney$";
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
        int hStep = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode) ? cfg.presetAutoFarmFullMoneyHarvestStep : cfg.presetAutoFarmHarvestStep;
        int pStep = cfg.presetAutoFarmPlantStep;
        int secWidth = computeOptimalSectorWidth(shortLen, longLen, hStep, pStep, usableSlots);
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
        // CHANGED: Automatically upsert Multi-Farm profile whenever both P1 & P2 exist
        String savedProfileName = "";
        if (cfg.hasAutoFarmArea()) {
            savedProfileName = upsertFarmProfileFromCurrentArea(mc, cfg);
        }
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
            String profTag = savedProfileName.isEmpty() ? "" : (" [" + savedProfileName + "]");
            String toast = "✔ " + ptName + profTag + " (" + pos.getX() + ", " + pos.getZ() + ") | "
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
        finalAuditRecoveryPasses = 0;
        finalAuditPlantPasses = 0;
        finalAuditVacuumPasses = 0;
        pendingFinalSellBeforeStop = false;
        finalSellSucceeded = false;
        floorGrid = null;
        activeTask = null;
        forcedNextTask = null;
        activeStartSweep = Double.NaN;
        activeEndSweep = Double.NaN;
        exhaustedHarvestRows.clear();
        completedHarvestRowsThisFloor.clear();
        exhaustedPlantRows.clear();
        completedHarvestTasks = 0;
        completedPlantTasks = 0;
        consecutivePlannerDispatches = 0;
        edgeCloseTicks = 0;
        edgeClicksFired = 0;
        wasPaused = false;
        pauseSavedSweep = Double.NaN;
        pauseSavedShift = Double.NaN;
        resetStripTelemetry();
        fullMoneyPickaxeSlot = -1;
        fullMoneyHoeSlot = -1;
        fullMoneyPickaxeName = "";
        fullMoneyHoeName = "";
        clearLagLastSec = -1;
        clearLagUpdatedMs = 0L;
        clearLagPanicMode = false;
        clearLagPlantOverrideUntilMs = 0L;
        vacuumFullFarm = false;
        vacuumTargetEntityId = -1;
        vacuumBestTargetDist = Double.POSITIVE_INFINITY;
        vacuumLastProgressMs = 0L;
        vacuumLastPickupMs = 0L;
        vacuumLastEntityCount = -1;
        lastSmartSellRowScanMs = 0L;
        lastVacuumRowScanMs = 0L;
        harvest1x1Sprinting = false;
        // CHANGED: Flush & save lifetime statistics on disconnect/stop
        lastStatsTickMs = 0L;
        vacuumLastTotalItems = -1;
        farmStats.save();
        resetMultiFloorSessionState();
        vacuumIgnoredEntities.clear();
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
        finalAuditRecoveryPasses = 0;
        finalAuditPlantPasses = 0;
        finalAuditVacuumPasses = 0;
        pendingFinalSellBeforeStop = false;
        finalSellSucceeded = false;
        floorGrid = null;
        activeTask = null;
        forcedNextTask = null;
        activeStartSweep = Double.NaN;
        activeEndSweep = Double.NaN;
        exhaustedHarvestRows.clear();
        completedHarvestRowsThisFloor.clear();
        exhaustedPlantRows.clear();
        completedHarvestTasks = 0;
        completedPlantTasks = 0;
        consecutivePlannerDispatches = 0;
        edgeCloseTicks = 0;
        edgeClicksFired = 0;
        wasPaused = false;
        pauseSavedSweep = Double.NaN;
        pauseSavedShift = Double.NaN;
        resetStripTelemetry();
        fullMoneyPickaxeSlot = -1;
        fullMoneyHoeSlot = -1;
        fullMoneyPickaxeName = "";
        fullMoneyHoeName = "";
        clearLagPanicMode = false;
        clearLagPlantOverrideUntilMs = 0L;
        vacuumFullFarm = false;
        vacuumTargetEntityId = -1;
        vacuumBestTargetDist = Double.POSITIVE_INFINITY;
        vacuumLastProgressMs = 0L;
        vacuumLastPickupMs = 0L;
        vacuumLastEntityCount = -1;
        lastSmartSellRowScanMs = 0L;
        lastVacuumRowScanMs = 0L;
        harvest1x1Sprinting = false;
        // CHANGED: Flush & save lifetime statistics on disconnect/stop
        lastStatsTickMs = 0L;
        vacuumLastTotalItems = -1;
        farmStats.save();
        resetMultiFloorSessionState();
        vacuumIgnoredEntities.clear();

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
                lastStatsTickMs = 0L;
                farmStats.save();
            }
            return;
        }

        // D. Jeda aman saat buka GUI atau Auto Eat: simpan titik sweep terakhir agar tidak meluncur melewati tanaman!
        if (mc.screen != null || pausedByEating) {
            // CHANGED: Pause active stats timer while eating or viewing a GUI screen
            this.lastStatsTickMs = 0L;
            if (!wasPaused) {
                wasPaused = true;
                if (state == FarmState.SWEEP_STRIP
                        || state == FarmState.START_EDGE_CLICK
                        || state == FarmState.END_EDGE_CLICK) {
                    double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                    // Mundurkan 1.0 blok berlawanan arah sapu agar tick awal jeda ikut tersapu ulang bersih
                    double pulledSw = curSw - (currentSweepDir * 1.0);
                    this.pauseSavedSweep = Math.max(sweepMin + 0.50, Math.min(sweepMax - 0.50, pulledSw));
                    this.pauseSavedShift = (activeTask != null || (!stripCenters.isEmpty() && currentStripIndex >= 0 && currentStripIndex < stripCenters.size()))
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
                    setTargetXZFromAxes(sweepAlongX ? savedX : savedZ, sweepAlongX ? savedZ : savedX);
                    notifyFarm(mc,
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

        // CHANGED: Track live active farming duration (excludes idle, calibration, eating pauses, and WAITING_REGROW)
        if (state == FarmState.WAITING_REGROW) {
            this.lastStatsTickMs = 0L;
        } else {
            if (this.lastStatsTickMs > 0L) {
                long dtStats = now - this.lastStatsTickMs;
                if (dtStats > 0L && dtStats <= 2000L) {
                    farmStats.addActiveElapsedMs(dtStats);
                }
            }
            this.lastStatsTickMs = now;
        }

        // Poll ClearLag scoreboard tiap 500ms & cek Panic Vacuum saat mode Full Money aktif
        if (isFullMoneyMode(cfg)) {
            pollClearLagScoreboard(mc, now);
            if (!checkFullMoneyDualToolDurability(mc, cfg)) {
                return;
            }
            if (checkAndTriggerClearLagPanic(mc, cfg, now)) {
                return;
            }
        } else {
            // Failsafe durability Hoe kritis (< 3%) untuk mode standar
            ItemStack held = mc.player.getMainHandItem();
            if (!held.isEmpty() && !held.has(DataComponents.UNBREAKABLE) && held.isDamageableItem() && held.getMaxDamage() > 0) {
                int rem = Math.max(0, held.getMaxDamage() - held.getDamageValue());
                double pct = (rem * 100.0) / held.getMaxDamage();
                if (pct <= 3.0 && !cfg.presetAutoRepairEnabled) {
                    stop(mc, "§c✦ Auto Farm berhenti: Durability Hoe kritis (<3%)!", true);
                    return;
                }
                // CHANGED: Emergency tool guard even when Auto Repair is ON (if /fix is on cooldown or failed!)
                if (cfg.presetAutoRepairEnabled && (pct <= 1.2 || rem <= 5)) {
                    trySendEmergencyRepair(mc, cfg, now);
                    if (pct <= 0.7 || rem <= 3) {
                        stop(mc, "§c✦ Auto Farm berhenti darurat: Durability Hoe kritis (" + rem + " sisa) & /fix gagal!", true);
                        return;
                    }
                }
            }
        }

        // CHANGED: Extra perimeter margin when approaching farm through outer door or transiting floors
        double marginOut = (state == FarmState.APPROACH_FARM_ENTRY || state == FarmState.ENSURE_MOVE_MODE)
                ? 26.0
                : (isInFloorTransitionState() ? (MULTI_FLOOR_SHAFT_MARGIN + 4.5) : 4.5);
        if (mc.player.getX() < cfg.getAutoFarmMinX() - marginOut
                || mc.player.getX() > cfg.getAutoFarmMaxX() + 1.0 + marginOut
                || mc.player.getZ() < cfg.getAutoFarmMinZ() - marginOut
                || mc.player.getZ() > cfg.getAutoFarmMaxZ() + 1.0 + marginOut) {
            stop(mc, "§c✦ Auto Farm berhenti: Karakter keluar dari area ladang!", true);
            return;
        }

        // CHANGED: Actively enforce FLY move mode mid-session if player touched ground unexpectedly!
        if (AutoFarmLogic.isMoveModeFly(cfg.presetAutoFarmMoveMode)
                && !mc.player.getAbilities().flying
                && state != FarmState.ENSURE_MOVE_MODE
                && state != FarmState.WAIT_SELL_SETTLE
                && state != FarmState.FINAL_SELL_COMPLETE
                && state != FarmState.CALIBRATING_MOTION
                && state != FarmState.TESTING_RADIUS) {
            enterEnsureMoveMode(mc, cfg, state, false, false, now);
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
            case VACUUM_LOOT -> tickVacuumLoot(mc, cfg, now);
            // CHANGED: Multi-floor transition states
            case FLOOR_TRANSIT_TO_SHAFT -> tickFloorTransitHorizontal(mc, cfg, now, false);
            case FLOOR_TRANSIT_VERTICAL -> tickFloorTransitVertical(mc, cfg, now);
            case FLOOR_TRANSIT_ENTER_FARM -> tickFloorTransitHorizontal(mc, cfg, now, true);
            case WAIT_SELL_SETTLE -> tickWaitSellSettle(mc, cfg, now);
            case FINAL_SELL_COMPLETE -> finishWithLayerAuditSummary(mc, cfg, now);
            // CHANGED: 24/7 Smart Auto-Loop, Anti-Stuck Obstacle Recovery & AFK Guard Clean-and-Secure
            case WAITING_REGROW -> tickWaitingRegrow(mc, cfg, now);
            case UNSTUCK_RECOVER -> tickUnstuckRecover(mc, cfg, now);
            case GUARD_CLEAN_AND_SECURE -> tickGuardCleanAndSecure(mc, cfg, now);
            // CHANGED: Move-mode enforcement (/fly + takeoff) & approach-through-door entry handlers
            case ENSURE_MOVE_MODE -> tickEnsureMoveMode(mc, cfg, now);
            case APPROACH_FARM_ENTRY -> tickApproachFarmEntry(mc, cfg, now);
            default -> {
            }
        }
    }

    // ==================== SESSION INITIALIZATION (WORLD-DRIVEN PLANNER) ====================
    private void startFarmSession(Minecraft mc, ModConfig cfg, long now) {
        // CHANGED: Clear stale AFK Guard HOLDING_IDLE banner if user manually restarted Auto Farm
        AfkGuardManager.getInstance().clearHoldingIdleOnManualStart(mc);
        // CHANGED: Auto-detect matching Multi-Farm profile from player's current dimension + (X, Z) before starting!
        autoDetectAndBindFarmProfile(mc, cfg);
        if (!cfg.hasAutoFarmArea()) {
            stop(mc, "§c✦ Area belum dikalibrasi! Aktifkan Setup Gold & Shift+Klik P1/P2.", false);
            return;
        }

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

        // CHANGED: Allow starting outside P1–P2 (up to 22 blocks away, e.g. outside entrance door) and auto-enter through doors!
        boolean outsideFarm = (px < minX - 2.0 || px > maxX + 2.0 || pz < minZ - 2.0 || pz > maxZ + 2.0);
        if (outsideFarm) {
            double clampX = Math.max(minX, Math.min(maxX, px));
            double clampZ = Math.max(minZ, Math.min(maxZ, pz));
            double distOutside = Math.hypot(px - clampX, pz - clampZ);
            if (distOutside > 22.0) {
                stop(mc, "§c✦ Terlalu jauh dari area kebun P1–P2 (" + String.format("%.0f", distOutside) + " blk)! Dekati ladang dulu.", false);
                return;
            }
            if (tryStartApproachFarmEntry(mc, cfg, rawMinX, rawMaxX, rawMinZ, rawMaxZ, now)) {
                return;
            }
            stop(mc, "§c✦ Tidak menemukan jalur masuk ke kebun P1–P2 (cek dinding/pintu besi)!", false);
            return;
        }

        // Kunci ketinggian Y lantai & petakan seluruh grid farmland vs air/slab/stair/trapdoor/obstacle
        this.lockedFloorY = findFloorSurfaceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ);
        this.lockedFloorBlockY = (int) Math.floor(this.lockedFloorY - 0.5);
        buildFloorObstacleMap(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);

        double ceilingY = findCeilingClearanceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);
        boolean fullMoney = isFullMoneyMode(cfg);
        // CHANGED: Keep minimum hover >= +0.34 above farmland so Shift/drift NEVER touches farmland or turns /fly off!
        double minSafeFlyY = this.lockedFloorY + 0.34;
        this.lockedMaxFlyY = Math.max(minSafeFlyY + 0.18, Math.min(this.lockedFloorY + 1.45, ceilingY - 1.92));

        // CHANGED: Move mode (FLY / SPRINT / WALK) is strictly enforced via ENSURE_MOVE_MODE below!

        double optimalOffset = fullMoney ? 0.40 : 0.48;
        double optimalFlyY = Math.max(minSafeFlyY, Math.min(this.lockedMaxFlyY, this.lockedFloorY + optimalOffset));
        if (mc.player.getAbilities().flying) {
            this.lockedFlyY = cfg.presetAutoFarmOptimalFlyHeight
                    ? optimalFlyY
                    : Math.max(minSafeFlyY, Math.min(this.lockedMaxFlyY, mc.player.getY()));
        } else {
            this.lockedFlyY = optimalFlyY;
        }
        this.wasJumpDown = mc.options.keyJump.isDown();
        this.lastJumpReleaseMs = 0L;
        this.flyLiftUntilMs = 0L;

        // Sumbu sapu utama = sisi terpanjang kotak (jumlah belokan paling sedikit)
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

        double pSweep = sweepAlongX ? px : pz;
        double pShift = sweepAlongX ? pz : px;
        this.sweepStartDir = (Math.abs(pSweep - sweepMin) <= Math.abs(pSweep - sweepMax)) ? 1 : -1;
        this.shiftDirection = (Math.abs(pShift - shiftMin) <= Math.abs(pShift - shiftMax)) ? 1 : -1;
        this.currentSweepDir = this.sweepStartDir;

        // Deteksi jenis tanaman mayoritas di area P1-P2 (atau manual override GUI)
        this.activeCrop = detectFloorCrop(mc, cfg, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);

        // Reset state khusus Full Money & auto-detect dual tool (Pickaxe Fortune VII + Hoe CE Planter sesuai crop)
        this.fullMoneyPickaxeSlot = -1;
        this.fullMoneyHoeSlot = -1;
        this.fullMoneyPickaxeName = "";
        this.fullMoneyHoeName = "";
        this.clearLagPanicMode = false;
        this.clearLagPlantOverrideUntilMs = 0L;
        this.vacuumFullFarm = false;
        this.vacuumTargetEntityId = -1;
        this.vacuumBestTargetDist = Double.POSITIVE_INFINITY;
        this.vacuumLastProgressMs = 0L;
        this.vacuumLastPickupMs = 0L;
        this.vacuumLastEntityCount = -1;
        this.vacuumLastTotalItems = -1;
        this.lastSmartSellRowScanMs = 0L;
        this.lastVacuumRowScanMs = 0L;
        this.harvest1x1Sprinting = false;
        // CHANGED: Initialize fresh multi-floor tracking & session statistics at brand-new session start
        farmStats.resetSession();
        this.lastStatsTickMs = now;
        this.taskStartMatureCount = 0;
        this.taskStartEmptyCount = 0;
        this.vacuumLastTotalItems = -1;
        resetMultiFloorSessionState();
        this.vacuumIgnoredEntities.clear();
        if (fullMoney) {
            pollClearLagScoreboard(mc, now);
            if (!resolveAndValidateFullMoneyTools(mc, true)) {
                return;
            }
        }

        // Reset seluruh state sesi
        this.sectors.clear();
        this.stripCenters.clear();
        this.currentSectorIndex = 0;
        this.currentStripIndex = 0;
        this.activeTask = null;
        this.forcedNextTask = null;
        this.activeStartSweep = Double.NaN;
        this.activeEndSweep = Double.NaN;
        this.exhaustedHarvestRows.clear();
        this.completedHarvestRowsThisFloor.clear();
        this.restockingSeedsForPlant = false;
        this.exhaustedPlantRows.clear();
        this.completedHarvestTasks = 0;
        this.completedPlantTasks = 0;
        this.consecutivePlannerDispatches = 0;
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
        this.finalAuditRecoveryPasses = 0;
        this.finalAuditPlantPasses = 0;
        this.finalAuditVacuumPasses = 0;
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
        this.lastMoveCheckX = px;
        this.lastMoveCheckZ = pz;
        this.lastMovedMs = now;
        this.moveStateStartMs = now;

        LayerAuditResult startAudit = auditFullLayer(mc);
        appendFarmLog(String.format(
                "=== SESSION START [WorldDriven+Rolling%dx%d] | mode=%s crop=%s P1=(%d,%d) P2=(%d,%d) stepH=%d stepP=%d flyY=%.2f(%s) | Map(farm=%d waterObs=%d) | Layer(farmland=%d mature=%d young=%d empty=%d seeds=%d unloaded=%d) ===",
                getEffectivePlantStep(cfg), getEffectivePlantStep(cfg),
                cfg.presetAutoFarmCycleMode, activeCrop.displayName,
                cfg.presetAutoFarmP1X, cfg.presetAutoFarmP1Z,
                cfg.presetAutoFarmP2X, cfg.presetAutoFarmP2Z,
                getEffectiveHarvestStep(cfg), getEffectivePlantStep(cfg),
                this.lockedFlyY, cfg.presetAutoFarmOptimalFlyHeight ? "OPT" : "MAN",
                mappedFarmlandCount, mappedObstacleCount,
                startAudit.totalFarmland(), startAudit.matureCrops(), startAudit.youngCrops(),
                startAudit.emptyFarmland(), startAudit.seedsInInventory(), startAudit.unloadedBlocks()
        ), true);

        // CHANGED: Enforce chosen Move Mode (FLY -> auto /fly + liftoff; SPRINT/WALK -> land cleanly) BEFORE starting work!
        boolean needFlyEngage = AutoFarmLogic.isMoveModeFly(cfg.presetAutoFarmMoveMode) && !mc.player.getAbilities().flying;
        boolean needLand = AutoFarmLogic.isMoveModeGroundOnly(cfg.presetAutoFarmMoveMode) && mc.player.getAbilities().flying;
        if (needFlyEngage || needLand) {
            enterEnsureMoveMode(mc, cfg, FarmState.IDLE, true, true, now);
            return;
        }

        // Langsung minta World-Driven Planner memilih pekerjaan terdekat yang paling optimal dari kondisi layer!
        dispatchNextWorkTask(mc, cfg, now, true);
    }

    // ==================== WORLD-DRIVEN PLANNER + ROLLING PLANTER ====================
    private List<RowProfile> scanAllRowProfiles(Minecraft mc) {
        List<RowProfile> profiles = new ArrayList<>();
        if (mc == null || mc.level == null) {
            return profiles;
        }
        int shMinBlk = (int) Math.floor(shiftMin);
        int shMaxBlk = (int) Math.ceil(shiftMax) - 1;
        int swMinBlk = (int) Math.floor(sweepMin);
        int swMaxBlk = (int) Math.ceil(sweepMax) - 1;
        int floorY = this.lockedFloorBlockY;
        int cropY = floorY + 1;
        // CHANGED: Read UI Matang% once per scan so every RowProfile enforces it consistently
        int floorMinMaturePct = ModConfig.get().presetAutoFarmLoopMinMaturePct;

        // CHANGED: Reuse MutableBlockPos to avoid thousands of BlockPos allocations per full-farm scan
        BlockPos.MutableBlockPos fp = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos cp = new BlockPos.MutableBlockPos();
        for (int rowBlk = shMinBlk; rowBlk <= shMaxBlk; rowBlk++) {
            int farm = 0;
            int mature = 0;
            int young = 0;
            int empty = 0;
            int unloaded = 0;
            double minMat = Double.POSITIVE_INFINITY;
            double maxMat = Double.NEGATIVE_INFINITY;
            double minEmp = Double.POSITIVE_INFINITY;
            double maxEmp = Double.NEGATIVE_INFINITY;

            for (int s = swMinBlk; s <= swMaxBlk; s++) {
                int bx = sweepAlongX ? s : rowBlk;
                int bz = sweepAlongX ? rowBlk : s;
                fp.set(bx, floorY, bz);
                if (!mc.level.hasChunkAt(fp)) {
                    unloaded++;
                    continue;
                }
                cp.set(bx, cropY, bz);
                BlockState cst = mc.level.getBlockState(cp);
                boolean liveCropHere = isCropState(cst);
                if (!liveCropHere && isObstacleTile(mc, bx, bz)) {
                    continue;
                }
                BlockState fst = mc.level.getBlockState(fp);
                if (!liveCropHere && !fst.is(Blocks.FARMLAND) && !fst.is(Blocks.SOUL_SAND)) {
                    continue;
                }
                farm++;
                double swC = s + 0.5;
                if (isCropState(cst)) {
                    if (isMatureCropState(cst)) {
                        mature++;
                        if (swC < minMat) minMat = swC;
                        if (swC > maxMat) maxMat = swC;
                    } else {
                        young++;
                    }
                } else if (cst.isAir()) {
                    empty++;
                    if (swC < minEmp) minEmp = swC;
                    if (swC > maxEmp) maxEmp = swC;
                }
            }

            profiles.add(new RowProfile(
                    rowBlk, farm, mature, young, empty, unloaded,
                    mature > 0 ? minMat : Double.NaN,
                    mature > 0 ? maxMat : Double.NaN,
                    empty > 0 ? minEmp : Double.NaN,
                    empty > 0 ? maxEmp : Double.NaN,
                    floorMinMaturePct
            ));
        }
        return profiles;
    }

    /**
     * Mengelompokkan baris-baris matang (atau UNKNOWN) yang berdekatan menjadi unit kerja HARVEST selebar stepH,
     * masing-masing dengan Segment Clamping (hanya menyapu segmen yang masih punya tanaman matang!).
     */
    private List<WorkTask> buildHarvestWorkTasks(List<RowProfile> profiles, int stepH, boolean preferHighToLow) {
        return buildHarvestWorkTasks(profiles, stepH, preferHighToLow, false);
    }

    // CHANGED: Added includePartialMature overload using AutoFarmLogic so final audit recovery never drops 4..11 mature rows
    private List<WorkTask> buildHarvestWorkTasks(
            List<RowProfile> profiles,
            int stepH,
            boolean preferHighToLow,
            boolean includePartialMature
    ) {
        List<WorkTask> tasks = new ArrayList<>();
        int n = profiles.size();
        if (n == 0) return tasks;

        boolean[] eligible = new boolean[n];
        for (int i = 0; i < n; i++) {
            RowProfile p = profiles.get(i);
            eligible[i] = AutoFarmLogic.isRowEligibleForHarvest(
                    p.isHarvestReady(), p.matureCount(), p.matureRatio(), p.isUnknownMaturity(), includePartialMature)
                    && !isRowHarvestLocked(p.rowBlk());
        }

        int rad = Math.max(0, stepH / 2);
        int i = 0;
        while (i < n) {
            if (!eligible[i]) {
                i++;
                continue;
            }
            int a = i;
            while (i < n && eligible[i]) {
                i++;
            }
            int b = i - 1;
            int runWidth = b - a + 1;

            List<int[]> chunks = new ArrayList<>();
            if (runWidth <= stepH) {
                int mid = (a + b) / 2;
                chunks.add(new int[]{a, b, mid});
            } else if (preferHighToLow) {
                int hi = b;
                while (hi - stepH + 1 > a) {
                    int lo = hi - stepH + 1;
                    chunks.add(new int[]{lo, hi, hi - rad});
                    hi = lo - 1;
                }
                int mid = (a + hi) / 2;
                if (runWidth >= stepH) {
                    mid = Math.max(a + rad, Math.min(b - rad, mid));
                }
                chunks.add(new int[]{a, hi, mid});
            } else {
                int lo = a;
                while (lo + stepH - 1 < b) {
                    int hi = lo + stepH - 1;
                    chunks.add(new int[]{lo, hi, lo + rad});
                    lo = hi + 1;
                }
                int mid = (lo + b) / 2;
                if (runWidth >= stepH) {
                    mid = Math.max(a + rad, Math.min(b - rad, mid));
                }
                chunks.add(new int[]{lo, b, mid});
            }

            for (int[] ch : chunks) {
                int lo = ch[0];
                int hi = ch[1];
                int mid = ch[2];
                int rowLowBlk = profiles.get(lo).rowBlk();
                int rowHighBlk = profiles.get(hi).rowBlk();
                double plannedShift = profiles.get(mid).rowBlk() + 0.5;

                boolean anyReady = false;
                boolean anyUnloaded = false;
                int estMature = 0;
                double minSw = Double.POSITIVE_INFINITY;
                double maxSw = Double.NEGATIVE_INFINITY;

                for (int k = lo; k <= hi; k++) {
                    RowProfile rp = profiles.get(k);
                    if (rp.isHarvestReady()) anyReady = true;
                    if (rp.unloadedSpots() > 0) anyUnloaded = true;
                    estMature += rp.matureCount();
                    if (!Double.isNaN(rp.minMatureSweep())) {
                        if (rp.minMatureSweep() < minSw) minSw = rp.minMatureSweep();
                        if (rp.maxMatureSweep() > maxSw) maxSw = rp.maxMatureSweep();
                    }
                }

                double segLow;
                double segHigh;
                if (anyUnloaded || Double.isInfinite(minSw)) {
                    segLow = sweepMin + 0.50;
                    segHigh = sweepMax - 0.50;
                } else {
                    segLow = Math.max(sweepMin + 0.50, minSw - 1.5);
                    segHigh = Math.min(sweepMax - 0.50, maxSw + 1.5);
                }

                tasks.add(new WorkTask(
                        Phase.HARVEST, rowLowBlk, rowHighBlk, plannedShift,
                        segLow, segHigh, estMature, !anyReady && anyUnloaded, (hi - lo + 1) == stepH
                ));
            }
        }
        return tasks;
    }

    /**
     * Rolling Planter kelipatan eksak stepP (5x5):
     * - Saat fullBandsOnly=true: HANYA mengeluarkan pita penuh selebar tepat stepP (5 baris), dipaketkan dari tepi luar
     *   (menjauh dari garis batas tanaman matang), sehingga sisa <5 baris dibiarkan menumpuk dan bergabung mulus menjadi 5 baris berikutnya!
     * - Saat fullBandsOnly=false: menutup SEMUA farmland kosong yang tersisa (untuk akhir lantai / mode PLANT saja / darurat).
     */
    private List<WorkTask> buildPlantWorkTasks(
            List<RowProfile> profiles,
            int stepP,
            boolean fullBandsOnly,
            boolean preferHighToLow,
            boolean plantOnlyMode
    ) {
        List<WorkTask> tasks = new ArrayList<>();
        int n = profiles.size();
        if (n == 0) return tasks;

        boolean[] harvReady = new boolean[n];
        boolean[] plantable = new boolean[n];
        for (int i = 0; i < n; i++) {
            RowProfile p = profiles.get(i);
            harvReady[i] = !plantOnlyMode && p.isHarvestReady() && !isRowHarvestLocked(p.rowBlk());
            plantable[i] = p.emptyCount() > 0 && !harvReady[i] && !exhaustedPlantRows.contains(p.rowBlk());
        }

        int rad = Math.max(0, stepP / 2);
        int i = 0;
        while (i < n) {
            if (!plantable[i]) {
                i++;
                continue;
            }
            int a = i;
            while (i < n && plantable[i]) {
                i++;
            }
            int b = i - 1;
            int w = b - a + 1;

            List<int[]> chunks = new ArrayList<>();
            if (fullBandsOnly) {
                if (w < stepP) {
                    continue;
                }
                // Tentukan tepi luar (yang TIDAK menempel dengan garis tanaman matang yg belum dipanen!)
                boolean harvBelow = (a - 1 >= 0 && harvReady[a - 1]);
                boolean harvAbove = (b + 1 < n && harvReady[b + 1]);
                boolean fromHigh = (harvBelow && !harvAbove)
                        ? true
                        : ((harvAbove && !harvBelow) ? false : preferHighToLow);

                int fullCount = w / stepP;
                if (fromHigh) {
                    int hi = b;
                    for (int k = 0; k < fullCount; k++) {
                        int lo = hi - stepP + 1;
                        chunks.add(new int[]{lo, hi, hi - rad});
                        hi = lo - 1;
                    }
                } else {
                    int lo = a;
                    for (int k = 0; k < fullCount; k++) {
                        int hi = lo + stepP - 1;
                        chunks.add(new int[]{lo, hi, lo + rad});
                        lo = hi + 1;
                    }
                }
            } else {
                // CHANGED: Keep partial/edge planting bands centered inside [a..b] so edge rows (e.g. Z=788) are never shifted over planted rows!
                if (w <= stepP) {
                    int mid = AutoFarmLogic.computePartialPlantBandMidIndex(a, b);
                    chunks.add(new int[]{a, b, mid});
                } else if (preferHighToLow) {
                    int hi = b;
                    while (hi - stepP + 1 > a) {
                        int lo = hi - stepP + 1;
                        chunks.add(new int[]{lo, hi, hi - rad});
                        hi = lo - 1;
                    }
                    int mid = AutoFarmLogic.computePartialPlantBandMidIndex(a, hi);
                    chunks.add(new int[]{a, hi, mid});
                } else {
                    int lo = a;
                    while (lo + stepP - 1 < b) {
                        int hi = lo + stepP - 1;
                        chunks.add(new int[]{lo, hi, lo + rad});
                        lo = hi + 1;
                    }
                    int mid = AutoFarmLogic.computePartialPlantBandMidIndex(lo, b);
                    chunks.add(new int[]{lo, b, mid});
                }
            }

            for (int[] ch : chunks) {
                int lo = ch[0];
                int hi = ch[1];
                int mid = ch[2];
                int rowLowBlk = profiles.get(lo).rowBlk();
                int rowHighBlk = profiles.get(hi).rowBlk();
                double plannedShift = profiles.get(mid).rowBlk() + 0.5;

                boolean anyUnloaded = false;
                int estEmpty = 0;
                double minSw = Double.POSITIVE_INFINITY;
                double maxSw = Double.NEGATIVE_INFINITY;

                for (int k = lo; k <= hi; k++) {
                    RowProfile rp = profiles.get(k);
                    if (rp.unloadedSpots() > 0) anyUnloaded = true;
                    estEmpty += rp.emptyCount();
                    if (!Double.isNaN(rp.minEmptySweep())) {
                        if (rp.minEmptySweep() < minSw) minSw = rp.minEmptySweep();
                        if (rp.maxEmptySweep() > maxSw) maxSw = rp.maxEmptySweep();
                    }
                }
                if (estEmpty <= 0 && !anyUnloaded) {
                    continue;
                }

                double segLow;
                double segHigh;
                if (anyUnloaded || Double.isInfinite(minSw)) {
                    segLow = sweepMin + 0.50;
                    segHigh = sweepMax - 0.50;
                } else {
                    segLow = Math.max(sweepMin + 0.50, minSw - 1.5);
                    segHigh = Math.min(sweepMax - 0.50, maxSw + 1.5);
                }

                tasks.add(new WorkTask(
                        Phase.PLANT, rowLowBlk, rowHighBlk, plannedShift,
                        segLow, segHigh, estEmpty, false, (hi - lo + 1) == stepP
                ));
            }
        }
        return tasks;
    }

    private WorkTask pickNearestTask(List<WorkTask> tasks, double curSweep, double curShift) {
        WorkTask best = tasks.get(0);
        double bestDist = best.nearestEndpointDist(curSweep, curShift);
        for (int i = 1; i < tasks.size(); i++) {
            WorkTask t = tasks.get(i);
            double d = t.nearestEndpointDist(curSweep, curShift);
            if (d < bestDist) {
                bestDist = d;
                best = t;
            }
        }
        return best;
    }

    // CHANGED: Strict sequential edge-first task selector (Row 1 -> Row 2 -> ...) delegating to pure AutoFarmLogic
    private WorkTask pickEdgeFirstTask(List<WorkTask> tasks, boolean preferHighToLow, double curSweep, double curShift) {
        int n = tasks.size();
        if (n == 1) {
            return tasks.get(0);
        }
        int[] lows = new int[n];
        int[] highs = new int[n];
        double[] dists = new double[n];
        for (int i = 0; i < n; i++) {
            WorkTask t = tasks.get(i);
            lows[i] = t.rowLowBlk();
            highs[i] = t.rowHighBlk();
            dists[i] = t.nearestEndpointDist(curSweep, curShift);
        }
        int idx = AutoFarmLogic.pickEdgeFirstTaskIndex(lows, highs, dists, preferHighToLow);
        return tasks.get(Math.max(0, idx));
    }

    private WorkTask pickOutermostPlantTask(List<WorkTask> tasks, boolean preferHighToLow) {
        WorkTask best = tasks.get(0);
        for (int i = 1; i < tasks.size(); i++) {
            WorkTask t = tasks.get(i);
            if (preferHighToLow ? (t.plannedShift() > best.plannedShift()) : (t.plannedShift() < best.plannedShift())) {
                best = t;
            }
        }
        return best;
    }

    /**
     * Otak Utama World-Driven Planner:
     * Memindai kondisi seluruh layer -> memilih kerja optimal berikutnya (Rolling Plant 5x5 / Harvest 3x3 terdekat / Pre-Sell)
     * -> meluncurkannya dengan Forward Sprint-Fly dan Segment Clamping, atau menyelesaikan sesi bila seluruh layer tuntas!
     */
    private void dispatchNextWorkTask(Minecraft mc, ModConfig cfg, long now, boolean isInitialStart) {
        int maxDispatches = isFullMoneyMode(cfg) ? 2500 : 500;
        if (++consecutivePlannerDispatches > maxDispatches) {
            appendFarmLog("[PLANNER_FAILSAFE] Batas maksimum " + maxDispatches + " tugas dalam 1 sesi tercapai.", false);
            finishWithLayerAuditSummary(mc, cfg, now);
            return;
        }

        List<RowProfile> profiles = scanAllRowProfiles(mc);
        boolean preferHighToLow = (this.shiftDirection < 0);
        boolean fullMoney = isFullMoneyMode(cfg);
        boolean harvestOnly = "HARVEST".equals(cfg.presetAutoFarmCycleMode);
        boolean plantOnly = "PLANT".equals(cfg.presetAutoFarmCycleMode);
        int effHarvestStep = getEffectiveHarvestStep(cfg);
        int effPlantStep = getEffectivePlantStep(cfg);

        List<WorkTask> hTasks = plantOnly
                ? new ArrayList<>()
                : buildHarvestWorkTasks(profiles, effHarvestStep, preferHighToLow);
        List<WorkTask> fullPTasks = harvestOnly
                ? new ArrayList<>()
                : buildPlantWorkTasks(profiles, effPlantStep, true, preferHighToLow, plantOnly);
        List<WorkTask> allPTasks = harvestOnly
                ? new ArrayList<>()
                : buildPlantWorkTasks(profiles, effPlantStep, false, preferHighToLow, plantOnly);

        int totalMatureReady = 0;
        int totalEmpty = 0;
        int youngRows = 0;
        int totalFarmlandAll = 0;
        int totalMatureAll = 0;
        int totalEmptyAll = 0;
        double maxRowMatRatio = 0.0;
        for (RowProfile rp : profiles) {
            totalFarmlandAll += rp.farmSpots();
            totalMatureAll += rp.matureCount();
            totalEmptyAll += rp.emptyCount();
            if (rp.matureRatio() > maxRowMatRatio) {
                maxRowMatRatio = rp.matureRatio();
            }
            if (rp.isHarvestReady() && !isRowHarvestLocked(rp.rowBlk())) {
                totalMatureReady += rp.matureCount();
            } else if (rp.youngCount() > 0 && rp.emptyCount() == 0) {
                youngRows++;
            }
            if (!exhaustedPlantRows.contains(rp.rowBlk())) {
                totalEmpty += rp.emptyCount();
            }
        }

        // CHANGED: Honor UI Matang% on initial start — don't harvest immature floor (< Matang%) with no strong mature rows!
        if (isInitialStart && !plantOnly && forcedNextTask == null
                && AutoFarmLogic.shouldWaitRegrowOnFloorStart(
                        cfg.presetAutoFarmCycleMode, cfg.presetAutoFarmAutoLoop,
                        totalFarmlandAll, totalMatureAll, totalEmptyAll, maxRowMatRatio,
                        cfg.presetAutoFarmLoopMinMaturePct)) {
            if (cfg.presetAutoFarmMultiFloor && tryStartMultiFloorTransition(mc, cfg, now, true)) {
                return;
            }
            int curPct = AutoFarmLogic.computeMaturityPercent(totalMatureAll, totalFarmlandAll);
            appendFarmLog("[FLOOR_MATURITY_WAIT] Lantai Y=" + this.lockedFloorBlockY
                    + " baru matang " + curPct + "% (< " + cfg.presetAutoFarmLoopMinMaturePct + "%) -> tunggu regrow!", false);
            enterWaitingRegrowOrStop(mc, cfg, now,
                    "§e✦ Lantai ini baru matang " + curPct + "% (< " + cfg.presetAutoFarmLoopMinMaturePct + "%)!");
            return;
        }

        Inventory inv = mc.player.getInventory();
        int seedsInAllSlots = countItemAllSlots(inv, activeCrop.seedItem);
        int usableSlots = Math.max(6, countUsableCropSlots(inv, activeCrop));
        int emptySlots = countEmptySlots(inv);
        int maxCap = usableSlots * 64;
        int effSafeSlots = Math.min(cfg.presetAutoFarmSafeEmptySlots, Math.max(2, usableSlots / 3));
        double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        double curShift = sweepAlongX ? mc.player.getZ() : mc.player.getX();

        WorkTask chosen = null;

        if (forcedNextTask != null) {
            chosen = forcedNextTask;
            forcedNextTask = null;
        } else if (this.restockingSeedsForPlant && !harvestOnly && !allPTasks.isEmpty() && seedsInAllSlots > 0) {
            // CHANGED: Seed restock succeeded -> IMMEDIATELY prioritize PLANT before selling anything!
            chosen = pickEdgeFirstTask(allPTasks, preferHighToLow, curSweep, curShift);
            this.restockingSeedsForPlant = false;
            appendFarmLog("[AUTO_RESTOCK_DONE] Bibit terisi (" + seedsInAllSlots
                    + ") -> langsung prioritas TANAM rows[" + chosen.rowLowBlk() + ".." + chosen.rowHighBlk() + "]!", false);
            notifyFarm(mc, "§a✦ Bibit terisi (" + seedsInAllSlots + ") — langsung lanjut tanam dulu!", 0xFF55FF88, 3500L);
        } else if (plantOnly) {
            if (allPTasks.isEmpty()) {
                // CHANGED: If Auto Multi-Floor is ON and starting floor is already planted, jump to next workable floor!
                if (isInitialStart && cfg.presetAutoFarmMultiFloor && tryStartMultiFloorTransition(mc, cfg, now, true)) {
                    return;
                }
                if (isInitialStart) {
                    enterWaitingRegrowOrStop(mc, cfg, now, "§a✔ Seluruh lantai ini sudah tertanam penuh!");
                } else {
                    finishWithLayerAuditSummary(mc, cfg, now);
                }
                return;
            }
            if (seedsInAllSlots <= 0) {
                stop(mc, "§e✦ Auto Farm berhenti: Bibit " + activeCrop.displayName + " habis!", true);
                return;
            }
            // CHANGED: Start strictly from Row 1 edge sequentially (skips already-planted rows)
            chosen = pickEdgeFirstTask(allPTasks, preferHighToLow, curSweep, curShift);
        } else if (harvestOnly) {
            if (hTasks.isEmpty()) {
                // CHANGED: If Auto Multi-Floor is ON and starting floor has no mature crops, jump to next workable floor!
                if (isInitialStart && cfg.presetAutoFarmMultiFloor && tryStartMultiFloorTransition(mc, cfg, now, true)) {
                    return;
                }
                if (isInitialStart) {
                    enterWaitingRegrowOrStop(mc, cfg, now, "§e✦ Lantai ini sudah dipanen / masih bibit muda — tidak ada strip siap panen!");
                } else {
                    finishWithLayerAuditSummary(mc, cfg, now);
                }
                return;
            }
            // CHANGED: Start strictly from Row 1 edge sequentially (skips already-harvested/young rows)
            chosen = pickEdgeFirstTask(hTasks, preferHighToLow, curSweep, curShift);
        } else {
            // Mode FULL_MONEY: Rolling Sector 3 baris (Pickaxe 1x1 -> Hoe 3x3 + Vacuum) + Radar ClearLag Live
            if (fullMoney) {
                int clSec = getEffectiveClearLagSec(now);
                LootScan fieldLoot = scanFarmLootItems(mc, true, 0, 0);

                // 1. ClearLag Darurat (<= 22s): sedot SEMUA loot dulu (jika slot cukup atau aman jual darurat), jika tas 0 slot & butuh tanam -> TANAM dulu dengan override!
                if (clSec >= 0 && clSec <= CLEARLAG_EMERGENCY_SEC) {
                    int offhandCl = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
                    boolean safeSellCl = AutoFarmLogic.isSafeToSellActiveSeed(
                            totalMatureReady, totalEmpty, offhandCl, getConservativeYieldPerBlock(mc));
                    boolean canEmergencySell = AutoFarmLogic.shouldEmergencySellInClearLagVacuum(
                            true, this.restockingSeedsForPlant, activeCrop.separateSeed,
                            emptySlots, totalEmpty, fieldLoot.seedItems(), offhandCl, safeSellCl);
                    if (fieldLoot.entityCount() > 0 && (emptySlots > 0 || canEmergencySell)) {
                        enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, true);
                        return;
                    }
                    if (!allPTasks.isEmpty() && seedsInAllSlots > 0) {
                        chosen = pickNearestTask(allPTasks, curSweep, curShift);
                        if (fieldLoot.entityCount() > 0 && emptySlots <= 0) {
                            this.clearLagPlantOverrideUntilMs = now + 5000L;
                        }
                    } else if (!hTasks.isEmpty()) {
                        // Tidak ada yang perlu ditanam -> manfaatkan waktu tunggu untuk jual proaktif jika tas sudah cukup terisi
                        if (emptySlots <= Math.max(effSafeSlots + 2, usableSlots / 2)) {
                            String clSell = pickSafePreSellCommand(mc, cfg, totalMatureReady, totalEmpty, false, false, !allPTasks.isEmpty());
                            if (clSell != null) {
                                appendFarmLog("[CLEARLAG_PROACTIVE_SELL] Sisa " + clSec + "s & lantai bersih -> /" + clSell, false);
                                this.clearLagPanicMode = true;
                                this.vacuumFullFarm = true;
                                queueSmartSell(mc, clSell, emptySlots, now, FarmState.VACUUM_LOOT, true);
                                return;
                            }
                        }
                        enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, true);
                        return;
                    }
                }

                // 2. ClearLag Waspada (23..38s): bila tas 0 slot & ada baris kosong -> tanam dulu agar slot lega; selain itu sedot loot!
                if (chosen == null && clSec > CLEARLAG_EMERGENCY_SEC && clSec <= CLEARLAG_CAUTION_SEC) {
                    if (fieldLoot.entityCount() > 0 && (emptySlots > 0 || allPTasks.isEmpty() || activeCrop.separateSeed)) {
                        enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                        return;
                    }
                    if (!allPTasks.isEmpty() && seedsInAllSlots > 0) {
                        chosen = pickNearestTask(allPTasks, curSweep, curShift);
                    } else if (!hTasks.isEmpty() && AutoFarmLogic.shouldHoldNewHarvestBeforeClearLag(clSec, CLEARLAG_EMERGENCY_SEC, 5)) {
                        // CHANGED: Do not start a new harvest strip at 23..27s right before 22s panic; proactively sell or wait cleanly
                        if (emptySlots <= Math.max(effSafeSlots + 2, usableSlots / 2)) {
                            String clSell = pickSafePreSellCommand(mc, cfg, totalMatureReady, totalEmpty, false, false, !allPTasks.isEmpty());
                            if (clSell != null) {
                                appendFarmLog("[CLEARLAG_PRE_HOLD_SELL] Sisa " + clSec + "s -> jual proaktif /" + clSell, false);
                                this.clearLagPanicMode = true;
                                this.vacuumFullFarm = true;
                                queueSmartSell(mc, clSell, emptySlots, now, FarmState.VACUUM_LOOT, true);
                                return;
                            }
                        }
                        enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, true);
                        return;
                    }
                }

                // 3. Alur normal Rolling Sector 3 baris
                if (chosen == null) {
                    if (hTasks.isEmpty()) {
                        if (allPTasks.isEmpty()) {
                            if (fieldLoot.entityCount() > 0) {
                                enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                                return;
                            }
                            // CHANGED: Auto Multi-Floor jump on already-complete starting floor (FULL_MONEY)
                            if (isInitialStart && cfg.presetAutoFarmMultiFloor && tryStartMultiFloorTransition(mc, cfg, now, true)) {
                                return;
                            }
                            if (isInitialStart && cfg.presetAutoFarmAutoLoop) {
                                this.visitedFloorYs.add(this.lockedFloorBlockY);
                                this.lastRegrowCheckMs = now;
                                this.lastRegrowPct = 0;
                                this.state = FarmState.WAITING_REGROW;
                                notifyFarm(mc, "§b✦ Auto-Loop ON: Lahan masih muda — menunggu matang ("
                                        + cfg.presetAutoFarmLoopMinMaturePct + "%)...", 0xFF66EEFF, 4500L);
                            } else if (isInitialStart) {
                                stop(mc, "§e✦ Lantai ini sudah dipanen & tertanam — tidak ada yang perlu dikerjakan!", true);
                            } else {
                                finishWithLayerAuditSummary(mc, cfg, now);
                            }
                            return;
                        }
                        if (seedsInAllSlots <= 0) {
                            if (fieldLoot.seedItems() > 0) {
                                enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                                return;
                            }
                            if (isInitialStart) {
                                stop(mc, "§e✦ Tanaman masih muda & bibit " + activeCrop.displayName + " di tas kosong!", true);
                            } else {
                                finishWithLayerAuditSummary(mc, cfg, now);
                            }
                            return;
                        }
                        // CHANGED: Sequential edge-first planting when finishing floor
                        chosen = pickEdgeFirstTask(allPTasks, preferHighToLow, curSweep, curShift);
                    } else {
                        // Rolling Plant pita penuh begitu siap, jika belum -> panen urut dari baris paling tepi (Row 1 -> Row 2 -> ...)
                        if (!fullPTasks.isEmpty()) {
                            WorkTask outerBand = pickOutermostPlantTask(fullPTasks, preferHighToLow);
                            int minSeedNeed = Math.min(64, Math.max(16, outerBand.estimatedBlocks() / 3));
                            if (seedsInAllSlots < minSeedNeed && fieldLoot.seedItems() > 0) {
                                enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                                return;
                            }
                            if (seedsInAllSlots > 0) {
                                chosen = outerBand;
                            }
                        }
                        if (chosen == null) {
                            // CHANGED: Always pick outermost unharvested row first (Row 1 -> Row 2 -> ...) regardless of player start row
                            chosen = pickEdgeFirstTask(hTasks, preferHighToLow, curSweep, curShift);
                        }
                    }
                }
            } else {
                // Mode FULL standar: Rolling Planter 5x5 + Nearest Harvest 3x3 (tidak diubah!)
                if (hTasks.isEmpty()) {
                    if (allPTasks.isEmpty()) {
                        // CHANGED: Auto Multi-Floor jump on already-complete starting floor (FULL)
                        if (isInitialStart && cfg.presetAutoFarmMultiFloor && tryStartMultiFloorTransition(mc, cfg, now, true)) {
                            return;
                        }
                        if (isInitialStart) {
                            enterWaitingRegrowOrStop(mc, cfg, now, "§e✦ Lantai ini sudah dipanen & tertanam — tidak ada yang perlu dikerjakan!");
                        } else {
                            finishWithLayerAuditSummary(mc, cfg, now);
                        }
                        return;
                    }
                    if (seedsInAllSlots <= 0) {
                        if (isInitialStart) {
                            stop(mc, "§e✦ Tanaman masih muda & bibit " + activeCrop.displayName + " di tas kosong!", true);
                        } else {
                            finishWithLayerAuditSummary(mc, cfg, now);
                        }
                        return;
                    }
                    // CHANGED: Sequential edge-first planting when finishing floor
                    chosen = pickEdgeFirstTask(allPTasks, preferHighToLow, curSweep, curShift);
                } else {
                    if (!fullPTasks.isEmpty()) {
                        WorkTask outerBand = pickOutermostPlantTask(fullPTasks, preferHighToLow);
                        if (seedsInAllSlots >= outerBand.estimatedBlocks()
                                || (seedsInAllSlots >= Math.max(128, (int) (maxCap * 0.52)) && emptySlots <= 3)) {
                            chosen = outerBand;
                        }
                    }
                    if (chosen == null) {
                        // CHANGED: Sequential edge-first harvesting (starts at outermost band, e.g., [0..2] centered on row 2 for 3x3)
                        chosen = pickEdgeFirstTask(hTasks, preferHighToLow, curSweep, curShift);
                    }
                }
            }
        }

        // CHANGED: NEVER pre-sell active seed-crops when launching PLANT or while restocking seeds!
        boolean queuedPreSell = false;
        boolean hasPlantableNow = !allPTasks.isEmpty();
        boolean nextIsPlant = (chosen.phase() == Phase.PLANT);
        if (!this.restockingSeedsForPlant && (!nextIsPlant || activeCrop.separateSeed)) {
            int dynamicExtra = 0;
            if (fullMoney) {
                LootScan preLoot = scanFarmLootItems(mc, true, 0, 0);
                dynamicExtra = Math.min(10, preLoot.estimatedStacks());
            }
            // CHANGED: Only pre-sell when bag is genuinely >= 67% full (<= ~10 empty slots), cutting pointless half-empty sells!
            int preSellThreshold = isInitialStart
                    ? Math.max(effSafeSlots, Math.min(8, effSafeSlots + dynamicExtra / 3))
                    : Math.max(effSafeSlots + 1, Math.min(10, (usableSlots / 3) + Math.min(3, dynamicExtra / 3)));
            if (emptySlots <= preSellThreshold) {
                String preSellCmd = pickSafePreSellCommand(mc, cfg, totalMatureReady, totalEmpty, harvestOnly, nextIsPlant, hasPlantableNow);
                if (preSellCmd != null) {
                    launchWorkTask(mc, cfg, chosen, now, isInitialStart, false);
                    if (this.state == FarmState.IDLE) {
                        return;
                    }
                    appendFarmLog("[PRE_SELL] emptySlots=" + emptySlots + "/" + usableSlots
                            + " remMature=" + totalMatureReady + " curEmpty=" + totalEmpty + " cmd=/" + preSellCmd, false);
                    queuedPreSell = queueSmartSell(mc, preSellCmd, emptySlots, now, FarmState.ROTATE_SMOOTH, true);
                }
            }
        }

        if (!queuedPreSell) {
            launchWorkTask(mc, cfg, chosen, now, isInitialStart, false);
        }

        if (isInitialStart) {
            String modeDesc = switch (cfg.presetAutoFarmCycleMode) {
                case "PLANT" -> "Tanam";
                case "HARVEST" -> "Panen";
                case "FULL_MONEY" -> "Full Money";
                default -> "Penuh";
            };
            String ax = sweepAlongX ? "Z" : "X";
            String extra = "";
            if (youngRows > 0) extra += " [Skip " + youngRows + " brs muda]";
            if (queuedPreSell) extra += " [Jual dulu]";
            notifyFarm(mc,
                    String.format("§a✦ Farm (%s • %s) | %s %s=%.1f | FlyY=%.2f%s",
                            modeDesc, activeCrop.displayName,
                            chosen.phase() == Phase.PLANT ? "Tanam" : "Panen",
                            ax, getActiveStripShift(), this.lockedFlyY, extra),
                    0xFF44FF66, 5500L);
        }
    }

    /**
     * Mengecek apakah aman melakukan Pre-Sell bersih di antara 2 strip tanpa mengorbankan cadangan bibit layer.
     */
    private String pickSafePreSellCommand(
            Minecraft mc,
            ModConfig cfg,
            int totalMatureReady,
            int totalEmpty,
            boolean harvestOnly,
            boolean isPlantTarget,
            boolean hasPlantableRows
    ) {
        if (harvestOnly) {
            return pickBestSellCommandForInventory(mc, cfg, true);
        }
        Inventory inv = mc.player.getInventory();
        int offhandBackup = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
        boolean safeSeedBudget = AutoFarmLogic.isSafeToSellActiveSeed(
                totalMatureReady, totalEmpty, offhandBackup, getConservativeYieldPerBlock(mc));
        // CHANGED: Use explicit isPlantTarget ONLY (never stale this.phase from a finished PLANT strip during VACUUM_LOOT/PRE_SELL!)
        boolean forbidActiveSeed = AutoFarmLogic.shouldForbidActiveSeedSell(
                this.restockingSeedsForPlant,
                isPlantTarget,
                activeCrop.separateSeed,
                totalEmpty,
                hasPlantableRows,
                safeSeedBudget
        );

        if (activeCrop.separateSeed) {
            if (!isSellCommandItemSafe(cfg.presetAutoFarmSellCommand)) {
                return null;
            }
            if (countItemInventoryAndHotbar(inv, activeCrop.cropItem) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
            }
            String other = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
            if (other != null) {
                return other;
            }
            if (!forbidActiveSeed && safeSeedBudget && countItemInventoryAndHotbar(inv, activeCrop.seedItem) > 0) {
                return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.seedSellName);
            }
            return null;
        }

        // Sell other non-seed leftover crops first (safe)
        String otherCropCmd = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
        if (otherCropCmd != null) {
            return otherCropCmd;
        }
        if (forbidActiveSeed) {
            return null;
        }
        int cropCount = countItemInventoryAndHotbar(inv, activeCrop.cropItem);
        int usableSlots = Math.max(6, countUsableCropSlots(inv, activeCrop));
        int maxCap = usableSlots * 64;
        if (cropCount > 0 && safeSeedBudget && totalEmpty < (int) (maxCap * 0.70)) {
            return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
        }
        return null;
    }

    /**
     * Meluncurkan 1 WorkTask dengan arah sapu dari ujung segmen terdekat, penyesuaian jalur ke baris kerja terbaik,
     * dan Forward Sprint-Fly transit.
     */
    private void launchWorkTask(Minecraft mc, ModConfig cfg, WorkTask task, long now, boolean isInitialCorner, boolean slowRevisit) {
        this.activeTask = task;
        this.phase = task.phase();
        // CHANGED: Clear restock lock once PLANT actually launches
        if (task.phase() == Phase.PLANT) {
            this.restockingSeedsForPlant = false;
        }
        if (isFullMoneyMode(cfg)) {
            if (!ensureFullMoneyToolForPhase(mc, task.phase())) {
                return;
            }
        }
        this.stripCenters.clear();
        this.stripCenters.add(task.plannedShift());
        this.currentStripIndex = 0;
        this.currentStripNeedsArrivalMaturityCheck = task.needsArrivalCheck();
        this.revisitSlowMode = slowRevisit;
        if (!slowRevisit) {
            this.currentStripRevisits = 0;
            // CHANGED: Reset per-task unstuck counter so long 24/7 sessions never accumulate unstuck budget across unrelated rows
            this.unstuckAttemptsInTask = 0;
        }
        this.revisitEndSweep = Double.NaN;
        this.lastYieldTrackSweep = Double.NaN;
        resetStripTelemetry();

        double flightShift = task.plannedShift();
        if (task.phase() == Phase.HARVEST) {
            StripMatureScan sc = scanBandMatureExact(mc, task.rowLowBlk(), task.rowHighBlk(), task.plannedShift(), this.lockedFloorBlockY);
            // CHANGED: Capture exact mature count before harvesting for world-verified block statistics
            this.taskStartMatureCount = sc.matureCount();
            this.taskStartEmptyCount = 0;
            flightShift = sc.recommendedFlightShift(task.plannedShift());
        } else {
            StripEmptyScan emp = scanBandEmptyExact(mc, task.rowLowBlk(), task.rowHighBlk(), task.plannedShift(), this.lockedFloorBlockY);
            // CHANGED: Capture exact empty farmland count before planting for world-verified block statistics
            this.taskStartEmptyCount = emp.emptyCount();
            this.taskStartMatureCount = 0;
            flightShift = emp.recommendedFlightShift(task.plannedShift());
        }
        this.activeFlightShift = flightShift;

        // Pilih ujung segmen terdekat dari posisi karakter saat ini (0 blok terbang balik sia-sia!)
        double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        if (Math.abs(curSweep - task.segLow()) <= Math.abs(curSweep - task.segHigh())) {
            this.currentSweepDir = 1;
            this.activeStartSweep = task.segLow();
            this.activeEndSweep = task.segHigh();
        } else {
            this.currentSweepDir = -1;
            this.activeStartSweep = task.segHigh();
            this.activeEndSweep = task.segLow();
        }

        setTargetXZFromAxes(this.activeStartSweep, flightShift);
        this.lastNavSweepTarget = this.activeStartSweep;
        beginMoveToStripTarget(mc, cfg, now, isInitialCorner);
    }

    private double getStripEdgeCoord(int sweepDir, boolean isStartEdge) {
        double edgeInset = 0.50;
        if (isStartEdge) {
            return (sweepDir > 0) ? (sweepMin + edgeInset) : (sweepMax - edgeInset);
        } else {
            return (sweepDir > 0) ? (sweepMax - edgeInset) : (sweepMin + edgeInset);
        }
    }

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
     * Memindai SELURUH blok tanaman matang secara eksak hanya di rentang baris [rowLowBlk .. rowHighBlk].
     */
    private StripMatureScan scanBandMatureExact(Minecraft mc, int rowLowBlk, int rowHighBlk, double plannedShift, int floorY) {
        if (mc == null || mc.level == null || rowHighBlk < rowLowBlk) {
            return new StripMatureScan(0, 0, 1, 0.0, 0, 0, plannedShift, Double.NaN, Double.NaN);
        }
        int rowCount = rowHighBlk - rowLowBlk + 1;
        int[] rowFarmSpots = new int[rowCount];
        int[] rowMatureSpots = new int[rowCount];

        int sMin = (int) Math.floor(sweepMin);
        int sMax = (int) Math.floor(sweepMax) - 1;
        int cropY = floorY + 1;

        int totalFarmSpots = 0;
        int matureCount = 0;
        int unloadedSpots = 0;
        double minMatSw = Double.POSITIVE_INFINITY;
        double maxMatSw = Double.NEGATIVE_INFINITY;

        // CHANGED: Reuse MutableBlockPos in scanBandMatureExact
        BlockPos.MutableBlockPos floorPos = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos cropPosMut = new BlockPos.MutableBlockPos();
        for (int s = sMin; s <= sMax; s++) {
            for (int rowBlk = rowLowBlk; rowBlk <= rowHighBlk; rowBlk++) {
                int rIdx = rowBlk - rowLowBlk;
                int bx = sweepAlongX ? s : rowBlk;
                int bz = sweepAlongX ? rowBlk : s;
                if (isObstacleTile(mc, bx, bz)) {
                    continue;
                }
                floorPos.set(bx, floorY, bz);
                if (!mc.level.hasChunkAt(floorPos)) {
                    unloadedSpots++;
                    continue;
                }
                BlockState floorSt = mc.level.getBlockState(floorPos);
                cropPosMut.set(bx, cropY, bz);
                BlockState cropSt = mc.level.getBlockState(cropPosMut);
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

        int plannedRowBlk = (int) Math.floor(plannedShift);
        int centerIdx = Math.max(0, Math.min(rowCount - 1, plannedRowBlk - rowLowBlk));
        int centerRowMature = rowMatureSpots[centerIdx];
        int bestRowMature = centerRowMature;
        int bestRowBlk = rowLowBlk + centerIdx;
        double maxRowRatio = 0.0;

        for (int i = 0; i < rowCount; i++) {
            if (rowFarmSpots[i] > 0) {
                double rRatio = rowMatureSpots[i] / (double) rowFarmSpots[i];
                if (rRatio > maxRowRatio) {
                    maxRowRatio = rRatio;
                }
            }
            int rowBlk = rowLowBlk + i;
            int cnt = rowMatureSpots[i];
            if (cnt > bestRowMature || (cnt == bestRowMature && Math.abs(rowBlk - plannedRowBlk) < Math.abs(bestRowBlk - plannedRowBlk))) {
                bestRowMature = cnt;
                bestRowBlk = rowBlk;
            }
        }
        double bestRowShift = bestRowBlk + 0.5;

        if (matureCount == 0) {
            return new StripMatureScan(0, totalFarmSpots, unloadedSpots, 0.0, 0, 0, plannedShift, Double.NaN, Double.NaN);
        }
        return new StripMatureScan(
                matureCount, totalFarmSpots, unloadedSpots,
                maxRowRatio, centerRowMature, bestRowMature, bestRowShift,
                minMatSw, maxMatSw
        );
    }

    /**
     * Memindai SELURUH blok farmland kosong secara eksak hanya di rentang baris [rowLowBlk .. rowHighBlk].
     */
    private StripEmptyScan scanBandEmptyExact(Minecraft mc, int rowLowBlk, int rowHighBlk, double plannedShift, int floorY) {
        if (mc == null || mc.level == null || rowHighBlk < rowLowBlk) {
            return new StripEmptyScan(0, 0, 1, 0, 0, plannedShift, Double.NaN, Double.NaN);
        }
        int rowCount = rowHighBlk - rowLowBlk + 1;
        int[] rowEmptySpots = new int[rowCount];

        int sMin = (int) Math.floor(sweepMin);
        int sMax = (int) Math.floor(sweepMax) - 1;

        int totalFarmSpots = 0;
        int emptyCount = 0;
        int unloadedSpots = 0;
        double minEmpSw = Double.POSITIVE_INFINITY;
        double maxEmpSw = Double.NEGATIVE_INFINITY;

        for (int s = sMin; s <= sMax; s++) {
            for (int rowBlk = rowLowBlk; rowBlk <= rowHighBlk; rowBlk++) {
                int bx = sweepAlongX ? s : rowBlk;
                int bz = sweepAlongX ? rowBlk : s;
                if (isObstacleTile(mc, bx, bz)) {
                    continue;
                }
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
                        rowEmptySpots[rowBlk - rowLowBlk]++;
                        double swCenter = s + 0.5;
                        if (swCenter < minEmpSw) minEmpSw = swCenter;
                        if (swCenter > maxEmpSw) maxEmpSw = swCenter;
                    }
                }
            }
        }

        int plannedRowBlk = (int) Math.floor(plannedShift);
        int centerIdx = Math.max(0, Math.min(rowCount - 1, plannedRowBlk - rowLowBlk));
        int centerEmpty = rowEmptySpots[centerIdx];
        int bestEmpty = centerEmpty;
        int bestRowBlk = rowLowBlk + centerIdx;

        for (int i = 0; i < rowCount; i++) {
            int rowBlk = rowLowBlk + i;
            int cnt = rowEmptySpots[i];
            if (cnt > bestEmpty || (cnt == bestEmpty && Math.abs(rowBlk - plannedRowBlk) < Math.abs(bestRowBlk - plannedRowBlk))) {
                bestEmpty = cnt;
                bestRowBlk = rowBlk;
            }
        }
        double bestRowShift = bestRowBlk + 0.5;
        if (emptyCount == 0) {
            return new StripEmptyScan(0, totalFarmSpots, unloadedSpots, 0, 0, plannedShift, Double.NaN, Double.NaN);
        }
        return new StripEmptyScan(
                emptyCount, totalFarmSpots, unloadedSpots,
                centerEmpty, bestEmpty, bestRowShift,
                minEmpSw, maxEmpSw
        );
    }

    private double getActiveStripShift() {
        if (!Double.isNaN(activeFlightShift)) {
            return activeFlightShift;
        }
        if (activeTask != null) {
            return activeTask.plannedShift();
        }
        if (!stripCenters.isEmpty() && currentStripIndex >= 0 && currentStripIndex < stripCenters.size()) {
            return stripCenters.get(currentStripIndex);
        }
        return 0.0;
    }

    /**
     * Audit menyeluruh 1 layer penuh (setiap blok P1-P2 pada lantai aktif):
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

        // CHANGED: Reuse MutableBlockPos in auditFullLayer
        BlockPos.MutableBlockPos fp = new BlockPos.MutableBlockPos();
        BlockPos.MutableBlockPos cp = new BlockPos.MutableBlockPos();
        for (int x = xMin; x <= xMax; x++) {
            for (int z = zMin; z <= zMax; z++) {
                fp.set(x, floorY, z);
                if (!mc.level.hasChunkAt(fp)) {
                    unloaded++;
                    continue;
                }
                BlockState fst = mc.level.getBlockState(fp);
                if (!fst.is(Blocks.FARMLAND) && !fst.is(Blocks.SOUL_SAND)) {
                    continue;
                }
                totalFarmland++;
                cp.set(x, cropY, z);
                BlockState cst = mc.level.getBlockState(cp);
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
     * Navigasi cerdas menuju (targetX, targetZ):
     * - Jarak dekat (<= 4.5 blok & tidak di belakang) -> langsung kunci Yaw sapu dan strafe A/D.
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
        if (isCropState(aboveSt)) {
            return CELL_FARMLAND;
        }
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
        int halfR = getEffectiveHarvestStep(cfg) / 2;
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
            // Jika task ini sebelumnya berstatus UNKNOWN (chunk belum termuat saat jauh),
            // verifikasi ulang sekarang setelah karakter tiba & chunk termuat sebelum mulai mengklik!
            if (phase == Phase.HARVEST && currentStripNeedsArrivalMaturityCheck && activeTask != null) {
                this.currentStripNeedsArrivalMaturityCheck = false;
                StripMatureScan arrivalScan = scanBandMatureExact(
                        mc, activeTask.rowLowBlk(), activeTask.rowHighBlk(), activeTask.plannedShift(), this.lockedFloorBlockY);
                if (arrivalScan.status() == StripMaturityStatus.YOUNG) {
                    this.navIsTransitMode = false;
                    appendFarmLog(String.format(
                            "[ARRIVAL_SKIP_YOUNG] Rows [%d..%d] (%s=%.1f) terkonfirmasi muda (%.1f%%) setelah chunk dimuat",
                            activeTask.rowLowBlk(), activeTask.rowHighBlk(), sweepAlongX ? "Z" : "X",
                            activeTask.plannedShift(),
                            arrivalScan.totalFarmSpots() > 0 ? arrivalScan.ratio() * 100.0 : 0.0
                    ), false);
                    for (int rb = activeTask.rowLowBlk(); rb <= activeTask.rowHighBlk(); rb++) {
                        exhaustedHarvestRows.add(rb);
                    }
                    this.activeTask = null;
                    dispatchNextWorkTask(mc, cfg, now, false);
                    return;
                }
                this.activeFlightShift = arrivalScan.recommendedFlightShift(activeTask.plannedShift());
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
        // CHANGED: Explicitly setSprinting(false) so releasing keySprint while holding W actually stops Sprint-Fly
        mc.options.keySprint.setDown(allowSprint);
        mc.player.setSprinting(allowSprint);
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
        if (isFullMoneyMode(cfg)) {
            if (!ensureFullMoneyToolForPhase(mc, phase)) {
                return;
            }
        }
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
            if (activeTask == null && (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size())) {
                onStripCompleted(mc, cfg, now);
                return;
            }
            double edgeSweep = !Double.isNaN(revisitEndSweep)
                    ? revisitEndSweep
                    : (!Double.isNaN(activeEndSweep) ? activeEndSweep : getStripEdgeCoord(currentSweepDir, false));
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
                    && !edgeAreaHasMatureCrop(mc, edgeTargetX, edgeTargetZ, getEffectiveHarvestStep(cfg));
            edgeVerifiedDone = (closeToEdge && edgeCloseTicks >= 2 && (edgeClicksFired >= 1 || worldClear))
                    || edgeClickTicks >= 12;
        } else {
            boolean worldPlanted = (edgeCloseTicks >= 2)
                    && !edgeAreaHasEmptyFarmland(mc, edgeTargetX, edgeTargetZ, getEffectivePlantStep(cfg));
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

    private void tickSweepStrip(Minecraft mc, ModConfig cfg, long now) {
        // 0. Pastikan tool yang dipegang selalu tepat di mode Full Money (Pickaxe saat panen, Hoe saat tanam)
        if (isFullMoneyMode(cfg)) {
            if (!ensureFullMoneyToolForPhase(mc, phase)) {
                return;
            }
        }

        // 1. Cek Smart Sell & Seed Lock sebelum melakukan aksi panen (dan saat tas hampir penuh waktu sedot/tanam di Full Money)
        if (phase == Phase.HARVEST) {
            if (handleSmartSellCheck(mc, cfg, now)) {
                return;
            }
        } else {
            if (isFullMoneyMode(cfg) && countEmptySlots(mc.player.getInventory()) <= 2) {
                if (handleSmartSellCheck(mc, cfg, now)) {
                    return;
                }
            }
            if (countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) <= 0) {
                handleOutOfSeedsDuringPlant(mc, cfg, now);
                return;
            }
        }

        if (activeTask == null && (stripCenters.isEmpty() || currentStripIndex < 0 || currentStripIndex >= stripCenters.size())) {
            onStripCompleted(mc, cfg, now);
            return;
        }

        double desiredShift = getActiveStripShift();
        double endSweep = !Double.isNaN(revisitEndSweep)
                ? revisitEndSweep
                : (!Double.isNaN(activeEndSweep) ? activeEndSweep : getStripEdgeCoord(currentSweepDir, false));

        double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        double curShift = sweepAlongX ? mc.player.getZ() : mc.player.getX();
        double remainingSweep = (endSweep - curSweep) * currentSweepDir;

        double startSweep = !Double.isNaN(activeStartSweep)
                ? activeStartSweep
                : getStripEdgeCoord(currentSweepDir, true);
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
        int effHarvestStepNow = getEffectiveHarvestStep(cfg);
        double obsLookAhead = (phase == Phase.HARVEST && effHarvestStepNow <= 1) ? 2.0 : 4.2;
        boolean obstacleAheadOnCenter = hasObstacleAheadOnCenterRow(mc, curSweep, desiredShift, 0.6, obsLookAhead);

        if (phase == Phase.HARVEST && (isCrosshairOnWaterCover(mc) || isCrosshairOnMappedObstacle(mc))) {
            // Crosshair menyentuh air/slab/stair -> arahkan langsung ke wortel matang di sebelah/depannya!
            BlockPos bypassCrop = findNearbyMatureBypassForObstacle(mc, cfg, curSweep, (activeTask != null ? activeTask.plannedShift() : getActiveStripShift()));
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
            int effH = getEffectiveHarvestStep(cfg);
            int effP = getEffectivePlantStep(cfg);
            boolean canSprintPhase;
            if (phase == Phase.HARVEST) {
                if (effH <= 1) {
                    // CHANGED: Hysteresis velocity-capped Sprint-Fly [0.80..0.91] (~16.5-17.5 b/s, 0 FOV stutter, 0 skipped blocks)
                    harvest1x1Sprinting = AutoFarmLogic.shouldSprintHarvest1x1(
                            revisitSlowMode, obstacleAheadOnCenter, velSweep, harvest1x1Sprinting);
                    canSprintPhase = harvest1x1Sprinting;
                } else {
                    canSprintPhase = !revisitSlowMode
                            && !obstacleAheadOnCenter;
                }
            } else {
                canSprintPhase = !revisitSlowMode
                        && (effP >= 3 && (mouseGrabbed || effP >= 5));
            }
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
        // CHANGED: Explicitly sync player sprinting state (both true & false) so velocity cap & obstacle braking actually take effect
        mc.options.keySprint.setDown(shouldSprint);
        mc.player.setSprinting(shouldSprint);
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
        } else if ((now - lastMovedMs) > 2400L) {
            // CHANGED: Trigger 2-stage Anti-Stuck Obstacle Recovery (detour first, break non-excluded only as last resort)
            if (!tryEnterUnstuckRecovery(mc, cfg, FarmState.SWEEP_STRIP,
                    sweepAlongX ? endSweep : desiredShift, sweepAlongX ? desiredShift : endSweep, now)) {
                stop(mc, "§c✦ Auto Farm berhenti: Karakter tertahan terlalu lama!", true);
            }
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

        double plannedShift = (activeTask != null) ? activeTask.plannedShift() : stripCenters.get(currentStripIndex);
        int step = (phase == Phase.PLANT) ? getEffectivePlantStep(cfg) : getEffectiveHarvestStep(cfg);
        int halfR = step / 2;
        int cShiftBlk = (int) Math.floor(plannedShift);

        int shBoundMin = (activeTask != null) ? activeTask.rowLowBlk() : (int) Math.floor(shiftMin);
        int shBoundMax = (activeTask != null) ? activeTask.rowHighBlk() : ((int) Math.ceil(shiftMax) - 1);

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
        if (isFullMoneyMode(cfg)) {
            if (!ensureFullMoneyToolForPhase(mc, phase)) {
                return;
            }
        }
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
        double plannedShift = (activeTask != null) ? activeTask.plannedShift() : stripCenters.get(currentStripIndex);
        int step = (phase == Phase.PLANT) ? getEffectivePlantStep(cfg) : getEffectiveHarvestStep(cfg);
        int halfR = step / 2;
        int cShiftBlk = (int) Math.floor(plannedShift);

        int shBoundMin = (activeTask != null) ? activeTask.rowLowBlk() : (int) Math.floor(shiftMin);
        int shBoundMax = (activeTask != null) ? activeTask.rowHighBlk() : ((int) Math.ceil(shiftMax) - 1);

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
        double prevFlightShift = getActiveStripShift();
        this.lastYieldTrackSweep = Double.NaN;
        this.revisitEndSweep = Double.NaN;
        this.activeFlightShift = Double.NaN;

        // ==================== VERIFIKASI HASIL PANEN / TANAM + LOG PER-TASK ====================
        if (activeTask != null) {
            WorkTask task = activeTask;
            if (task.phase() == Phase.HARVEST) {
                StripMatureScan verify = scanBandMatureExact(
                        mc, task.rowLowBlk(), task.rowHighBlk(), task.plannedShift(), this.lockedFloorBlockY);
                // CHANGED: Record exact world-verified harvested block delta
                int harvestedDelta = Math.max(0, this.taskStartMatureCount - verify.matureCount());
                if (harvestedDelta > 0) {
                    farmStats.addHarvestedBlocks(harvestedDelta);
                }
                this.taskStartMatureCount = verify.matureCount();
                double revisitShift = verify.recommendedFlightShift(task.plannedShift());
                int maxRevisits = (getEffectiveHarvestStep(cfg) <= 1) ? 3 : MAX_STRIP_REVISITS;
                boolean shiftedToNewRow = Math.abs(revisitShift - prevFlightShift) > 0.25;
                boolean zeroClickStall = (currentStripRevisits > 0 && stripClicksFired == 0 && !shiftedToNewRow && verify.matureCount() < 15);
                boolean needRevisit = verify.matureCount() >= 1 && currentStripRevisits < maxRevisits && !zeroClickStall;
                logCompletedTask(cfg, task, prevFlightShift, verify, null, needRevisit ? "REVISIT" : "NEXT");

                if (needRevisit) {
                    this.currentStripRevisits++;
                    this.revisitSlowMode = true;
                    this.activeFlightShift = revisitShift;
                    resetStripTelemetry();

                    double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                    double patchLow = Math.max(sweepMin + 0.50, verify.minMatureSweep() - 1.5);
                    double patchHigh = Math.min(sweepMax - 0.50, verify.maxMatureSweep() + 1.5);
                    if (Math.abs(curSw - patchLow) <= Math.abs(curSw - patchHigh)) {
                        this.currentSweepDir = 1;
                        this.activeStartSweep = patchLow;
                        this.activeEndSweep = patchHigh;
                    } else {
                        this.currentSweepDir = -1;
                        this.activeStartSweep = patchHigh;
                        this.activeEndSweep = patchLow;
                    }
                    this.revisitEndSweep = this.activeEndSweep;
                    setTargetXZFromAxes(this.activeStartSweep, revisitShift);
                    notifyFarm(mc,
                            "§e✦ Verifikasi Panen #" + (completedHarvestTasks + 1) + ": sisa "
                                    + verify.matureCount() + " matang — sapu ulang (" + currentStripRevisits + "/" + maxRevisits + ")",
                            0xFFFFCC44, 3200L);
                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }

                // CHANGED: Lock completed harvest rows for this floor pass so early regrowth never causes backtracking!
                for (int rb = task.rowLowBlk(); rb <= task.rowHighBlk(); rb++) {
                    completedHarvestRowsThisFloor.add(rb);
                    if (verify.matureCount() >= 1 && (currentStripRevisits >= maxRevisits || zeroClickStall)) {
                        exhaustedHarvestRows.add(rb);
                    }
                }
                completedHarvestTasks++;
            } else {
                StripEmptyScan empVerify = scanBandEmptyExact(
                        mc, task.rowLowBlk(), task.rowHighBlk(), task.plannedShift(), this.lockedFloorBlockY);
                // CHANGED: Record exact world-verified planted block delta
                int plantedDelta = Math.max(0, this.taskStartEmptyCount - empVerify.emptyCount());
                if (plantedDelta > 0) {
                    farmStats.addPlantedBlocks(plantedDelta);
                }
                this.taskStartEmptyCount = empVerify.emptyCount();
                double revisitShift = empVerify.recommendedFlightShift(task.plannedShift());
                boolean shiftedToNewRow = Math.abs(revisitShift - prevFlightShift) > 0.25;
                boolean zeroClickStall = (currentStripRevisits > 0 && stripClicksFired == 0 && !shiftedToNewRow);
                boolean hasSeeds = countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem) > 0;
                boolean needPlantRevisit = hasSeeds && empVerify.emptyCount() >= 1
                        && currentStripRevisits < MAX_STRIP_REVISITS && !zeroClickStall;
                logCompletedTask(cfg, task, prevFlightShift, null, empVerify, needPlantRevisit ? "REVISIT" : "NEXT");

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
                        this.activeStartSweep = patchLow;
                        this.activeEndSweep = patchHigh;
                    } else {
                        this.currentSweepDir = -1;
                        this.activeStartSweep = patchHigh;
                        this.activeEndSweep = patchLow;
                    }
                    this.revisitEndSweep = this.activeEndSweep;
                    setTargetXZFromAxes(this.activeStartSweep, revisitShift);
                    notifyFarm(mc,
                            "§b✦ Verifikasi Tanam #" + (completedPlantTasks + 1) + ": sisa "
                                    + empVerify.emptyCount() + " kosong — tambal (" + currentStripRevisits + "/" + MAX_STRIP_REVISITS + ")",
                            0xFF66EEFF, 3200L);
                    beginMoveToStripTarget(mc, cfg, now, false);
                    return;
                }

                // CHANGED: Lock newly planted rows from harvest during this floor pass!
                for (int rb = task.rowLowBlk(); rb <= task.rowHighBlk(); rb++) {
                    completedHarvestRowsThisFloor.add(rb);
                    if (empVerify.emptyCount() >= 1 && hasSeeds && (currentStripRevisits >= MAX_STRIP_REVISITS || zeroClickStall)) {
                        exhaustedPlantRows.add(rb);
                    }
                }
                completedPlantTasks++;
            }
        }

        WorkTask finishedTask = this.activeTask;
        // Bersih / cap revisit tercapai -> bersihkan sisa loot sektor di mode Full Money sebelum lanjut!
        this.activeTask = null;
        this.currentStripRevisits = 0;
        this.revisitSlowMode = false;
        this.harvest1x1Sprinting = false;
        this.activeFlightShift = Double.NaN;
        this.activeStartSweep = Double.NaN;
        this.activeEndSweep = Double.NaN;
        resetStripTelemetry();

        // CHANGED: Right after finishing a seed-restock HARVEST in Full Money, vacuum dropped seeds FIRST (protected from selling) so PLANT has full seeds!
        if (isFullMoneyMode(cfg) && this.restockingSeedsForPlant && finishedTask != null && finishedTask.phase() == Phase.HARVEST) {
            LootScan restockLoot = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);
            if (restockLoot.seedItems() > 0) {
                appendFarmLog("[AUTO_RESTOCK_VACUUM] Sedot " + restockLoot.seedItems() + " bibit hasil panen restock (jual dikunci -> tanam dulu)!", false);
                enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                return;
            }
        }

        if (isFullMoneyMode(cfg) && finishedTask != null && finishedTask.phase() == Phase.PLANT) {
            // Pindai SELURUH area lahan P1–P2 (ringan <0.05ms) agar item 4–5 blok di kanan/kiri TIDAK pernah terlewat!
            LootScan fieldLeftover = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);
            if (fieldLeftover.entityCount() > 0) {
                int clSec = getEffectiveClearLagSec(now);
                boolean clSoon = (clSec >= 0 && clSec <= CLEARLAG_CAUTION_SEC);
                boolean clEmergency = (clSec >= 0 && clSec <= CLEARLAG_EMERGENCY_SEC);
                if (clSoon || shouldVacuumBandLeftover(mc, finishedTask, fieldLeftover)) {
                    enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, clEmergency);
                    return;
                }
            }
        }

        // CHANGED: Return to AFK Guard Clean-and-Secure coordinator after finishing plant strip
        if (this.afkGuardCleanMode) {
            this.state = FarmState.GUARD_CLEAN_AND_SECURE;
            return;
        }
        // CHANGED: Cross-Floor Seed Rescue completion check on donor floor (replant donor rows -> return to origin floor!)
        if (this.seedRescueActive && this.lockedFloorBlockY != this.seedRescueOriginFloorY) {
            int seedsNow = countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem);
            if (finishedTask != null && finishedTask.phase() == Phase.HARVEST) {
                this.seedRescueHarvestedDonor = true;
            }
            if (this.seedRescueHarvestedDonor && seedsNow >= this.seedRescueTargetSeeds) {
                List<RowProfile> donorProfiles = scanAllRowProfiles(mc);
                List<WorkTask> donorPlant = buildPlantWorkTasks(donorProfiles, getEffectivePlantStep(cfg), false, this.shiftDirection < 0, false);
                if (!donorPlant.isEmpty()) {
                    double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                    double curSh = sweepAlongX ? mc.player.getZ() : mc.player.getX();
                    launchWorkTask(mc, cfg, pickNearestTask(donorPlant, curSw, curSh), now, false, false);
                    return;
                }
                if (tryReturnFromSeedRescue(mc, cfg, now)) {
                    return;
                }
            }
        }
        dispatchNextWorkTask(mc, cfg, now, false);
    }

    private void finishWithLayerAuditSummary(Minecraft mc, ModConfig cfg, long now) {
        LayerAuditResult finalAudit = auditFullLayer(mc);

        // CHANGED: STRICT 3-PART PRE-EXIT FLOOR AUDIT (1. Mature Crops, 2. Empty Farmland, 3. Floating Loot — NEVER skipped!)
        if (!pendingFinalSellBeforeStop) {
            // 1) Mandatory Mature Crop Audit (up to 3 passes)
            if (!"PLANT".equals(cfg.presetAutoFarmCycleMode) && finalAuditRecoveryPasses < 3) {
                List<RowProfile> auditProfiles = scanAllRowProfiles(mc);
                int recoverableRows = 0;
                int recoverableMature = 0;
                for (RowProfile rp : auditProfiles) {
                    // CHANGED: Skip rows already harvested & replanted in this floor pass (do not backtrack for 1-2 newly regrown crops!)
                    if (completedHarvestRowsThisFloor.contains(rp.rowBlk())) {
                        continue;
                    }
                    boolean hasMatureRow = AutoFarmLogic.isRowEligibleForHarvest(
                            rp.isHarvestReady(), rp.matureCount(), rp.matureRatio(), rp.isUnknownMaturity(), true)
                            || rp.matureCount() >= 1;
                    if (hasMatureRow) {
                        exhaustedHarvestRows.remove(rp.rowBlk());
                        recoverableRows++;
                        recoverableMature += rp.matureCount();
                    }
                }
                if (recoverableRows > 0) {
                    finalAuditRecoveryPasses++;
                    this.floorGrid = null;
                    buildFloorObstacleMap(mc, cfg.getAutoFarmMinX(), cfg.getAutoFarmMaxX(),
                            cfg.getAutoFarmMinZ(), cfg.getAutoFarmMaxZ(), this.lockedFloorBlockY);
                    appendFarmLog(String.format(
                            "[FINAL_AUDIT_MATURE #%d] Terdeteksi %d baris (%d matang, %d unloaded) -> sapu ulang!",
                            finalAuditRecoveryPasses, recoverableRows, recoverableMature, finalAudit.unloadedBlocks()
                    ), false);
                    notifyFarm(mc,
                            "§e✦ Audit akhir: sisa " + recoverableMature + " matang — menyapu bersih!",
                            0xFFFFCC44, 3800L);
                    List<RowProfile> freshProfiles = scanAllRowProfiles(mc);
                    List<WorkTask> recoveryTasks = buildHarvestWorkTasks(
                            freshProfiles, getEffectiveHarvestStep(cfg), this.shiftDirection < 0, true);
                    if (!recoveryTasks.isEmpty()) {
                        double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                        double curSh = sweepAlongX ? mc.player.getZ() : mc.player.getX();
                        launchWorkTask(mc, cfg, pickNearestTask(recoveryTasks, curSw, curSh), now, false, false);
                        return;
                    }
                }
            }

            // 2) Mandatory Empty Farmland Audit (NEVER mark floor complete while empty farmland & seeds exist!)
            if (!"HARVEST".equals(cfg.presetAutoFarmCycleMode) && finalAudit.emptyFarmland() > 0 && finalAuditPlantPasses < 3) {
                finalAuditPlantPasses++;
                List<RowProfile> emptyProfiles = scanAllRowProfiles(mc);
                for (RowProfile rp : emptyProfiles) {
                    if (rp.emptyCount() > 0) {
                        exhaustedPlantRows.remove(rp.rowBlk());
                    }
                }
                int seedsNow = countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem);
                if (seedsNow > 0) {
                    List<WorkTask> plantRec = buildPlantWorkTasks(
                            emptyProfiles, getEffectivePlantStep(cfg), false, this.shiftDirection < 0, true);
                    if (!plantRec.isEmpty()) {
                        appendFarmLog("[FINAL_AUDIT_EMPTY #" + finalAuditPlantPasses + "] Sisa "
                                + finalAudit.emptyFarmland() + " farmland kosong -> tanam ulang!", false);
                        notifyFarm(mc, "§b✦ Audit akhir: sisa " + finalAudit.emptyFarmland() + " farmland kosong — menanam!", 0xFF66EEFF, 3800L);
                        double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                        double curSh = sweepAlongX ? mc.player.getZ() : mc.player.getX();
                        launchWorkTask(mc, cfg, pickEdgeFirstTask(plantRec, this.shiftDirection < 0, curSw, curSh), now, false, false);
                        return;
                    }
                } else {
                    // Check floor loot for seeds first, then cross-floor seed rescue!
                    this.vacuumIgnoredEntities.clear();
                    LootScan seedLoot = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);
                    if (seedLoot.seedItems() > 0) {
                        enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                        return;
                    }
                    if (!this.seedRescueActive && tryStartCrossFloorSeedRescue(mc, cfg, emptyProfiles, now)) {
                        return;
                    }
                }
            }

            // 3) Mandatory Floating Loot Audit (separate counter up to 4 passes — NEVER leave loot behind on floor!)
            if (!"PLANT".equals(cfg.presetAutoFarmCycleMode) && finalAuditVacuumPasses < 4) {
                if (finalAuditVacuumPasses == 0) {
                    this.vacuumIgnoredEntities.clear();
                }
                LootScan finalLoot = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);
                if (finalLoot.entityCount() > 0) {
                    finalAuditVacuumPasses++;
                    appendFarmLog("[FINAL_AUDIT_LOOT #" + finalAuditVacuumPasses + "] Masih ada "
                            + finalLoot.totalItems() + " loot (" + finalLoot.entityCount() + " entitas) di lantai -> sedot!", false);
                    notifyFarm(mc, "§6✦ Audit akhir: menyedot " + finalLoot.totalItems() + " sisa loot di lantai!", 0xFFFFAA44, 3800L);
                    enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                    return;
                }
            }
        }

        // CHANGED: Global Multi-Floor Auto-Transition — when current floor finishes cleanly, move to next workable floor (UP/DOWN)!
        if (!pendingFinalSellBeforeStop && cfg.presetAutoFarmMultiFloor) {
            if (tryStartMultiFloorTransition(mc, cfg, now, false)) {
                return;
            }
        }

        // Setelah 100% farmland (dan semua lantai bila Multi-Floor ON) terverifikasi tertanam ulang, jual sisa hasil panen!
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
        if (finalAudit.matureCrops() > 0 && !"PLANT".equals(cfg.presetAutoFarmCycleMode)) {
            note.append(" (sisa ").append(finalAudit.matureCrops()).append(" matang)");
        }
        if (finalAudit.emptyFarmland() > 0 && finalAudit.seedsInInventory() <= 0) {
            note.append(" (sisa ").append(finalAudit.emptyFarmland()).append(" kosong: bibit habis)");
        } else if (finalAudit.emptyFarmland() > 0) {
            note.append(" (sisa ").append(finalAudit.emptyFarmland()).append(" kosong)");
        }
        // CHANGED: Report total floors completed when Multi-Floor processed >1 floor
        // CHANGED: Count the final completed floor in AutoFarmStats before stopping
        farmStats.incrementFloorCompleted();
        farmStats.save();
        int totalFloorsDone = completedFloorsCount + 1;
        int totH = totalMultiFloorHarvestTasks + completedHarvestTasks;
        int totP = totalMultiFloorPlantTasks + completedPlantTasks;
        appendFarmLog(String.format(
                "=== SESSION COMPLETE | Floors=%d Tasks(H=%d P=%d) | LayerFinal(Y=%d farmland=%d mature=%d young=%d empty=%d seeds=%d)%s ===",
                totalFloorsDone, totH, totP, this.lockedFloorBlockY,
                finalAudit.totalFarmland(), finalAudit.matureCrops(), finalAudit.youngCrops(),
                finalAudit.emptyFarmland(), finalAudit.seedsInInventory(), note
        ), false);
        // CHANGED: 24/7 Smart Auto-Loop — guard against stranded 0-farmland floor & NEVER reset lastRegrowCheckMs to 0!
        if (cfg.presetAutoFarmAutoLoop) {
            if (AutoFarmLogic.shouldStopUnreachableEmptyLoop(finalAudit.totalFarmland(), this.consecutiveNoShaftFailures)) {
                stop(mc, "§c✦ Auto Farm berhenti: Tidak ada farmland di Y=" + this.lockedFloorBlockY
                        + " & jalur ke lantai lain terhalang! Masuk ke area ladang dulu.", true);
                return;
            }
            this.loopCyclesCompleted++;
            this.visitedFloorYs.add(this.lockedFloorBlockY);
            long waitBackoff = (this.consecutiveNoShaftFailures > 0)
                    ? AutoFarmLogic.computeNoShaftBackoffMs(this.consecutiveNoShaftFailures)
                    : 0L;
            this.lastRegrowCheckMs = now + waitBackoff;
            this.lastRegrowPct = 0;
            this.lastStatsTickMs = 0L;
            this.activeTask = null;
            releaseKeys(mc, true, false);
            appendFarmLog(String.format(
                    "[AUTO_LOOP_WAIT] Siklus #%d selesai (%d lantai) -> menunggu regrow >= %d%%",
                    loopCyclesCompleted, totalFloorsDone, cfg.presetAutoFarmLoopMinMaturePct
            ), false);
            notifyFarm(mc,
                    "§b✦ Auto-Loop #" + loopCyclesCompleted + " selesai — menunggu tanaman matang ("
                            + cfg.presetAutoFarmLoopMinMaturePct + "%)...",
                    0xFF66EEFF, 4500L);
            this.state = FarmState.WAITING_REGROW;
            return;
        }

        String floorSummary = (totalFloorsDone > 1)
                ? ("selesai " + totalFloorsDone + " lantai")
                : "selesai 1 lantai terverifikasi";
        stop(mc, "§a✔ Auto Farm " + floorSummary + " (H:" + totH + " P:" + totP + ")!" + note, true);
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

    private void logCompletedTask(
            ModConfig cfg,
            WorkTask task,
            double flightShift,
            StripMatureScan matVerify,
            StripEmptyScan empVerify,
            String action
    ) {
        String ax = sweepAlongX ? "Z" : "X";
        String shiftStr = (Math.abs(flightShift - task.plannedShift()) > 0.1)
                ? String.format("%s=%.1f->%.1f", ax, task.plannedShift(), flightShift)
                : String.format("%s=%.1f", ax, task.plannedShift());
        int idx = (task.phase() == Phase.PLANT) ? (completedPlantTasks + 1) : (completedHarvestTasks + 1);
        String segStr = String.format("[%.0f..%.0f]", task.segLow(), task.segHigh());

        if (task.phase() == Phase.HARVEST) {
            String remPart = (matVerify != null)
                    ? String.format("remMature=%d/%d (%.1f%%)",
                        matVerify.matureCount(), matVerify.totalFarmSpots(),
                        matVerify.totalFarmSpots() > 0 ? (matVerify.ratio() * 100.0) : 0.0)
                    : "remMature=?";
            String line = String.format(
                    "H#%d rows[%d..%d] %s seg=%s dir=%+d rev=%d -> %s | %s | clicks=%d midFix=%d | skips(w=%d y=%d nc=%d cd=%d p=%d)",
                    idx, task.rowLowBlk(), task.rowHighBlk(), shiftStr, segStr,
                    currentSweepDir, currentStripRevisits, action, remPart,
                    stripClicksFired, midRecoverCountInStrip,
                    stripSkipWater, stripSkipYoung, stripSkipNonCrop, stripSkipCooldown, stripPauseCount
            );
            appendFarmLog(line, false);
        } else {
            String remPart = (empVerify != null)
                    ? String.format("remEmpty=%d/%d", empVerify.emptyCount(), empVerify.totalFarmSpots())
                    : "remEmpty=?";
            String line = String.format(
                    "P#%d rows[%d..%d] %s seg=%s dir=%+d rev=%d -> %s | %s | clicks=%d midFix=%d | skips(w=%d cd=%d sh=%d pl=%d p=%d)",
                    idx, task.rowLowBlk(), task.rowHighBlk(), shiftStr, segStr,
                    currentSweepDir, currentStripRevisits, action, remPart,
                    stripClicksFired, midRecoverCountInStrip,
                    stripSkipWater, stripSkipCooldown, stripSkipShiftWait, stripSkipAlreadyPlanted, stripPauseCount
            );
            appendFarmLog(line, false);
        }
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
     * World-Driven Planner langsung mencari klaster matang terdekat untuk dipanen isi ulang bibit,
     * lalu otomatis kembali menyelesaikan farmland kosong yang tersisa!
     */
    private void handleOutOfSeedsDuringPlant(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, true, false);
        if (!"FULL".equals(cfg.presetAutoFarmCycleMode) && !isFullMoneyMode(cfg)) {
            stop(mc, "§e✦ Auto Farm berhenti: Bibit " + activeCrop.displayName + " habis!", true);
            return;
        }

        // CHANGED: Lock active-seed selling throughout the entire restock harvest + vacuum until PLANT resumes!
        if (isFullMoneyMode(cfg)) {
            LootScan floorSeeds = scanFarmLootItems(mc, true, 0, 0);
            if (floorSeeds.seedItems() > 0) {
                this.restockingSeedsForPlant = true;
                this.activeTask = null;
                appendFarmLog("[AUTO_RESTOCK_FLOOR] Bibit habis saat tanam -> sedot " + floorSeeds.seedItems() + " bibit lantai (jual dikunci -> tanam dulu)!", false);
                enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
                return;
            }
        }

        List<RowProfile> profiles = scanAllRowProfiles(mc);
        // CHANGED: Prefer full harvest-ready rows FIRST for restock (avoid jumping 10 rows back for 2 partial carrots!)
        List<WorkTask> hTasks = buildHarvestWorkTasks(profiles, getEffectiveHarvestStep(cfg), this.shiftDirection < 0, false);
        if (hTasks.isEmpty()) {
            hTasks = buildHarvestWorkTasks(profiles, getEffectiveHarvestStep(cfg), this.shiftDirection < 0, true);
        }
        if (!hTasks.isEmpty()) {
            double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
            double curShift = sweepAlongX ? mc.player.getZ() : mc.player.getX();
            WorkTask restockTask = pickNearestTask(hTasks, curSweep, curShift);
            this.restockingSeedsForPlant = true;
            this.activeTask = null;
            appendFarmLog("[AUTO_RESTOCK] Bibit habis saat tanam -> panen rows["
                    + restockTask.rowLowBlk() + ".." + restockTask.rowHighBlk() + "] untuk isi bibit (jual bibit dikunci)", false);
            notifyFarm(mc, "§e✦ Bibit habis — panen baris matang terdekat dulu untuk isi bibit!", 0xFFFFCC44, 4200L);
            launchWorkTask(mc, cfg, restockTask, now, false, false);
            return;
        }

        // CHANGED: Cross-Floor Seed Rescue — borrow seeds from a mature donor floor, replant donor, then return here!
        if (!this.seedRescueActive && tryStartCrossFloorSeedRescue(mc, cfg, profiles, now)) {
            return;
        }

        stop(mc, "§e✦ Auto Farm berhenti: Bibit " + activeCrop.displayName + " habis & tidak ada tanaman matang di semua lantai!", true);
    }

    // ==================== SMART SELL + SEED RETENTION (WORLD-DRIVEN) ====================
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
        // CHANGED: For crop==seed (!separateSeed), sell non-seed items FIRST and strictly honor allowSellingSeeds!
        String otherNonSeed = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
        if (otherNonSeed != null) {
            return otherNonSeed;
        }
        if (allowSellingSeeds && countItemInventoryAndHotbar(inv, activeCrop.cropItem) > 0) {
            return buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
        }
        if (allowSellingSeeds && hasAnySellableFarmItem(inv)) {
            return cfg.presetAutoFarmSellCommand;
        }
        return null;
    }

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
        int usableSlots = Math.max(6, countUsableCropSlots(inv, activeCrop));
        int emptySlots = countEmptySlots(inv);
        boolean fullMoney = isFullMoneyMode(cfg);
        int effSafeSlots = Math.min(cfg.presetAutoFarmSafeEmptySlots, Math.max(2, usableSlots / 3));
        // CHANGED: Fast-exit before scanning entities/rows when inventory clearly exceeds maximum possible dynamic threshold
        int maxPossibleSafe = fullMoney ? Math.max(effSafeSlots, Math.max(4, usableSlots / 2)) : effSafeSlots;
        if (emptySlots > maxPossibleSafe) {
            return false;
        }
        LootScan liveFloorLoot = fullMoney ? scanFarmLootItems(mc, true, 0, 0) : null;
        if (fullMoney && liveFloorLoot != null) {
            int dynamicTarget = Math.min(Math.max(4, usableSlots / 2), 4 + Math.min(10, liveFloorLoot.estimatedStacks()));
            effSafeSlots = Math.max(effSafeSlots, dynamicTarget);
        }

        if (emptySlots > effSafeSlots) {
            return false;
        }

        // Mode HARVEST saja: langsung jual otomatis begitu slot kosong <= effSafeSlots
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

        // CHANGED: Throttle non-critical full-farm row scans in handleSmartSellCheck to max 2x/sec
        if (emptySlots > 1 && (now - lastSmartSellRowScanMs) < 500L) {
            return false;
        }
        lastSmartSellRowScanMs = now;
        List<RowProfile> profiles = scanAllRowProfiles(mc);
        boolean preferHighToLow = (this.shiftDirection < 0);
        int remMature = 0;
        int curEmpty = 0;
        for (RowProfile rp : profiles) {
            if (rp.isHarvestReady() && !isRowHarvestLocked(rp.rowBlk())) {
                remMature += rp.matureCount();
            }
            if (!exhaustedPlantRows.contains(rp.rowBlk())) {
                curEmpty += rp.emptyCount();
            }
        }

        int offhandBackup = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
        // CHANGED: Strict exact seed lock (never counts floor drops; forbids selling seeds while curEmpty > 0 & remMature == 0)
        boolean safeToSellSeeds = AutoFarmLogic.isSafeToSellActiveSeed(
                remMature, curEmpty, offhandBackup, getConservativeYieldPerBlock(mc));
        int maxCap = usableSlots * 64;

        if (activeCrop.separateSeed) {
            if (!isSellCommandItemSafe(cfg.presetAutoFarmSellCommand)) {
                if (emptySlots == 0) {
                    stop(mc, "§c✦ Auto Farm berhenti: Tambahkan {item} di Sell Command agar bibit tidak ikut terjual!", true);
                    return true;
                }
                return false;
            }
            int mainCropCount = countItemInventoryAndHotbar(inv, activeCrop.cropItem);
            if (mainCropCount > 0) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }
            String otherNonSeedCmd = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
            if (otherNonSeedCmd != null) {
                return triggerSmartSell(mc, otherNonSeedCmd, emptySlots, now);
            }

            int seedCount = countItemInventoryAndHotbar(inv, activeCrop.seedItem);
            boolean forbidSepSeed = AutoFarmLogic.shouldForbidActiveSeedSell(
                    this.restockingSeedsForPlant, phase == Phase.PLANT, true, curEmpty, curEmpty > 0, safeToSellSeeds);
            if (!forbidSepSeed && seedCount > 0 && safeToSellSeeds) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.seedSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }

            if (phase != Phase.PLANT && emptySlots <= 1 && !safeToSellSeeds && seedCount >= 64) {
                if (tryInterruptForRollingPlant(mc, cfg, profiles, preferHighToLow, now, false)) {
                    return true;
                }
            }
            if (emptySlots == 0 && phase != Phase.PLANT && AutoFarmLogic.shouldStopForNonFarmFull(emptySlots, countAllFarmItemsInventory(inv))) {
                stop(mc, "§e✦ Auto Farm berhenti: Tas penuh oleh item non-farm!", true);
                return true;
            }
            return false;
        } else {
            // Carrot / Potato / Nether Wart (crop == seed)
            int cropCount = countItemInventoryAndHotbar(inv, activeCrop.cropItem);
            List<WorkTask> fullPTasks = buildPlantWorkTasks(profiles, getEffectivePlantStep(cfg), true, preferHighToLow, false);
            List<WorkTask> anyPTasks = buildPlantWorkTasks(profiles, getEffectivePlantStep(cfg), false, preferHighToLow, false);
            boolean forbidSeedSell = AutoFarmLogic.shouldForbidActiveSeedSell(
                    this.restockingSeedsForPlant, phase == Phase.PLANT, false, curEmpty, !anyPTasks.isEmpty(), safeToSellSeeds);

            // 0. During PLANT phase with active seeds in bag, NEVER sell active seeds while curEmpty > 0!
            if (phase == Phase.PLANT && cropCount > 0) {
                String otherSafe = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
                if (otherSafe != null) {
                    return triggerSmartSell(mc, otherSafe, emptySlots, now);
                }
                if (!forbidSeedSell && curEmpty == 0) {
                    String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                    return triggerSmartSell(mc, cmd, emptySlots, now);
                }
                return false;
            }

            // 1. CHANGED: If NOT restocking & safeToSellSeeds -> SELL EXCESS IMMEDIATELY (0.2s) & FINISH FULL 5-ROW HARVEST!
            //    Never cut a harvest row in half to plant a single 1-row strip with a 5x5 Hoe!
            if (!forbidSeedSell && cropCount > 0 && safeToSellSeeds && curEmpty < (int) (maxCap * 0.70)) {
                String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                return triggerSmartSell(mc, cmd, emptySlots, now);
            }

            // 2. If a FULL 5x5 plant band is ready & bag is getting full (or restocking/seed-locked) -> plant the full 5x5 band!
            if (phase != Phase.PLANT && !fullPTasks.isEmpty()) {
                WorkTask outerBand = pickOutermostPlantTask(fullPTasks, preferHighToLow);
                if (cropCount >= outerBand.estimatedBlocks()
                        && (this.restockingSeedsForPlant || curEmpty >= (int) (maxCap * 0.45) || emptySlots <= 2)) {
                    appendFarmLog("[ROLL_PLANT_MID] Pita penuh 5x5 siap rows["
                            + outerBand.rowLowBlk() + ".." + outerBand.rowHighBlk() + "] inv=" + cropCount, false);
                    releaseKeys(mc, true, false);
                    this.activeTask = null;
                    notifyFarm(mc, "§b✦ Pita 5×5 siap — tanam 5 baris sekaligus!", 0xFF66EEFF, 3600L);
                    launchWorkTask(mc, cfg, outerBand, now, false, false);
                    return true;
                }
            }

            // 3. Tas kritis (<= 1 slot kosong)
            if (emptySlots <= 1) {
                if (phase != Phase.PLANT && !fullPTasks.isEmpty() && cropCount >= 16) {
                    if (tryInterruptForRollingPlant(mc, cfg, profiles, preferHighToLow, now, true)) {
                        return true;
                    }
                }
                double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                double endSw = !Double.isNaN(activeEndSweep) ? activeEndSweep : getStripEdgeCoord(currentSweepDir, false);
                double remSw = (endSw - curSw) * currentSweepDir;
                if (emptySlots >= 1 && remSw <= 18.0 && (cropCount + offhandBackup) >= (curEmpty + remMature)) {
                    return false;
                }
                if (phase != Phase.PLANT && cropCount >= 8 && tryInterruptForRollingPlant(mc, cfg, profiles, preferHighToLow, now, false)) {
                    return true;
                }
                String otherSafe = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
                if (otherSafe != null) {
                    return triggerSmartSell(mc, otherSafe, emptySlots, now);
                }
                if (!forbidSeedSell && cropCount > 0 && (safeToSellSeeds || curEmpty == 0)) {
                    String cmd = buildSpecificSellCommand(cfg.presetAutoFarmSellCommand, activeCrop.cropSellName);
                    return triggerSmartSell(mc, cmd, emptySlots, now);
                }
                if (cropCount > 0) {
                    return false;
                }
            }
        }

        // CHANGED: Strictly verify via AutoFarmLogic that inventory genuinely has ZERO farm items before saying "item non-farm"!
        if (AutoFarmLogic.shouldStopForNonFarmFull(emptySlots, countAllFarmItemsInventory(inv))) {
            stop(mc, "§e✦ Auto Farm berhenti: Tas penuh oleh item non-farm!", true);
            return true;
        }
        return false;
    }

    private boolean tryInterruptForRollingPlant(
            Minecraft mc,
            ModConfig cfg,
            List<RowProfile> profiles,
            boolean preferHighToLow,
            long now,
            boolean fullBandsOnly
    ) {
        List<WorkTask> pTasks = buildPlantWorkTasks(profiles, getEffectivePlantStep(cfg), fullBandsOnly, preferHighToLow, false);
        if (pTasks.isEmpty() && !fullBandsOnly) {
            // CHANGED: Fallback to plantOnlyMode=true so empty spots on mixed rows can be planted to free inventory slots
            pTasks = buildPlantWorkTasks(profiles, getEffectivePlantStep(cfg), false, preferHighToLow, true);
        }
        if (pTasks.isEmpty()) {
            return false;
        }
        WorkTask chosen = fullBandsOnly
                ? pickOutermostPlantTask(pTasks, preferHighToLow)
                : pickLargestBlockTask(pTasks);
        if (chosen.estimatedBlocks() < 1) {
            return false;
        }
        appendFarmLog("[ROLL_PLANT_INT] fullOnly=" + fullBandsOnly + " rows["
                + chosen.rowLowBlk() + ".." + chosen.rowHighBlk() + "] estEmpty=" + chosen.estimatedBlocks(), false);
        releaseKeys(mc, true, false);
        this.activeTask = null;
        notifyFarm(mc, "§e✦ Tas penuh saat kunci bibit — tanam pita kosong dulu, lalu lanjut panen!", 0xFFFFCC44, 4000L);
        launchWorkTask(mc, cfg, chosen, now, false, false);
        return true;
    }

    private WorkTask pickLargestBlockTask(List<WorkTask> tasks) {
        WorkTask best = tasks.get(0);
        for (int i = 1; i < tasks.size(); i++) {
            if (tasks.get(i).estimatedBlocks() > best.estimatedBlocks()) {
                best = tasks.get(i);
            }
        }
        return best;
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
                sessionHarvestedBlocksEst += ds * getEffectiveHarvestStep(cfg);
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
        // CHANGED: Allow up to 6 progressive retry attempts across server sell cooldowns
        if (consecutiveFailedSells >= 6) {
            stop(mc, "§c✦ Auto Farm berhenti: Jual gagal 6x berturut-turut (cek command jual / cooldown)!", true);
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
        // CHANGED: Also accept Shop chat confirmation (lastShopChatSaleMs >= sellSentMs) when player simultaneously picks up new drops!
        boolean chatConfirmedSale = (sellSentMs > 0L && lastShopChatSaleMs >= sellSentMs);
        if (emptyNow > sellEmptySlotsBefore || cropCountNow < sellCropCountBefore || chatConfirmedSale) {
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
            if (stateAfterSell == FarmState.VACUUM_LOOT) {
                this.vacuumLastPickupMs = now;
                this.vacuumLastProgressMs = now;
            }
            this.state = stateAfterSell;
            this.lastMoveCheckX = mc.player.getX();
            this.lastMoveCheckZ = mc.player.getZ();
            this.lastMovedMs = now;
            return;
        }

        // CHANGED: 3.0s settle window + 6 progressive retries (3s..10s) so server sell cooldowns never kill 24/7 AFK!
        if (now - sellSentMs > 3000L) {
            this.consecutiveFailedSells++;
            if (this.consecutiveFailedSells >= 6) {
                if (stateAfterSell == FarmState.FINAL_SELL_COMPLETE || stateAfterSell == FarmState.GUARD_CLEAN_AND_SECURE) {
                    this.state = stateAfterSell;
                    return;
                }
                stop(mc, "§c✦ Auto Farm berhenti: Jual gagal 6x berturut-turut (cek command jual / cooldown server)!", true);
                return;
            }

            long backoffMs = AutoFarmLogic.computeSellRetryBackoffMs(this.consecutiveFailedSells);
            this.sellBackoffUntilMs = now + backoffMs;
            notifyFarm(mc,
                    "§e✦ Jual kena cooldown/gagal (" + consecutiveFailedSells + "/6), coba lagi dalam "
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
            applyFlyAltitudeControl(mc, cfg, false, now);
            mc.options.keyUse.setDown(false);
            int effHStep = getEffectiveHarvestStep(cfg);
            BlockPos cropPos = getCrosshairCropPos(mc);
            Direction breakFace = Direction.UP;
            boolean usedRowAssist = false;

            if (cropPos != null && mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                breakFace = bhr.getDirection();
            } else if (cropPos == null && effHStep <= 1 && state == FarmState.SWEEP_STRIP) {
                // CHANGED: 1x1 Row-Target Assist when crosshair hits the 9/16 farmland gap (max 1 block/tick, strictly on active row within 4.05 reach)
                cropPos = findRowAssistCropPos(mc, now);
                usedRowAssist = (cropPos != null);
            }

            if (cropPos != null) {
                boolean newBlock = !cropPos.equals(lastHarvestPulsePos);
                long elapsed = now - lastHarvestPulseMs;
                long harvestIntervalMs = (effHStep <= 1 && newBlock) ? 0L : getCalibratedClickIntervalMs(mc, cfg, false);
                long sameBlockRetryMs = (effHStep <= 1) ? 105L : (harvestIntervalMs + 65L);
                boolean readyToClick = (newBlock && elapsed >= harvestIntervalMs) || elapsed >= sameBlockRetryMs;

                // CHANGED: For 1x1 harvest, ALWAYS use direct 0-lag startDestroyBlock + swing (eliminates 1-tick pulseRealMouseClick lag that caused checkerboard skips!)
                if (effHStep <= 1 && mc.gameMode != null) {
                    mc.options.keyAttack.setDown(false);
                    if (readyToClick) {
                        mc.gameMode.startDestroyBlock(cropPos, breakFace);
                        mc.player.swing(InteractionHand.MAIN_HAND);
                        lastHarvestPulseMs = now;
                        lastHarvestPulsePos = cropPos;
                        stripClicksFired++; totalStripClicksCounter++;
                        return true;
                    } else {
                        stripSkipCooldown++;
                    }
                } else if (mouseGrabbed && !usedRowAssist) {
                    mc.options.keyAttack.setDown(false);
                    if (readyToClick) {
                        pulseRealMouseClick(mc, GLFW.GLFW_MOUSE_BUTTON_LEFT, 0);
                        lastHarvestPulseMs = now;
                        lastHarvestPulsePos = cropPos;
                        stripClicksFired++; totalStripClicksCounter++;
                        return true;
                    } else {
                        stripSkipCooldown++;
                    }
                } else if (mc.gameMode != null && mc.hitResult instanceof BlockHitResult bhr
                        && bhr.getType() == HitResult.Type.BLOCK && bhr.getBlockPos().equals(cropPos)) {
                    mc.options.keyAttack.setDown(false);
                    if (readyToClick) {
                        mc.gameMode.startDestroyBlock(cropPos, bhr.getDirection());
                        mc.player.swing(InteractionHand.MAIN_HAND);
                        lastHarvestPulseMs = now;
                        lastHarvestPulsePos = cropPos;
                        stripClicksFired++; totalStripClicksCounter++;
                        return true;
                    } else {
                        stripSkipCooldown++;
                    }
                } else {
                    mc.options.keyAttack.setDown(pulseOn);
                    if (pulseOn) {
                        stripClicksFired++; totalStripClicksCounter++;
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
                        stripClicksFired++; totalStripClicksCounter++;
                        return true;
                    } else {
                        stripSkipCooldown++;
                    }
                } else {
                    mc.options.keyUse.setDown(pulseOn);
                    if (pulseOn) {
                        stripClicksFired++; totalStripClicksCounter++;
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

    /**
     * CHANGED: Fallback 1x1 row targeter when crosshair momentarily touches the farmland gap between broken crops.
     * Scans strictly along the active row from trailing (-1.1 blk) to front (+3.4 blk) within 4.05 3D reach so
     * Sprint-Fly 1x1 leaves 0 skipped crops behind and avoids costly mid-strip stops / Ulang revisits.
     */
    private BlockPos findRowAssistCropPos(Minecraft mc, long now) {
        if (mc == null || mc.level == null || mc.player == null) {
            return null;
        }
        double plannedShift = getActiveStripShift();
        if (Double.isNaN(plannedShift)) {
            return null;
        }
        int rowBlk = (int) Math.floor(plannedShift);
        int cropY = this.lockedFloorBlockY + 1;
        double curSweep = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        int swMinBlk = (int) Math.floor(sweepMin);
        int swMaxBlk = (int) Math.ceil(sweepMax) - 1;

        double eyeX = mc.player.getX();
        double eyeY = mc.player.getEyeY();
        double eyeZ = mc.player.getZ();
        double maxReachSq = 4.05 * 4.05;

        // Scan trailing-to-front along currentSweepDir so any crop about to pass under us is caught FIRST!
        int startOff = -1;
        int endOff = 4;
        for (int step = startOff; step <= endOff; step++) {
            int s = (int) Math.floor(curSweep) + step * currentSweepDir;
            if (s < swMinBlk || s > swMaxBlk) {
                continue;
            }
            int bx = sweepAlongX ? s : rowBlk;
            int bz = sweepAlongX ? rowBlk : s;
            rowAssistMutPos.set(bx, cropY, bz);
            if (!mc.level.hasChunkAt(rowAssistMutPos)) {
                continue;
            }
            BlockState st = mc.level.getBlockState(rowAssistMutPos);
            if (!isMatureCropState(st) || isWaterCoverState(st)) {
                continue;
            }
            if (lastHarvestPulsePos != null
                    && lastHarvestPulsePos.getX() == bx
                    && lastHarvestPulsePos.getY() == cropY
                    && lastHarvestPulsePos.getZ() == bz
                    && (now - lastHarvestPulseMs) < 105L) {
                continue;
            }
            double dx = (bx + 0.5) - eyeX;
            double dy = (cropY + 0.35) - eyeY;
            double dz = (bz + 0.5) - eyeZ;
            if (dx * dx + dy * dy + dz * dz <= maxReachSq) {
                return rowAssistMutPos.immutable();
            }
        }
        return null;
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

        // CHANGED: Anti-touchdown & zero-bounce fly altitude controller!
        // Never descends below lockedFloorY + 0.36 and NEVER presses Shift without Space during PLANT!
        boolean pickupLowGuard = isFullMoneyMode(cfg) && (state == FarmState.VACUUM_LOOT || phase == Phase.PLANT);
        double safeMinHover = lockedFloorY + 0.36;
        double targetFlyY = pickupLowGuard
                ? Math.max(safeMinHover, Math.min(lockedMaxFlyY, lockedFloorY + 0.42))
                : Math.max(lockedFloorY + 0.40, lockedFlyY);

        if (needSneakForPlant) {
            if (curY < lockedFloorY + 0.28) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
                return;
            }
            double maxUpTol = pickupLowGuard ? 0.32 : 0.38;
            if ((predY > targetFlyY + maxUpTol || curY > lockedMaxFlyY + 0.10) && curY > lockedFloorY + 0.50) {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(true);
                return;
            }
            // Hold Space + Shift strictly in lockstep (ONLY hold Shift when jumpActive == true -> zero dive into farmland!)
            boolean jumpActive = setJumpKeySafe(mc, true, now);
            mc.options.keyShift.setDown(jumpActive);
        } else {
            double tol = 0.18;
            double minDescendY = lockedFloorY + 0.44;
            if (predY < targetFlyY - tol || curY < safeMinHover) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
            } else if (predY > targetFlyY + tol && curY > minDescendY) {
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
        int plantRadius = Math.max(1, getEffectivePlantStep(ModConfig.get()) / 2);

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
                // CHANGED: Clear entity sprint flag alongside keySprint release
            mc.options.keySprint.setDown(false);
            if (mc.player != null) {
                mc.player.setSprinting(false);
            }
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
        int step = isPlant ? getEffectivePlantStep(cfg) : getEffectiveHarvestStep(cfg);
        if (!isPlant && step <= 1) {
            return 35L;
        }
        double calSpeed = getActiveSpeedBps(mc, cfg);
        double liveSpeed = 0.0;
        if (mc != null && mc.player != null) {
            Vec3 v = mc.player.getDeltaMovement();
            liveSpeed = Math.hypot(v.x, v.z) * 20.0;
        }
        double speedBps = Math.max(4.0, Math.max(calSpeed, liveSpeed));
        if (isPlant) {
            // Tanam 3x3 / 5x5 Sprint-Fly: klik tiap ~35% lebar AoE (45–110 ms) agar overlap rapat & 0 blok bolong!
            long idealPlantMs = Math.round((step * 0.35 / speedBps) * 1000.0);
            return Math.max(45L, Math.min(110L, idealPlantMs));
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
            // CHANGED: Trigger 2-stage Anti-Stuck Recovery before stopping
            if (!tryEnterUnstuckRecovery(mc, ModConfig.get(), this.state, this.targetX, this.targetZ, now)) {
                stop(mc, "§c✦ Auto Farm berhenti: Terhalang / tidak bisa bergerak!", true);
            }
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

    // ==================== MODE FULL MONEY: DUAL-TOOL AUTO-DETECT, VACUUM & CLEARLAG RADAR ====================

    public boolean isFullMoneyMode(ModConfig cfg) {
        return cfg != null && "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode);
    }

    private int getEffectiveHarvestStep(ModConfig cfg) {
        return isFullMoneyMode(cfg) ? cfg.presetAutoFarmFullMoneyHarvestStep : cfg.presetAutoFarmHarvestStep;
    }

    private int getEffectivePlantStep(ModConfig cfg) {
        return cfg.presetAutoFarmPlantStep;
    }

    public String getFullMoneyToolPreview(Minecraft mc) {
        if (mc == null || mc.player == null) {
            return "Full Money: Masuk world utk deteksi Pickaxe & Hoe.";
        }
        Inventory inv = mc.player.getInventory();
        CropKind previewCrop = activeCrop;
        ModConfig cfg = ModConfig.get();
        if (!"AUTO".equals(cfg.presetAutoFarmCropOverride)) {
            for (CropKind k : CropKind.values()) {
                if (k.name().equals(cfg.presetAutoFarmCropOverride)) {
                    previewCrop = k;
                    break;
                }
            }
        }
        int pSlot = findFullMoneyPickaxeSlot(inv);
        int hSlot = findFullMoneyHoeSlot(inv, previewCrop);
        if (pSlot >= 0 && hSlot >= 0) {
            return "Tools ✓: Pick[#" + (pSlot + 1) + "] + Hoe " + previewCrop.displayName + "[#" + (hSlot + 1) + "]";
        }
        if (pSlot < 0 && hSlot < 0) {
            return "⚠ Butuh Pick Fort VII+ & Hoe Planter!";
        }
        if (pSlot < 0) {
            return "⚠ Pick Fort VII+ (non-Telep) tak ada!";
        }
        return "⚠ Hoe " + previewCrop.displayName + " Planter tak ada!";
    }

    private boolean resolveAndValidateFullMoneyTools(Minecraft mc, boolean notifyOnSuccess) {
        if (mc == null || mc.player == null) {
            return false;
        }
        Inventory inv = mc.player.getInventory();
        int pSlot = findFullMoneyPickaxeSlot(inv);
        if (pSlot < 0) {
            stop(mc, "§c✦ Full Money berhenti: Tidak ditemukan Pickaxe Fortune VII+ (tanpa Telepathy) di hotbar (slot 1–9)!", true);
            return false;
        }
        int hSlot = findFullMoneyHoeSlot(inv, activeCrop);
        if (hSlot < 0) {
            stop(mc, "§c✦ Full Money berhenti: Tidak ditemukan Hoe CE " + activeCrop.displayName + " Planter di hotbar (slot 1–9)!", true);
            return false;
        }
        this.fullMoneyPickaxeSlot = pSlot;
        this.fullMoneyHoeSlot = hSlot;
        this.fullMoneyPickaxeName = stripColorCodes(inv.getItem(pSlot).getHoverName().getString());
        this.fullMoneyHoeName = stripColorCodes(inv.getItem(hSlot).getHoverName().getString());
        if (notifyOnSuccess) {
            appendFarmLog("[FULL_MONEY_TOOLS] Pickaxe=slot#" + (pSlot + 1) + "(" + fullMoneyPickaxeName
                    + ") | Hoe=slot#" + (hSlot + 1) + "(" + fullMoneyHoeName + ") crop=" + activeCrop.displayName, false);
            notifyFarm(mc,
                    "§6✦ Full Money Tools: §bPick #" + (pSlot + 1) + " (Fort VII+) §7+ §aHoe #" + (hSlot + 1)
                            + " (" + activeCrop.displayName + " Planter)",
                    0xFFFFCC44, 5000L);
        }
        return true;
    }

    private boolean ensureFullMoneyToolForPhase(Minecraft mc, Phase targetPhase) {
        if (mc == null || mc.player == null) {
            return false;
        }
        Inventory inv = mc.player.getInventory();
        int desiredSlot;
        if (targetPhase == Phase.HARVEST) {
            if (fullMoneyPickaxeSlot < 0 || fullMoneyPickaxeSlot > 8 || !isQualifyingFullMoneyPickaxe(inv.getItem(fullMoneyPickaxeSlot))) {
                fullMoneyPickaxeSlot = findFullMoneyPickaxeSlot(inv);
                if (fullMoneyPickaxeSlot < 0) {
                    stop(mc, "§c✦ Full Money berhenti: Pickaxe Fortune VII+ (tanpa Telepathy) hilang dari hotbar!", true);
                    return false;
                }
            }
            desiredSlot = fullMoneyPickaxeSlot;
        } else {
            if (fullMoneyHoeSlot < 0 || fullMoneyHoeSlot > 8 || scoreHoePlanterForCrop(inv.getItem(fullMoneyHoeSlot), activeCrop) <= 0) {
                fullMoneyHoeSlot = findFullMoneyHoeSlot(inv, activeCrop);
                if (fullMoneyHoeSlot < 0) {
                    stop(mc, "§c✦ Full Money berhenti: Hoe CE " + activeCrop.displayName + " Planter hilang dari hotbar!", true);
                    return false;
                }
            }
            desiredSlot = fullMoneyHoeSlot;
        }
        if (inv.getSelectedSlot() != desiredSlot) {
            inv.setSelectedSlot(desiredSlot);
        }
        return true;
    }

    private boolean checkFullMoneyDualToolDurability(Minecraft mc, ModConfig cfg) {
        Inventory inv = mc.player.getInventory();
        int[] slots = {fullMoneyPickaxeSlot, fullMoneyHoeSlot};
        String[] labels = {"Pickaxe Panen", "Hoe Tanam"};
        long now = System.currentTimeMillis();
        for (int i = 0; i < slots.length; i++) {
            int s = slots[i];
            if (s < 0 || s > 8) continue;
            ItemStack st = inv.getItem(s);
            if (!st.isEmpty() && !st.has(DataComponents.UNBREAKABLE) && st.isDamageableItem() && st.getMaxDamage() > 0) {
                int rem = Math.max(0, st.getMaxDamage() - st.getDamageValue());
                double pct = (rem * 100.0) / st.getMaxDamage();
                if (!cfg.presetAutoRepairEnabled && pct <= 3.0) {
                    stop(mc, "§c✦ Full Money berhenti: Durability " + labels[i] + " kritis (<3%)!", true);
                    return false;
                }
                // CHANGED: Emergency tool rescue even with Auto Repair ON (switch to damaged tool + send /fix, stop at <=3 uses!)
                if (cfg.presetAutoRepairEnabled && (pct <= 1.2 || rem <= 5)) {
                    if (inv.getSelectedSlot() != s) {
                        inv.setSelectedSlot(s);
                    }
                    trySendEmergencyRepair(mc, cfg, now);
                    if (pct <= 0.7 || rem <= 3) {
                        stop(mc, "§c✦ Full Money berhenti darurat: " + labels[i] + " hampir pecah (" + rem + " sisa)!", true);
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private void trySendEmergencyRepair(Minecraft mc, ModConfig cfg, long now) {
        if (mc == null || mc.player == null || mc.player.connection == null) return;
        if ((now - lastEmergencyRepairCmdMs) < 3000L) return;
        String cmd = (cfg.presetAutoRepairCommand == null || cfg.presetAutoRepairCommand.isBlank())
                ? "fix"
                : cfg.presetAutoRepairCommand.trim();
        if (cmd.startsWith("/")) cmd = cmd.substring(1).trim();
        if (!cmd.isEmpty()) {
            mc.player.connection.sendCommand(cmd);
            lastEmergencyRepairCmdMs = now;
        }
    }

    private int findFullMoneyPickaxeSlot(Inventory inv) {
        int bestSlot = -1;
        int bestScore = -1;
        for (int slot = 0; slot < 9; slot++) {
            ItemStack st = inv.getItem(slot);
            if (!isQualifyingFullMoneyPickaxe(st)) {
                continue;
            }
            int fort = getFortuneLevel(st);
            int score = fort * 100;
            String nameLow = stripColorCodes(st.getHoverName().getString()).toLowerCase(Locale.ROOT);
            if (nameLow.contains("monsoon")) {
                score += 50;
            }
            if (!st.isDamageableItem()) {
                score += 20;
            }
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    private boolean isQualifyingFullMoneyPickaxe(ItemStack st) {
        if (st == null || st.isEmpty() || !isPickaxeStack(st)) {
            return false;
        }
        if (hasTelepathyEnchant(st)) {
            return false;
        }
        return getFortuneLevel(st) >= FULL_MONEY_MIN_FORTUNE;
    }

    private int findFullMoneyHoeSlot(Inventory inv, CropKind crop) {
        int bestSlot = -1;
        int bestScore = 0;
        for (int slot = 0; slot < 9; slot++) {
            ItemStack st = inv.getItem(slot);
            int score = scoreHoePlanterForCrop(st, crop);
            if (score > bestScore) {
                bestScore = score;
                bestSlot = slot;
            }
        }
        return bestSlot;
    }

    private int scoreHoePlanterForCrop(ItemStack st, CropKind crop) {
        if (st == null || st.isEmpty() || !isHoeStack(st) || crop == null) {
            return 0;
        }
        List<String> lines = extractTooltipLinesLower(st);
        boolean matchedExactCrop = false;
        boolean matchedUniversal = false;
        int planterLvl = 1;

        for (String line : lines) {
            if (!PLANTER_WORD_PATTERN.matcher(line).find()) {
                continue;
            }
            Matcher lm = PLANTER_LEVEL_PATTERN.matcher(line);
            if (lm.find()) {
                planterLvl = Math.max(planterLvl, parseRomanOrInt(lm.group(1)));
            }
            boolean mentionsTarget = lineMatchesCropKeyword(line, crop);
            boolean mentionsOtherCrop = false;
            for (CropKind other : CropKind.values()) {
                if (other != crop && lineMatchesCropKeyword(line, other)) {
                    mentionsOtherCrop = true;
                    break;
                }
            }
            if (mentionsTarget) {
                matchedExactCrop = true;
            } else if (!mentionsOtherCrop) {
                matchedUniversal = true;
            }
        }

        if (matchedExactCrop) {
            return 200 + planterLvl * 10;
        }
        if (matchedUniversal) {
            return 100 + planterLvl * 10;
        }
        return 0;
    }

    private boolean lineMatchesCropKeyword(String lowLine, CropKind crop) {
        return switch (crop) {
            case CARROT -> lowLine.contains("carrot") || lowLine.contains("wortel");
            case POTATO -> lowLine.contains("potato") || lowLine.contains("kentang");
            case WHEAT -> lowLine.contains("wheat") || lowLine.contains("gandum")
                    || (lowLine.contains("seed") && !lowLine.contains("beet"));
            case BEETROOT -> lowLine.contains("beetroot") || lowLine.contains("beet");
            case NETHER_WART -> lowLine.contains("nether wart") || lowLine.contains("nether_wart")
                    || lowLine.contains("netherwart") || lowLine.contains("wart");
        };
    }

    private boolean isPickaxeStack(ItemStack st) {
        if (st == null || st.isEmpty()) return false;
        Item it = st.getItem();
        if (it == Items.NETHERITE_PICKAXE || it == Items.DIAMOND_PICKAXE || it == Items.IRON_PICKAXE
                || it == Items.GOLDEN_PICKAXE || it == Items.STONE_PICKAXE || it == Items.WOODEN_PICKAXE) {
            return true;
        }
        return it.toString().toLowerCase(Locale.ROOT).contains("pickaxe");
    }

    private boolean isHoeStack(ItemStack st) {
        if (st == null || st.isEmpty()) return false;
        Item it = st.getItem();
        if (it == Items.NETHERITE_HOE || it == Items.DIAMOND_HOE || it == Items.IRON_HOE
                || it == Items.GOLDEN_HOE || it == Items.STONE_HOE || it == Items.WOODEN_HOE) {
            return true;
        }
        String id = it.toString().toLowerCase(Locale.ROOT);
        return id.contains("_hoe") || id.endsWith(":hoe");
    }

    private int getFortuneLevel(ItemStack st) {
        int maxLvl = 0;
        ItemEnchantments ench = st.get(DataComponents.ENCHANTMENTS);
        if (ench != null && !ench.isEmpty()) {
            for (var entry : ench.entrySet()) {
                Holder<Enchantment> holder = entry.getKey();
                int lvl = entry.getIntValue();
                String reg = holder.getRegisteredName().toLowerCase(Locale.ROOT);
                String desc = stripColorCodes(holder.value().description().getString()).toLowerCase(Locale.ROOT);
                if (reg.endsWith(":fortune") || reg.equals("fortune") || desc.contains("fortune")) {
                    if (lvl > maxLvl) {
                        maxLvl = lvl;
                    }
                }
            }
        }
        for (String line : extractTooltipLinesLower(st)) {
            Matcher m = FORTUNE_LORE_PATTERN.matcher(line);
            if (m.find()) {
                int lvl = parseRomanOrInt(m.group(1));
                if (lvl > maxLvl) {
                    maxLvl = lvl;
                }
            }
        }
        return maxLvl;
    }

    private boolean hasTelepathyEnchant(ItemStack st) {
        for (String line : extractTooltipLinesLower(st)) {
            if (line.contains("telepathy") || line.contains("telekinesis") || line.contains("magnet")) {
                return true;
            }
        }
        return false;
    }

    private List<String> extractTooltipLinesLower(ItemStack st) {
        List<String> out = new ArrayList<>();
        if (st == null || st.isEmpty()) {
            return out;
        }
        out.add(stripColorCodes(st.getHoverName().getString()).toLowerCase(Locale.ROOT));

        ItemEnchantments ench = st.get(DataComponents.ENCHANTMENTS);
        if (ench != null && !ench.isEmpty()) {
            for (var entry : ench.entrySet()) {
                Holder<Enchantment> holder = entry.getKey();
                int lvl = entry.getIntValue();
                String reg = holder.getRegisteredName().toLowerCase(Locale.ROOT).replace('_', ' ');
                String desc = stripColorCodes(holder.value().description().getString()).toLowerCase(Locale.ROOT);
                out.add(reg + " " + lvl);
                out.add(desc + " " + lvl);
            }
        }

        ItemLore lore = st.get(DataComponents.LORE);
        if (lore != null && !lore.lines().isEmpty()) {
            for (Component c : lore.lines()) {
                if (c != null) {
                    out.add(stripColorCodes(c.getString()).toLowerCase(Locale.ROOT));
                }
            }
        }
        return out;
    }

    private static int parseRomanOrInt(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        String t = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException ignored) {
        }
        int total = 0;
        int prev = 0;
        for (int i = t.length() - 1; i >= 0; i--) {
            int val = switch (t.charAt(i)) {
                case 'I' -> 1;
                case 'V' -> 5;
                case 'X' -> 10;
                case 'L' -> 50;
                case 'C' -> 100;
                default -> 0;
            };
            if (val == 0) {
                return 0;
            }
            if (val < prev) {
                total -= val;
            } else {
                total += val;
            }
            prev = val;
        }
        return total;
    }

    private static String stripColorCodes(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return STRIP_COLOR_PATTERN.matcher(s).replaceAll("").trim();
    }

    // ==================== RADAR CLEARLAG LIVE (SCOREBOARD + CHAT/ACTIONBAR) ====================

    public void onServerGameMessage(Component message) {
        onServerGameMessage(message, false);
    }

    // CHANGED: Parse both ClearLag countdowns (chat + overlay) and Shop sell earnings (chat only, deduplicated)
    public void onServerGameMessage(Component message, boolean overlay) {
        if (message == null) {
            return;
        }
        String plain = stripColorCodes(message.getString());
        if (plain.isEmpty()) {
            return;
        }
        // CHANGED: NEVER parse TinyMacGz's own notifyFarm()/HUD overlay messages (prevents CL:22s self-feeding freeze!)
        if (AutoFarmLogic.isInternalModNotification(plain)) {
            return;
        }
        long now = System.currentTimeMillis();

        if (!overlay && (state != FarmState.IDLE || (now - lastSellCommandMs) <= 6000L)) {
            Matcher fm = SHOP_SELL_FULL_PATTERN.matcher(plain);
            if (fm.find()) {
                try {
                    long soldItems = Long.parseLong(fm.group(1).replace(",", ""));
                    double earned = Double.parseDouble(fm.group(2).replace(",", ""));
                    if (earned > 0.0 && !(Math.abs(earned - lastShopChatSaleAmount) < 0.01 && (now - lastShopChatSaleMs) < 1200L)) {
                        farmStats.addSale(earned, soldItems);
                        farmStats.save();
                        lastShopChatSaleMs = now;
                        lastShopChatSaleAmount = earned;
                    }
                } catch (NumberFormatException ignored) {
                }
            } else {
                Matcher mm = SHOP_SELL_MONEY_PATTERN.matcher(plain);
                if (mm.find()) {
                    try {
                        double earned = Double.parseDouble(mm.group(1).replace(",", ""));
                        if (earned > 0.0 && !(Math.abs(earned - lastShopChatSaleAmount) < 0.01 && (now - lastShopChatSaleMs) < 1200L)) {
                            farmStats.addSale(earned, 0L);
                            farmStats.save();
                            lastShopChatSaleMs = now;
                            lastShopChatSaleAmount = earned;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        if (CLEARLAG_CLEARED_PATTERN.matcher(plain).find()) {
            this.clearLagLastSec = -1;
            this.clearLagUpdatedMs = now;
            this.clearLagPanicMode = false;
        this.clearLagPlantOverrideUntilMs = 0L;
            return;
        }
        // CHANGED: Ignore noisy chat/overlay ClearLag guesses while live Scoreboard is actively updating (<4s fresh)!
        if ((now - this.lastScoreboardClearLagMs) >= 4000L) {
            int parsed = parseClearLagSecondsFromLine(plain, true);
            if (parsed >= 0) {
                this.clearLagLastSec = parsed;
                this.clearLagUpdatedMs = now;
            }
        }
    }

    private void flushActiveTaskStatsBeforeInterrupt(Minecraft mc) {
        if (activeTask == null || mc == null || mc.level == null) {
            return;
        }
        if (activeTask.phase() == Phase.HARVEST && taskStartMatureCount > 0) {
            StripMatureScan sc = scanBandMatureExact(
                    mc, activeTask.rowLowBlk(), activeTask.rowHighBlk(), activeTask.plannedShift(), this.lockedFloorBlockY);
            int delta = Math.max(0, taskStartMatureCount - sc.matureCount());
            if (delta > 0) {
                farmStats.addHarvestedBlocks(delta);
            }
            taskStartMatureCount = sc.matureCount();
        } else if (activeTask.phase() == Phase.PLANT && taskStartEmptyCount > 0) {
            StripEmptyScan emp = scanBandEmptyExact(
                    mc, activeTask.rowLowBlk(), activeTask.rowHighBlk(), activeTask.plannedShift(), this.lockedFloorBlockY);
            int delta = Math.max(0, taskStartEmptyCount - emp.emptyCount());
            if (delta > 0) {
                farmStats.addPlantedBlocks(delta);
            }
            taskStartEmptyCount = emp.emptyCount();
        }
    }

    private void pollClearLagScoreboard(Minecraft mc, long now) {
        if (mc == null || mc.level == null || (now - lastClearLagPollMs) < 500L) {
            return;
        }
        lastClearLagPollMs = now;
        try {
            Scoreboard sb = mc.level.getScoreboard();
            Objective sidebar = sb.getDisplayObjective(DisplaySlot.SIDEBAR);
            if (sidebar == null) {
                return;
            }
            Collection<PlayerScoreEntry> entries = sb.listPlayerScores(sidebar);
            for (PlayerScoreEntry entry : entries) {
                String owner = entry.owner();
                // CHANGED: Always combine team prefix + display/owner + team suffix for modern Paper/TAB scoreboards
                StringBuilder line = new StringBuilder();
                PlayerTeam team = sb.getPlayersTeam(owner);
                if (team != null) {
                    line.append(team.getPlayerPrefix().getString());
                }
                if (entry.display() != null) {
                    String disp = entry.display().getString();
                    line.append(disp.isEmpty() ? owner : disp);
                } else {
                    line.append(owner);
                }
                if (team != null) {
                    line.append(team.getPlayerSuffix().getString());
                }
                String clean = stripColorCodes(line.toString());
                int parsed = parseClearLagSecondsFromLine(clean, false);
                if (parsed >= 0) {
                    this.clearLagLastSec = parsed;
                    this.clearLagUpdatedMs = now;
                    this.lastScoreboardClearLagMs = now;
                    if (parsed > CLEARLAG_EMERGENCY_SEC + 4) {
                        this.clearLagPanicMode = false;
                        this.clearLagPlantOverrideUntilMs = 0L;
                    }
                    return;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private int parseClearLagSecondsFromLine(String cleanText, boolean allowChatWarnPattern) {
        if (cleanText == null || cleanText.isEmpty()) {
            return -1;
        }
        Matcher m = CLEARLAG_TIME_PATTERN.matcher(cleanText);
        if (m.find()) {
            return parseMinSecMatch(m.group(1), m.group(2));
        }
        if (allowChatWarnPattern) {
            Matcher cm = CLEARLAG_CHAT_WARN_PATTERN.matcher(cleanText);
            if (cm.find()) {
                return parseMinSecMatch(cm.group(1), cm.group(2));
            }
        }
        return -1;
    }

    private static int parseMinSecMatch(String minStr, String secStr) {
        try {
            int mins = (minStr != null && !minStr.isEmpty()) ? Integer.parseInt(minStr) : 0;
            int secs = (secStr != null && !secStr.isEmpty()) ? Integer.parseInt(secStr) : 0;
            int total = mins * 60 + secs;
            return (total >= 0 && total <= 3600) ? total : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int getEffectiveClearLagSec(long now) {
        int baseSec = this.clearLagLastSec;
        long updatedMs = this.clearLagUpdatedMs;
        if (baseSec < 0 || updatedMs <= 0L) {
            return -1;
        }
        long elapsedSec = Math.max(0L, (now - updatedMs) / 1000L);
        int rawRem = baseSec - (int) elapsedSec;
        // Jika sudah lewat >3 detik dari 0s (ClearLag sudah selesai), otomatis reset agar tidak nyangkut di 0s!
        if (rawRem < -3) {
            this.clearLagLastSec = -1;
            this.clearLagPanicMode = false;
        this.clearLagPlantOverrideUntilMs = 0L;
            return -1;
        }
        return Math.max(0, rawRem);
    }

    private boolean checkAndTriggerClearLagPanic(Minecraft mc, ModConfig cfg, long now) {
        if (state == FarmState.IDLE || state == FarmState.VACUUM_LOOT
                || isInFloorTransitionState()
                || state == FarmState.WAIT_SELL_SETTLE || state == FarmState.FINAL_SELL_COMPLETE || state == FarmState.WAITING_REGROW || state == FarmState.UNSTUCK_RECOVER || state == FarmState.GUARD_CLEAN_AND_SECURE || state == FarmState.ENSURE_MOVE_MODE || state == FarmState.APPROACH_FARM_ENTRY || afkGuardCleanMode
                || state == FarmState.CALIBRATING_MOTION || state == FarmState.TESTING_RADIUS) {
            return false;
        }
        int clSec = getEffectiveClearLagSec(now);
        if (clSec < 0 || clSec > CLEARLAG_EMERGENCY_SEC) {
            return false;
        }
        int emptySlots = countEmptySlots(mc.player.getInventory());
        boolean withinPlantOverride = (now < this.clearLagPlantOverrideUntilMs) && emptySlots < 4;
        LootScan fieldLoot = scanFarmLootItems(mc, true, 0, 0);
        // CHANGED: Single unified arbiter — NEVER hijack PLANT into VACUUM_LOOT when bag is 0-slot full or within plant-override window!
        if (AutoFarmLogic.shouldTriggerClearLagPanicInterrupt(
                clSec, CLEARLAG_EMERGENCY_SEC, fieldLoot.entityCount(),
                phase == Phase.PLANT, emptySlots, withinPlantOverride)) {
            // CHANGED: Flush partial harvested/planted block stats before ClearLag panic clears activeTask & record save
            flushActiveTaskStatsBeforeInterrupt(mc);
            farmStats.incrementClearLagSave();
            releaseKeys(mc, true, false);
            this.activeTask = null;
            appendFarmLog("[CLEARLAG_PANIC] Sisa " + clSec + "s (phase=" + phase + ") -> sedot seluruh lahan: "
                    + fieldLoot.totalItems() + " item (" + fieldLoot.entityCount() + " entitas)", false);
            notifyFarm(mc, "§6⚠ ClearLag " + clSec + "s! Sapu bersih " + fieldLoot.totalItems() + " loot seluruh lahan!", 0xFFFF9933, 4200L);
            enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, true);
            return true;
        }
        return false;
    }

    // ==================== ENTITY-GUIDED VACUUM LOOT (PICKUP ALTITUDE GUARD) ====================

    private boolean isFarmLootItem(Item it) {
        return it == Items.CARROT || it == Items.POTATO || it == Items.POISONOUS_POTATO
                || it == Items.WHEAT || it == Items.WHEAT_SEEDS
                || it == Items.BEETROOT || it == Items.BEETROOT_SEEDS
                || it == Items.NETHER_WART;
    }

    private LootScan scanFarmLootItems(Minecraft mc, boolean fullFarm, int bandRowLowBlk, int bandRowHighBlk) {
        List<LootDrop> drops = new ArrayList<>();
        if (mc == null || mc.level == null) {
            return new LootScan(0, 0, 0, 0, drops);
        }
        long now = System.currentTimeMillis();
        ModConfig cfg = ModConfig.get();
        double minX = cfg.getAutoFarmMinX() - 2.0;
        double maxX = cfg.getAutoFarmMaxX() + 3.0;
        double minZ = cfg.getAutoFarmMinZ() - 2.0;
        double maxZ = cfg.getAutoFarmMaxZ() + 3.0;
        double minY = this.lockedFloorY - 2.0;
        double maxY = this.lockedFloorY + 4.0;

        int totalItems = 0;
        int seedItems = 0;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity ie) || ie.isRemoved() || !ie.isAlive()) {
                continue;
            }
            Long ignoredUntil = vacuumIgnoredEntities.get(ie.getId());
            if (ignoredUntil != null && now < ignoredUntil) {
                continue;
            }
            ItemStack st = ie.getItem();
            if (st.isEmpty() || !isFarmLootItem(st.getItem())) {
                continue;
            }
            double ex = ie.getX();
            double ey = ie.getY();
            double ez = ie.getZ();
            if (ex < minX || ex > maxX || ez < minZ || ez > maxZ || ey < minY || ey > maxY) {
                continue;
            }
            if (!fullFarm) {
                double shiftCoord = sweepAlongX ? ez : ex;
                if (shiftCoord < (bandRowLowBlk - 0.5) || shiftCoord > (bandRowHighBlk + 1.5)) {
                    continue;
                }
            }
            int cnt = st.getCount();
            boolean isSeed = st.is(activeCrop.seedItem);
            totalItems += cnt;
            if (isSeed) {
                seedItems += cnt;
            }
            drops.add(new LootDrop(ie.getId(), ex, ey, ez, cnt, isSeed));
        }
        int estStacks = (totalItems <= 0) ? 0 : (int) Math.ceil(totalItems / 64.0);
        return new LootScan(drops.size(), totalItems, seedItems, estStacks, drops);
    }

    private void enterVacuumLoot(
            Minecraft mc,
            ModConfig cfg,
            boolean fullFarm,
            int rowLowBlk,
            int rowHighBlk,
            long now,
            boolean panicClearLag
    ) {
        releaseKeys(mc, true, false);
        this.vacuumFullFarm = true; // Selalu pindai seluruh lahan P1–P2 saat VACUUM_LOOT agar 0 loot samping terlewat!
        this.vacuumRowLowBlk = rowLowBlk;
        this.vacuumRowHighBlk = rowHighBlk;
        this.clearLagPanicMode = panicClearLag;
        if (panicClearLag) {
            this.vacuumIgnoredEntities.clear();
        }
        this.vacuumTargetEntityId = -1;
        this.vacuumBestTargetDist = Double.POSITIVE_INFINITY;
        this.vacuumLastProgressMs = now;
        this.vacuumLastPickupMs = now;
        this.vacuumLastEntityCount = -1;
        this.lastMoveCheckX = mc.player.getX();
        this.lastMoveCheckZ = mc.player.getZ();
        this.lastMovedMs = now;
        this.state = FarmState.VACUUM_LOOT;
    }

    private void tickVacuumLoot(Minecraft mc, ModConfig cfg, long now) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);

        Inventory inv = mc.player.getInventory();
        int emptySlots = countEmptySlots(inv);
        int clSec = getEffectiveClearLagSec(now);

        // CHANGED: Unified conflict-free arbiter inside VACUUM_LOOT (zero VACUUM <-> PLANT ping-pong!)
        boolean clEmergencyNow = (clSec >= 0 && clSec <= CLEARLAG_EMERGENCY_SEC);
        if (emptySlots <= 2 && (emptySlots == 0 || (now - lastVacuumRowScanMs) >= 500L)) {
            lastVacuumRowScanMs = now;
            List<RowProfile> profiles = scanAllRowProfiles(mc);
            int remMature = 0;
            int curEmpty = 0;
            for (RowProfile rp : profiles) {
                if (rp.isHarvestReady() && !isRowHarvestLocked(rp.rowBlk())) remMature += rp.matureCount();
                if (!exhaustedPlantRows.contains(rp.rowBlk())) curEmpty += rp.emptyCount();
            }
            int seedsNow = countItemAllSlots(inv, activeCrop.seedItem);
            int offhandSeeds = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
            List<WorkTask> vacFullPlantTasks = buildPlantWorkTasks(profiles, getEffectivePlantStep(cfg), true, this.shiftDirection < 0, false);
            List<WorkTask> vacPlantTasks = buildPlantWorkTasks(profiles, getEffectivePlantStep(cfg), false, this.shiftDirection < 0, false);
            boolean safeSell = AutoFarmLogic.isSafeToSellActiveSeed(
                    remMature, curEmpty, offhandSeeds, getConservativeYieldPerBlock(mc));

            // Always sell non-seed leftover crops first if any exist (never touches active seeds!)
            String nonSeedOther = pickOtherNonSeedFarmSellCommand(inv, cfg, activeCrop.seedItem);
            if (nonSeedOther != null) {
                queueSmartSell(mc, nonSeedOther, emptySlots, now, FarmState.VACUUM_LOOT, true);
                return;
            }

            // A) CLEARLAG EMERGENCY (<= 22s) WITH FULL BAG (<= 1 slot):
            //    Sell immediately ONLY if floor loot + offhand or standing mature crops guarantee replanting -> saves all loot before ClearLag wipes it!
            if (clEmergencyNow && emptySlots <= 1) {
                LootScan curLootCheck = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);
                if (curLootCheck.entityCount() > 0 && AutoFarmLogic.shouldEmergencySellInClearLagVacuum(
                        true, this.restockingSeedsForPlant, activeCrop.separateSeed,
                        emptySlots, curEmpty, curLootCheck.seedItems(), offhandSeeds, safeSell)) {
                    String emCmd = pickBestSellCommandForInventory(mc, cfg, !activeCrop.separateSeed || curEmpty == 0);
                    if (emCmd != null) {
                        appendFarmLog("[CLEARLAG_VACUUM_SELL] CL " + clSec + "s & tas penuh (" + emptySlots
                                + " slot) -> jual cepat utk selamatkan " + curLootCheck.totalItems() + " loot: /" + emCmd, false);
                        queueSmartSell(mc, emCmd, emptySlots, now, FarmState.VACUUM_LOOT, true);
                        return;
                    }
                }
            }

            // B) PLANT-FIRST PRIORITY (only when restocking, seed-locked, OR a full 5x5 plant band is ready!):
            //    Preserves 5x5 batching speed while guaranteeing restocked seeds are NEVER sold before planting!
            if (!"HARVEST".equals(cfg.presetAutoFarmCycleMode)
                    && AutoFarmLogic.shouldPrioritizePlantOverVacuumSell(
                            this.restockingSeedsForPlant, activeCrop.separateSeed, emptySlots, curEmpty, seedsNow,
                            safeSell, !vacFullPlantTasks.isEmpty())) {
                for (RowProfile rp : profiles) {
                    if (rp.emptyCount() > 0) {
                        exhaustedPlantRows.remove(rp.rowBlk());
                    }
                }
                boolean fullOnlyFirst = !this.restockingSeedsForPlant && safeSell && !vacFullPlantTasks.isEmpty();
                if (tryInterruptForRollingPlant(mc, cfg, profiles, this.shiftDirection < 0, now, fullOnlyFirst)) {
                    this.clearLagPanicMode = false;
                    this.clearLagPlantOverrideUntilMs = now + 5000L;
                    appendFarmLog("[VACUUM_PLANT_FIRST] Tas terisi (" + emptySlots + " slot, bibit=" + seedsNow
                            + ", curEmpty=" + curEmpty + ", full5x5=" + fullOnlyFirst + ") -> PRIORITAS TANAM DULU!", false);
                    return;
                }
            }

            // C) Standard Vacuum Sell (with stale Phase.PLANT fixed; at 0 empty slots also allows selling whenever safeSell==true!)
            String sellCmd = pickSafePreSellCommand(mc, cfg, remMature, curEmpty, false, false, !vacPlantTasks.isEmpty());
            if (sellCmd == null && emptySlots == 0) {
                sellCmd = pickBestSellCommandForInventory(mc, cfg, !this.restockingSeedsForPlant && (curEmpty == 0 || safeSell));
            }
            if (sellCmd != null) {
                appendFarmLog("[VACUUM_SELL] Tas penuh (" + emptySlots + " slot) saat sedot -> /" + sellCmd, false);
                queueSmartSell(mc, sellCmd, emptySlots, now, FarmState.VACUUM_LOOT, true);
                return;
            }

            // D) CHANGED: Hard 0-slot invariant — NEVER fall through to chase floating loot with a 100% full inventory!
            if (emptySlots == 0) {
                LootScan curLootCheck = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);
                int totalFarmInv = countAllFarmItemsInventory(inv);
                AutoFarmLogic.ZeroSlotVacuumAction action = AutoFarmLogic.decideZeroSlotVacuumFallback(
                        this.restockingSeedsForPlant,
                        "HARVEST".equals(cfg.presetAutoFarmCycleMode),
                        activeCrop.separateSeed,
                        safeSell,
                        curEmpty,
                        seedsNow,
                        totalFarmInv,
                        curLootCheck.seedItems(),
                        offhandSeeds
                );
                if (action == AutoFarmLogic.ZeroSlotVacuumAction.STOP_NON_FARM) {
                    stop(mc, "§e✦ Auto Farm berhenti: Tas penuh oleh item non-farm!", true);
                    return;
                }
                if (action == AutoFarmLogic.ZeroSlotVacuumAction.SELL) {
                    String emCmd = pickBestSellCommandForInventory(mc, cfg, true);
                    if (emCmd != null) {
                        appendFarmLog("[VACUUM_0SLOT_SELL] Tas 0 slot -> jual paksa aman: /" + emCmd, false);
                        queueSmartSell(mc, emCmd, emptySlots, now, FarmState.VACUUM_LOOT, true);
                        return;
                    }
                }
                if (action == AutoFarmLogic.ZeroSlotVacuumAction.PLANT) {
                    for (RowProfile rp : profiles) {
                        if (rp.emptyCount() > 0) {
                            exhaustedPlantRows.remove(rp.rowBlk());
                        }
                    }
                    if (tryInterruptForRollingPlant(mc, cfg, profiles, this.shiftDirection < 0, now, false)) {
                        this.clearLagPanicMode = false;
                        this.clearLagPlantOverrideUntilMs = now + 5000L;
                        appendFarmLog("[VACUUM_0SLOT_PLANT] Tas 0 slot & kunci bibit -> tanam dulu (override 5s)!", false);
                        return;
                    }
                }
                // Guaranteed exit: never circle over drops with 0 empty slots!
                releaseKeys(mc, true, false);
                this.restockingSeedsForPlant = false;
                this.clearLagPanicMode = false;
                this.vacuumTargetEntityId = -1;
                appendFarmLog("[VACUUM_0SLOT_EXIT] Tas 0 slot tak bisa sedot -> keluar ke planner!", false);
                dispatchNextWorkTask(mc, cfg, now, false);
                return;
            }
        }

        // 2. Pindai SELURUH lahan P1–P2 setiap tick vacuum (0 penalti performa, semua loot kiri/kanan terdeteksi!)
        if (clSec >= 0 && clSec <= CLEARLAG_EMERGENCY_SEC && !clearLagPanicMode) {
            this.clearLagPanicMode = true;
            this.vacuumIgnoredEntities.clear();
        }
        LootScan scan = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);

        if (scan.drops().isEmpty()) {
            releaseKeys(mc, true, false);
            // CHANGED: Also handle 23..27s pre-ClearLag hold cleanly & throttle full-farm row scan to 500ms while waiting!
            if (clearLagPanicMode && AutoFarmLogic.shouldHoldNewHarvestBeforeClearLag(clSec, CLEARLAG_EMERGENCY_SEC, 5)) {
                this.vacuumTargetEntityId = -1;
                if ((now - lastVacuumRowScanMs) < 500L) {
                    applyFlyAltitudeControl(mc, cfg, false, now);
                    return;
                }
                lastVacuumRowScanMs = now;
                int seedsNow = countItemAllSlots(inv, activeCrop.seedItem);
                List<RowProfile> clProfiles = scanAllRowProfiles(mc);
                if (seedsNow > 0) {
                    List<WorkTask> clPlantTasks = buildPlantWorkTasks(
                            clProfiles, getEffectivePlantStep(cfg), false, this.shiftDirection < 0, false);
                    if (!clPlantTasks.isEmpty()) {
                        double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                        double curSh = sweepAlongX ? mc.player.getZ() : mc.player.getX();
                        WorkTask pTask = pickNearestTask(clPlantTasks, curSw, curSh);
                        this.clearLagPanicMode = false;
        this.clearLagPlantOverrideUntilMs = 0L;
                        appendFarmLog("[CLEARLAG_PLANT] Lantai bersih (CL " + clSec + "s) -> sambil tanam rows["
                                + pTask.rowLowBlk() + ".." + pTask.rowHighBlk() + "]", false);
                        notifyFarm(mc, "§b✦ Lantai bersih (CL " + clSec + "s) — sambil tanam!", 0xFF66EEFF, 3200L);
                        launchWorkTask(mc, cfg, pTask, now, false, false);
                        return;
                    }
                }
                int usableSlots = Math.max(6, countUsableCropSlots(inv, activeCrop));
                int effSafe = Math.min(cfg.presetAutoFarmSafeEmptySlots, Math.max(2, usableSlots / 3));
                if (emptySlots <= Math.max(effSafe + 2, usableSlots / 2)) {
                    int remMat = 0;
                    int curEmp = 0;
                    for (RowProfile rp : clProfiles) {
                        if (rp.isHarvestReady() && !isRowHarvestLocked(rp.rowBlk())) remMat += rp.matureCount();
                        if (!exhaustedPlantRows.contains(rp.rowBlk())) curEmp += rp.emptyCount();
                    }
                    String proSell = pickSafePreSellCommand(mc, cfg, remMat, curEmp, false, false, curEmp > 0);
                    if (proSell != null) {
                        appendFarmLog("[CLEARLAG_PROACTIVE_SELL] Tunggu CL " + clSec + "s -> jual dulu /" + proSell, false);
                        queueSmartSell(mc, proSell, emptySlots, now, FarmState.VACUUM_LOOT, true);
                        return;
                    }
                }
                applyFlyAltitudeControl(mc, cfg, false, now);
                return;
            }
            this.clearLagPanicMode = false;
        this.clearLagPlantOverrideUntilMs = 0L;
            this.vacuumTargetEntityId = -1;
            if (this.afkGuardCleanMode) {
                this.state = FarmState.GUARD_CLEAN_AND_SECURE;
                return;
            }
            dispatchNextWorkTask(mc, cfg, now, false);
            return;
        }

        // Reset timer inaktivitas setiap kali ada item yang berhasil tersedot (tidak memotong panen besar di tengah jalan!)
        if (vacuumLastEntityCount < 0 || scan.entityCount() < vacuumLastEntityCount) {
            vacuumLastPickupMs = now;
        }
        // CHANGED: Track live vacuumed floor crop items cleanly
        if (vacuumLastTotalItems > 0 && scan.totalItems() < vacuumLastTotalItems) {
            int picked = vacuumLastTotalItems - scan.totalItems();
            if (picked > 0 && picked <= 2560) {
                farmStats.addVacuumedItems(picked);
            }
        }
        vacuumLastTotalItems = scan.totalItems();
        vacuumLastEntityCount = scan.entityCount();

        if (!clearLagPanicMode && (now - vacuumLastPickupMs) > 12_000L) {
            releaseKeys(mc, true, false);
            this.vacuumTargetEntityId = -1;
            dispatchNextWorkTask(mc, cfg, now, false);
            return;
        }

        // 3. Pilih target loot (anti-goyang: abaikan item yg sudah di dalam radius hisap <=1.15 blk saat masih ada item di depan
        //    agar ping removal 1 tick tidak memicu kamera membanting 180° ke belakang!)
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        Vec3 vel = mc.player.getDeltaMovement();
        double speedSq = vel.x * vel.x + vel.z * vel.z;
        double headX;
        double headZ;
        if (speedSq > 0.01) {
            double sp = Math.sqrt(speedSq);
            headX = vel.x / sp;
            headZ = vel.z / sp;
        } else {
            double pYawRad = Math.toRadians(mc.player.getYRot());
            headX = -Math.sin(pYawRad);
            headZ = Math.cos(pYawRad);
        }

        List<LootDrop> candidates = new ArrayList<>();
        for (LootDrop d : scan.drops()) {
            if (Math.hypot(d.x() - px, d.z() - pz) > 1.15) {
                candidates.add(d);
            }
        }
        if (candidates.isEmpty()) {
            candidates = scan.drops();
        }

        LootDrop nearest = candidates.get(0);
        double bestScore = Double.POSITIVE_INFINITY;
        for (LootDrop d : candidates) {
            double tdx = d.x() - px;
            double tdz = d.z() - pz;
            double dDist = Math.hypot(tdx, tdz);
            double cosAng = (tdx * headX + tdz * headZ) / Math.max(0.001, dDist);
            double score = dDist * (1.0 + 0.45 * (1.0 - cosAng));
            if (score < bestScore) {
                bestScore = score;
                nearest = d;
            }
        }

        double dx = nearest.x() - px;
        double dz = nearest.z() - pz;
        double dist = Math.hypot(dx, dz);

        // Deteksi stuck berbasis PROGRES JARAK (aman untuk terbang 60–100 blok ke ujung lahan tanpa pernah salah-ban item jauh!)
        if (nearest.entityId() != vacuumTargetEntityId) {
            vacuumTargetEntityId = nearest.entityId();
            vacuumBestTargetDist = dist;
            vacuumLastProgressMs = now;
        } else {
            if (dist < vacuumBestTargetDist - 0.35) {
                vacuumBestTargetDist = dist;
                vacuumLastProgressMs = now;
            } else if ((now - vacuumLastProgressMs) > 2400L) {
                // CHANGED: Use 10s ban during ClearLag panic to stop wall-bashing loops on unreachable drops
                long banMs = AutoFarmLogic.computeVacuumBanMs(clearLagPanicMode);
                vacuumIgnoredEntities.put(nearest.entityId(), now + banMs);
                vacuumTargetEntityId = -1;
                vacuumBestTargetDist = Double.POSITIVE_INFINITY;
                return;
            }
        }

        // 4. CORRIDOR RAIL LOCK: jika ada >= 2 tumpukan loot sejajar di lajur lurus (sumbu sapu ladang),
        //    KUNCI kamera lurus sejajar lajur (0 goyangan kiri-kanan!) & geser halus pakai A/D hanya jika perlu!
        double pSweep = sweepAlongX ? px : pz;
        double pShift = sweepAlongX ? pz : px;
        double nSweep = sweepAlongX ? nearest.x() : nearest.z();
        double nShift = sweepAlongX ? nearest.z() : nearest.x();
        int laneDir = (nSweep >= pSweep) ? 1 : -1;

        double laneShiftSum = nShift;
        int laneCount = 1;
        double laneMaxFwd = Math.max(0.0, (nSweep - pSweep) * laneDir);
        for (LootDrop o : scan.drops()) {
            if (o.entityId() == nearest.entityId()) continue;
            double oSw = sweepAlongX ? o.x() : o.z();
            double oSh = sweepAlongX ? o.z() : o.x();
            double oFwd = (oSw - pSweep) * laneDir;
            double oLat = Math.abs(oSh - nShift);
            if (oFwd > 0.5 && oFwd <= 28.0 && oLat <= 1.65) {
                laneCount++;
                laneShiftSum += oSh;
                if (oFwd > laneMaxFwd) {
                    laneMaxFwd = oFwd;
                }
            }
        }

        boolean inStraightLane = (laneCount >= 2)
                && Math.abs(nShift - pShift) <= 2.4
                && ((nSweep - pSweep) * laneDir) > 0.3;

        boolean pressUp;
        boolean pressDown;
        boolean pressRight;
        boolean pressLeft;
        boolean allowSprint;

        if (inStraightLane) {
            float laneYaw = getSweepYaw(laneDir);
            applySmoothTrackingCamera(mc, laneYaw, 48.0F, 0.45F);

            double yawRad = Math.toRadians(laneYaw);
            double fwdX = -Math.sin(yawRad);
            double fwdZ = Math.cos(yawRad);
            double rightX = -Math.cos(yawRad);
            double rightZ = -Math.sin(yawRad);

            double avgCorridorShift = laneShiftSum / laneCount;
            // CHANGED: Tighten lateral clamp (±0.50) via AutoFarmLogic so high-speed Sprint-Fly never grazes outside pickup radius
            double targetShift = AutoFarmLogic.computeCorridorTargetShift(nShift, avgCorridorShift, 0.50);
            double latDx = sweepAlongX ? 0.0 : (targetShift - pShift);
            double latDz = sweepAlongX ? (targetShift - pShift) : 0.0;
            double latErr = latDx * rightX + latDz * rightZ;

            double velFwd = vel.x * fwdX + vel.z * fwdZ;
            double velLat = vel.x * rightX + vel.z * rightZ;
            boolean hasCont = laneMaxFwd > 2.5;
            double brake = hasCont ? 0.0 : (getCalibratedBrakeTicks(mc, cfg) * 0.45);
            double predFwd = laneMaxFwd - velFwd * brake;
            double predRight = latErr - velLat * 1.15;

            pressUp = hasCont || predFwd > 0.15;
            pressDown = false;
            // CHANGED: Tighten strafe deadzone to 0.25 blocks (max 0.75 total offset -> guaranteed pickup at 21.6 b/s)
            pressRight = predRight > 0.25;
            pressLeft = predRight < -0.25;
            allowSprint = pressUp && !"WALK".equals(cfg.presetAutoFarmMoveMode) && (hasCont || laneMaxFwd > 1.4);
        } else {
            // Mode bebas (item tunggal / pindah ke lajur samping 4–5 blok): gunakan titik look-ahead & bekukan kamera saat <1.8 blk!
            float rawYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            double rawRad = Math.toRadians(rawYaw);
            double rfX = -Math.sin(rawRad);
            double rfZ = Math.cos(rawRad);
            double rrX = -Math.cos(rawRad);
            double rrZ = -Math.sin(rawRad);

            double aimX = nearest.x();
            double aimZ = nearest.z();
            double bestAhead = dist;
            boolean hasContinuationAhead = false;
            for (LootDrop other : scan.drops()) {
                if (other.entityId() == nearest.entityId()) continue;
                double odx = other.x() - px;
                double odz = other.z() - pz;
                double oFwd = odx * rfX + odz * rfZ;
                double oLat = Math.abs(odx * rrX + odz * rrZ);
                if (oFwd > dist + 0.5 && oFwd < dist + 20.0 && oLat <= 1.8) {
                    hasContinuationAhead = true;
                    if (oFwd > bestAhead) {
                        bestAhead = oFwd;
                        aimX = other.x();
                        aimZ = other.z();
                    }
                }
            }

            // Saat jarak <1.8 blok ke item terakhir, BEKUKAN yaw kamera agar tidak banting 180° saat melintasinya!
            float desiredYaw = (dist < 1.8 && !hasContinuationAhead)
                    ? mc.player.getYRot()
                    : (float) Math.toDegrees(Math.atan2(-(aimX - px), (aimZ - pz)));
            applySmoothTrackingCamera(mc, desiredYaw, 50.0F, 0.55F);

            double yawRad = Math.toRadians(mc.player.getYRot());
            double fwdX = -Math.sin(yawRad);
            double fwdZ = Math.cos(yawRad);
            double rightX = -Math.cos(yawRad);
            double rightZ = -Math.sin(yawRad);

            double velFwd = vel.x * fwdX + vel.z * fwdZ;
            double velLat = vel.x * rightX + vel.z * rightZ;
            double alignCos = (speedSq > 0.04 && dist > 0.2)
                    ? ((dx * headX + dz * headZ) / Math.max(0.001, dist))
                    : 1.0;

            boolean sharpTurn = (speedSq > 0.12 && alignCos < 0.50 && dist < 6.0);
            double brake = (hasContinuationAhead && !sharpTurn) ? 0.0 : (getCalibratedBrakeTicks(mc, cfg) * 0.42);
            double predFwd = (dx * fwdX + dz * fwdZ) - velFwd * brake;
            double predRight = (dx * rightX + dz * rightZ) - velLat * Math.max(0.5, brake * 0.70);

            pressUp = (hasContinuationAhead && !sharpTurn) || predFwd > 0.10 || dist > 0.65;
            pressDown = !pressUp && predFwd < -0.18;
            pressRight = predRight > 0.22;
            pressLeft = predRight < -0.22;
            allowSprint = pressUp
                    && !sharpTurn
                    && !"WALK".equals(cfg.presetAutoFarmMoveMode)
                    && (hasContinuationAhead || dist > 1.35);
        }

        mc.options.keyUp.setDown(pressUp);
        mc.options.keyDown.setDown(pressDown);
        mc.options.keyRight.setDown(pressRight);
        mc.options.keyLeft.setDown(pressLeft);
        // CHANGED: Explicitly setSprinting(false) so releasing keySprint while holding W actually stops Sprint-Fly
        mc.options.keySprint.setDown(allowSprint);
        mc.player.setSprinting(allowSprint);
        applyFlyAltitudeControl(mc, cfg, false, now);
        keysControlled = true;
    }

    /**
     * Memutuskan apakah sisa loot di pita yang baru selesai ditanam perlu langsung disedot sekarang:
     * - Jika ada loot di sisi luar/tengah yang tidak akan dilewati lagi, ATAU total item >= 32,
     *   ATAU tidak ada baris panen bersebelahan yang belum dipanen -> langsung sedot!
     * - Jika hanya 1–2 tumpukan kecil tepat di tepi yang menempel baris panen berikutnya -> biarkan
     *   tersedot otomatis GRATIS saat panen baris berikutnya (hemat waktu balik 90 blok!).
     */
    private boolean shouldVacuumBandLeftover(Minecraft mc, WorkTask plantTask, LootScan leftover) {
        if (leftover.totalItems() >= 12) {
            return true;
        }
        int lowAdj = plantTask.rowLowBlk() - 1;
        int highAdj = plantTask.rowHighBlk() + 1;
        boolean pendingLow = hasAdjacentPendingHarvestRow(mc, lowAdj);
        boolean pendingHigh = hasAdjacentPendingHarvestRow(mc, highAdj);
        if (!pendingLow && !pendingHigh) {
            return true;
        }
        for (LootDrop d : leftover.drops()) {
            double sh = sweepAlongX ? d.z() : d.x();
            boolean nearPendingLow = pendingLow && Math.abs(sh - (lowAdj + 0.5)) <= 1.35;
            boolean nearPendingHigh = pendingHigh && Math.abs(sh - (highAdj + 0.5)) <= 1.35;
            if (!nearPendingLow && !nearPendingHigh) {
                return true; // Ada loot di sisi yang sudah tidak akan dilewati lagi -> wajib sedot sekarang!
            }
        }
        return false;
    }

    private boolean hasAdjacentPendingHarvestRow(Minecraft mc, int rowBlk) {
        int shMinBlk = (int) Math.floor(shiftMin);
        int shMaxBlk = (int) Math.ceil(shiftMax) - 1;
        if (rowBlk < shMinBlk || rowBlk > shMaxBlk || isRowHarvestLocked(rowBlk)) {
            return false;
        }
        int swMinBlk = (int) Math.floor(sweepMin);
        int swMaxBlk = (int) Math.ceil(sweepMax) - 1;
        int cropY = this.lockedFloorBlockY + 1;
        for (int s = swMinBlk; s <= swMaxBlk; s += 2) {
            int bx = sweepAlongX ? s : rowBlk;
            int bz = sweepAlongX ? rowBlk : s;
            BlockPos cp = new BlockPos(bx, cropY, bz);
            if (mc.level.hasChunkAt(cp) && isMatureCropState(mc.level.getBlockState(cp))) {
                return true;
            }
        }
        return false;
    }


    // ==================== CHANGED: DYNAMIC MULTI-FLOOR DETECTION & BFS VERTICAL TRANSIT ====================

    private record FloorTransitionPlan(
            int shaftX,
            int shaftZ,
            List<AutoFarmLogic.FloorWaypoint> toShaftWaypoints,
            List<AutoFarmLogic.FloorWaypoint> enterFarmWaypoints
    ) {
    }

    private boolean isInFloorTransitionState() {
        return state == FarmState.FLOOR_TRANSIT_TO_SHAFT
                || state == FarmState.FLOOR_TRANSIT_VERTICAL
                || state == FarmState.FLOOR_TRANSIT_ENTER_FARM;
    }

    private void resetMultiFloorSessionState() {
        this.visitedFloorYs.clear();
        this.completedFloorsCount = 0;
        this.totalMultiFloorHarvestTasks = 0;
        this.totalMultiFloorPlantTasks = 0;
        this.multiFloorVerticalDir = 1;
        this.targetFloorBlockY = Integer.MIN_VALUE;
        this.floorTargetFlyY = 0.0;
        this.floorShaftX = 0;
        this.floorShaftZ = 0;
        this.floorWaypoints.clear();
        this.floorExitWaypoints.clear();
        this.floorWaypointIdx = 0;
        this.floorTransitStartMs = 0L;
        this.floorLastProgressMs = 0L;
        this.floorBestProgressMetric = Double.POSITIVE_INFINITY;
        this.floorFlyToggleTick = 0;
        this.loopCyclesCompleted = 0;
        this.lastRegrowCheckMs = 0L;
        this.lastRegrowPct = 0;
        this.unstuckWaypoints.clear();
        this.unstuckWpIdx = 0;
        this.unstuckBreakPos = null;
        this.unstuckAttemptsInTask = 0;
        this.seedRescueActive = false;
        this.seedRescueOriginFloorY = Integer.MIN_VALUE;
        this.seedRescueTargetSeeds = 0;
        this.seedRescueHarvestedDonor = false;
        this.restockingSeedsForPlant = false;
        this.afkGuardCleanMode = false;
        this.unreachableFloorBackoffUntil.clear();
        this.consecutiveNoShaftFailures = 0;
        this.lastDoorOpenClickMs = 0L;
        this.doorAimOffsetIdx = 0;
        this.doorAimTargetX = Integer.MIN_VALUE;
        this.doorClickAttempts = 0;
        this.doorSkipUntilMs.clear();
        this.waitedForMayfly = false;
        this.stateAfterEnsureMoveMode = FarmState.IDLE;
        this.dispatchAfterEnsureMoveMode = false;
        this.dispatchInitialAfterEnsure = false;
        this.flyCmdAttempts = 0;
        this.flyLiftoffTicks = 0;
        this.approachWaypoints.clear();
        this.approachWpIdx = 0;
    }

    /**
     * Dynamically scans floors above and below within +-64 Y (zero hardcoded Y spacing),
     * picks the best unvisited workable floor (UP first, then DOWN), finds the shortest
     * unobstructed vertical shaft via 2D BFS, and enters the explicit multi-floor state machine.
     */
    private boolean tryStartMultiFloorTransition(Minecraft mc, ModConfig cfg, long now, boolean fromInitialStart) {
        if (mc == null || mc.level == null || mc.player == null || !cfg.presetAutoFarmMultiFloor) {
            return false;
        }
        this.visitedFloorYs.add(this.lockedFloorBlockY);

        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();

        List<Integer> workableFloors = scanDynamicWorkableFloorYs(mc, cfg, rawMinX, rawMaxX, rawMinZ, rawMaxZ);
        if (workableFloors.isEmpty()) {
            return false;
        }

        // CHANGED: Respect unreachable backoff & cap failed BFS attempts to max 2 per tick to guarantee 0 render-thread freeze!
        Set<Integer> attemptVisited = new HashSet<>(this.visitedFloorYs);
        int bfsAttempts = 0;
        while (bfsAttempts < 2) {
            int nextY = AutoFarmLogic.chooseNextFloorY(
                    workableFloors, attemptVisited, this.lockedFloorBlockY, this.multiFloorVerticalDir);
            if (nextY == Integer.MIN_VALUE) {
                return false;
            }
            attemptVisited.add(nextY);
            Long coolUntil = this.unreachableFloorBackoffUntil.get(nextY);
            if (coolUntil != null && now < coolUntil) {
                continue;
            }
            bfsAttempts++;

            FloorTransitionPlan plan = findBestFloorTransitionPath(mc, cfg, this.lockedFloorBlockY, nextY);
            if (plan == null) {
                this.visitedFloorYs.add(nextY);
                this.consecutiveNoShaftFailures++;
                this.unreachableFloorBackoffUntil.put(nextY, now + AutoFarmLogic.computeNoShaftBackoffMs(this.consecutiveNoShaftFailures));
                appendFarmLog(String.format(
                        "[MULTI_FLOOR_NO_SHAFT] Lantai Y=%d siap tapi belum ada jalur terbuka dari Y=%d (margin +-%d blk)",
                        nextY, this.lockedFloorBlockY, MULTI_FLOOR_SHAFT_MARGIN
                ), false);
                continue;
            }
            this.consecutiveNoShaftFailures = 0;

            if (!fromInitialStart) {
                this.completedFloorsCount++;
                this.totalMultiFloorHarvestTasks += this.completedHarvestTasks;
                this.totalMultiFloorPlantTasks += this.completedPlantTasks;
                // CHANGED: Record completed floor & persist lifetime stats before transitioning floors
                farmStats.incrementFloorCompleted();
                farmStats.save();
            }

            this.multiFloorVerticalDir = (nextY > this.lockedFloorBlockY) ? 1 : -1;
            this.targetFloorBlockY = nextY;
            this.floorShaftX = plan.shaftX();
            this.floorShaftZ = plan.shaftZ();

            double nextCeilY = findCeilingClearanceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, nextY);
            boolean fullMoney = isFullMoneyMode(cfg);
            double nextMinSafe = (nextY + 1.0) + (fullMoney ? 0.14 : 0.22);
            double nextMaxFly = Math.max(nextMinSafe + 0.15, Math.min((nextY + 1.0) + 1.45, nextCeilY - 1.92));
            double nextOptOffset = fullMoney ? 0.20 : 0.42;
            this.floorTargetFlyY = Math.max(nextMinSafe, Math.min(nextMaxFly, (nextY + 1.0) + nextOptOffset));

            this.floorWaypoints.clear();
            this.floorWaypoints.addAll(plan.toShaftWaypoints());
            this.floorExitWaypoints.clear();
            this.floorExitWaypoints.addAll(plan.enterFarmWaypoints());
            this.floorWaypointIdx = 0;
            this.floorTransitStartMs = now;
            this.floorLastProgressMs = now;
            this.floorBestProgressMetric = Double.POSITIVE_INFINITY;
            this.floorFlyToggleTick = 0;
            this.activeTask = null;
            releaseKeys(mc, true, false);

            String dirText = (nextY > this.lockedFloorBlockY) ? "NAIK" : "TURUN";
            appendFarmLog(String.format(
                    "[MULTI_FLOOR_TRANSIT] %s Y=%d -> Y=%d (dY=%+d) | shaft=(%d,%d) wpIn=%d wpOut=%d | workable=%s",
                    dirText, this.lockedFloorBlockY, nextY, (nextY - this.lockedFloorBlockY),
                    this.floorShaftX, this.floorShaftZ,
                    this.floorWaypoints.size(), this.floorExitWaypoints.size(), workableFloors
            ), false);
            notifyFarm(mc,
                    String.format("§b✦ Auto Lantai: %s ke Y=%d (jalur %d,%d)!",
                            dirText, nextY, this.floorShaftX, this.floorShaftZ),
                    0xFF66EEFF, 4500L);

            double distToShaft = Math.hypot((this.floorShaftX + 0.5) - mc.player.getX(),
                    (this.floorShaftZ + 0.5) - mc.player.getZ());
            if (distToShaft <= 0.35 && this.floorWaypoints.size() <= 1) {
                this.state = FarmState.FLOOR_TRANSIT_VERTICAL;
            } else {
                this.state = FarmState.FLOOR_TRANSIT_TO_SHAFT;
            }
            return true;
        }
        // CHANGED: Return false when BFS attempt cap (2) is reached without finding a reachable shaft
        return false;
    }

    /**
     * Dynamically scans vertical slice [currentFloorY - 64 .. currentFloorY + 64] on a sampled XZ grid
     * inside P1..P2 using reused MutableBlockPos (zero per-block allocations, <1.5ms total).
     */
    private List<Integer> scanDynamicWorkableFloorYs(
            Minecraft mc,
            ModConfig cfg,
            int minX,
            int maxX,
            int minZ,
            int maxZ
    ) {
        int widthX = Math.max(1, maxX - minX + 1);
        int lengthZ = Math.max(1, maxZ - minZ + 1);
        int stepX = Math.max(1, widthX / 12);
        int stepZ = Math.max(1, lengthZ / 12);

        List<int[]> sampleCols = new ArrayList<>();
        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                floorScanMutPos.set(x, this.lockedFloorBlockY, z);
                if (mc.level.hasChunkAt(floorScanMutPos)) {
                    sampleCols.add(new int[]{x, z});
                }
            }
        }
        if (sampleCols.isEmpty()) {
            return new ArrayList<>();
        }

        int scanMinY = Math.max(-64, this.lockedFloorBlockY - MULTI_FLOOR_SCAN_RANGE_Y);
        int scanMaxY = Math.min(319, this.lockedFloorBlockY + MULTI_FLOOR_SCAN_RANGE_Y);

        Map<Integer, Integer> farmlandCounts = new HashMap<>();
        Map<Integer, Integer> matureCounts = new HashMap<>();
        Map<Integer, Integer> emptyCounts = new HashMap<>();

        for (int y = scanMinY; y <= scanMaxY; y++) {
            int farmCnt = 0;
            int matCnt = 0;
            int empCnt = 0;
            for (int[] col : sampleCols) {
                int x = col[0];
                int z = col[1];
                floorScanMutPos.set(x, y, z);
                BlockState fst = mc.level.getBlockState(floorScanMutPos);
                if (!fst.is(Blocks.FARMLAND) && !fst.is(Blocks.SOUL_SAND)) {
                    continue;
                }
                farmCnt++;
                floorScanMutPos2.set(x, y + 1, z);
                BlockState cst = mc.level.getBlockState(floorScanMutPos2);
                if (isCropState(cst)) {
                    if (isMatureCropState(cst)) {
                        matCnt++;
                    }
                } else if (cst.isAir()) {
                    empCnt++;
                }
            }
            if (farmCnt > 0) {
                farmlandCounts.put(y, farmCnt);
                matureCounts.put(y, matCnt);
                emptyCounts.put(y, empCnt);
            }
        }

        int minSamples = Math.max(3, sampleCols.size() / 8);
        List<Integer> distinctFloors = AutoFarmLogic.clusterDetectedFloorYs(farmlandCounts, minSamples);
        Inventory inv = mc.player.getInventory();
        boolean hasAnySeed = hasAnyFarmSeedInInventory(inv);

        List<Integer> workable = new ArrayList<>();
        for (int y : distinctFloors) {
            if (Math.abs(y - this.lockedFloorBlockY) < 3) {
                continue;
            }
            int farmCnt = farmlandCounts.getOrDefault(y, 0);
            int mat = matureCounts.getOrDefault(y, 0);
            int emp = emptyCounts.getOrDefault(y, 0);
            // CHANGED: Pass sampled farmland count + UI Matang% so Multi-Floor NEVER jumps to unripe floors!
            if (AutoFarmLogic.isFloorWorkableForMode(
                    cfg.presetAutoFarmCycleMode, farmCnt, mat, emp, cfg.presetAutoFarmLoopMinMaturePct, hasAnySeed)) {
                workable.add(y);
            }
        }
        return workable;
    }

    private boolean hasAnyFarmSeedInInventory(Inventory inv) {
        for (CropKind kind : CropKind.values()) {
            if (countItemAllSlots(inv, kind.seedItem) > 0) {
                return true;
            }
        }
        return false;
    }

    // CHANGED: Hand-openable Doors, Trapdoors, & Fence Gates are treated as passable (auto-opened during transit!)
    private boolean isHandOpenableDoorLike(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        boolean isDoor = b instanceof DoorBlock;
        boolean isTrap = b instanceof TrapDoorBlock;
        boolean isGate = b instanceof FenceGateBlock;
        boolean isIron = st.is(Blocks.IRON_DOOR) || st.is(Blocks.IRON_TRAPDOOR);
        return AutoFarmLogic.isOpenableByHand(isDoor, isTrap, isGate, isIron);
    }

    private boolean isClosedHandOpenable(BlockState st) {
        if (!isHandOpenableDoorLike(st)) return false;
        Block b = st.getBlock();
        if (b instanceof DoorBlock) {
            return st.hasProperty(DoorBlock.OPEN) && !st.getValue(DoorBlock.OPEN);
        }
        if (b instanceof TrapDoorBlock) {
            return st.hasProperty(TrapDoorBlock.OPEN) && !st.getValue(TrapDoorBlock.OPEN);
        }
        if (b instanceof FenceGateBlock) {
            return st.hasProperty(FenceGateBlock.OPEN) && !st.getValue(FenceGateBlock.OPEN);
        }
        return false;
    }

    // CHANGED: Horizontal door check EXCLUDES flat TrapDoorBlock (so water-cover trapdoors in farmland are NEVER opened!)
    private boolean isClosedHorizontalDoorOrGate(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        boolean isDoor = b instanceof DoorBlock;
        boolean isGate = b instanceof FenceGateBlock;
        boolean isIron = st.is(Blocks.IRON_DOOR);
        if (!AutoFarmLogic.isHorizontalDoorOrGate(isDoor, isGate, isIron)) {
            return false;
        }
        if (b instanceof DoorBlock) {
            return st.hasProperty(DoorBlock.OPEN) && !st.getValue(DoorBlock.OPEN);
        }
        return st.hasProperty(FenceGateBlock.OPEN) && !st.getValue(FenceGateBlock.OPEN);
    }

    private boolean isPassableForFloorTransit(Minecraft mc, int x, int y, int z) {
        floorScanMutPos.set(x, y, z);
        if (!mc.level.hasChunkAt(floorScanMutPos)) {
            return false;
        }
        BlockState st = mc.level.getBlockState(floorScanMutPos);
        if (st.isAir() || isCropState(st) || !st.blocksMotion()) {
            return true;
        }
        if (isHandOpenableDoorLike(st)) {
            // Never treat a trapdoor covering a water channel as a vertical drop shaft!
            if (st.getBlock() instanceof TrapDoorBlock) {
                floorScanMutPos2.set(x, y - 1, z);
                BlockState below = mc.level.getBlockState(floorScanMutPos2);
                if (below.is(Blocks.WATER) || !below.getFluidState().isEmpty()) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private boolean isPassableHorizontalTransit(Minecraft mc, int x, int y, int z) {
        floorScanMutPos.set(x, y, z);
        if (!mc.level.hasChunkAt(floorScanMutPos)) {
            return false;
        }
        BlockState st = mc.level.getBlockState(floorScanMutPos);
        if (st.isAir() || isCropState(st) || !st.blocksMotion()) {
            return true;
        }
        Block b = st.getBlock();
        return AutoFarmLogic.isHorizontalDoorOrGate(b instanceof DoorBlock, b instanceof FenceGateBlock, st.is(Blocks.IRON_DOOR));
    }

    private boolean isHorizontallyWalkableOnFloor(Minecraft mc, int x, int z, int floorY) {
        return isPassableHorizontalTransit(mc, x, floorY + 1, z)
                && isPassableHorizontalTransit(mc, x, floorY + 2, z);
    }

    private boolean isVerticalShaftClear(Minecraft mc, int x, int z, int curFloorY, int tgtFloorY) {
        // CHANGED: Fast-reject barrier layer (curFloorY when going down, curFloorY+3 when going up) in 1 lookup!
        int fastCheckY = (tgtFloorY < curFloorY) ? curFloorY : (curFloorY + 3);
        if (!isPassableForFloorTransit(mc, x, fastCheckY, z)) {
            return false;
        }
        int yLow = Math.min(curFloorY, tgtFloorY) + 1;
        int yHigh = Math.max(curFloorY, tgtFloorY) + 2;
        for (int y = yLow; y <= yHigh; y++) {
            if (y == fastCheckY) continue;
            if (!isPassableForFloorTransit(mc, x, y, z)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Finds the shortest unobstructed path on curFloorY to a valid vertical shaft connecting
     * curFloorY and tgtFloorY, plus an entry path from the shaft back into P1..P2 on tgtFloorY.
     * Supports internal shafts, perimeter/glass walkways, open edges, water lifts, and ladders.
     */
    private FloorTransitionPlan findBestFloorTransitionPath(Minecraft mc, ModConfig cfg, int curFloorY, int tgtFloorY) {
        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();

        int margin = MULTI_FLOOR_SHAFT_MARGIN;
        int gridMinX = rawMinX - margin;
        int gridMaxX = rawMaxX + margin;
        int gridMinZ = rawMinZ - margin;
        int gridMaxZ = rawMaxZ + margin;

        int gridW = gridMaxX - gridMinX + 1;
        int gridH = gridMaxZ - gridMinZ + 1;
        if (gridW * gridH > 65_536) {
            margin = 3;
            gridMinX = rawMinX - margin;
            gridMaxX = rawMaxX + margin;
            gridMinZ = rawMinZ - margin;
            gridMaxZ = rawMaxZ + margin;
            gridW = gridMaxX - gridMinX + 1;
            gridH = gridMaxZ - gridMinZ + 1;
            if (gridW * gridH > 90_000) {
                return null;
            }
        }

        int totalCells = gridW * gridH;
        int startX = Math.max(gridMinX, Math.min(gridMaxX, mc.player.getBlockX()));
        int startZ = Math.max(gridMinZ, Math.min(gridMaxZ, mc.player.getBlockZ()));

        int[] dist = new int[totalCells];
        int[] parent = new int[totalCells];
        Arrays.fill(dist, -1);
        Arrays.fill(parent, -1);

        int startIdx = (startX - gridMinX) + (startZ - gridMinZ) * gridW;
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        dist[startIdx] = 0;
        queue.add(startIdx);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};

        int bestShaftIdx = -1;
        double bestShaftScore = Double.POSITIVE_INFINITY;
        List<AutoFarmLogic.FloorWaypoint> bestEntryPath = null;
        int visitedNodes = 0;
        // CHANGED: Hard 20ms render-thread wall-clock budget + 12k node cap prevents any client freeze/crash
        long bfsStartNs = System.nanoTime();

        while (!queue.isEmpty() && visitedNodes < 12_000) {
            if ((visitedNodes & 255) == 0 && (System.nanoTime() - bfsStartNs) > MULTI_FLOOR_BFS_BUDGET_NS) {
                break;
            }
            int idx = queue.poll();
            int curDist = dist[idx];
            if (bestShaftIdx >= 0 && curDist > bestShaftScore + 6.0) {
                break;
            }
            visitedNodes++;
            int cx = gridMinX + (idx % gridW);
            int cz = gridMinZ + (idx / gridW);

            if (isVerticalShaftClear(mc, cx, cz, curFloorY, tgtFloorY)) {
                boolean insideFarm = (cx >= rawMinX && cx <= rawMaxX && cz >= rawMinZ && cz <= rawMaxZ);
                int clearNeighbors = 0;
                for (int k = 0; k < 4; k++) {
                    if (isVerticalShaftClear(mc, cx + dx4[k], cz + dz4[k], curFloorY, tgtFloorY)) {
                        clearNeighbors++;
                    }
                }
                double candScore = AutoFarmLogic.scoreShaftCandidate(curDist, clearNeighbors, insideFarm);
                if (candScore < bestShaftScore) {
                    List<AutoFarmLogic.FloorWaypoint> entryPath = insideFarm
                            ? new ArrayList<>()
                            : findTargetFloorEntryPath(mc, cx, cz, tgtFloorY, rawMinX, rawMaxX, rawMinZ, rawMaxZ,
                                    gridMinX, gridMaxX, gridMinZ, gridMaxZ);
                    if (entryPath != null) {
                        bestShaftScore = candScore;
                        bestShaftIdx = idx;
                        bestEntryPath = entryPath;
                    }
                }
            }

            for (int k = 0; k < 4; k++) {
                int nx = cx + dx4[k];
                int nz = cz + dz4[k];
                if (nx < gridMinX || nx > gridMaxX || nz < gridMinZ || nz > gridMaxZ) {
                    continue;
                }
                int nIdx = (nx - gridMinX) + (nz - gridMinZ) * gridW;
                if (dist[nIdx] != -1) {
                    continue;
                }
                if (!isHorizontallyWalkableOnFloor(mc, nx, nz, curFloorY)) {
                    continue;
                }
                dist[nIdx] = curDist + 1;
                parent[nIdx] = idx;
                queue.add(nIdx);
            }
        }

        if (bestShaftIdx < 0 || bestEntryPath == null) {
            return null;
        }

        List<AutoFarmLogic.FloorWaypoint> rawToShaft = new ArrayList<>();
        int trace = bestShaftIdx;
        while (trace >= 0) {
            int tx = gridMinX + (trace % gridW);
            int tz = gridMinZ + (trace / gridW);
            rawToShaft.add(new AutoFarmLogic.FloorWaypoint(tx, tz));
            trace = parent[trace];
        }
        Collections.reverse(rawToShaft);
        List<AutoFarmLogic.FloorWaypoint> simplifiedToShaft = AutoFarmLogic.simplifyWaypoints(rawToShaft);
        if (simplifiedToShaft.size() > 1) {
            simplifiedToShaft.remove(0);
        }

        int sx = gridMinX + (bestShaftIdx % gridW);
        int sz = gridMinZ + (bestShaftIdx / gridW);
        return new FloorTransitionPlan(sx, sz, simplifiedToShaft, bestEntryPath);
    }

    /**
     * Quick bounded BFS on tgtFloorY from shaft (sx, sz) back into the nearest passable cell inside P1..P2.
     */
    private List<AutoFarmLogic.FloorWaypoint> findTargetFloorEntryPath(
            Minecraft mc,
            int sx,
            int sz,
            int tgtFloorY,
            int rawMinX,
            int rawMaxX,
            int rawMinZ,
            int rawMaxZ,
            int gridMinX,
            int gridMaxX,
            int gridMinZ,
            int gridMaxZ
    ) {
        if (sx >= rawMinX && sx <= rawMaxX && sz >= rawMinZ && sz <= rawMaxZ) {
            return new ArrayList<>();
        }
        int gridW = gridMaxX - gridMinX + 1;
        int startIdx = (sx - gridMinX) + (sz - gridMinZ) * gridW;

        Map<Integer, Integer> parentMap = new HashMap<>();
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        parentMap.put(startIdx, -1);
        queue.add(startIdx);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};
        int goalIdx = -1;
        int expanded = 0;

        while (!queue.isEmpty() && expanded < 2500) {
            int idx = queue.poll();
            expanded++;
            int cx = gridMinX + (idx % gridW);
            int cz = gridMinZ + (idx / gridW);

            if (cx >= rawMinX && cx <= rawMaxX && cz >= rawMinZ && cz <= rawMaxZ) {
                goalIdx = idx;
                break;
            }
            for (int k = 0; k < 4; k++) {
                int nx = cx + dx4[k];
                int nz = cz + dz4[k];
                if (nx < gridMinX || nx > gridMaxX || nz < gridMinZ || nz > gridMaxZ) {
                    continue;
                }
                int nIdx = (nx - gridMinX) + (nz - gridMinZ) * gridW;
                if (parentMap.containsKey(nIdx)) {
                    continue;
                }
                if (!isHorizontallyWalkableOnFloor(mc, nx, nz, tgtFloorY)) {
                    continue;
                }
                parentMap.put(nIdx, idx);
                queue.add(nIdx);
            }
        }

        if (goalIdx < 0) {
            return null;
        }
        List<AutoFarmLogic.FloorWaypoint> rawPath = new ArrayList<>();
        int trace = goalIdx;
        while (trace >= 0) {
            int tx = gridMinX + (trace % gridW);
            int tz = gridMinZ + (trace / gridW);
            rawPath.add(new AutoFarmLogic.FloorWaypoint(tx, tz));
            trace = parentMap.getOrDefault(trace, -1);
        }
        Collections.reverse(rawPath);
        // CHANGED: Keep the tile BEFORE, AT, and AFTER any DoorBlock/FenceGateBlock so character aligns dead-straight through doorway!
        Set<Integer> keepIdx = new HashSet<>();
        for (int i = 0; i < rawPath.size(); i++) {
            AutoFarmLogic.FloorWaypoint w = rawPath.get(i);
            floorScanMutPos.set(w.x(), tgtFloorY + 1, w.z());
            if (mc.level.hasChunkAt(floorScanMutPos)) {
                Block b = mc.level.getBlockState(floorScanMutPos).getBlock();
                if (b instanceof DoorBlock || b instanceof FenceGateBlock) {
                    if (i > 0) keepIdx.add(i - 1);
                    keepIdx.add(i);
                    if (i + 1 < rawPath.size()) keepIdx.add(i + 1);
                }
            }
        }
        List<AutoFarmLogic.FloorWaypoint> simp = AutoFarmLogic.simplifyWaypointsPreservingIndices(rawPath, keepIdx);
        if (simp.size() > 1) {
            simp.remove(0);
        }
        return simp;
    }

    /**
     * Explicit handler for FLOOR_TRANSIT_TO_SHAFT and FLOOR_TRANSIT_ENTER_FARM.
     */
    private void tickFloorTransitHorizontal(Minecraft mc, ModConfig cfg, long now, boolean enteringTargetFarm) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);

        List<AutoFarmLogic.FloorWaypoint> list = enteringTargetFarm ? this.floorExitWaypoints : this.floorWaypoints;
        if (list.isEmpty() || this.floorWaypointIdx >= list.size()) {
            releaseKeys(mc, true, false);
            if (enteringTargetFarm) {
                beginNextFloorSession(mc, cfg, now);
            } else {
                this.floorLastProgressMs = now;
                this.floorBestProgressMetric = Double.POSITIVE_INFINITY;
                this.floorFlyToggleTick = 0;
                this.state = FarmState.FLOOR_TRANSIT_VERTICAL;
            }
            return;
        }

        AutoFarmLogic.FloorWaypoint wp = list.get(this.floorWaypointIdx);
        double[] safePt = resolveDoorSafeTargetXZ(mc, wp.x(), wp.z(), this.lockedFloorBlockY);
        double tx = safePt[0];
        double tz = safePt[1];
        double dx = tx - mc.player.getX();
        double dz = tz - mc.player.getZ();
        double dist = Math.hypot(dx, dz);

        boolean isLast = (this.floorWaypointIdx == list.size() - 1);
        Vec3 vel = mc.player.getDeltaMovement();
        double hSpeed = Math.hypot(vel.x, vel.z);

        // CHANGED: Open any closed door/fence gate BEFORE checking horizontal stuck timeout!
        if (tryAutoOpenDoorAlongHorizontal(mc, tx, tz, now)) {
            return;
        }

        if (dist < this.floorBestProgressMetric - 0.25) {
            this.floorBestProgressMetric = dist;
            this.floorLastProgressMs = now;
        } else if ((now - this.floorLastProgressMs) > 6000L) {
            if (tryEnterUnstuckRecovery(mc, cfg, this.state, tx, tz, now)) {
                this.floorLastProgressMs = now;
                return;
            }
            releaseKeys(mc, true, false);
            appendFarmLog("[MULTI_FLOOR_STUCK_HORIZ] Tertahan menuju waypoint (" + wp.x() + "," + wp.z() + ")!", false);
            stop(mc, "§e✦ Auto Lantai berhenti: Jalur menuju tangga/lubang lantai terhalang!", true);
            return;
        }

        double arriveTol = isLast ? (enteringTargetFarm ? 0.38 : 0.22) : 0.75;
        boolean speedOk = !isLast || hSpeed <= 0.14 || (now - this.floorTransitStartMs) > 4000L;
        if (dist <= arriveTol && speedOk) {
            this.floorWaypointIdx++;
            this.floorBestProgressMetric = Double.POSITIVE_INFINITY;
            this.floorLastProgressMs = now;
            if (this.floorWaypointIdx >= list.size()) {
                releaseKeys(mc, true, false);
                if (enteringTargetFarm) {
                    beginNextFloorSession(mc, cfg, now);
                } else {
                    this.floorFlyToggleTick = 0;
                    this.state = FarmState.FLOOR_TRANSIT_VERTICAL;
                }
            }
            return;
        }

        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        applySmoothTrackingCamera(mc, desiredYaw, 20.0F, 0.55F);

        double yawRad = Math.toRadians(mc.player.getYRot());
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        double errFwd = dx * fwdX + dz * fwdZ;
        double errRight = dx * rightX + dz * rightZ;
        double velFwd = vel.x * fwdX + vel.z * fwdZ;
        double velRight = vel.x * rightX + vel.z * rightZ;
        double brake = isLast ? (getCalibratedBrakeTicks(mc, cfg) * 0.85) : (getCalibratedBrakeTicks(mc, cfg) * 0.45);
        double predFwd = errFwd - velFwd * brake;
        double predRight = errRight - velRight * brake;

        boolean pressUp = predFwd > 0.10;
        boolean allowSprint = pressUp
                && !"WALK".equals(cfg.presetAutoFarmMoveMode)
                && Math.abs(errRight) < 1.0
                && (!isLast || dist > getCalibratedSprintLead(mc, cfg));

        mc.options.keyUp.setDown(pressUp);
        mc.options.keyDown.setDown(predFwd < -0.12);
        mc.options.keyRight.setDown(predRight > 0.10);
        mc.options.keyLeft.setDown(predRight < -0.10);
        mc.options.keySprint.setDown(allowSprint);
        mc.player.setSprinting(allowSprint);
        applyFlyAltitudeControl(mc, cfg, false, now);
        keysControlled = true;
    }

    /**
     * Explicit handler for FLOOR_TRANSIT_VERTICAL: centers strictly on the vertical shaft
     * and smoothly ascends/descends to targetFloorBlockY (supports /fly, water lift, ladder, & gravity drop).
     */
    private void tickFloorTransitVertical(Minecraft mc, ModConfig cfg, long now) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.player.setSprinting(false);

        double curX = mc.player.getX();
        double curY = mc.player.getY();
        double curZ = mc.player.getZ();
        double targetY = this.floorTargetFlyY;
        double errY = targetY - curY;
        boolean goingUp = errY > 0.0;

        Vec3 vel = mc.player.getDeltaMovement();
        double velY = vel.y;

        double dx = (this.floorShaftX + 0.5) - curX;
        double dz = (this.floorShaftZ + 0.5) - curZ;
        double yawRad = Math.toRadians(mc.player.getYRot());
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);
        double predFwd = (dx * fwdX + dz * fwdZ) - (vel.x * fwdX + vel.z * fwdZ) * 2.0;
        double predRight = (dx * rightX + dz * rightZ) - (vel.x * rightX + vel.z * rightZ) * 2.0;

        mc.options.keyUp.setDown(predFwd > 0.08);
        mc.options.keyDown.setDown(predFwd < -0.08);
        mc.options.keyRight.setDown(predRight > 0.08);
        mc.options.keyLeft.setDown(predRight < -0.08);
        keysControlled = true;

        boolean isFlying = mc.player.getAbilities().flying;
        boolean arrived = Math.abs(errY) <= 0.25 && Math.abs(velY) <= 0.14;
        if (!isFlying && !goingUp && Math.abs(curY - (this.targetFloorBlockY + 1.0)) <= 0.45 && Math.abs(velY) <= 0.06) {
            arrived = true;
        }

        if (arrived) {
            releaseKeys(mc, true, false);
            this.lockedFloorBlockY = this.targetFloorBlockY;
            this.lockedFloorY = this.targetFloorBlockY + 1.0;
            this.lockedFlyY = this.floorTargetFlyY;
            this.floorWaypointIdx = 0;
            this.floorBestProgressMetric = Double.POSITIVE_INFINITY;
            this.floorLastProgressMs = now;
            if (!this.floorExitWaypoints.isEmpty()) {
                this.state = FarmState.FLOOR_TRANSIT_ENTER_FARM;
            } else {
                beginNextFloorSession(mc, cfg, now);
            }
            return;
        }

        double absErrY = Math.abs(errY);
        if (absErrY < this.floorBestProgressMetric - 0.30) {
            this.floorBestProgressMetric = absErrY;
            this.floorLastProgressMs = now;
        } else if ((now - this.floorLastProgressMs) > 6500L) {
            releaseKeys(mc, true, false);
            appendFarmLog("[MULTI_FLOOR_STUCK_VERT] Tertahan di Y=" + String.format("%.2f", curY)
                    + " menuju Y=" + String.format("%.2f", targetY), false);
            stop(mc, "§e✦ Auto Lantai berhenti: Karakter tertahan saat naik/turun lantai!", true);
            return;
        }

        // CHANGED: Automatically open any closed trapdoor/door/gate directly above or below us in the shaft!
        if (tryAutoOpenDoorInVerticalShaft(mc, goingUp, now)) {
            return;
        }

        if (isFlying) {
            double predY = curY + velY * 2.2;
            if (predY < targetY - 0.12) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
            } else if (predY > targetY + 0.12) {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(true);
            } else {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(false);
            }
        } else {
            floorScanMutPos.set(mc.player.getBlockX(), mc.player.getBlockY(), mc.player.getBlockZ());
            BlockState atBody = mc.level.getBlockState(floorScanMutPos);
            boolean inClimbOrWater = atBody.is(Blocks.WATER) || !atBody.getFluidState().isEmpty()
                    || atBody.is(Blocks.LADDER) || atBody.is(Blocks.VINE);
            if (goingUp) {
                if (inClimbOrWater) {
                    mc.options.keyShift.setDown(false);
                    mc.options.keyJump.setDown(true);
                } else if (mc.player.getAbilities().mayfly) {
                    floorFlyToggleTick++;
                    mc.options.keyShift.setDown(false);
                    mc.options.keyJump.setDown((floorFlyToggleTick % 3) != 0);
                } else {
                    releaseKeys(mc, true, false);
                    stop(mc, "§e✦ Auto Lantai berhenti: Aktifkan /fly atau gunakan tangga/lift air untuk naik ke Y="
                            + this.targetFloorBlockY + "!", true);
                }
            } else {
                mc.options.keyJump.setDown(false);
                mc.options.keyShift.setDown(false);
            }
        }
    }

    /**
     * Re-initializes floor-specific geometry, obstacle map, ceiling fly height, crop type,
     * and Full Money dual-tools on the newly reached floor while preserving multi-floor session progress.
     */
    private void beginNextFloorSession(Minecraft mc, ModConfig cfg, long now) {
        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();

        double px = mc.player.getX();
        double pz = mc.player.getZ();

        this.lockedFloorBlockY = (this.targetFloorBlockY != Integer.MIN_VALUE)
                ? this.targetFloorBlockY
                : (int) Math.floor(findFloorSurfaceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ) - 0.5);
        this.lockedFloorY = this.lockedFloorBlockY + 1.0;
        buildFloorObstacleMap(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);

        double ceilingY = findCeilingClearanceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);
        boolean fullMoney = isFullMoneyMode(cfg);
        double minSafeFlyY = this.lockedFloorY + 0.34;
        this.lockedMaxFlyY = Math.max(minSafeFlyY + 0.18, Math.min(this.lockedFloorY + 1.45, ceilingY - 1.92));
        double optimalOffset = fullMoney ? 0.40 : 0.48;
        this.lockedFlyY = Math.max(minSafeFlyY, Math.min(this.lockedMaxFlyY, this.lockedFloorY + optimalOffset));
        this.wasJumpDown = mc.options.keyJump.isDown();
        this.lastJumpReleaseMs = 0L;
        this.unstuckAttemptsInTask = 0;

        double pSweep = sweepAlongX ? px : pz;
        double pShift = sweepAlongX ? pz : px;
        this.sweepStartDir = (Math.abs(pSweep - sweepMin) <= Math.abs(pSweep - sweepMax)) ? 1 : -1;
        this.shiftDirection = (Math.abs(pShift - shiftMin) <= Math.abs(pShift - shiftMax)) ? 1 : -1;
        this.currentSweepDir = this.sweepStartDir;

        this.activeCrop = detectFloorCrop(mc, cfg, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);

        if (fullMoney) {
            pollClearLagScoreboard(mc, now);
            if (!resolveAndValidateFullMoneyTools(mc, true)) {
                return;
            }
        }

        // Reset per-floor trackers ONLY (keep visitedFloorYs, completedFloorsCount, cumulative totals!)
        this.stripCenters.clear();
        this.currentStripIndex = 0;
        this.activeTask = null;
        this.forcedNextTask = null;
        this.activeStartSweep = Double.NaN;
        this.activeEndSweep = Double.NaN;
        this.exhaustedHarvestRows.clear();
        this.completedHarvestRowsThisFloor.clear();
        this.restockingSeedsForPlant = false;
        this.exhaustedPlantRows.clear();
        this.completedHarvestTasks = 0;
        this.completedPlantTasks = 0;
        this.consecutivePlannerDispatches = 0;
        this.currentStripRevisits = 0;
        this.revisitSlowMode = false;
        this.harvest1x1Sprinting = false;
        this.revisitEndSweep = Double.NaN;
        this.activeFlightShift = Double.NaN;
        this.navIsTransitMode = false;
        this.midRecoverTargetSweep = Double.NaN;
        this.midRecoverTargetShift = Double.NaN;
        this.midRecoverResumeShift = Double.NaN;
        this.midRecoverCountInStrip = 0;
        this.midRecoverCooldownUntilMs = 0L;
        this.finalAuditRecoveryPasses = 0;
        this.finalAuditPlantPasses = 0;
        this.finalAuditVacuumPasses = 0;
        this.pendingFinalSellBeforeStop = false;
        this.finalSellSucceeded = false;
        this.clearLagPanicMode = false;
        this.clearLagPlantOverrideUntilMs = 0L;
        this.vacuumTargetEntityId = -1;
        this.vacuumBestTargetDist = Double.POSITIVE_INFINITY;
        this.vacuumIgnoredEntities.clear();
        this.targetFloorBlockY = Integer.MIN_VALUE;
        this.floorWaypoints.clear();
        this.floorExitWaypoints.clear();
        this.floorWaypointIdx = 0;
        resetStripTelemetry();
        this.lastObservedCropInvCount = countItemInventoryAndHotbar(mc.player.getInventory(), this.activeCrop.cropItem);
        this.lastYieldTrackSweep = Double.NaN;
        this.lastMoveCheckX = px;
        this.lastMoveCheckZ = pz;
        this.lastMovedMs = now;
        this.moveStateStartMs = now;

        LayerAuditResult floorAudit = auditFullLayer(mc);
        appendFarmLog(String.format(
                "=== FLOOR #%d START | Y=%d crop=%s flyY=%.2f | Layer(farmland=%d mature=%d young=%d empty=%d seeds=%d) ===",
                completedFloorsCount + 1, this.lockedFloorBlockY, activeCrop.displayName, this.lockedFlyY,
                floorAudit.totalFarmland(), floorAudit.matureCrops(), floorAudit.youngCrops(),
                floorAudit.emptyFarmland(), floorAudit.seedsInInventory()
        ), false);
        notifyFarm(mc,
                String.format("§a✦ Lantai #%d (Y=%d • %s) dimulai!",
                        completedFloorsCount + 1, this.lockedFloorBlockY, activeCrop.displayName),
                0xFF44FF66, 4200L);

        dispatchNextWorkTask(mc, cfg, now, false);
    }


    // ==================== CHANGED: MULTI-FARM AUTO-DETECT & 24/7 SMART AUTO-LOOP ====================

    private String getCurrentDimensionKey(Minecraft mc) {
        if (mc == null || mc.level == null) {
            return "";
        }
        try {
            return mc.level.dimension().toString();
        } catch (Exception e) {
            return "";
        }
    }

    private boolean autoDetectAndBindFarmProfile(Minecraft mc, ModConfig cfg) {
        if (mc == null || mc.player == null || cfg.presetAutoFarmProfiles == null || cfg.presetAutoFarmProfiles.isEmpty()) {
            return false;
        }
        int idx = findDetectedFarmProfileIndex(mc, cfg);
        if (idx < 0 || idx >= cfg.presetAutoFarmProfiles.size()) {
            return false;
        }
        ModConfig.FarmProfile prof = cfg.presetAutoFarmProfiles.get(idx);
        this.activeFarmProfileIndex = idx;
        this.activeFarmProfileName = prof.name;
        cfg.presetAutoFarmHasP1 = true;
        cfg.presetAutoFarmHasP2 = true;
        cfg.presetAutoFarmP1X = prof.p1X;
        cfg.presetAutoFarmP1Z = prof.p1Z;
        cfg.presetAutoFarmP2X = prof.p2X;
        cfg.presetAutoFarmP2Z = prof.p2Z;
        if (prof.cropOverride != null && !"AUTO".equals(prof.cropOverride)) {
            cfg.presetAutoFarmCropOverride = prof.cropOverride;
        }
        appendFarmLog(String.format(
                "[MULTI_FARM_DETECT] Auto-detect '%s' (#%d) | P1=(%d,%d) P2=(%d,%d) %dx%d",
                prof.name, idx + 1, prof.p1X, prof.p1Z, prof.p2X, prof.p2Z, prof.widthX(), prof.lengthZ()
        ), false);
        notifyFarm(mc,
                "§a✦ Auto-Detect Ladang: §f" + prof.name + " §7(" + prof.widthX() + "×" + prof.lengthZ() + ")",
                0xFF44FF66, 3600L);
        return true;
    }

    public int findDetectedFarmProfileIndex(Minecraft mc, ModConfig cfg) {
        if (mc == null || mc.player == null || cfg == null
                || cfg.presetAutoFarmProfiles == null || cfg.presetAutoFarmProfiles.isEmpty()) {
            return -1;
        }
        int n = cfg.presetAutoFarmProfiles.size();
        String[] dims = new String[n];
        int[] minXs = new int[n];
        int[] maxXs = new int[n];
        int[] minZs = new int[n];
        int[] maxZs = new int[n];
        for (int i = 0; i < n; i++) {
            ModConfig.FarmProfile fp = cfg.presetAutoFarmProfiles.get(i);
            dims[i] = fp.dimensionKey;
            minXs[i] = fp.minX();
            maxXs[i] = fp.maxX();
            minZs[i] = fp.minZ();
            maxZs[i] = fp.maxZ();
        }
        // CHANGED: Widen auto-detect margin to 18.0 blocks so starting right outside an entrance door finds the farm!
        return AutoFarmLogic.findMatchingFarmProfileIndex(
                mc.player.getX(), mc.player.getZ(), getCurrentDimensionKey(mc),
                dims, minXs, maxXs, minZs, maxZs, 18.0);
    }

    public String getDetectedFarmSummary(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        int total = (cfg.presetAutoFarmProfiles == null) ? 0 : cfg.presetAutoFarmProfiles.size();
        if (total == 0) {
            return "Ladang Tersimpan: 0 (set P1 & P2 dulu)";
        }
        int idx = findDetectedFarmProfileIndex(mc, cfg);
        if (idx >= 0) {
            ModConfig.FarmProfile fp = cfg.presetAutoFarmProfiles.get(idx);
            return "Auto-Detect ✓: " + fp.name + " (" + fp.widthX() + "×" + fp.lengthZ() + ") [" + (idx + 1) + "/" + total + "]";
        }
        return "Tersimpan: " + total + " ladang (berdiri di ladang utk auto)";
    }

    private String upsertFarmProfileFromCurrentArea(Minecraft mc, ModConfig cfg) {
        if (!cfg.hasAutoFarmArea()) {
            return "";
        }
        if (cfg.presetAutoFarmProfiles == null) {
            cfg.presetAutoFarmProfiles = new ArrayList<>();
        }
        String dimKey = getCurrentDimensionKey(mc);
        int newMinX = cfg.getAutoFarmMinX();
        int newMaxX = cfg.getAutoFarmMaxX();
        int newMinZ = cfg.getAutoFarmMinZ();
        int newMaxZ = cfg.getAutoFarmMaxZ();

        for (int i = 0; i < cfg.presetAutoFarmProfiles.size(); i++) {
            ModConfig.FarmProfile fp = cfg.presetAutoFarmProfiles.get(i);
            boolean sameDim = fp.dimensionKey.isEmpty() || dimKey.isEmpty() || fp.dimensionKey.equals(dimKey);
            if (!sameDim) continue;
            boolean overlaps = !(newMaxX < fp.minX() - 2 || newMinX > fp.maxX() + 2
                    || newMaxZ < fp.minZ() - 2 || newMinZ > fp.maxZ() + 2);
            if (overlaps) {
                fp.p1X = cfg.presetAutoFarmP1X;
                fp.p1Z = cfg.presetAutoFarmP1Z;
                fp.p2X = cfg.presetAutoFarmP2X;
                fp.p2Z = cfg.presetAutoFarmP2Z;
                if (fp.dimensionKey.isEmpty() && !dimKey.isEmpty()) {
                    fp.dimensionKey = dimKey;
                }
                fp.cropOverride = cfg.presetAutoFarmCropOverride;
                this.activeFarmProfileIndex = i;
                this.activeFarmProfileName = fp.name;
                return fp.name;
            }
        }

        String name = "Ladang " + (cfg.presetAutoFarmProfiles.size() + 1);
        ModConfig.FarmProfile created = new ModConfig.FarmProfile(
                name, dimKey,
                cfg.presetAutoFarmP1X, cfg.presetAutoFarmP1Z,
                cfg.presetAutoFarmP2X, cfg.presetAutoFarmP2Z,
                cfg.presetAutoFarmCropOverride
        );
        cfg.presetAutoFarmProfiles.add(created);
        this.activeFarmProfileIndex = cfg.presetAutoFarmProfiles.size() - 1;
        this.activeFarmProfileName = name;
        return name;
    }

    public void prepareNewFarmProfileSetup() {
        ModConfig cfg = ModConfig.get();
        cfg.presetAutoFarmHasP1 = false;
        cfg.presetAutoFarmHasP2 = false;
        cfg.presetAutoFarmSetupIngot = true;
        setupSessionSetP1 = false;
        setupSessionSetP2 = false;
        ModConfig.save();
    }

    public boolean deleteDetectedOrLastFarmProfile(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (cfg.presetAutoFarmProfiles == null || cfg.presetAutoFarmProfiles.isEmpty()) {
            return false;
        }
        int idx = findDetectedFarmProfileIndex(mc, cfg);
        if (idx < 0) {
            idx = cfg.presetAutoFarmProfiles.size() - 1;
        }
        cfg.presetAutoFarmProfiles.remove(idx);
        if (cfg.presetAutoFarmProfiles.isEmpty()) {
            cfg.presetAutoFarmHasP1 = false;
            cfg.presetAutoFarmHasP2 = false;
        } else {
            ModConfig.FarmProfile next = cfg.presetAutoFarmProfiles.get(0);
            cfg.presetAutoFarmHasP1 = true;
            cfg.presetAutoFarmHasP2 = true;
            cfg.presetAutoFarmP1X = next.p1X;
            cfg.presetAutoFarmP1Z = next.p1Z;
            cfg.presetAutoFarmP2X = next.p2X;
            cfg.presetAutoFarmP2Z = next.p2Z;
        }
        ModConfig.save();
        return true;
    }

    private void tickWaitingRegrow(Minecraft mc, ModConfig cfg, long now) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.player.setSprinting(false);
        applyFlyAltitudeControl(mc, cfg, false, now);
        keysControlled = true;

        if (!cfg.presetAutoFarmAutoLoop) {
            stop(mc, "§e✦ Auto-Loop dimatikan — sesi berhenti.", false);
            return;
        }

        if (lastRegrowCheckMs > 0L && (now - lastRegrowCheckMs) < 3000L) {
            return;
        }
        lastRegrowCheckMs = now;

        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();

        // CHANGED: Dynamic bottom-up floor discovery — prioritizes LOWEST floor first (planted earliest -> matures first!)
        Set<Integer> candidateFloorYs = new HashSet<>();
        candidateFloorYs.add(this.lockedFloorBlockY);
        if (cfg.presetAutoFarmMultiFloor) {
            candidateFloorYs.addAll(this.visitedFloorYs);
            candidateFloorYs.addAll(scanAllDistinctFloorYs(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ));
        }

        boolean hasSeeds = hasAnyFarmSeedInInventory(mc.player.getInventory());
        List<Integer> floorList = new ArrayList<>(candidateFloorYs);
        Collections.sort(floorList);
        Map<Integer, Integer> matPctByY = new HashMap<>();
        int bestPct = 0;
        int readyFloorY = Integer.MIN_VALUE;

        for (int fy : floorList) {
            int[] sample = sampleFloorReadiness(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, fy);
            int farmSamples = sample[0];
            int matSamples = sample[1];
            int empSamples = sample[2];
            int pct = AutoFarmLogic.computeMaturityPercent(matSamples, farmSamples);
            matPctByY.put(fy, pct);
            if (pct > bestPct) {
                bestPct = pct;
            }
            if ("PLANT".equals(cfg.presetAutoFarmCycleMode)
                    && AutoFarmLogic.isRegrowReadyForNextCycle(
                    cfg.presetAutoFarmCycleMode, matSamples, empSamples, farmSamples,
                    cfg.presetAutoFarmLoopMinMaturePct, hasSeeds)
                    && readyFloorY == Integer.MIN_VALUE) {
                readyFloorY = fy;
            }
        }
        if (!"PLANT".equals(cfg.presetAutoFarmCycleMode)) {
            readyFloorY = AutoFarmLogic.chooseBottomUpReadyFloorY(floorList, matPctByY, cfg.presetAutoFarmLoopMinMaturePct);
        }
        this.lastRegrowPct = bestPct;

        if (readyFloorY == Integer.MIN_VALUE) {
            return;
        }

        if (isFullMoneyMode(cfg) && !resolveAndValidateFullMoneyTools(mc, false)) {
            return;
        }

        this.visitedFloorYs.clear();
        this.exhaustedHarvestRows.clear();
        this.completedHarvestRowsThisFloor.clear();
        this.restockingSeedsForPlant = false;
        this.exhaustedPlantRows.clear();
        this.finalAuditRecoveryPasses = 0;
        this.finalAuditPlantPasses = 0;
        this.finalAuditVacuumPasses = 0;
        this.pendingFinalSellBeforeStop = false;
        this.finalSellSucceeded = false;
        this.consecutivePlannerDispatches = 0;
        this.lastStatsTickMs = now;
        this.lastMovedMs = now;

        appendFarmLog(String.format(
                "[AUTO_LOOP_RESUME] Siklus #%d siap (%d%% >= %d%%) pada Y=%d (current Y=%d)!",
                loopCyclesCompleted + 1, bestPct, cfg.presetAutoFarmLoopMinMaturePct, readyFloorY, this.lockedFloorBlockY
        ), false);

        if (readyFloorY != this.lockedFloorBlockY && cfg.presetAutoFarmMultiFloor) {
            if (tryStartDirectFloorTransition(mc, cfg, readyFloorY, now, true)) {
                this.consecutiveNoShaftFailures = 0;
                this.unreachableFloorBackoffUntil.clear();
                this.multiFloorVerticalDir = 1;
                notifyFarm(mc,
                        "§a✦ Auto-Loop #" + (loopCyclesCompleted + 1) + ": Lantai bawah Y=" + readyFloorY + " matang (" + bestPct + "%)!",
                        0xFF44FF66, 4200L);
                return;
            }
            // CHANGED: Transition to readyFloorY failed -> apply backoff & stay in WAITING_REGROW (NEVER busy-loop!)
            this.consecutiveNoShaftFailures++;
            long backoffMs = AutoFarmLogic.computeNoShaftBackoffMs(this.consecutiveNoShaftFailures);
            this.unreachableFloorBackoffUntil.put(readyFloorY, now + backoffMs);
            this.lastRegrowCheckMs = now + backoffMs;
            int[] curSample = sampleFloorReadiness(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, this.lockedFloorBlockY);
            if (AutoFarmLogic.shouldStopUnreachableEmptyLoop(curSample[0], this.consecutiveNoShaftFailures)) {
                stop(mc, "§c✦ Auto Farm berhenti: Tidak menemukan jalur dari Y=" + this.lockedFloorBlockY
                        + " ke lantai Y=" + readyFloorY + " (buka akses/masuk ladang dulu)!", true);
                return;
            }
            notifyFarm(mc,
                    "§e✦ Lantai Y=" + readyFloorY + " matang, jalur belum terbuka — cek ulang " + (backoffMs / 1000L) + "s...",
                    0xFFFFAA44, 4000L);
            return;
        }

        this.consecutiveNoShaftFailures = 0;
        notifyFarm(mc,
                "§a✦ Auto-Loop #" + (loopCyclesCompleted + 1) + ": Lahan matang (" + bestPct + "%) — mulai panen!",
                0xFF44FF66, 4200L);
        dispatchNextWorkTask(mc, cfg, now, false);
    }

    private int[] sampleFloorReadiness(Minecraft mc, int minX, int maxX, int minZ, int maxZ, int floorY) {
        int stepX = Math.max(1, (maxX - minX + 1) / 14);
        int stepZ = Math.max(1, (maxZ - minZ + 1) / 14);
        int farm = 0;
        int mature = 0;
        int empty = 0;
        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                floorScanMutPos.set(x, floorY, z);
                if (!mc.level.hasChunkAt(floorScanMutPos)) continue;
                BlockState fst = mc.level.getBlockState(floorScanMutPos);
                if (!fst.is(Blocks.FARMLAND) && !fst.is(Blocks.SOUL_SAND)) continue;
                farm++;
                floorScanMutPos2.set(x, floorY + 1, z);
                BlockState cst = mc.level.getBlockState(floorScanMutPos2);
                if (isCropState(cst)) {
                    if (isMatureCropState(cst)) mature++;
                } else if (cst.isAir()) {
                    empty++;
                }
            }
        }
        return new int[]{farm, mature, empty};
    }


    // ==================== CHANGED: 2-STAGE ANTI-STUCK OBSTACLE RECOVERY (DETOUR FIRST, EXCLUDE-PROTECTED BREAK) ====================

    private boolean tryEnterUnstuckRecovery(
            Minecraft mc,
            ModConfig cfg,
            FarmState resumeState,
            double destX,
            double destZ,
            long now
    ) {
        if (mc == null || mc.player == null || mc.level == null) {
            return false;
        }
        if (this.unstuckAttemptsInTask >= 3) {
            return false;
        }
        this.unstuckAttemptsInTask++;
        this.stateBeforeUnstuck = resumeState;
        this.unstuckWaypoints.clear();
        this.unstuckWpIdx = 0;
        this.unstuckBreakPos = null;
        this.unstuckStartMs = now;
        this.lastMoveCheckX = mc.player.getX();
        this.lastMoveCheckZ = mc.player.getZ();
        this.lastMovedMs = now;

        int sx = mc.player.getBlockX();
        int sz = mc.player.getBlockZ();
        int gx = (int) Math.floor(destX);
        int gz = (int) Math.floor(destZ);

        List<AutoFarmLogic.FloorWaypoint> detour = findLocalDetourPath(mc, sx, sz, gx, gz, this.lockedFloorBlockY, 10);
        if (detour != null && !detour.isEmpty()) {
            this.unstuckWaypoints.addAll(detour);
            appendFarmLog("[UNSTUCK_DETOUR] Mencari jalan memutar (" + detour.size() + " wp) menuju (" + gx + "," + gz + ")", false);
            notifyFarm(mc, "§e✦ Terhalang — memutar otomatis mencari jalur alternatif...", 0xFFFFCC44, 3000L);
            this.state = FarmState.UNSTUCK_RECOVER;
            return true;
        }

        if (cfg.presetAutoFarmAllowBreakObstacle) {
            BlockPos blocker = findBreakableBlockingBlockAhead(mc, cfg, destX, destZ);
            if (blocker != null) {
                this.unstuckBreakPos = blocker;
                appendFarmLog("[UNSTUCK_BREAK] Menghancurkan penghalang non-exclude di " + blocker.toShortString(), false);
                notifyFarm(mc, "§e✦ Terhalang — membersihkan blok penghalang & lanjut...", 0xFFFFAA44, 3000L);
                this.state = FarmState.UNSTUCK_RECOVER;
                return true;
            }
        }

        List<AutoFarmLogic.FloorWaypoint> wideDetour = findLocalDetourPath(mc, sx, sz, gx, gz, this.lockedFloorBlockY, 14);
        if (wideDetour != null && !wideDetour.isEmpty()) {
            this.unstuckWaypoints.addAll(wideDetour);
            appendFarmLog("[UNSTUCK_WIDE_DETOUR] Blok dilindungi exclude -> memutar lebar (" + wideDetour.size() + " wp)", false);
            notifyFarm(mc, "§b✦ Dinding/Lampu dilindungi — memutar mencari celah lain!", 0xFF66EEFF, 3200L);
            this.state = FarmState.UNSTUCK_RECOVER;
            return true;
        }
        return false;
    }

    private List<AutoFarmLogic.FloorWaypoint> findLocalDetourPath(
            Minecraft mc,
            int sx,
            int sz,
            int gx,
            int gz,
            int floorY,
            int radius
    ) {
        int minX = sx - radius;
        int maxX = sx + radius;
        int minZ = sz - radius;
        int maxZ = sz + radius;
        int clampedGx = Math.max(minX, Math.min(maxX, gx));
        int clampedGz = Math.max(minZ, Math.min(maxZ, gz));

        int w = maxX - minX + 1;
        int h = maxZ - minZ + 1;
        int total = w * h;
        int[] parent = new int[total];
        Arrays.fill(parent, -2);

        int startIdx = (sx - minX) + (sz - minZ) * w;
        parent[startIdx] = -1;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        q.add(startIdx);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};
        int bestGoalIdx = -1;
        double bestGoalDist = Math.hypot(clampedGx - sx, clampedGz - sz);

        while (!q.isEmpty()) {
            int idx = q.poll();
            int cx = minX + (idx % w);
            int cz = minZ + (idx / w);

            if (cx == clampedGx && cz == clampedGz && idx != startIdx) {
                bestGoalIdx = idx;
                break;
            }
            if (idx != startIdx) {
                double d = Math.hypot(clampedGx - cx, clampedGz - cz);
                if (d < bestGoalDist - 0.8) {
                    bestGoalDist = d;
                    bestGoalIdx = idx;
                }
            }
            for (int k = 0; k < 4; k++) {
                int nx = cx + dx4[k];
                int nz = cz + dz4[k];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                int nIdx = (nx - minX) + (nz - minZ) * w;
                if (parent[nIdx] != -2) continue;
                if (!isHorizontallyWalkableOnFloor(mc, nx, nz, floorY)) continue;
                parent[nIdx] = idx;
                q.add(nIdx);
            }
        }

        if (bestGoalIdx < 0) {
            return null;
        }
        List<AutoFarmLogic.FloorWaypoint> raw = new ArrayList<>();
        int trace = bestGoalIdx;
        while (trace >= 0) {
            raw.add(new AutoFarmLogic.FloorWaypoint(minX + (trace % w), minZ + (trace / w)));
            trace = parent[trace];
        }
        Collections.reverse(raw);
        List<AutoFarmLogic.FloorWaypoint> simp = AutoFarmLogic.simplifyWaypoints(raw);
        if (simp.size() > 1) {
            simp.remove(0);
        }
        return simp;
    }

    private BlockPos findBreakableBlockingBlockAhead(Minecraft mc, ModConfig cfg, double destX, double destZ) {
        double dx = destX - mc.player.getX();
        double dz = destZ - mc.player.getZ();
        double len = Math.max(0.001, Math.hypot(dx, dz));
        double ux = dx / len;
        double uz = dz / len;

        int baseY = this.lockedFloorBlockY + 1;
        for (int step = 1; step <= 2; step++) {
            int bx = (int) Math.floor(mc.player.getX() + ux * step);
            int bz = (int) Math.floor(mc.player.getZ() + uz * step);
            for (int dy = 0; dy <= 1; dy++) {
                floorScanMutPos.set(bx, baseY + dy, bz);
                if (!mc.level.hasChunkAt(floorScanMutPos)) continue;
                BlockState st = mc.level.getBlockState(floorScanMutPos);
                if (st.isAir() || isCropState(st) || !st.blocksMotion()) continue;
                String blockDesc = st.getBlock().toString() + " " + st.getBlock().getName().getString();
                if (!AutoFarmLogic.isBlockExcludedFromBreaking(blockDesc, cfg.presetAutoFarmBreakExcludeBlocks)) {
                    return floorScanMutPos.immutable();
                }
            }
        }
        return null;
    }

    private void tickUnstuckRecover(Minecraft mc, ModConfig cfg, long now) {
        if ((now - this.unstuckStartMs) > 6500L) {
            releaseKeys(mc, true, false);
            this.unstuckBreakPos = null;
            this.unstuckWaypoints.clear();
            this.state = this.stateBeforeUnstuck;
            this.lastMoveCheckX = mc.player.getX();
            this.lastMoveCheckZ = mc.player.getZ();
            this.lastMovedMs = now;
            return;
        }

        if (this.unstuckBreakPos != null) {
            BlockState st = mc.level.getBlockState(this.unstuckBreakPos);
            if (st.isAir() || !st.blocksMotion()) {
                releaseKeys(mc, true, false);
                this.unstuckBreakPos = null;
                this.state = this.stateBeforeUnstuck;
                this.lastMoveCheckX = mc.player.getX();
                this.lastMoveCheckZ = mc.player.getZ();
                this.lastMovedMs = now;
                return;
            }
            double bx = unstuckBreakPos.getX() + 0.5;
            double by = unstuckBreakPos.getY() + 0.5;
            double bz = unstuckBreakPos.getZ() + 0.5;
            double dx = bx - mc.player.getX();
            double dy = by - mc.player.getEyeY();
            double dz = bz - mc.player.getZ();
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
            float pitch = (float) Math.max(-85.0, Math.min(85.0, Math.toDegrees(-Math.atan2(dy, Math.max(0.05, Math.hypot(dx, dz))))));
            mc.player.setYRot(yaw);
            mc.player.setXRot(pitch);
            mc.options.keyUse.setDown(false);
            mc.options.keyAttack.setDown(true);
            applyFlyAltitudeControl(mc, cfg, false, now);
            keysControlled = true;
            return;
        }

        if (this.unstuckWaypoints.isEmpty() || this.unstuckWpIdx >= this.unstuckWaypoints.size()) {
            releaseKeys(mc, true, false);
            this.state = this.stateBeforeUnstuck;
            this.lastMoveCheckX = mc.player.getX();
            this.lastMoveCheckZ = mc.player.getZ();
            this.lastMovedMs = now;
            return;
        }

        AutoFarmLogic.FloorWaypoint wp = this.unstuckWaypoints.get(this.unstuckWpIdx);
        double dx = (wp.x() + 0.5) - mc.player.getX();
        double dz = (wp.z() + 0.5) - mc.player.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= 0.55) {
            this.unstuckWpIdx++;
            if (this.unstuckWpIdx >= this.unstuckWaypoints.size()) {
                releaseKeys(mc, true, false);
                this.state = this.stateBeforeUnstuck;
                this.lastMoveCheckX = mc.player.getX();
                this.lastMoveCheckZ = mc.player.getZ();
                this.lastMovedMs = now;
            }
            return;
        }

        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        applySmoothTrackingCamera(mc, yaw, 25.0F, 0.65F);
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keyUp.setDown(true);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.player.setSprinting(false);
        applyFlyAltitudeControl(mc, cfg, false, now);
        keysControlled = true;
    }

    // ==================== CHANGED: CROSS-FLOOR SEED RESCUE & DIRECT FLOOR TRANSIT ====================

    private List<Integer> scanAllDistinctFloorYs(Minecraft mc, int minX, int maxX, int minZ, int maxZ) {
        int widthX = Math.max(1, maxX - minX + 1);
        int lengthZ = Math.max(1, maxZ - minZ + 1);
        int stepX = Math.max(1, widthX / 12);
        int stepZ = Math.max(1, lengthZ / 12);

        List<int[]> cols = new ArrayList<>();
        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                floorScanMutPos.set(x, this.lockedFloorBlockY, z);
                if (mc.level.hasChunkAt(floorScanMutPos)) {
                    cols.add(new int[]{x, z});
                }
            }
        }
        if (cols.isEmpty()) return new ArrayList<>();

        int scanMinY = Math.max(-64, this.lockedFloorBlockY - MULTI_FLOOR_SCAN_RANGE_Y);
        int scanMaxY = Math.min(319, this.lockedFloorBlockY + MULTI_FLOOR_SCAN_RANGE_Y);
        Map<Integer, Integer> counts = new HashMap<>();
        for (int y = scanMinY; y <= scanMaxY; y++) {
            int c = 0;
            for (int[] col : cols) {
                floorScanMutPos.set(col[0], y, col[1]);
                BlockState fst = mc.level.getBlockState(floorScanMutPos);
                if (fst.is(Blocks.FARMLAND) || fst.is(Blocks.SOUL_SAND)) c++;
            }
            if (c > 0) counts.put(y, c);
        }
        return AutoFarmLogic.clusterDetectedFloorYs(counts, Math.max(3, cols.size() / 8));
    }

    private boolean tryStartDirectFloorTransition(Minecraft mc, ModConfig cfg, int destFloorY, long now, boolean skipFloorCountIncrement) {
        if (destFloorY == this.lockedFloorBlockY) return false;
        FloorTransitionPlan plan = findBestFloorTransitionPath(mc, cfg, this.lockedFloorBlockY, destFloorY);
        if (plan == null) return false;

        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();

        if (!skipFloorCountIncrement) {
            this.completedFloorsCount++;
            this.totalMultiFloorHarvestTasks += this.completedHarvestTasks;
            this.totalMultiFloorPlantTasks += this.completedPlantTasks;
            farmStats.incrementFloorCompleted();
            farmStats.save();
        }

        this.multiFloorVerticalDir = (destFloorY > this.lockedFloorBlockY) ? 1 : -1;
        this.targetFloorBlockY = destFloorY;
        this.floorShaftX = plan.shaftX();
        this.floorShaftZ = plan.shaftZ();

        double nextCeilY = findCeilingClearanceY(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, destFloorY);
        boolean fullMoney = isFullMoneyMode(cfg);
        double nextMinSafe = (destFloorY + 1.0) + (fullMoney ? 0.14 : 0.22);
        double nextMaxFly = Math.max(nextMinSafe + 0.15, Math.min((destFloorY + 1.0) + 1.45, nextCeilY - 1.92));
        double nextOptOffset = fullMoney ? 0.24 : 0.42;
        this.floorTargetFlyY = Math.max(nextMinSafe, Math.min(nextMaxFly, (destFloorY + 1.0) + nextOptOffset));

        this.floorWaypoints.clear();
        this.floorWaypoints.addAll(plan.toShaftWaypoints());
        this.floorExitWaypoints.clear();
        this.floorExitWaypoints.addAll(plan.enterFarmWaypoints());
        this.floorWaypointIdx = 0;
        this.floorTransitStartMs = now;
        this.floorLastProgressMs = now;
        this.floorBestProgressMetric = Double.POSITIVE_INFINITY;
        this.floorFlyToggleTick = 0;
        this.activeTask = null;
        releaseKeys(mc, true, false);

        double distToShaft = Math.hypot((this.floorShaftX + 0.5) - mc.player.getX(),
                (this.floorShaftZ + 0.5) - mc.player.getZ());
        this.state = (distToShaft <= 0.35 && this.floorWaypoints.size() <= 1)
                ? FarmState.FLOOR_TRANSIT_VERTICAL
                : FarmState.FLOOR_TRANSIT_TO_SHAFT;
        return true;
    }

    private boolean tryStartCrossFloorSeedRescue(Minecraft mc, ModConfig cfg, List<RowProfile> currentProfiles, long now) {
        int emptyNeeded = 0;
        for (RowProfile rp : currentProfiles) {
            emptyNeeded += rp.emptyCount();
        }
        if (emptyNeeded <= 0) return false;

        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();
        List<Integer> allFloors = scanAllDistinctFloorYs(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ);
        if (allFloors.size() <= 1) return false;

        int bestDonorY = Integer.MIN_VALUE;
        int bestMature = 0;
        for (int fy : allFloors) {
            if (Math.abs(fy - this.lockedFloorBlockY) < 3) continue;
            CropKind donorCrop = detectFloorCrop(mc, cfg, rawMinX, rawMaxX, rawMinZ, rawMaxZ, fy);
            if (donorCrop != this.activeCrop) continue;
            int[] sample = sampleFloorReadiness(mc, rawMinX, rawMaxX, rawMinZ, rawMaxZ, fy);
            if (sample[1] > bestMature) {
                bestMature = sample[1];
                bestDonorY = fy;
            }
        }
        if (bestDonorY == Integer.MIN_VALUE || bestMature <= 0) {
            return false;
        }

        int originY = this.lockedFloorBlockY;
        if (!tryStartDirectFloorTransition(mc, cfg, bestDonorY, now, true)) {
            return false;
        }
        this.seedRescueActive = true;
        this.seedRescueOriginFloorY = originY;
        this.seedRescueTargetSeeds = Math.min(640, emptyNeeded + 64);
        this.seedRescueHarvestedDonor = false;
        appendFarmLog("[SEED_RESCUE] Bibit habis di Y=" + originY + " (butuh " + emptyNeeded
                + ") -> ambil bibit ke lantai donor Y=" + bestDonorY, false);
        notifyFarm(mc, "§e✦ Bibit habis — pinjam bibit di lantai Y=" + bestDonorY + " lalu balik lagi!", 0xFFFFCC44, 4800L);
        return true;
    }

    private boolean tryReturnFromSeedRescue(Minecraft mc, ModConfig cfg, long now) {
        int returnY = this.seedRescueOriginFloorY;
        this.seedRescueActive = false;
        this.seedRescueOriginFloorY = Integer.MIN_VALUE;
        this.seedRescueTargetSeeds = 0;
        this.seedRescueHarvestedDonor = false;
        if (returnY == Integer.MIN_VALUE || returnY == this.lockedFloorBlockY) {
            return false;
        }
        appendFarmLog("[SEED_RESCUE_RETURN] Lantai donor sudah ditanam ulang -> kembali ke Y=" + returnY, false);
        notifyFarm(mc, "§a✦ Bibit cukup & donor aman — kembali ke lantai Y=" + returnY + "!", 0xFF44FF66, 4200L);
        return tryStartDirectFloorTransition(mc, cfg, returnY, now, true);
    }

    // ==================== CHANGED: AFK GUARD CLEAN-AND-SECURE & ANOMALY HELPERS ====================

    public int[] sampleCurrentFloorForGuard(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (mc == null || mc.level == null || !cfg.hasAutoFarmArea()) return null;
        return sampleFloorReadiness(mc, cfg.getAutoFarmMinX(), cfg.getAutoFarmMaxX(),
                cfg.getAutoFarmMinZ(), cfg.getAutoFarmMaxZ(), this.lockedFloorBlockY);
    }

    public int getTotalStripClicksCounter() {
        return totalStripClicksCounter;
    }

    public boolean isInAfkGuardCleanState() {
        return afkGuardCleanMode && state != FarmState.IDLE;
    }

    public boolean enterAfkGuardCleanAndSecure(Minecraft mc, long now) {
        if (mc == null || mc.player == null || mc.level == null || state == FarmState.IDLE) {
            return false;
        }
        releaseKeys(mc, true, false);
        this.activeTask = null;
        this.afkGuardCleanMode = true;
        this.clearLagPanicMode = false;
        this.clearLagPlantOverrideUntilMs = 0L;
        this.state = FarmState.GUARD_CLEAN_AND_SECURE;
        appendFarmLog("[AFK_GUARD_CLEAN] Masuk mode Bereskan & Jual (panen dilarang total!)", false);
        return true;
    }

    private void tickGuardCleanAndSecure(Minecraft mc, ModConfig cfg, long now) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);

        LootScan fieldLoot = scanFarmLootItems(mc, true, Integer.MIN_VALUE, Integer.MAX_VALUE);
        List<RowProfile> profiles = scanAllRowProfiles(mc);
        int totalEmpty = 0;
        for (RowProfile rp : profiles) {
            if (!exhaustedPlantRows.contains(rp.rowBlk())) totalEmpty += rp.emptyCount();
        }
        int seedsInBag = countItemAllSlots(mc.player.getInventory(), activeCrop.seedItem);

        boolean preferVacuum = AfkGuardLogic.shouldPrioritizeVacuumBeforePlant(fieldLoot.totalItems(), totalEmpty, seedsInBag);
        if (preferVacuum && fieldLoot.entityCount() > 0) {
            enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
            return;
        }

        if (totalEmpty > 0 && seedsInBag > 0) {
            List<WorkTask> pTasks = buildPlantWorkTasks(profiles, getEffectivePlantStep(cfg), false, this.shiftDirection < 0, true);
            if (!pTasks.isEmpty()) {
                double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                double curSh = sweepAlongX ? mc.player.getZ() : mc.player.getX();
                launchWorkTask(mc, cfg, pickEdgeFirstTask(pTasks, this.shiftDirection < 0, curSw, curSh), now, false, false);
                return;
            }
        }

        if (fieldLoot.entityCount() > 0) {
            enterVacuumLoot(mc, cfg, true, Integer.MIN_VALUE, Integer.MAX_VALUE, now, false);
            return;
        }

        if (!pendingFinalSellBeforeStop) {
            String sellCmd = pickBestSellCommandForInventory(mc, cfg, totalEmpty == 0 && !activeCrop.separateSeed);
            if (sellCmd != null) {
                this.pendingFinalSellBeforeStop = true;
                int emptyNow = countEmptySlots(mc.player.getInventory());
                queueSmartSell(mc, sellCmd, emptyNow, now, FarmState.GUARD_CLEAN_AND_SECURE, true);
                return;
            }
        }

        this.afkGuardCleanMode = false;
        stop(mc, "§a✔ AFK Guard: Loot tersedot, lahan tertanam & terjual — posisi diam aman!", true);
    }


    // ==================== CHANGED: AUTO-OPEN CLOSED DOORS / TRAPDOORS / FENCE GATES DURING TRANSIT ====================

    // ==================== CHANGED: CROSSHAIR-VERIFIED AUTO-OPEN DOORS, ENSURE MOVE MODE, & APPROACH FARM ENTRY ====================

    private boolean tryAutoOpenDoorAlongHorizontal(Minecraft mc, double destX, double destZ, long now) {
        if (mc == null || mc.player == null || mc.level == null) return false;
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        double dx = destX - px;
        double dz = destZ - pz;
        double len = Math.hypot(dx, dz);
        double ux = (len >= 0.05) ? (dx / len) : 0.0;
        double uz = (len >= 0.05) ? (dz / len) : 0.0;
        int pbx = mc.player.getBlockX();
        int pbz = mc.player.getBlockZ();
        int baseY = (int) Math.floor(mc.player.getY());

        int bestX = Integer.MIN_VALUE;
        int bestY = 0;
        int bestZ = 0;
        double bestDistSq = 2.8 * 2.8;

        for (int ox = -2; ox <= 2; ox++) {
            for (int oz = -2; oz <= 2; oz++) {
                int bx = pbx + ox;
                int bz = pbz + oz;
                double relX = (bx + 0.5) - px;
                double relZ = (bz + 0.5) - pz;
                double dSq = relX * relX + relZ * relZ;
                if (dSq > bestDistSq) continue;
                // Only interact with doors roughly ahead of movement or right next to us
                if (dSq > 1.3 * 1.3 && (relX * ux + relZ * uz) < 0.15) continue;
                for (int dy = 0; dy <= 1; dy++) {
                    floorScanMutPos.set(bx, baseY + dy, bz);
                    if (!mc.level.hasChunkAt(floorScanMutPos)) continue;
                    BlockState st = mc.level.getBlockState(floorScanMutPos);
                    // CHANGED: Only open closed DoorBlock/FenceGateBlock horizontally (NEVER water-cover TrapDoorBlock!) & respect skip map
                    long posKey = BlockPos.asLong(bx, baseY + dy, bz);
                    Long skipUntil = doorSkipUntilMs.get(posKey);
                    if (skipUntil != null && now < skipUntil) continue;
                    if (isClosedHorizontalDoorOrGate(st)) {
                        bestDistSq = dSq;
                        bestX = bx;
                        bestY = baseY + dy;
                        bestZ = bz;
                        break;
                    }
                }
            }
        }
        if (bestX != Integer.MIN_VALUE) {
            interactOpenBlockAt(mc, bestX, bestY, bestZ, now);
            return true;
        }
        return false;
    }

    private boolean tryAutoOpenDoorInVerticalShaft(Minecraft mc, boolean goingUp, long now) {
        if (mc == null || mc.player == null || mc.level == null) return false;
        int baseY = (int) Math.floor(mc.player.getY());
        int startDy = goingUp ? 1 : 0;
        int endDy = goingUp ? 3 : -3;
        int stepDy = goingUp ? 1 : -1;

        for (int dy = startDy; goingUp ? (dy <= endDy) : (dy >= endDy); dy += stepDy) {
            floorScanMutPos.set(this.floorShaftX, baseY + dy, this.floorShaftZ);
            if (!mc.level.hasChunkAt(floorScanMutPos)) continue;
            BlockState st = mc.level.getBlockState(floorScanMutPos);
            long posKey = BlockPos.asLong(floorScanMutPos.getX(), floorScanMutPos.getY(), floorScanMutPos.getZ());
            Long skipUntil = doorSkipUntilMs.get(posKey);
            if (skipUntil != null && now < skipUntil) continue;
            if (isClosedHandOpenable(st)) {
                interactOpenBlockAt(mc, floorScanMutPos.getX(), floorScanMutPos.getY(), floorScanMutPos.getZ(), now);
                return true;
            }
        }
        return false;
    }

    /**
     * Crosshair-verified door/trapdoor/fence gate opener:
     * 1. Releases movement & Shift first (waits for !isShiftKeyDown() so right-click always opens door).
     * 2. Cycles 7 aim offsets across the block until mc.hitResult actually locks onto the door/trapdoor/gate hitbox!
     * 3. Fires right-click ONLY once crosshair is confirmed on the door block!
     */
    private void interactOpenBlockAt(Minecraft mc, int bx, int by, int bz, long now) {
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyAttack.setDown(false);
        mc.player.setSprinting(false);
        keysControlled = true;

        if (bx != doorAimTargetX || by != doorAimTargetY || bz != doorAimTargetZ) {
            doorAimTargetX = bx;
            doorAimTargetY = by;
            doorAimTargetZ = bz;
            doorAimOffsetIdx = 0;
            doorClickAttempts = 0;
        }

        // CHANGED: Skip plugin/claim-locked door for 10s after 5 failed right-click attempts so bot never stalls forever!
        if (doorClickAttempts >= 5) {
            doorSkipUntilMs.put(BlockPos.asLong(bx, by, bz), now + 10_000L);
            doorClickAttempts = 0;
            doorAimTargetX = Integer.MIN_VALUE;
            return;
        }

        boolean crosshairOnDoor = false;
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            BlockState hSt = mc.level.getBlockState(hp);
            if (hp.getX() == bx && hp.getZ() == bz && Math.abs(hp.getY() - by) <= 1 && isClosedHandOpenable(hSt)) {
                crosshairOnDoor = true;
            }
        }

        if (crosshairOnDoor && !mc.player.isShiftKeyDown()) {
            if ((now - lastDoorOpenClickMs) >= 320L) {
                boolean grabbed = (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed());
                if (grabbed) {
                    mc.options.keyUse.setDown(false);
                    pulseRealMouseClick(mc, GLFW.GLFW_MOUSE_BUTTON_RIGHT, 0);
                } else {
                    mc.options.keyUse.setDown(true);
                }
                lastDoorOpenClickMs = now;
                doorClickAttempts++;
            } else {
                mc.options.keyUse.setDown(false);
            }
            return;
        }

        // Not yet aiming at the thin door hitbox -> cycle to next offset & wait 1 tick for mc.hitResult to update!
        mc.options.keyUse.setDown(false);
        double[] off = AutoFarmLogic.DOOR_AIM_OFFSETS[doorAimOffsetIdx % AutoFarmLogic.DOOR_AIM_OFFSETS.length];
        doorAimOffsetIdx++;

        double tx = bx + off[0];
        double ty = by + off[1];
        double tz = bz + off[2];
        double dx = tx - mc.player.getX();
        double dy = ty - mc.player.getEyeY();
        double dz = tz - mc.player.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.max(-88.0, Math.min(88.0, Math.toDegrees(-Math.atan2(dy, Math.max(0.02, Math.hypot(dx, dz))))));
        mc.player.setYRot(yaw);
        mc.player.setXRot(pitch);
    }

    /**
     * Enforces the user's selected Move Mode (FLY / SPRINT / WALK):
     * - FLY: automatically runs /fly if needed, double-taps Jump to lift off, and verifies abilities.flying == true!
     * - SPRINT / WALK: descends smoothly until no longer flying!
     */
    private void enterEnsureMoveMode(
            Minecraft mc,
            ModConfig cfg,
            FarmState nextState,
            boolean dispatchOnDone,
            boolean dispatchIsInitial,
            long now
    ) {
        releaseKeys(mc, true, false);
        this.stateAfterEnsureMoveMode = nextState;
        this.dispatchAfterEnsureMoveMode = dispatchOnDone;
        this.dispatchInitialAfterEnsure = dispatchIsInitial;
        this.ensureMoveStartMs = now;
        this.lastFlyCmdSentMs = 0L;
        this.flyCmdAttempts = 0;
        this.flyLiftoffTicks = 0;
        this.waitedForMayfly = false;
        this.state = FarmState.ENSURE_MOVE_MODE;
    }

    private void tickEnsureMoveMode(Minecraft mc, ModConfig cfg, long now) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.player.setSprinting(false);
        keysControlled = true;

        boolean wantFly = AutoFarmLogic.isMoveModeFly(cfg.presetAutoFarmMoveMode);
        if (wantFly) {
            if (mc.player.getAbilities().flying) {
                // CHANGED: Lift cleanly to lockedFloorY + 0.42 & wait for vertical speed to settle so player never touches farmland!
                double minClearY = (!Double.isNaN(lockedFloorY) && lockedFloorY > -60.0)
                        ? Math.min(lockedMaxFlyY, lockedFloorY + 0.42)
                        : (mc.player.getY() - 1.0);
                if (mc.player.getY() < minClearY && (now - ensureMoveStartMs) < 1600L) {
                    mc.options.keyShift.setDown(false);
                    mc.options.keyJump.setDown(true);
                    return;
                }
                mc.options.keyJump.setDown(false);
                mc.options.keyShift.setDown(false);
                if (Math.abs(mc.player.getDeltaMovement().y) > 0.12 && (now - ensureMoveStartMs) < 1800L) {
                    return;
                }
                releaseKeys(mc, true, false);
                this.wasJumpDown = false;
                this.lastJumpReleaseMs = now;
                finishEnsureMoveMode(mc, cfg, now);
                return;
            }

            // Step 1: Ensure server granted mayfly (send /fly automatically up to 3x!)
            if (!mc.player.getAbilities().mayfly) {
                this.waitedForMayfly = true;
                mc.options.keyJump.setDown(false);
                mc.options.keyShift.setDown(false);
                if (flyCmdAttempts == 0 || (flyCmdAttempts < 3 && (now - lastFlyCmdSentMs) >= 1500L)) {
                    if (mc.player.connection != null) {
                        mc.player.connection.sendCommand("fly");
                        lastFlyCmdSentMs = now;
                        flyCmdAttempts++;
                        appendFarmLog("[ENSURE_FLY] Mengirim /fly otomatis (percobaan #" + flyCmdAttempts + ")", false);
                        notifyFarm(mc, "§b✦ Mode Fly dipilih — mengaktifkan /fly otomatis...", 0xFF66EEFF, 3000L);
                    }
                    return;
                }
                if ((now - ensureMoveStartMs) > 5200L) {
                    stop(mc, "§c✦ Auto Farm berhenti: Mode Fly dipilih tapi server tidak mengizinkan /fly! Ubah ke Lari/Jalan.", true);
                }
                return;
            }

            // CHANGED: Reset liftoff timer right when mayfly becomes true so liftoff gets its full window
            if (this.waitedForMayfly) {
                this.waitedForMayfly = false;
                this.ensureMoveStartMs = now;
                this.flyLiftoffTicks = 0;
            }

            // Step 2: Rapid 8-tick double-tap Space (tick 0=true, 1=false, 2..3=true -> works even under 2-block ceilings!)
            mc.options.keyShift.setDown(false);
            boolean pressJump = AutoFarmLogic.shouldPressJumpForFlyLiftoff(flyLiftoffTicks);
            mc.options.keyJump.setDown(pressJump);
            flyLiftoffTicks++;

            if ((now - ensureMoveStartMs) > 5000L) {
                stop(mc, "§c✦ Auto Farm berhenti: Gagal lepas landas ke mode Fly (cek ruang di atas kepala)!", true);
            }
        } else {
            // SPRINT or WALK mode selected: if currently flying, land cleanly!
            if (!mc.player.getAbilities().flying || (now - ensureMoveStartMs) > 3500L) {
                releaseKeys(mc, true, false);
                finishEnsureMoveMode(mc, cfg, now);
                return;
            }
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(true);
        }
    }

    private void finishEnsureMoveMode(Minecraft mc, ModConfig cfg, long now) {
        this.lastMoveCheckX = mc.player.getX();
        this.lastMoveCheckZ = mc.player.getZ();
        this.lastMovedMs = now;
        this.moveStateStartMs = now;
        if (this.dispatchAfterEnsureMoveMode) {
            boolean initFlag = this.dispatchInitialAfterEnsure;
            this.dispatchAfterEnsureMoveMode = false;
            this.dispatchInitialAfterEnsure = false;
            dispatchNextWorkTask(mc, cfg, now, initFlag);
        } else if (this.stateAfterEnsureMoveMode != FarmState.IDLE) {
            this.state = this.stateAfterEnsureMoveMode;
        } else {
            dispatchNextWorkTask(mc, cfg, now, false);
        }
    }

    /**
     * Computes a bounded 2D BFS entry path from outside P1–P2 (up to 22 blocks away) through any
     * doors/trapdoors/fence gates into the nearest walkable tile inside P1–P2.
     */
    private boolean tryStartApproachFarmEntry(
            Minecraft mc,
            ModConfig cfg,
            int rawMinX,
            int rawMaxX,
            int rawMinZ,
            int rawMaxZ,
            long now
    ) {
        int sx = mc.player.getBlockX();
        int sz = mc.player.getBlockZ();
        int playerFloorY = (int) Math.floor(mc.player.getY()) - 1;
        this.lockedFloorBlockY = playerFloorY;
        this.lockedFloorY = playerFloorY + 1.0;
        this.lockedMaxFlyY = this.lockedFloorY + 1.25;
        this.lockedFlyY = this.lockedFloorY + 0.28;

        int gridMinX = Math.min(rawMinX, sx) - 4;
        int gridMaxX = Math.max(rawMaxX, sx) + 4;
        int gridMinZ = Math.min(rawMinZ, sz) - 4;
        int gridMaxZ = Math.max(rawMaxZ, sz) + 4;

        List<AutoFarmLogic.FloorWaypoint> entryPath = findTargetFloorEntryPath(
                mc, sx, sz, playerFloorY,
                rawMinX, rawMaxX, rawMinZ, rawMaxZ,
                gridMinX, gridMaxX, gridMinZ, gridMaxZ);
        if (entryPath == null || entryPath.isEmpty()) {
            // Try 1 block lower floorY (e.g. if player is flying 1 block above entrance floor)
            entryPath = findTargetFloorEntryPath(
                    mc, sx, sz, playerFloorY - 1,
                    rawMinX, rawMaxX, rawMinZ, rawMaxZ,
                    gridMinX, gridMaxX, gridMinZ, gridMaxZ);
        }
        if (entryPath == null || entryPath.isEmpty()) {
            return false;
        }

        this.approachWaypoints.clear();
        this.approachWaypoints.addAll(entryPath);
        this.approachWpIdx = 0;
        this.approachStartMs = now;
        this.approachLastProgressMs = now;
        this.approachBestDist = Double.POSITIVE_INFINITY;
        appendFarmLog("[APPROACH_ENTRY] Mulai dari luar ladang (" + sx + "," + sz + ") -> masuk ke P1–P2 (" + entryPath.size() + " wp)", false);
        notifyFarm(mc, "§b✦ Menuju & masuk ke area ladang otomatis (buka pintu bila ada)...", 0xFF66EEFF, 4000L);

        boolean needFly = AutoFarmLogic.isMoveModeFly(cfg.presetAutoFarmMoveMode) && !mc.player.getAbilities().flying;
        if (needFly) {
            enterEnsureMoveMode(mc, cfg, FarmState.APPROACH_FARM_ENTRY, false, false, now);
        } else {
            this.state = FarmState.APPROACH_FARM_ENTRY;
        }
        return true;
    }

    private void tickApproachFarmEntry(Minecraft mc, ModConfig cfg, long now) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);

        int rawMinX = cfg.getAutoFarmMinX();
        int rawMaxX = cfg.getAutoFarmMaxX();
        int rawMinZ = cfg.getAutoFarmMinZ();
        int rawMaxZ = cfg.getAutoFarmMaxZ();
        double px = mc.player.getX();
        double pz = mc.player.getZ();

        // Once cleanly inside P1–P2, start the real farm session immediately!
        if (px >= rawMinX + 0.3 && px <= rawMaxX + 0.7 && pz >= rawMinZ + 0.3 && pz <= rawMaxZ + 0.7) {
            releaseKeys(mc, true, false);
            this.approachWaypoints.clear();
            this.state = FarmState.IDLE;
            startFarmSession(mc, cfg, now);
            return;
        }

        if (approachWaypoints.isEmpty() || approachWpIdx >= approachWaypoints.size()) {
            releaseKeys(mc, true, false);
            this.state = FarmState.IDLE;
            startFarmSession(mc, cfg, now);
            return;
        }

        AutoFarmLogic.FloorWaypoint wp = approachWaypoints.get(approachWpIdx);
        // CHANGED: Center cleanly on double-door open gap & use 4-way velocity-damped alignment (zero corner clipping!)
        double[] safePt = resolveDoorSafeTargetXZ(mc, wp.x(), wp.z(), this.lockedFloorBlockY);
        double tx = safePt[0];
        double tz = safePt[1];
        boolean wpIsDoor = isDoorOrGateTile(mc, wp.x(), wp.z(), this.lockedFloorBlockY);
        boolean nextIsDoor = (approachWpIdx + 1 < approachWaypoints.size())
                && isDoorOrGateTile(mc, approachWaypoints.get(approachWpIdx + 1).x(), approachWaypoints.get(approachWpIdx + 1).z(), this.lockedFloorBlockY);

        double dx = tx - px;
        double dz = tz - pz;
        double dist = Math.hypot(dx, dz);

        if (tryAutoOpenDoorAlongHorizontal(mc, tx, tz, now)) {
            this.approachLastProgressMs = now;
            return;
        }

        if (dist < approachBestDist - 0.18) {
            approachBestDist = dist;
            approachLastProgressMs = now;
        } else if ((now - approachLastProgressMs) > 2200L && (now - approachStartMs) < 18_000L) {
            // Fast self-recovery: recompute entry path from current position if snagged on a doorframe!
            int sx = mc.player.getBlockX();
            int sz = mc.player.getBlockZ();
            int gMinX = Math.min(rawMinX, sx) - 4;
            int gMaxX = Math.max(rawMaxX, sx) + 4;
            int gMinZ = Math.min(rawMinZ, sz) - 4;
            int gMaxZ = Math.max(rawMaxZ, sz) + 4;
            List<AutoFarmLogic.FloorWaypoint> fresh = findTargetFloorEntryPath(
                    mc, sx, sz, this.lockedFloorBlockY, rawMinX, rawMaxX, rawMinZ, rawMaxZ, gMinX, gMaxX, gMinZ, gMaxZ);
            if (fresh != null && !fresh.isEmpty()) {
                this.approachWaypoints.clear();
                this.approachWaypoints.addAll(fresh);
                this.approachWpIdx = 0;
                this.approachBestDist = Double.POSITIVE_INFINITY;
                this.approachLastProgressMs = now;
                return;
            }
        }
        if ((now - approachLastProgressMs) > 6500L || (now - approachStartMs) > 22_000L) {
            stop(mc, "§e✦ Auto Farm berhenti: Tertahan saat mencoba masuk ke area ladang!", true);
            return;
        }

        boolean isLast = (approachWpIdx == approachWaypoints.size() - 1);
        Vec3 vel = mc.player.getDeltaMovement();
        double hSpeed = Math.hypot(vel.x, vel.z);
        double arriveTol = (wpIsDoor || nextIsDoor) ? 0.28 : (isLast ? 0.38 : 0.55);
        boolean speedOk = (!wpIsDoor && !nextIsDoor && !isLast) || hSpeed <= 0.14 || (now - approachLastProgressMs) > 1200L;
        if (dist <= arriveTol && speedOk) {
            approachWpIdx++;
            approachBestDist = Double.POSITIVE_INFINITY;
            approachLastProgressMs = now;
            return;
        }

        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        applySmoothTrackingCamera(mc, desiredYaw, 18.0F, 0.72F);

        double yawRad = Math.toRadians(mc.player.getYRot());
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        double errFwd = dx * fwdX + dz * fwdZ;
        double errRight = dx * rightX + dz * rightZ;
        double velFwd = vel.x * fwdX + vel.z * fwdZ;
        double velRight = vel.x * rightX + vel.z * rightZ;
        double brake = (wpIsDoor || nextIsDoor || isLast)
                ? (getCalibratedBrakeTicks(mc, cfg) * 0.90)
                : (getCalibratedBrakeTicks(mc, cfg) * 0.50);
        double predFwd = errFwd - velFwd * brake;
        double predRight = errRight - velRight * brake;

        boolean pressUp = predFwd > 0.08;
        boolean allowSprint = pressUp
                && !wpIsDoor
                && !nextIsDoor
                && !"WALK".equals(cfg.presetAutoFarmMoveMode)
                && Math.abs(errRight) < 0.65
                && dist > 3.2;

        mc.options.keyUp.setDown(pressUp);
        mc.options.keyDown.setDown(predFwd < -0.10);
        mc.options.keyRight.setDown(predRight > 0.08);
        mc.options.keyLeft.setDown(predRight < -0.08);
        mc.options.keySprint.setDown(allowSprint);
        mc.player.setSprinting(allowSprint);
        applyFlyAltitudeControl(mc, cfg, false, now);
        keysControlled = true;
    }


    // CHANGED: Unified helper so ALL 4 cycle modes enter WAITING_REGROW when Auto-Loop is ON instead of prematurely stopping!
    private void enterWaitingRegrowOrStop(Minecraft mc, ModConfig cfg, long now, String stopMessage) {
        if (cfg.presetAutoFarmAutoLoop) {
            this.visitedFloorYs.add(this.lockedFloorBlockY);
            this.lastRegrowCheckMs = now;
            this.lastRegrowPct = 0;
            this.lastStatsTickMs = 0L;
            this.activeTask = null;
            releaseKeys(mc, true, false);
            this.state = FarmState.WAITING_REGROW;
            notifyFarm(mc,
                    "§b✦ Auto-Loop ON: Lahan belum siap — menunggu matang (" + cfg.presetAutoFarmLoopMinMaturePct + "%)...",
                    0xFF66EEFF, 4500L);
        } else {
            stop(mc, stopMessage, true);
        }
    }


    // ==================== CHANGED: DOUBLE-DOOR & SINGLE-DOOR SAFE CENTERLINE HELPERS ====================

    private boolean isDoorOrGateTile(Minecraft mc, int x, int z, int floorY) {
        if (mc == null || mc.level == null) return false;
        for (int dy = 1; dy <= 2; dy++) {
            floorScanMutPos.set(x, floorY + dy, z);
            if (!mc.level.hasChunkAt(floorScanMutPos)) continue;
            Block b = mc.level.getBlockState(floorScanMutPos).getBlock();
            if (b instanceof DoorBlock || b instanceof FenceGateBlock) {
                return true;
            }
        }
        return false;
    }

    private boolean isDoorBlockAt(Minecraft mc, int x, int y, int z) {
        floorScanMutPos.set(x, y, z);
        if (!mc.level.hasChunkAt(floorScanMutPos)) return false;
        return mc.level.getBlockState(floorScanMutPos).getBlock() instanceof DoorBlock;
    }

    private double[] resolveDoorSafeTargetXZ(Minecraft mc, int wx, int wz, int floorY) {
        int doorY = floorY + 1;
        if (!isDoorBlockAt(mc, wx, doorY, wz)) {
            return new double[]{wx + 0.5, wz + 0.5};
        }
        boolean posX = isDoorBlockAt(mc, wx + 1, doorY, wz);
        boolean negX = isDoorBlockAt(mc, wx - 1, doorY, wz);
        boolean posZ = isDoorBlockAt(mc, wx, doorY, wz + 1);
        boolean negZ = isDoorBlockAt(mc, wx, doorY, wz - 1);
        return AutoFarmLogic.computeDoorwayPassPoint(wx, wz, posX, negX, posZ, negZ);
    }


    // CHANGED: Unified row harvest-lock check (exhausted OR already completed in this floor pass)
    private boolean isRowHarvestLocked(int rowBlk) {
        return exhaustedHarvestRows.contains(rowBlk) || completedHarvestRowsThisFloor.contains(rowBlk);
    }

}
