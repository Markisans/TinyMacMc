package com.tinymacgz.farm;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.farm.FarmGoalPlanner.AgentPlan;
import com.tinymacgz.farm.FarmGoalPlanner.GoalType;
import com.tinymacgz.farm.FarmSkillRunner.SkillMode;
import com.tinymacgz.farm.FarmSkillRunner.SkillStatus;
import com.tinymacgz.farm.FarmWorldSnapshot.FloorSummary;
import com.tinymacgz.farm.FarmWorldSnapshot.LootSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.RowSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.WorldSnapshot;
import com.tinymacgz.guard.AfkGuardManager;
import com.tinymacgz.preset.AutoFarmLogic;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.AutoFarmManager.CropKind;
import com.tinymacgz.preset.AutoFarmStats;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Layer 0 (Modular Auto-Farm Engine) — 4-Phase Autonomous Loop:
 * 1. Watchdog & external guard checks (contextual teleport /back, reconnect resume, durability emergency).
 * 2. Build fresh immutable FarmWorldSnapshot (Perception + 3D FloorAtlas + ClearLag Scoreboard).
 * 3. Execute active skill OR invoke FarmGoalPlanner (Priority Rule-Based Planner) when replanning is needed.
 * 4. Record live stats, adaptive profiling, and structured debug log (autofarm.log).
 */
public final class FarmAgentEngine {

    private static final DateTimeFormatter LOG_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern CLEARLAG_TIME = Pattern.compile(
            "(?i)(?:clear\\s*lag|clearlag|clag|rlag|entity\\s*clear|hapus\\s*item|pembersihan)[^0-9]{0,28}(?:(\\d+)\\s*m(?:in|enit)?\\s*)?(\\d+)\\s*(?:s|sec|detik|dtk)?\\b");
    private static final Pattern CLEARLAG_CHAT = Pattern.compile(
            "(?i)(?:ground\\s*items?|dropped\\s*items?|entit(?:y|ies)|item\\s*di\\s*lantai|semua\\s*item).{0,40}?(?:will\\s*be\\s*removed|removed|cleared|akan\\s*dihapus|dihapus|dibersihkan).{0,25}?(?:(\\d+)\\s*m(?:in|enit)?\\s*)?(\\d+)\\s*(?:s|sec|second|detik|dtk)");
    private static final Pattern CLEARLAG_CLEARED = Pattern.compile(
            "(?i)(?:clear\\s*lag|clearlag|clag|rlag|ground\\s*items?|entit(?:y|ies)|item\\s*di\\s*lantai).{0,35}?(?:removed\\s+\\d+|cleared\\s+\\d+|berhasil\\s+dihapus|telah\\s+dihapus|dibersihkan)");
    private static final Pattern SHOP_SELL_FULL = Pattern.compile(
            "(?i)(?:sold|terjual|menjual)\\s+([0-9,]+)\\s+(?:items?|buah|pcs|blok)?\\s*(?:for|seharga|senilai|untuk)?\\s*\\$?\\s*([0-9,]+(?:\\.[0-9]+)?)");
    private static final Pattern SHOP_SELL_MONEY = Pattern.compile(
            "(?i)(?:sold|terjual|menjual).{0,45}?\\$\\s*([0-9,]+(?:\\.[0-9]+)?)");

    private final FarmFloorAtlas atlas = new FarmFloorAtlas();
    private final FarmMotionController motion = new FarmMotionController();
    private final FarmAdaptiveProfiler profiler = new FarmAdaptiveProfiler();
    private final FarmSkillRunner runner = new FarmSkillRunner();
    private final AutoFarmWatchdog watchdog = new AutoFarmWatchdog();
    private final AutoFarmStats stats = AutoFarmStats.load();

    private boolean running = false;
    private boolean sessionInitialized = false;
    private boolean afkGuardCleanActive = false;
    private boolean acquiringSeedsForPlant = false;
    // CHANGED: Triggers immediate Corridor Sprint-Fly loot banking right after finishing a PLANT_BAND in FULL_MONEY!
    private boolean justFinishedPlantBand = false;
    private CropKind activeCrop = CropKind.CARROT;
    private int fullMoneyPickaxeSlot = -1;
    private int fullMoneyHoeSlot = -1;

    private int lockedFloorBlockY = 63;
    private double lockedFloorY = 64.0;
    private double lockedFlyY = 64.42;
    private double lockedMaxFlyY = 65.4;
    private boolean sweepAlongX = true;
    private double sweepMin = 0.0;
    private double sweepMax = 0.0;
    private boolean preferHighToLow = true;
    private int completedFloorsCount = 0;
    private int currentFloorAuditsDone = 0;
    // CHANGED: Tracks end-of-floor sell attempts so unsellable hotbar leftovers never trap the bot in Farm:Jual$
    private int endOfFloorSellAttempts = 0;
    private int lastBestRegrowPct = 0;

    private volatile int clearLagLastSec = -1;
    private volatile long clearLagUpdatedMs = 0L;
    private volatile long lastScoreboardClMs = 0L;
    private long lastClPollMs = 0L;
    private volatile long lastShopChatSaleMs = 0L;
    private volatile double lastShopChatSaleAmt = 0.0;
    private long lastStatsTickMs = 0L;
    private long lastEmergencyRepairMs = 0L;
    private long lastClearLagInterruptCheckMs = 0L;

    private boolean sessionHasPlannedOnce = false;
    private String lastLoggedPlanKey = "";
    private long lastLoggedPlanMs = 0L;

    private String hudToastText = "";
    private int hudToastAccent = 0xFF66EEFF;
    private long hudToastUntilMs = 0L;

    public AutoFarmStats getStats() {
        return stats;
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

    public boolean isRunning() {
        return running || watchdog.isRecovering();
    }

    public boolean isInjectingClick() {
        return motion.isInjectingClick();
    }

    public int getTotalClicksCounter() {
        return motion.getTotalClicksCounter();
    }

    public boolean isInAfkGuardCleanState() {
        return afkGuardCleanActive && running;
    }

    public String getActiveHudToast() {
        if (System.currentTimeMillis() > hudToastUntilMs) {
            hudToastText = "";
            return "";
        }
        return hudToastText;
    }

    public int getActiveHudToastAccent() {
        return hudToastAccent;
    }

    public void showHudToast(String text, int accent, long durMs) {
        this.hudToastText = text;
        this.hudToastAccent = accent;
        this.hudToastUntilMs = System.currentTimeMillis() + durMs;
    }

    public void notifyFarm(Minecraft mc, String rawMsg, int accent, long durMs) {
        if (rawMsg == null || rawMsg.isEmpty()) return;
        showHudToast(FarmCropTools.stripColors(rawMsg), accent, durMs);
        if (mc != null && mc.player != null) {
            mc.player.sendOverlayMessage(Component.literal(rawMsg));
        }
    }

    public void stopByUser(Minecraft mc, String reason, boolean ringBell) {
        watchdog.onUserStopped();
        stopInternal(mc, reason, ringBell, true);
    }

    public void pauseForAfkGuard(Minecraft mc) {
        stopInternal(mc, "", false, false);
    }

    public void stopBySystem(Minecraft mc, String reason, boolean ringBell, boolean allowWatchdogRestart) {
        if (allowWatchdogRestart && watchdog.triggerAbnormalRestart(System.currentTimeMillis(), reason)) {
            runner.resetAll(mc, motion);
            sessionInitialized = false;
            running = false;
            appendLog("[WATCHDOG] Gangguan terdeteksi (" + FarmCropTools.stripColors(reason) + ") -> auto-restart dalam 1.8s!", false);
            notifyFarm(mc, "§e✦ Watchdog: Memulihkan & melanjutkan Auto Farm otomatis...", 0xFFFFCC44, 3500L);
            return;
        }
        stopInternal(mc, reason, ringBell, false);
    }

    private void stopInternal(Minecraft mc, String reason, boolean ringBell, boolean disableConfigToggle) {
        runner.resetAll(mc, motion);
        running = false;
        sessionInitialized = false;
        afkGuardCleanActive = false;
        acquiringSeedsForPlant = false;
        justFinishedPlantBand = false;
        lastStatsTickMs = 0L;
        stats.save();
        if (disableConfigToggle) {
            ModConfig cfg = ModConfig.get();
            if (cfg.presetAutoFarmEnabled) {
                cfg.presetAutoFarmEnabled = false;
                ModConfig.save();
            }
        }
        if (reason != null && !reason.isEmpty()) {
            appendLog("[STOP] " + FarmCropTools.stripColors(reason), false);
            notifyFarm(mc, reason, reason.startsWith("§a") ? 0xFF44FF66 : 0xFFFFAA44, 4800L);
        }
        if (ringBell && mc != null && mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BELL_BLOCK, 1.0F, 1.4F));
        }
    }

    public void onDisconnected(Minecraft mc) {
        runner.resetAll(mc, motion);
        running = false;
        sessionInitialized = false;
        afkGuardCleanActive = false;
        lastStatsTickMs = 0L;
        stats.save();
        watchdog.onClientDisconnected();
    }

    public void onContextualTeleportDetected(Minecraft mc, long now) {
        runner.resetAll(mc, motion);
        running = false;
        sessionInitialized = false;
        watchdog.triggerContextualTeleportRecovery(now, "Teleport ke luar ladang (non-staff)");
        appendLog("[WATCHDOG] Teleport kontekstual (tanpa Staff/Captcha) -> tunggu 8s lalu /back otomatis!", false);
        notifyFarm(mc, "§b✦ Watchdog: Terdeteksi teleport event/lobby — auto /back dalam 8s...", 0xFF66EEFF, 4500L);
    }

    public boolean enterAfkGuardCleanAndSecure(Minecraft mc, long now) {
        if (!running || mc == null || mc.player == null) return false;
        this.afkGuardCleanActive = true;
        runner.resetAll(mc, motion);
        appendLog("[AFK_GUARD] Masuk mode Clean & Secure (sedot -> tanam -> jual -> aman)", false);
        return true;
    }

    public int[] sampleCurrentFloorForGuard(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (mc == null || mc.level == null || !cfg.hasAutoFarmArea()) return null;
        int minX = cfg.getAutoFarmMinX(), maxX = cfg.getAutoFarmMaxX();
        int minZ = cfg.getAutoFarmMinZ(), maxZ = cfg.getAutoFarmMaxZ();
        int stepX = Math.max(1, (maxX - minX + 1) / 10);
        int stepZ = Math.max(1, (maxZ - minZ + 1) / 10);
        int farm = 0, mature = 0, empty = 0;
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                p.set(x, lockedFloorBlockY, z);
                if (!mc.level.hasChunkAt(p) || !FarmCropTools.isFarmlandBase(mc.level.getBlockState(p))) continue;
                farm++;
                p.setY(lockedFloorBlockY + 1);
                var st = mc.level.getBlockState(p);
                if (FarmCropTools.isCropState(st)) {
                    if (FarmCropTools.isMatureCropState(st)) mature++;
                } else if (st.isAir()) {
                    empty++;
                }
            }
        }
        return new int[]{farm, mature, empty};
    }

    public void onServerGameMessage(Component message, boolean overlay) {
        if (message == null) return;
        String plain = FarmCropTools.stripColors(message.getString());
        if (plain.isEmpty() || AutoFarmLogic.isInternalModNotification(plain)) return;
        long now = System.currentTimeMillis();

        if (!overlay && (running || watchdog.isRecovering() || (now - lastShopChatSaleMs) <= 8000L)) {
            Matcher fm = SHOP_SELL_FULL.matcher(plain);
            if (fm.find()) {
                try {
                    long sold = Long.parseLong(fm.group(1).replace(",", ""));
                    double earned = Double.parseDouble(fm.group(2).replace(",", ""));
                    if (earned > 0.0 && !(Math.abs(earned - lastShopChatSaleAmt) < 0.01 && (now - lastShopChatSaleMs) < 1200L)) {
                        stats.addSale(earned, sold);
                        stats.save();
                        lastShopChatSaleMs = now;
                        lastShopChatSaleAmt = earned;
                    }
                } catch (NumberFormatException ignored) {
                }
            } else {
                Matcher mm = SHOP_SELL_MONEY.matcher(plain);
                if (mm.find()) {
                    try {
                        double earned = Double.parseDouble(mm.group(1).replace(",", ""));
                        if (earned > 0.0 && !(Math.abs(earned - lastShopChatSaleAmt) < 0.01 && (now - lastShopChatSaleMs) < 1200L)) {
                            stats.addSale(earned, 0L);
                            stats.save();
                            lastShopChatSaleMs = now;
                            lastShopChatSaleAmt = earned;
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        if (CLEARLAG_CLEARED.matcher(plain).find()) {
            this.clearLagLastSec = -1;
            this.clearLagUpdatedMs = now;
            return;
        }
        if ((now - lastScoreboardClMs) >= 4000L) {
            int parsed = parseClearLagSeconds(plain, true);
            if (parsed >= 0) {
                this.clearLagLastSec = parsed;
                this.clearLagUpdatedMs = now;
            }
        }
    }

    public void tick(Minecraft mc, boolean pausedByEating) {
        ModConfig cfg = ModConfig.get();
        long now = System.currentTimeMillis();

        if (watchdog.isRecovering()) {
            boolean nearFarm = isPlayerWithinFarmMargin(mc, cfg, 22.0);
            if (watchdog.tickRecovery(mc, cfg, now, nearFarm)) {
                appendLog("[WATCHDOG] Pemulihan selesai (" + watchdog.getLastReason() + ") -> melanjutkan Auto Farm!", false);
                notifyFarm(mc, "§a✦ Watchdog: Kembali ke ladang — melanjutkan Auto Farm!", 0xFF44FF66, 4000L);
                sessionInitialized = false;
                running = true;
            }
            return;
        }

        if (!cfg.presetAutoFarmEnabled) {
            if (running) {
                stopByUser(mc, "", false);
            }
            return;
        }

        if (mc.screen != null || pausedByEating) {
            lastStatsTickMs = 0L;
            motion.releaseKeys(mc, true, pausedByEating && mc.screen == null);
            return;
        }

        try {
            tickAgentInternal(mc, cfg, now);
        } catch (Throwable t) {
            appendLog("[AGENT_ERROR] " + t.getClass().getSimpleName() + ": " + t.getMessage(), false);
            stopBySystem(mc, "§c✦ Auto Farm error (" + t.getClass().getSimpleName() + ")", false, true);
        }
    }

    private void tickAgentInternal(Minecraft mc, ModConfig cfg, long now) {
        if (!sessionInitialized) {
            if (!initializeSession(mc, cfg, now)) {
                return;
            }
        }

        if (runner.getMode() == SkillMode.STANDBY_REGROW) {
            lastStatsTickMs = 0L;
        } else {
            if (lastStatsTickMs > 0L) {
                long dt = now - lastStatsTickMs;
                if (dt > 0L && dt <= 2000L) stats.addActiveElapsedMs(dt);
            }
            lastStatsTickMs = now;
        }

        // CHANGED: Align outside-farm margin with APPROACH_FARM_ENTRY (24 blk) & wait until first plan ran (prevents false teleport loop!)
        boolean nearFarm = isPlayerWithinFarmMargin(mc, cfg, 24.0);
        if (watchdog.checkUnexpectedTeleport(mc, cfg, now, nearFarm)) {
            runner.resetAll(mc, motion);
            running = false;
            sessionInitialized = false;
            appendLog("[WATCHDOG] Terdeteksi teleport mendadak ke luar ladang -> tunggu 8s lalu /back!", false);
            notifyFarm(mc, "§b✦ Watchdog: Teleport terdeteksi — auto /back dalam 8s...", 0xFF66EEFF, 4500L);
            return;
        }
        if (sessionHasPlannedOnce && !nearFarm && !runner.isInApproachOrMoveMode() && !runner.isInFloorTransit()) {
            onContextualTeleportDetected(mc, now);
            return;
        }

        if ("FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)) {
            pollClearLagScoreboard(mc, now);
        }
        if (!checkToolDurabilitySafety(mc, cfg, now)) {
            return;
        }

        int clSec = getEffectiveClearLagSec(now);

        if (AutoFarmLogic.isMoveModeFly(cfg.presetAutoFarmMoveMode)
                && !mc.player.getAbilities().flying
                && runner.getMode() != SkillMode.ENSURE_MOVE_MODE
                && runner.getMode() != SkillMode.SELL_INVENTORY) {
            runner.startPlan(mc, cfg, AgentPlan.simple(GoalType.ENSURE_MOVE_MODE, 980.0, "Auto-pulihkan /fly"),
                    atlas, motion, activeCrop, lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY,
                    sweepAlongX, sweepMin, sweepMax, fullMoneyPickaxeSlot, fullMoneyHoeSlot, now);
        }

        // CHANGED: Earlier ClearLag safety interrupt — at <= 26s for big loot piles (>= 1200) during harvest,
        //          at <= 22s for ANY loot during harvest, and at <= 18s during planting ONLY when bag has >= 4 empty slots (zero ping-pong!)
        if ("FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                && clSec >= 0 && clSec <= 26
                && (runner.isActivelyHarvesting() || runner.isActivelyPlanting())
                && (now - lastClearLagInterruptCheckMs) >= 400L) {
            lastClearLagInterruptCheckMs = now;
            LootSnapshot liveLoot = atlas.scanFloorLoot(mc, cfg.getAutoFarmMinX(), cfg.getAutoFarmMaxX(),
                    cfg.getAutoFarmMinZ(), cfg.getAutoFarmMaxZ(), lockedFloorY, activeCrop, runner.getVacuumIgnored(), now);
            boolean interruptHarvest = runner.isActivelyHarvesting()
                    && ((clSec <= FarmGoalPlanner.CLEARLAG_EMERGENCY_SEC && liveLoot.entityCount() > 0)
                    || (clSec <= 26 && liveLoot.totalItems() >= 1200));
            int empNow = FarmCropTools.countEmptySlots(mc.player.getInventory());
            boolean interruptPlant = runner.isActivelyPlanting()
                    && !acquiringSeedsForPlant
                    && clSec <= 18
                    && empNow >= 4
                    && liveLoot.totalItems() >= 256;
            if (interruptHarvest || interruptPlant) {
                stats.incrementClearLagSave();
                motion.releaseKeys(mc, true, false);
                replanAndLaunch(mc, cfg, now, clSec);
                return;
            }
        }

        if (runner.getMode() != SkillMode.NONE) {
            SkillStatus st = runner.tick(mc, cfg, atlas, motion, profiler, stats, activeCrop,
                    lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY,
                    sweepAlongX, sweepMin, sweepMax, clSec, lastShopChatSaleMs, acquiringSeedsForPlant, now);
            if (st == SkillStatus.RUNNING) {
                return;
            }
            if (st == SkillStatus.COMPLETED) {
                onSkillCompleted(mc, cfg, now);
            } else if (st == SkillStatus.FAILED) {
                appendLog("[SKILL_FAILED] " + runner.getFailureReason(), false);
                stopBySystem(mc, "§e✦ " + runner.getFailureReason(), false, true);
                return;
            }
        }

        replanAndLaunch(mc, cfg, now, clSec);
    }

    private boolean initializeSession(Minecraft mc, ModConfig cfg, long now) {
        AfkGuardManager.getInstance().clearHoldingIdleOnManualStart(mc);
        AutoFarmManager.getInstance().autoDetectAndBindFarmProfileInternal(mc, cfg);
        if (!cfg.hasAutoFarmArea()) {
            stopByUser(mc, "§c✦ Area P1–P2 belum diset! Gunakan Setup Gold dulu.", false);
            return false;
        }
        watchdog.onUserStarted();
        running = true;
        sessionInitialized = true;
        afkGuardCleanActive = false;
        acquiringSeedsForPlant = false;
        justFinishedPlantBand = false;
        completedFloorsCount = 0;
        currentFloorAuditsDone = 0;
        endOfFloorSellAttempts = 0;
        sessionHasPlannedOnce = false;
        lastLoggedPlanKey = "";
        lastLoggedPlanMs = 0L;
        atlas.resetAll();
        motion.resetTransientState(mc);
        runner.resetAll(mc, motion);

        bindFloorContext(mc, cfg, false, Integer.MIN_VALUE);
        appendLog(String.format(
                "=== AUTO FARM v2.2.6 START | mode=%s crop=%s Y=%d P1=(%d,%d) P2=(%d,%d) flyY=%.2f ===",
                cfg.presetAutoFarmCycleMode, activeCrop.displayName, lockedFloorBlockY,
                cfg.presetAutoFarmP1X, cfg.presetAutoFarmP1Z, cfg.presetAutoFarmP2X, cfg.presetAutoFarmP2Z, lockedFlyY
        ), true);
        return true;
    }

    private void bindFloorContext(Minecraft mc, ModConfig cfg, boolean explicitFloorY, int newFloorY) {
        int minX = cfg.getAutoFarmMinX(), maxX = cfg.getAutoFarmMaxX();
        int minZ = cfg.getAutoFarmMinZ(), maxZ = cfg.getAutoFarmMaxZ();

        if (explicitFloorY) {
            lockedFloorBlockY = newFloorY;
            lockedFloorY = newFloorY + 1.0;
        } else {
            lockedFloorY = atlas.findFloorSurfaceY(mc, minX, maxX, minZ, maxZ);
            lockedFloorBlockY = (int) Math.floor(lockedFloorY - 0.5);
        }
        atlas.resetForFloor(lockedFloorBlockY);
        atlas.ensureObstacleMap(mc, minX, maxX, minZ, maxZ, lockedFloorBlockY);

        double ceilY = atlas.findCeilingClearanceY(mc, minX, maxX, minZ, maxZ, lockedFloorBlockY);
        boolean fm = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode);
        double minHover = lockedFloorY + 0.34;
        lockedMaxFlyY = Math.max(minHover + 0.18, Math.min(lockedFloorY + 1.45, ceilY - 1.92));
        double optY = Math.max(minHover, Math.min(lockedMaxFlyY, lockedFloorY + (fm ? 0.40 : 0.48)));
        lockedFlyY = (mc.player.getAbilities().flying && !cfg.presetAutoFarmOptimalFlyHeight)
                ? Math.max(minHover, Math.min(lockedMaxFlyY, mc.player.getY()))
                : optY;

        double lenX = (maxX + 1.0) - minX;
        double lenZ = (maxZ + 1.0) - minZ;
        sweepAlongX = (lenX >= lenZ);
        sweepMin = sweepAlongX ? minX : minZ;
        sweepMax = sweepAlongX ? (maxX + 1.0) : (maxZ + 1.0);
        double shiftMin = sweepAlongX ? minZ : minX;
        double shiftMax = sweepAlongX ? (maxZ + 1.0) : (maxX + 1.0);
        double pShift = sweepAlongX ? mc.player.getZ() : mc.player.getX();
        preferHighToLow = Math.abs(pShift - shiftMax) < Math.abs(pShift - shiftMin);

        activeCrop = atlas.detectFloorCrop(mc, cfg, minX, maxX, minZ, maxZ, lockedFloorBlockY);
        if (fm) {
            fullMoneyPickaxeSlot = FarmCropTools.findFullMoneyPickaxeHotbarSlot(mc.player.getInventory());
            fullMoneyHoeSlot = FarmCropTools.ensureHoePlanterInHotbar(mc, activeCrop, fullMoneyPickaxeSlot);
        }
        boolean enchanted = mc.player.getMainHandItem().isEnchanted() || fullMoneyPickaxeSlot >= 0;
        profiler.resetSession(enchanted);
        currentFloorAuditsDone = 0;
        endOfFloorSellAttempts = 0;
    }

    private void onSkillCompleted(Minecraft mc, ModConfig cfg, long now) {
        AgentPlan done = runner.getActivePlan();
        if (done == null) return;
        if (done.goal() == GoalType.TRANSIT_FLOOR && done.targetFloorY() != Integer.MIN_VALUE) {
            completedFloorsCount++;
            stats.incrementFloorCompleted();
            stats.save();
            bindFloorContext(mc, cfg, true, done.targetFloorY());
            appendLog("[FLOOR_ARRIVED] Tiba di Y=" + lockedFloorBlockY + " | auto-crop=" + activeCrop.displayName
                    + " | Pick=#" + (fullMoneyPickaxeSlot + 1) + " Hoe=#" + (fullMoneyHoeSlot + 1), false);
            notifyFarm(mc, "§a✦ Lantai Y=" + lockedFloorBlockY + " (" + activeCrop.displayName + ") siap!", 0xFF44FF66, 3500L);
        } else if (done.goal() == GoalType.APPROACH_FARM_ENTRY) {
            bindFloorContext(mc, cfg, false, Integer.MIN_VALUE);
        } else if (done.goal() == GoalType.PLANT_BAND) {
            acquiringSeedsForPlant = false;
            justFinishedPlantBand = true;
        } else if (done.goal() == GoalType.HARVEST_ROW) {
            endOfFloorSellAttempts = 0;
        } else if (done.goal() == GoalType.VACUUM_LOOT || done.goal() == GoalType.CLEARLAG_VACUUM) {
            justFinishedPlantBand = false;
            endOfFloorSellAttempts = 0;
        } else if (done.goal() == GoalType.SELL_INVENTORY) {
            // CHANGED: Cap end-of-floor final sell attempts (u <= 63) so unsellable hotbar leftovers NEVER trap Farm:Jual$!
            if (done.utility() <= 63.0) {
                if (!runner.didLastSellReduceItems()) {
                    endOfFloorSellAttempts = 2;
                } else {
                    endOfFloorSellAttempts++;
                }
            }
        }
    }

    private void replanAndLaunch(Minecraft mc, ModConfig cfg, long now, int clearLagSec) {
        if ("FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)) {
            if (fullMoneyPickaxeSlot < 0 || !FarmCropTools.isPickaxe(mc.player.getInventory().getItem(fullMoneyPickaxeSlot))) {
                fullMoneyPickaxeSlot = FarmCropTools.findFullMoneyPickaxeHotbarSlot(mc.player.getInventory());
            }
            if (fullMoneyHoeSlot < 0 || FarmCropTools.scoreHoePlanterForCrop(mc.player.getInventory().getItem(fullMoneyHoeSlot), activeCrop) <= 0) {
                fullMoneyHoeSlot = FarmCropTools.ensureHoePlanterInHotbar(mc, activeCrop, fullMoneyPickaxeSlot);
            }
            if (fullMoneyPickaxeSlot < 0) {
                stopByUser(mc, "§c✦ Full Money butuh Pickaxe Fortune VII+ (non-Telepathy) di hotbar!", true);
                return;
            }
            if (fullMoneyHoeSlot < 0) {
                stopByUser(mc, "§c✦ Full Money butuh Hoe Planter untuk " + activeCrop.displayName + " di hotbar/tas!", true);
                return;
            }
        }

        WorldSnapshot snap = buildWorldSnapshot(mc, cfg, clearLagSec, now);
        AgentPlan plan = FarmGoalPlanner.decide(snap);

        if (plan.goal() == GoalType.STOP_COMPLETE) {
            stats.incrementFloorCompleted();
            stats.save();
            stopByUser(mc, "§a✔ " + plan.reason(), true);
            return;
        }
        if (plan.goal() == GoalType.STOP_ERROR) {
            stopByUser(mc, "§e✦ Auto Farm berhenti: " + plan.reason(), true);
            return;
        }

        if (plan.seedProtected() && (plan.goal() == GoalType.HARVEST_ROW || plan.goal() == GoalType.VACUUM_LOOT)) {
            acquiringSeedsForPlant = true;
        }
        if (plan.goal() == GoalType.HARVEST_ROW && plan.reason().startsWith("Audit akhir")) {
            currentFloorAuditsDone++;
        }
        if (plan.goal() != GoalType.PLANT_BAND && plan.goal() != GoalType.SELL_INVENTORY) {
            justFinishedPlantBand = false;
        }
        if (plan.goal() == GoalType.STANDBY_REGROW) {
            atlas.resetForFloor(lockedFloorBlockY);
        }

        sessionHasPlannedOnce = true;
        String bandTag = (plan.goal() == GoalType.HARVEST_ROW || plan.goal() == GoalType.PLANT_BAND)
                ? String.format(" rows[%d..%d] seg=[%.0f..%.0f]", plan.rowLowBlk(), plan.rowHighBlk(), plan.segLow(), plan.segHigh())
                : "";
        String planKey = plan.goal().name() + "|" + bandTag + "|" + (plan.goal() == GoalType.CLEARLAG_VACUUM ? "CL_HOLD" : plan.reason());
        if (!planKey.equals(lastLoggedPlanKey) || (now - lastLoggedPlanMs) >= 5000L) {
            lastLoggedPlanKey = planKey;
            lastLoggedPlanMs = now;
            appendLog(String.format("[FARM_PLAN] %s (u=%.0f)%s | %s | Y=%d crop=%s empSlots=%d seeds=%d empty=%d loot=%d CL=%ds",
                    plan.goal(), plan.utility(), bandTag, plan.reason(), lockedFloorBlockY, activeCrop.displayName,
                    snap.emptySlots(), snap.activeSeedCount(), snap.floorEmptyCount(), snap.loot().totalItems(), clearLagSec), false);
        }

        if (!runner.startPlan(mc, cfg, plan, atlas, motion, activeCrop,
                lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY,
                sweepAlongX, sweepMin, sweepMax, fullMoneyPickaxeSlot, fullMoneyHoeSlot, now)) {
            appendLog("[PLAN_START_FAIL] " + runner.getFailureReason(), false);
            if (plan.goal() == GoalType.TRANSIT_FLOOR) {
                atlas.invalidateAtlasCache();
                runner.startPlan(mc, cfg, AgentPlan.simple(GoalType.STANDBY_REGROW, 40.0, "Tunggu jalur lantai"),
                        atlas, motion, activeCrop, lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY,
                        sweepAlongX, sweepMin, sweepMax, fullMoneyPickaxeSlot, fullMoneyHoeSlot, now);
            } else {
                stopBySystem(mc, "§e✦ " + runner.getFailureReason(), false, true);
            }
        }
    }

    private WorldSnapshot buildWorldSnapshot(Minecraft mc, ModConfig cfg, int clearLagSec, long now) {
        int minX = cfg.getAutoFarmMinX(), maxX = cfg.getAutoFarmMaxX();
        int minZ = cfg.getAutoFarmMinZ(), maxZ = cfg.getAutoFarmMaxZ();
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();

        double clampX = Math.max(minX, Math.min(maxX + 1.0, px));
        double clampZ = Math.max(minZ, Math.min(maxZ + 1.0, pz));
        double distOut = Math.hypot(px - clampX, pz - clampZ);
        boolean inside = distOut <= 2.2;

        Inventory inv = mc.player.getInventory();
        int usableSlots = FarmCropTools.countUsableCropSlots(inv, activeCrop);
        int emptySlots = FarmCropTools.countEmptySlots(inv);
        int activeCrops = FarmCropTools.countItemInventoryAndHotbar(inv, activeCrop.cropItem);
        int activeSeeds = FarmCropTools.countItemAllSlots(mc, activeCrop.seedItem);
        int offhandSeeds = mc.player.getOffhandItem().is(activeCrop.seedItem) ? mc.player.getOffhandItem().getCount() : 0;
        boolean itemSafe = AutoFarmManager.isSellCommandItemSafe(cfg.presetAutoFarmSellCommand);
        String nonSeedCmd = FarmCropTools.pickOtherNonSeedSellCommand(inv, cfg, activeCrop.seedItem, itemSafe);
        int totalFarmItems = FarmCropTools.countAllFarmItemsInventory(inv);

        List<RowSnapshot> rows = inside
                ? atlas.scanAllRows(mc, minX, maxX, minZ, maxZ, lockedFloorBlockY, sweepAlongX)
                : List.of();
        int totFarm = 0, totMat = 0, totEmp = 0;
        int strongMatureRows = 0;
        int freshlyReplantedRows = 0;
        for (RowSnapshot r : rows) {
            totFarm += r.farmSpots();
            totMat += r.matureCount();
            totEmp += r.emptyCount();
            if (r.farmSpots() >= 10) {
                double mRatio = r.matureRatio();
                double yRatio = r.youngCount() / (double) r.farmSpots();
                if (!r.isHarvestLocked() && mRatio >= 0.85) {
                    strongMatureRows++;
                }
                if (mRatio <= 0.15 && yRatio >= 0.75) {
                    freshlyReplantedRows++;
                }
            }
        }
        // CHANGED: True half-harvested detection requiring mature + freshly replanted/empty contrast (honors UI Matang%!)
        boolean halfCluster = FarmGoalPlanner.isHalfHarvestedFloorDistribution(strongMatureRows, freshlyReplantedRows, totEmp);
        int floorPct = AutoFarmLogic.computeMaturityPercent(totMat, totFarm);

        LootSnapshot loot = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                ? atlas.scanFloorLoot(mc, minX, maxX, minZ, maxZ, lockedFloorY, activeCrop, runner.getVacuumIgnored(), now)
                : LootSnapshot.EMPTY;
        LootSnapshot rawLoot = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                ? atlas.scanFloorLoot(mc, minX, maxX, minZ, maxZ, lockedFloorY, activeCrop, null, now)
                : LootSnapshot.EMPTY;

        // CHANGED: Refresh multi-floor atlas immediately once current floor finishes planting or is below Matang%
        boolean forceAtlas = (runner.getMode() == SkillMode.STANDBY_REGROW
                || (totEmp == 0 && floorPct < cfg.presetAutoFarmLoopMinMaturePct));
        List<FloorSummary> allFloors = cfg.presetAutoFarmMultiFloor
                ? atlas.getOrScanFloorAtlas(mc, cfg, minX, maxX, minZ, maxZ, lockedFloorBlockY, now, forceAtlas)
                : List.of();
        int bestPct = floorPct;
        for (FloorSummary f : allFloors) {
            if (f.maturePct() > bestPct) bestPct = f.maturePct();
        }
        lastBestRegrowPct = bestPct;

        int hStep = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                ? cfg.presetAutoFarmFullMoneyHarvestStep
                : cfg.presetAutoFarmHarvestStep;
        boolean ench = mc.player.getMainHandItem().isEnchanted() || fullMoneyPickaxeSlot >= 0;

        return new WorldSnapshot(
                cfg.presetAutoFarmCycleMode,
                cfg.presetAutoFarmMoveMode,
                cfg.presetAutoFarmMultiFloor,
                cfg.presetAutoFarmAutoLoop,
                cfg.presetAutoFarmLoopMinMaturePct,
                hStep,
                cfg.presetAutoFarmPlantStep,
                cfg.presetAutoFarmSafeEmptySlots,
                activeCrop.separateSeed,
                activeCrop.cropSellName,
                activeCrop.seedSellName,
                cfg.presetAutoFarmSellCommand,
                itemSafe,
                px, py, pz, inside, distOut,
                mc.player.getAbilities().flying,
                mc.player.getAbilities().mayfly,
                sweepAlongX, sweepMin, sweepMax, preferHighToLow,
                usableSlots, emptySlots, activeCrops, activeSeeds, offhandSeeds,
                nonSeedCmd != null ? 1 : 0, nonSeedCmd, totalFarmItems,
                lockedFloorBlockY, totFarm, totMat, totEmp, floorPct, halfCluster, rows,
                loot, rawLoot, clearLagSec, allFloors,
                profiler.getConservativeYieldPerBlock(ench),
                afkGuardCleanActive,
                acquiringSeedsForPlant,
                runner.getMode() != SkillMode.NONE,
                runner.getActivePlan() != null ? runner.getActivePlan().goal().name() : "",
                currentFloorAuditsDone,
                justFinishedPlantBand,
                endOfFloorSellAttempts >= 2
        );
    }

    private void pollClearLagScoreboard(Minecraft mc, long now) {
        if (mc == null || mc.level == null || (now - lastClPollMs) < 500L) return;
        lastClPollMs = now;
        try {
            Scoreboard sb = mc.level.getScoreboard();
            Objective sidebar = sb.getDisplayObjective(DisplaySlot.SIDEBAR);
            if (sidebar == null) return;
            Collection<PlayerScoreEntry> entries = sb.listPlayerScores(sidebar);
            for (PlayerScoreEntry entry : entries) {
                String owner = entry.owner();
                StringBuilder line = new StringBuilder();
                PlayerTeam team = sb.getPlayersTeam(owner);
                if (team != null) line.append(team.getPlayerPrefix().getString());
                if (entry.display() != null) {
                    String disp = entry.display().getString();
                    line.append(disp.isEmpty() ? owner : disp);
                } else {
                    line.append(owner);
                }
                if (team != null) line.append(team.getPlayerSuffix().getString());
                int parsed = parseClearLagSeconds(FarmCropTools.stripColors(line.toString()), false);
                if (parsed >= 0) {
                    clearLagLastSec = parsed;
                    clearLagUpdatedMs = now;
                    lastScoreboardClMs = now;
                    return;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private int parseClearLagSeconds(String clean, boolean allowChat) {
        if (clean == null || clean.isEmpty()) return -1;
        Matcher m = CLEARLAG_TIME.matcher(clean);
        if (m.find()) return parseMinSec(m.group(1), m.group(2));
        if (allowChat) {
            Matcher cm = CLEARLAG_CHAT.matcher(clean);
            if (cm.find()) return parseMinSec(cm.group(1), cm.group(2));
        }
        return -1;
    }

    private static int parseMinSec(String minStr, String secStr) {
        try {
            int mins = (minStr != null && !minStr.isEmpty()) ? Integer.parseInt(minStr) : 0;
            int secs = (secStr != null && !secStr.isEmpty()) ? Integer.parseInt(secStr) : 0;
            int tot = mins * 60 + secs;
            return (tot >= 0 && tot <= 3600) ? tot : -1;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private int getEffectiveClearLagSec(long now) {
        int base = clearLagLastSec;
        long upd = clearLagUpdatedMs;
        if (base < 0 || upd <= 0L) return -1;
        int rem = base - (int) Math.max(0L, (now - upd) / 1000L);
        if (rem < -3) {
            clearLagLastSec = -1;
            return -1;
        }
        return Math.max(0, rem);
    }

    private boolean checkToolDurabilitySafety(Minecraft mc, ModConfig cfg, long now) {
        Inventory inv = mc.player.getInventory();
        int[] slots = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)
                ? new int[]{fullMoneyPickaxeSlot, fullMoneyHoeSlot}
                : new int[]{inv.getSelectedSlot()};
        for (int s : slots) {
            if (s < 0 || s > 8) continue;
            ItemStack st = inv.getItem(s);
            if (st.isEmpty() || st.has(DataComponents.UNBREAKABLE) || !st.isDamageableItem() || st.getMaxDamage() <= 0) {
                continue;
            }
            int rem = Math.max(0, st.getMaxDamage() - st.getDamageValue());
            double pct = (rem * 100.0) / st.getMaxDamage();
            if (!cfg.presetAutoRepairEnabled && pct <= 3.0) {
                stopByUser(mc, "§c✦ Auto Farm berhenti: Durability tool kritis (<3%)!", true);
                return false;
            }
            if (cfg.presetAutoRepairEnabled && (pct <= 1.2 || rem <= 5)) {
                if (inv.getSelectedSlot() != s) inv.setSelectedSlot(s);
                if ((now - lastEmergencyRepairMs) >= 3000L && mc.player.connection != null) {
                    String cmd = (cfg.presetAutoRepairCommand == null || cfg.presetAutoRepairCommand.isBlank())
                            ? "fix" : cfg.presetAutoRepairCommand.trim();
                    if (cmd.startsWith("/")) cmd = cmd.substring(1).trim();
                    if (!cmd.isEmpty()) {
                        mc.player.connection.sendCommand(cmd);
                        lastEmergencyRepairMs = now;
                    }
                }
                if (pct <= 0.7 || rem <= 3) {
                    stopByUser(mc, "§c✦ Auto Farm berhenti darurat: Tool hampir pecah (" + rem + " sisa)!", true);
                    return false;
                }
            }
        }
        return true;
    }

    private boolean isPlayerWithinFarmMargin(Minecraft mc, ModConfig cfg, double margin) {
        if (mc == null || mc.player == null || !cfg.hasAutoFarmArea()) return false;
        double px = mc.player.getX(), pz = mc.player.getZ();
        return px >= cfg.getAutoFarmMinX() - margin
                && px <= cfg.getAutoFarmMaxX() + 1.0 + margin
                && pz >= cfg.getAutoFarmMinZ() - margin
                && pz <= cfg.getAutoFarmMaxZ() + 1.0 + margin;
    }

    public String getHudLabel() {
        ModConfig cfg = ModConfig.get();
        if (watchdog.isRecovering()) {
            return watchdog.getHudLabel();
        }
        if (!running) {
            return "Farm:" + cfg.presetAutoFarmCycleMode;
        }
        int cl = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode) ? getEffectiveClearLagSec(System.currentTimeMillis()) : -1;
        String clTag = (cl >= 0) ? (" CL:" + cl + "s") : "";
        String flTag = cfg.presetAutoFarmMultiFloor ? (" Y" + lockedFloorBlockY) : "";
        return switch (runner.getMode()) {
            case ENSURE_MOVE_MODE -> "Farm:Fly" + flTag;
            case APPROACH_ENTRY -> "Farm:MasukPintu";
            case SELL_INVENTORY -> "Farm:Jual$" + clTag;
            case VACUUM_LOOT -> "Farm:Sedot" + clTag;
            case TRANSIT_TO_SHAFT, TRANSIT_VERTICAL, TRANSIT_ENTER_FARM -> "Farm:PindahLantai";
            case STANDBY_REGROW -> "Farm:Tunggu " + lastBestRegrowPct + "%/" + cfg.presetAutoFarmLoopMinMaturePct + "%";
            case STRIP_MOVE_START, STRIP_ROTATE, STRIP_EDGE_START, STRIP_SWEEP, STRIP_EDGE_END -> {
                String p = runner.isActivelyPlanting() ? "Tanam" : "Panen";
                String ax = sweepAlongX ? "Z" : "X";
                yield String.format("Farm:%s%s %s=%.1f%s", p, flTag, ax, runner.getActiveStripShift(), clTag);
            }
            default -> "Farm:Siap" + flTag + clTag;
        };
    }

    public void appendLog(String message, boolean isSessionStart) {
        String formatted = "[" + LocalTime.now().format(LOG_FMT) + "] " + message;
        System.out.println("[TinyMacGz][Farm] " + formatted);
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
}
