package com.tinymacgz.farm;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.farm.FarmFloorAtlas.BandVerifyScan;
import com.tinymacgz.farm.FarmFloorAtlas.FloorTransitionPlan;
import com.tinymacgz.farm.FarmGoalPlanner.AgentPlan;
import com.tinymacgz.farm.FarmGoalPlanner.GoalType;
import com.tinymacgz.farm.FarmWorldSnapshot.LootDrop;
import com.tinymacgz.farm.FarmWorldSnapshot.LootSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.RowCycleState;
import com.tinymacgz.preset.AutoFarmLogic;
import com.tinymacgz.preset.AutoFarmManager.CropKind;
import com.tinymacgz.preset.AutoFarmStats;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Layer 3 (Atomic Skill Executor) — Clean, explicit sub-state machine executing one AgentPlan at a time.
 * Reports RUNNING / COMPLETED / NEED_REPLAN / FAILED back to FarmAgentEngine with zero hidden cross-skill side effects.
 */
public final class FarmSkillRunner {

    public enum SkillStatus {
        RUNNING,
        COMPLETED,
        NEED_REPLAN,
        FAILED
    }

    public enum SkillMode {
        NONE,
        ENSURE_MOVE_MODE,
        APPROACH_ENTRY,
        STRIP_MOVE_START,
        STRIP_ROTATE,
        STRIP_EDGE_START,
        STRIP_SWEEP,
        STRIP_EDGE_END,
        VACUUM_LOOT,
        SELL_INVENTORY,
        TRANSIT_TO_SHAFT,
        TRANSIT_VERTICAL,
        TRANSIT_ENTER_FARM,
        STANDBY_REGROW
    }

    private SkillMode mode = SkillMode.NONE;
    private AgentPlan activePlan = null;
    private String failureReason = "";

    private long moveModeStartMs = 0L;
    private long lastFlyCmdMs = 0L;
    private int flyCmdAttempts = 0;
    private int flyLiftoffTicks = 0;
    private boolean waitedForMayfly = false;

    private final List<AutoFarmLogic.FloorWaypoint> transitWaypoints = new ArrayList<>();
    private final List<AutoFarmLogic.FloorWaypoint> transitEnterWaypoints = new ArrayList<>();
    private int transitWpIdx = 0;
    private int transitShaftX = 0;
    private int transitShaftZ = 0;
    private int transitTargetFloorY = Integer.MIN_VALUE;
    private double transitTargetFlyY = 64.0;
    private long transitStartMs = 0L;
    private long transitLastProgressMs = 0L;
    private double transitBestDist = Double.POSITIVE_INFINITY;

    private boolean stripIsPlant = false;
    private int stripSweepDir = 1;
    private double stripStartSweep = 0.0;
    private double stripEndSweep = 0.0;
    private double stripFlightShift = 0.0;
    private int stripRevisits = 0;
    private boolean stripSlowRevisit = false;
    private boolean harvest1x1Sprinting = false;
    private int stripStartBlockCount = 0;
    private int stripStartInvCrops = 0;
    private int stripClicksFired = 0;
    private int edgeTicks = 0;
    private int edgeCloseTicks = 0;
    private int edgeClicksFired = 0;
    private long stripLastMoveMs = 0L;
    private double stripLastX = 0.0;
    private double stripLastZ = 0.0;

    private float rotStartYaw = 0.0F;
    private float rotStartPitch = 0.0F;
    private float rotTargetYaw = 0.0F;
    private float rotTargetPitch = 0.0F;
    private long rotStartMs = 0L;
    private long rotDurationMs = 140L;
    private SkillMode modeAfterRotate = SkillMode.STRIP_EDGE_START;

    private final Map<Integer, Long> vacuumIgnored = new HashMap<>();
    private int vacuumTargetId = -1;
    private double vacuumBestDist = Double.POSITIVE_INFINITY;
    private long vacuumLastProgressMs = 0L;
    private long vacuumLastPickupMs = 0L;
    private int vacuumLastCount = -1;
    private int vacuumLastItems = -1;

    private String sellCmd = "";
    private long sellSentMs = 0L;
    private long lastSellCmdMs = 0L;
    private long sellBackoffUntilMs = 0L;
    private int sellEmptyBefore = 0;
    private int sellFarmItemsBefore = 0;
    private int consecutiveSellFails = 0;
    private double sellHoldX = Double.NaN;
    private double sellHoldZ = Double.NaN;

    private long standbyStartMs = 0L;

    public SkillMode getMode() {
        return mode;
    }

    public AgentPlan getActivePlan() {
        return activePlan;
    }

    public String getFailureReason() {
        return failureReason;
    }

    public Map<Integer, Long> getVacuumIgnored() {
        return vacuumIgnored;
    }

    public boolean isInFloorTransit() {
        return mode == SkillMode.TRANSIT_TO_SHAFT
                || mode == SkillMode.TRANSIT_VERTICAL
                || mode == SkillMode.TRANSIT_ENTER_FARM;
    }

    public boolean isInApproachOrMoveMode() {
        return mode == SkillMode.APPROACH_ENTRY || mode == SkillMode.ENSURE_MOVE_MODE;
    }

    public boolean isActivelyPlanting() {
        return stripIsPlant && (mode == SkillMode.STRIP_MOVE_START
                || mode == SkillMode.STRIP_ROTATE
                || mode == SkillMode.STRIP_EDGE_START
                || mode == SkillMode.STRIP_SWEEP
                || mode == SkillMode.STRIP_EDGE_END);
    }

    public boolean isActivelyHarvesting() {
        return !stripIsPlant && (mode == SkillMode.STRIP_MOVE_START
                || mode == SkillMode.STRIP_ROTATE
                || mode == SkillMode.STRIP_EDGE_START
                || mode == SkillMode.STRIP_SWEEP
                || mode == SkillMode.STRIP_EDGE_END);
    }

    public double getActiveStripShift() {
        return stripFlightShift;
    }

    public void resetAll(Minecraft mc, FarmMotionController motion) {
        motion.releaseKeys(mc, true, false);
        mode = SkillMode.NONE;
        activePlan = null;
        failureReason = "";
        transitWaypoints.clear();
        transitEnterWaypoints.clear();
        vacuumIgnored.clear();
        vacuumTargetId = -1;
        consecutiveSellFails = 0;
        sellCmd = "";
        sellSentMs = 0L;
        stripRevisits = 0;
    }

    public boolean startPlan(
            Minecraft mc,
            ModConfig cfg,
            AgentPlan plan,
            FarmFloorAtlas atlas,
            FarmMotionController motion,
            CropKind activeCrop,
            int lockedFloorBlockY,
            double lockedFloorY,
            double lockedFlyY,
            double lockedMaxFlyY,
            boolean sweepAlongX,
            double sweepMin,
            double sweepMax,
            int pickaxeSlot,
            int hoeSlot,
            long now
    ) {
        this.activePlan = plan;
        this.failureReason = "";

        switch (plan.goal()) {
            case ENSURE_MOVE_MODE -> {
                motion.releaseKeys(mc, true, false);
                this.moveModeStartMs = now;
                this.lastFlyCmdMs = 0L;
                this.flyCmdAttempts = 0;
                this.flyLiftoffTicks = 0;
                this.waitedForMayfly = false;
                this.mode = SkillMode.ENSURE_MOVE_MODE;
                return true;
            }
            case APPROACH_FARM_ENTRY -> {
                int sx = mc.player.getBlockX(), sz = mc.player.getBlockZ();
                int pFloorY = (int) Math.floor(mc.player.getY()) - 1;
                int minX = cfg.getAutoFarmMinX(), maxX = cfg.getAutoFarmMaxX();
                int minZ = cfg.getAutoFarmMinZ(), maxZ = cfg.getAutoFarmMaxZ();
                int gMinX = Math.min(minX, sx) - 4, gMaxX = Math.max(maxX, sx) + 4;
                int gMinZ = Math.min(minZ, sz) - 4, gMaxZ = Math.max(maxZ, sz) + 4;
                List<AutoFarmLogic.FloorWaypoint> path = atlas.findEntryPathIntoFarm(
                        mc, sx, sz, pFloorY, minX, maxX, minZ, maxZ, gMinX, gMaxX, gMinZ, gMaxZ);
                if (path == null || path.isEmpty()) {
                    path = atlas.findEntryPathIntoFarm(
                            mc, sx, sz, pFloorY - 1, minX, maxX, minZ, maxZ, gMinX, gMaxX, gMinZ, gMaxZ);
                }
                if (path == null || path.isEmpty()) {
                    this.failureReason = "Tidak menemukan jalur masuk ke P1–P2 (cek dinding/pintu besi)";
                    this.mode = SkillMode.NONE;
                    return false;
                }
                transitWaypoints.clear();
                transitWaypoints.addAll(path);
                transitWpIdx = 0;
                transitStartMs = now;
                transitLastProgressMs = now;
                transitBestDist = Double.POSITIVE_INFINITY;
                this.mode = SkillMode.APPROACH_ENTRY;
                return true;
            }
            case HARVEST_ROW, PLANT_BAND -> {
                boolean isPlant = (plan.goal() == GoalType.PLANT_BAND);
                if ("FULL_MONEY".equals(cfg.presetAutoFarmCycleMode)) {
                    int slot = isPlant ? hoeSlot : pickaxeSlot;
                    if (slot < 0 || slot > 8) {
                        this.failureReason = isPlant ? "Hoe Planter tidak ditemukan di hotbar" : "Pickaxe Fortune VII+ tidak ditemukan di hotbar";
                        this.mode = SkillMode.NONE;
                        return false;
                    }
                    if (mc.player.getInventory().getSelectedSlot() != slot) {
                        mc.player.getInventory().setSelectedSlot(slot);
                    }
                }
                this.stripIsPlant = isPlant;
                this.stripRevisits = 0;
                this.stripSlowRevisit = false;
                this.harvest1x1Sprinting = false;
                this.stripClicksFired = 0;

                int swMinBlk = (int) Math.floor(sweepMin);
                int swMaxBlk = (int) Math.ceil(sweepMax) - 1;
                BandVerifyScan pre = atlas.scanBandExact(
                        mc, plan.rowLowBlk(), plan.rowHighBlk(), plan.plannedShift(),
                        swMinBlk, swMaxBlk, lockedFloorBlockY, sweepAlongX, !isPlant);
                this.stripStartBlockCount = pre.count();
                this.stripStartInvCrops = FarmCropTools.countItemInventoryAndHotbar(mc.player.getInventory(), activeCrop.cropItem);
                this.stripFlightShift = pre.recommendedFlightShift(plan.plannedShift());

                double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
                if (Math.abs(curSw - plan.segLow()) <= Math.abs(curSw - plan.segHigh())) {
                    this.stripSweepDir = 1;
                    this.stripStartSweep = plan.segLow();
                    this.stripEndSweep = plan.segHigh();
                } else {
                    this.stripSweepDir = -1;
                    this.stripStartSweep = plan.segHigh();
                    this.stripEndSweep = plan.segLow();
                }
                this.stripLastX = mc.player.getX();
                this.stripLastZ = mc.player.getZ();
                this.stripLastMoveMs = now;
                this.mode = SkillMode.STRIP_MOVE_START;
                return true;
            }
            case VACUUM_LOOT, CLEARLAG_VACUUM, AFK_GUARD_CLEAN -> {
                motion.releaseKeys(mc, true, false);
                if (plan.urgentClearLag()) {
                    vacuumIgnored.clear();
                }
                vacuumTargetId = -1;
                vacuumBestDist = Double.POSITIVE_INFINITY;
                vacuumLastProgressMs = now;
                vacuumLastPickupMs = now;
                vacuumLastCount = -1;
                vacuumLastItems = -1;
                this.mode = SkillMode.VACUUM_LOOT;
                return true;
            }
            case SELL_INVENTORY -> {
                motion.releaseKeys(mc, true, false);
                this.sellCmd = (plan.sellCommand() == null) ? "" : plan.sellCommand().trim();
                if (this.sellCmd.startsWith("/")) this.sellCmd = this.sellCmd.substring(1).trim();
                if (this.sellCmd.isEmpty()) {
                    this.mode = SkillMode.NONE;
                    return false;
                }
                this.sellHoldX = mc.player.getX();
                this.sellHoldZ = mc.player.getZ();
                this.sellEmptyBefore = FarmCropTools.countEmptySlots(mc.player.getInventory());
                this.sellFarmItemsBefore = FarmCropTools.countAllFarmItemsInventory(mc.player.getInventory());
                this.sellSentMs = 0L;
                this.mode = SkillMode.SELL_INVENTORY;
                return true;
            }
            case TRANSIT_FLOOR -> {
                int minX = cfg.getAutoFarmMinX(), maxX = cfg.getAutoFarmMaxX();
                int minZ = cfg.getAutoFarmMinZ(), maxZ = cfg.getAutoFarmMaxZ();
                FloorTransitionPlan tp = atlas.findFloorTransitionPath(
                        mc, minX, maxX, minZ, maxZ, lockedFloorBlockY, plan.targetFloorY());
                if (tp == null) {
                    this.failureReason = "Tidak menemukan celah vertikal ke Y=" + plan.targetFloorY();
                    this.mode = SkillMode.NONE;
                    return false;
                }
                motion.releaseKeys(mc, true, false);
                this.transitTargetFloorY = plan.targetFloorY();
                this.transitShaftX = tp.shaftX();
                this.transitShaftZ = tp.shaftZ();
                double nextCeil = atlas.findCeilingClearanceY(mc, minX, maxX, minZ, maxZ, transitTargetFloorY);
                double nextMin = (transitTargetFloorY + 1.0) + 0.34;
                double nextMax = Math.max(nextMin + 0.18, Math.min((transitTargetFloorY + 1.0) + 1.45, nextCeil - 1.92));
                double nextOpt = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode) ? 0.40 : 0.48;
                this.transitTargetFlyY = Math.max(nextMin, Math.min(nextMax, (transitTargetFloorY + 1.0) + nextOpt));

                transitWaypoints.clear();
                transitWaypoints.addAll(tp.toShaftWaypoints());
                transitEnterWaypoints.clear();
                transitEnterWaypoints.addAll(tp.enterFarmWaypoints());
                transitWpIdx = 0;
                transitStartMs = now;
                transitLastProgressMs = now;
                transitBestDist = Double.POSITIVE_INFINITY;

                double dShaft = Math.hypot((transitShaftX + 0.5) - mc.player.getX(), (transitShaftZ + 0.5) - mc.player.getZ());
                this.mode = (dShaft <= 0.35 && transitWaypoints.isEmpty()) ? SkillMode.TRANSIT_VERTICAL : SkillMode.TRANSIT_TO_SHAFT;
                return true;
            }
            case STANDBY_REGROW -> {
                motion.releaseKeys(mc, true, false);
                this.standbyStartMs = now;
                this.mode = SkillMode.STANDBY_REGROW;
                return true;
            }
            default -> {
                this.mode = SkillMode.NONE;
                return false;
            }
        }
    }

    public SkillStatus tick(
            Minecraft mc,
            ModConfig cfg,
            FarmFloorAtlas atlas,
            FarmMotionController motion,
            FarmAdaptiveProfiler profiler,
            AutoFarmStats stats,
            CropKind activeCrop,
            int lockedFloorBlockY,
            double lockedFloorY,
            double lockedFlyY,
            double lockedMaxFlyY,
            boolean sweepAlongX,
            double sweepMin,
            double sweepMax,
            int clearLagSec,
            long lastShopChatSaleMs,
            long now
    ) {
        return switch (mode) {
            case ENSURE_MOVE_MODE -> tickEnsureMoveMode(mc, cfg, motion, lockedFloorY, lockedMaxFlyY, now);
            case APPROACH_ENTRY -> tickApproachEntry(mc, cfg, atlas, motion, profiler, lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY, now);
            case STRIP_MOVE_START -> tickStripMoveStart(mc, cfg, motion, profiler, lockedFloorY, lockedFlyY, lockedMaxFlyY, sweepAlongX, now);
            case STRIP_ROTATE -> tickStripRotate(mc, cfg, motion, lockedFloorY, lockedFlyY, lockedMaxFlyY, now);
            case STRIP_EDGE_START -> tickStripEdge(mc, cfg, atlas, motion, profiler, stats, activeCrop, lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY, sweepAlongX, sweepMin, sweepMax, true, now);
            case STRIP_SWEEP -> tickStripSweep(mc, cfg, atlas, motion, profiler, activeCrop, lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY, sweepAlongX, now);
            case STRIP_EDGE_END -> tickStripEdge(mc, cfg, atlas, motion, profiler, stats, activeCrop, lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY, sweepAlongX, sweepMin, sweepMax, false, now);
            case VACUUM_LOOT -> tickVacuumLoot(mc, cfg, atlas, motion, profiler, stats, activeCrop, lockedFloorY, lockedFlyY, lockedMaxFlyY, clearLagSec, now);
            case SELL_INVENTORY -> tickSellInventory(mc, cfg, motion, profiler, lockedFloorY, lockedFlyY, lockedMaxFlyY, lastShopChatSaleMs, now);
            case TRANSIT_TO_SHAFT -> tickTransitHorizontal(mc, cfg, motion, profiler, lockedFloorBlockY, lockedFloorY, lockedFlyY, lockedMaxFlyY, false, now);
            case TRANSIT_VERTICAL -> tickTransitVertical(mc, motion, now);
            case TRANSIT_ENTER_FARM -> tickTransitHorizontal(mc, cfg, motion, profiler, transitTargetFloorY, transitTargetFloorY + 1.0, transitTargetFlyY, transitTargetFlyY + 0.8, true, now);
            case STANDBY_REGROW -> tickStandbyRegrow(mc, motion, lockedFloorY, lockedFlyY, lockedMaxFlyY, now);
            default -> SkillStatus.COMPLETED;
        };
    }

    private SkillStatus tickEnsureMoveMode(
            Minecraft mc, ModConfig cfg, FarmMotionController motion,
            double lockedFloorY, double lockedMaxFlyY, long now
    ) {
        motion.releaseKeys(mc, false, false);
        boolean wantFly = AutoFarmLogic.isMoveModeFly(cfg.presetAutoFarmMoveMode);
        if (wantFly) {
            if (mc.player.getAbilities().flying) {
                double minY = Math.min(lockedMaxFlyY, lockedFloorY + 0.42);
                if (mc.player.getY() < minY && (now - moveModeStartMs) < 1600L) {
                    mc.options.keyShift.setDown(false);
                    mc.options.keyJump.setDown(true);
                    return SkillStatus.RUNNING;
                }
                mc.options.keyJump.setDown(false);
                mc.options.keyShift.setDown(false);
                if (Math.abs(mc.player.getDeltaMovement().y) > 0.12 && (now - moveModeStartMs) < 1800L) {
                    return SkillStatus.RUNNING;
                }
                motion.releaseKeys(mc, true, false);
                motion.resetTransientState(mc);
                mode = SkillMode.NONE;
                return SkillStatus.COMPLETED;
            }
            if (!mc.player.getAbilities().mayfly) {
                waitedForMayfly = true;
                mc.options.keyJump.setDown(false);
                mc.options.keyShift.setDown(false);
                if (flyCmdAttempts == 0 || (flyCmdAttempts < 3 && (now - lastFlyCmdMs) >= 1500L)) {
                    if (mc.player.connection != null) {
                        mc.player.connection.sendCommand("fly");
                        lastFlyCmdMs = now;
                        flyCmdAttempts++;
                    }
                    return SkillStatus.RUNNING;
                }
                if ((now - moveModeStartMs) > 5200L) {
                    failureReason = "Server tidak mengizinkan /fly — ubah mode gerak ke Lari/Jalan!";
                    mode = SkillMode.NONE;
                    return SkillStatus.FAILED;
                }
                return SkillStatus.RUNNING;
            }
            if (waitedForMayfly) {
                waitedForMayfly = false;
                moveModeStartMs = now;
                flyLiftoffTicks = 0;
            }
            mc.options.keyShift.setDown(false);
            mc.options.keyJump.setDown(AutoFarmLogic.shouldPressJumpForFlyLiftoff(flyLiftoffTicks));
            flyLiftoffTicks++;
            if ((now - moveModeStartMs) > 5000L) {
                failureReason = "Gagal lepas landas /fly (cek ruang atas kepala)";
                mode = SkillMode.NONE;
                return SkillStatus.FAILED;
            }
            return SkillStatus.RUNNING;
        } else {
            if (!mc.player.getAbilities().flying || (now - moveModeStartMs) > 3500L) {
                motion.releaseKeys(mc, true, false);
                mode = SkillMode.NONE;
                return SkillStatus.COMPLETED;
            }
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(true);
            return SkillStatus.RUNNING;
        }
    }

    private SkillStatus tickApproachEntry(
            Minecraft mc, ModConfig cfg, FarmFloorAtlas atlas, FarmMotionController motion, FarmAdaptiveProfiler profiler,
            int floorBlockY, double floorY, double flyY, double maxFlyY, long now
    ) {
        int minX = cfg.getAutoFarmMinX(), maxX = cfg.getAutoFarmMaxX();
        int minZ = cfg.getAutoFarmMinZ(), maxZ = cfg.getAutoFarmMaxZ();
        double px = mc.player.getX(), pz = mc.player.getZ();

        if (px >= minX + 0.3 && px <= maxX + 0.7 && pz >= minZ + 0.3 && pz <= maxZ + 0.7) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.COMPLETED;
        }
        if (transitWaypoints.isEmpty() || transitWpIdx >= transitWaypoints.size()) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }

        AutoFarmLogic.FloorWaypoint wp = transitWaypoints.get(transitWpIdx);
        double[] pt = motion.resolveDoorSafeTargetXZ(mc, wp.x(), wp.z(), floorBlockY);
        double tx = pt[0], tz = pt[1];
        boolean wpDoor = motion.isDoorOrGateTile(mc, wp.x(), wp.z(), floorBlockY);
        boolean nextDoor = (transitWpIdx + 1 < transitWaypoints.size())
                && motion.isDoorOrGateTile(mc, transitWaypoints.get(transitWpIdx + 1).x(), transitWaypoints.get(transitWpIdx + 1).z(), floorBlockY);

        if (motion.tryAutoOpenDoorHorizontal(mc, tx, tz, now)) {
            transitLastProgressMs = now;
            return SkillStatus.RUNNING;
        }

        double dist = Math.hypot(tx - px, tz - pz);
        if (dist < transitBestDist - 0.18) {
            transitBestDist = dist;
            transitLastProgressMs = now;
        } else if ((now - transitLastProgressMs) > 2500L && (now - transitStartMs) < 18_000L) {
            int sx = mc.player.getBlockX(), sz = mc.player.getBlockZ();
            List<AutoFarmLogic.FloorWaypoint> fresh = atlas.findEntryPathIntoFarm(
                    mc, sx, sz, floorBlockY, minX, maxX, minZ, maxZ,
                    Math.min(minX, sx) - 4, Math.max(maxX, sx) + 4, Math.min(minZ, sz) - 4, Math.max(maxZ, sz) + 4);
            if (fresh != null && !fresh.isEmpty()) {
                transitWaypoints.clear();
                transitWaypoints.addAll(fresh);
                transitWpIdx = 0;
                transitBestDist = Double.POSITIVE_INFINITY;
                transitLastProgressMs = now;
                return SkillStatus.RUNNING;
            }
        }
        if ((now - transitLastProgressMs) > 6500L || (now - transitStartMs) > 22_000L) {
            failureReason = "Tertahan saat masuk ke area ladang";
            mode = SkillMode.NONE;
            return SkillStatus.FAILED;
        }

        Vec3 vel = mc.player.getDeltaMovement();
        double hSp = Math.hypot(vel.x, vel.z);
        boolean isLast = (transitWpIdx == transitWaypoints.size() - 1);
        double tol = (wpDoor || nextDoor) ? 0.28 : (isLast ? 0.38 : 0.55);
        if (dist <= tol && ((!wpDoor && !nextDoor && !isLast) || hSp <= 0.15 || (now - transitLastProgressMs) > 1200L)) {
            transitWpIdx++;
            transitBestDist = Double.POSITIVE_INFINITY;
            transitLastProgressMs = now;
            return SkillStatus.RUNNING;
        }

        float yaw = (float) Math.toDegrees(Math.atan2(-(tx - px), (tz - pz)));
        double brake = profiler.getBrakeTicks(cfg, mc.player.getAbilities().flying) * ((wpDoor || nextDoor || isLast) ? 0.90 : 0.50);
        boolean sprint = !wpDoor && !nextDoor && dist > 3.2;
        motion.driveHorizontal4Way(mc, cfg, tx, tz, brake, sprint, yaw, 18.0F);
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, false, false, now);
        return SkillStatus.RUNNING;
    }

    private SkillStatus tickStripMoveStart(
            Minecraft mc, ModConfig cfg, FarmMotionController motion, FarmAdaptiveProfiler profiler,
            double floorY, double flyY, double maxFlyY, boolean sweepAlongX, long now
    ) {
        double tx = sweepAlongX ? stripStartSweep : stripFlightShift;
        double tz = sweepAlongX ? stripFlightShift : stripStartSweep;
        double dx = tx - mc.player.getX();
        double dz = tz - mc.player.getZ();
        double dist = Math.hypot(dx, dz);
        Vec3 vel = mc.player.getDeltaMovement();
        double hSp = Math.hypot(vel.x, vel.z);

        if (dist <= 0.42 && (hSp <= 0.28 || (now - stripLastMoveMs) > 1600L)) {
            float finalYaw = FarmMotionController.getSweepYaw(sweepAlongX, stripSweepDir);
            startRotate(mc, finalYaw, (float) cfg.presetAutoFarmPitch, cfg.presetAutoFarmTurnDelayMs, SkillMode.STRIP_EDGE_START, now);
            return SkillStatus.RUNNING;
        }

        if (Math.hypot(mc.player.getX() - stripLastX, mc.player.getZ() - stripLastZ) > 0.25) {
            stripLastX = mc.player.getX();
            stripLastZ = mc.player.getZ();
            stripLastMoveMs = now;
        } else if ((now - stripLastMoveMs) > 4500L) {
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }

        float camYaw = (dist > 3.5)
                ? (float) Math.toDegrees(Math.atan2(-dx, dz))
                : FarmMotionController.getSweepYaw(sweepAlongX, stripSweepDir);
        double brake = profiler.getBrakeTicks(cfg, mc.player.getAbilities().flying) * 0.80;
        boolean sprint = dist > profiler.getSprintLead(cfg, mc.player.getAbilities().flying);
        motion.driveHorizontal4Way(mc, cfg, tx, tz, brake, sprint, camYaw, (float) cfg.presetAutoFarmPitch);
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, false, "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode), now);
        return SkillStatus.RUNNING;
    }

    private void startRotate(Minecraft mc, float tgtYaw, float tgtPitch, long durMs, SkillMode nextMode, long now) {
        rotStartYaw = mc.player.getYRot();
        rotStartPitch = mc.player.getXRot();
        rotTargetYaw = tgtYaw;
        rotTargetPitch = tgtPitch;
        rotStartMs = now;
        rotDurationMs = Math.max(60L, Math.min(350L, durMs));
        modeAfterRotate = nextMode;
        mode = SkillMode.STRIP_ROTATE;
    }

    private SkillStatus tickStripRotate(
            Minecraft mc, ModConfig cfg, FarmMotionController motion,
            double floorY, double flyY, double maxFlyY, long now
    ) {
        motion.releaseKeys(mc, false, false);
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, stripIsPlant, "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode), now);
        double t = (rotDurationMs <= 0L) ? 1.0 : Math.min(1.0, (now - rotStartMs) / (double) rotDurationMs);
        double eased = t * t * (3.0 - 2.0 * t);
        float dYaw = FarmMotionController.wrapDegrees180(rotTargetYaw - rotStartYaw);
        mc.player.setYRot(rotStartYaw + (float) (dYaw * eased));
        mc.player.setXRot(rotStartPitch + (float) ((rotTargetPitch - rotStartPitch) * eased));
        if (t >= 1.0) {
            edgeTicks = 0;
            edgeCloseTicks = 0;
            edgeClicksFired = 0;
            stripLastX = mc.player.getX();
            stripLastZ = mc.player.getZ();
            stripLastMoveMs = now;
            mode = modeAfterRotate;
        }
        return SkillStatus.RUNNING;
    }

    private SkillStatus tickStripEdge(
            Minecraft mc, ModConfig cfg, FarmFloorAtlas atlas, FarmMotionController motion,
            FarmAdaptiveProfiler profiler, AutoFarmStats stats, CropKind activeCrop,
            int floorBlockY, double floorY, double flyY, double maxFlyY,
            boolean sweepAlongX, double sweepMin, double sweepMax,
            boolean isStartEdge, long now
    ) {
        if (stripIsPlant && FarmCropTools.countItemAllSlots(mc, activeCrop.seedItem) <= 0) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }
        if (!stripIsPlant && FarmCropTools.countEmptySlots(mc.player.getInventory()) <= 1) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }

        double edgeSw = isStartEdge ? stripStartSweep : stripEndSweep;
        double tx = sweepAlongX ? edgeSw : stripFlightShift;
        double tz = sweepAlongX ? stripFlightShift : edgeSw;
        float lockedYaw = FarmMotionController.getSweepYaw(sweepAlongX, stripSweepDir);

        double brake = profiler.getBrakeTicks(cfg, mc.player.getAbilities().flying) * 0.85;
        motion.driveHorizontal4Way(mc, cfg, tx, tz, brake, false, lockedYaw, 84.0F);
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, stripIsPlant, "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode), now);

        int effH = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode) ? cfg.presetAutoFarmFullMoneyHarvestStep : cfg.presetAutoFarmHarvestStep;
        int effP = cfg.presetAutoFarmPlantStep;
        long clickMs = profiler.getClickIntervalMs(cfg, stripIsPlant, mc.player.getAbilities().flying, stripIsPlant ? effP : effH);
        boolean fired = stripIsPlant
                ? motion.tryFirePlantClick(mc, cfg, effP, clickMs, now)
                : motion.tryFireHarvestClick(mc, cfg, atlas, effH, floorBlockY, sweepAlongX, stripSweepDir,
                activePlan.rowLowBlk(), activePlan.rowHighBlk(), stripFlightShift, clickMs, now);
        if (fired) {
            stripClicksFired++;
            edgeClicksFired++;
        }

        double dist = Math.hypot(tx - mc.player.getX(), tz - mc.player.getZ());
        boolean shiftOk = !stripIsPlant || (mc.options.keyShift.isDown() && mc.player.isShiftKeyDown());
        edgeTicks++;
        if (dist <= 0.45 && shiftOk) edgeCloseTicks++;

        boolean done = (edgeCloseTicks >= 2 && edgeClicksFired >= 1)
                || edgeTicks >= (stripIsPlant ? 18 : 10);
        if (done) {
            edgeTicks = 0;
            edgeCloseTicks = 0;
            edgeClicksFired = 0;
            if (isStartEdge) {
                stripLastX = mc.player.getX();
                stripLastZ = mc.player.getZ();
                stripLastMoveMs = now;
                mode = SkillMode.STRIP_SWEEP;
            } else {
                return finishOrRevisitStrip(mc, cfg, atlas, motion, profiler, stats, activeCrop,
                        floorBlockY, sweepAlongX, sweepMin, sweepMax, now);
            }
        }
        return SkillStatus.RUNNING;
    }

    private SkillStatus tickStripSweep(
            Minecraft mc, ModConfig cfg, FarmFloorAtlas atlas, FarmMotionController motion, FarmAdaptiveProfiler profiler,
            CropKind activeCrop, int floorBlockY, double floorY, double flyY, double maxFlyY,
            boolean sweepAlongX, long now
    ) {
        if (stripIsPlant && FarmCropTools.countItemAllSlots(mc, activeCrop.seedItem) <= 0) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }
        if (!stripIsPlant && FarmCropTools.countEmptySlots(mc.player.getInventory()) <= 1) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }

        double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
        double remSw = (stripEndSweep - curSw) * stripSweepDir;
        Vec3 vel = mc.player.getDeltaMovement();
        double velSw = (sweepAlongX ? vel.x : vel.z) * stripSweepDir;

        if (remSw <= 0.45 && Math.abs(velSw) <= 0.35) {
            edgeTicks = 0;
            edgeCloseTicks = 0;
            edgeClicksFired = 0;
            mode = SkillMode.STRIP_EDGE_END;
            return SkillStatus.RUNNING;
        }

        if (Math.hypot(mc.player.getX() - stripLastX, mc.player.getZ() - stripLastZ) > 0.22) {
            stripLastX = mc.player.getX();
            stripLastZ = mc.player.getZ();
            stripLastMoveMs = now;
        } else if ((now - stripLastMoveMs) > 4500L) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }

        float lockedYaw = FarmMotionController.getSweepYaw(sweepAlongX, stripSweepDir);
        float aimPitch = (float) cfg.presetAutoFarmPitch;
        if (remSw < 2.2) aimPitch = Math.min(82.0F, aimPitch + 8.0F);

        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, stripIsPlant, "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode), now);

        int effH = "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode) ? cfg.presetAutoFarmFullMoneyHarvestStep : cfg.presetAutoFarmHarvestStep;
        int effP = cfg.presetAutoFarmPlantStep;
        long clickMs = profiler.getClickIntervalMs(cfg, stripIsPlant, mc.player.getAbilities().flying, stripIsPlant ? effP : effH);
        boolean fired = stripIsPlant
                ? motion.tryFirePlantClick(mc, cfg, effP, clickMs, now)
                : motion.tryFireHarvestClick(mc, cfg, atlas, effH, floorBlockY, sweepAlongX, stripSweepDir,
                activePlan.rowLowBlk(), activePlan.rowHighBlk(), stripFlightShift, clickMs, now);
        if (fired) stripClicksFired++;

        boolean isFlying = mc.player.getAbilities().flying;
        double brake = profiler.getBrakeTicks(cfg, isFlying);
        double sprintLead = profiler.getSprintLead(cfg, isFlying);

        boolean holdForShift = stripIsPlant && isFlying && (!mc.options.keyShift.isDown() || !mc.player.isShiftKeyDown());
        boolean allowSprint = false;
        if (!holdForShift && !"WALK".equals(cfg.presetAutoFarmMoveMode) && !stripSlowRevisit && (remSw - velSw * brake) > sprintLead) {
            if (!stripIsPlant && effH <= 1 && isFlying) {
                harvest1x1Sprinting = AutoFarmLogic.shouldSprintHarvest1x1(false, false, velSw, harvest1x1Sprinting);
                allowSprint = harvest1x1Sprinting;
            } else {
                allowSprint = !stripIsPlant || effP >= 3;
            }
        }

        double tx = sweepAlongX ? stripEndSweep : stripFlightShift;
        double tz = sweepAlongX ? stripFlightShift : stripEndSweep;
        if (holdForShift) {
            motion.smoothLook(mc, lockedYaw, aimPitch, 0.75F);
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.player.setSprinting(false);
        } else {
            motion.driveHorizontal4Way(mc, cfg, tx, tz, brake * 0.85, allowSprint, lockedYaw, aimPitch);
        }
        return SkillStatus.RUNNING;
    }

    private SkillStatus finishOrRevisitStrip(
            Minecraft mc, ModConfig cfg, FarmFloorAtlas atlas, FarmMotionController motion,
            FarmAdaptiveProfiler profiler, AutoFarmStats stats, CropKind activeCrop,
            int floorBlockY, boolean sweepAlongX, double sweepMin, double sweepMax, long now
    ) {
        motion.releaseKeys(mc, true, false);
        int swMinBlk = (int) Math.floor(sweepMin);
        int swMaxBlk = (int) Math.ceil(sweepMax) - 1;
        BandVerifyScan ver = atlas.scanBandExact(
                mc, activePlan.rowLowBlk(), activePlan.rowHighBlk(), activePlan.plannedShift(),
                swMinBlk, swMaxBlk, floorBlockY, sweepAlongX, !stripIsPlant);

        int delta = Math.max(0, stripStartBlockCount - ver.count());
        if (delta > 0) {
            if (stripIsPlant) {
                stats.addPlantedBlocks(delta);
            } else {
                stats.addHarvestedBlocks(delta);
                int invDelta = Math.max(0, FarmCropTools.countItemInventoryAndHotbar(mc.player.getInventory(), activeCrop.cropItem) - stripStartInvCrops);
                profiler.recordHarvestSample(delta, invDelta);
            }
        }
        stripStartBlockCount = ver.count();

        boolean hasSeeds = !stripIsPlant || FarmCropTools.countItemAllSlots(mc, activeCrop.seedItem) > 0;
        int maxRev = 2;
        boolean needRevisit = hasSeeds && ver.count() >= 1 && stripRevisits < maxRev
                && !(stripRevisits > 0 && stripClicksFired == 0);

        if (needRevisit) {
            stripRevisits++;
            stripSlowRevisit = true;
            stripClicksFired = 0;
            stripFlightShift = ver.recommendedFlightShift(activePlan.plannedShift());
            double pLo = Math.max(sweepMin + 0.50, ver.minSweep() - 1.5);
            double pHi = Math.min(sweepMax - 0.50, ver.maxSweep() + 1.5);
            double curSw = sweepAlongX ? mc.player.getX() : mc.player.getZ();
            if (Math.abs(curSw - pLo) <= Math.abs(curSw - pHi)) {
                stripSweepDir = 1;
                stripStartSweep = pLo;
                stripEndSweep = pHi;
            } else {
                stripSweepDir = -1;
                stripStartSweep = pHi;
                stripEndSweep = pLo;
            }
            stripLastMoveMs = now;
            mode = SkillMode.STRIP_MOVE_START;
            return SkillStatus.RUNNING;
        }

        RowCycleState nextRowState = stripIsPlant ? RowCycleState.PLANTED : RowCycleState.HARVESTED;
        if (ver.count() >= 1 && stripRevisits >= maxRev) {
            nextRowState = RowCycleState.EXHAUSTED;
        }
        atlas.markRowsRange(activePlan.rowLowBlk(), activePlan.rowHighBlk(), nextRowState);
        mode = SkillMode.NONE;
        return SkillStatus.COMPLETED;
    }

    private SkillStatus tickVacuumLoot(
            Minecraft mc, ModConfig cfg, FarmFloorAtlas atlas, FarmMotionController motion,
            FarmAdaptiveProfiler profiler, AutoFarmStats stats, CropKind activeCrop,
            double floorY, double flyY, double maxFlyY, int clearLagSec, long now
    ) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);

        int emptySlots = FarmCropTools.countEmptySlots(mc.player.getInventory());
        if (emptySlots == 0) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }

        LootSnapshot scan = atlas.scanFloorLoot(
                mc, cfg.getAutoFarmMinX(), cfg.getAutoFarmMaxX(), cfg.getAutoFarmMinZ(), cfg.getAutoFarmMaxZ(),
                floorY, activeCrop, vacuumIgnored, now);

        if (scan.drops().isEmpty()) {
            motion.releaseKeys(mc, true, false);
            if (activePlan != null && activePlan.urgentClearLag() && clearLagSec >= 0 && clearLagSec <= FarmGoalPlanner.CLEARLAG_EMERGENCY_SEC) {
                motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, false, true, now);
                if ((now - vacuumLastProgressMs) >= 600L) {
                    vacuumLastProgressMs = now;
                    return SkillStatus.NEED_REPLAN;
                }
                return SkillStatus.RUNNING;
            }
            mode = SkillMode.NONE;
            return SkillStatus.COMPLETED;
        }

        if (vacuumLastCount < 0 || scan.entityCount() < vacuumLastCount) {
            vacuumLastPickupMs = now;
        }
        if (vacuumLastItems > 0 && scan.totalItems() < vacuumLastItems) {
            int picked = vacuumLastItems - scan.totalItems();
            if (picked > 0 && picked <= 2560) stats.addVacuumedItems(picked);
        }
        vacuumLastItems = scan.totalItems();
        vacuumLastCount = scan.entityCount();

        boolean urgent = activePlan != null && activePlan.urgentClearLag();
        if (!urgent && (now - vacuumLastPickupMs) > 10_000L) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.COMPLETED;
        }

        if (emptySlots <= 1 && scan.estimatedStacks() >= 2 && (now - vacuumLastProgressMs) >= 400L) {
            motion.releaseKeys(mc, true, false);
            mode = SkillMode.NONE;
            return SkillStatus.NEED_REPLAN;
        }

        double px = mc.player.getX(), pz = mc.player.getZ();
        LootDrop best = scan.drops().get(0);
        double bestDist = Double.POSITIVE_INFINITY;
        for (LootDrop d : scan.drops()) {
            double dist = Math.hypot(d.x() - px, d.z() - pz);
            if (dist < bestDist) {
                bestDist = dist;
                best = d;
            }
        }

        if (best.entityId() != vacuumTargetId) {
            vacuumTargetId = best.entityId();
            vacuumBestDist = bestDist;
            vacuumLastProgressMs = now;
        } else if (bestDist < vacuumBestDist - 0.30) {
            vacuumBestDist = bestDist;
            vacuumLastProgressMs = now;
        } else if ((now - vacuumLastProgressMs) > 2200L) {
            vacuumIgnored.put(best.entityId(), now + AutoFarmLogic.computeVacuumBanMs(urgent));
            vacuumTargetId = -1;
            vacuumBestDist = Double.POSITIVE_INFINITY;
            return SkillStatus.RUNNING;
        }

        float yaw = (float) Math.toDegrees(Math.atan2(-(best.x() - px), (best.z() - pz)));
        double brake = profiler.getBrakeTicks(cfg, mc.player.getAbilities().flying) * 0.45;
        motion.driveHorizontal4Way(mc, cfg, best.x(), best.z(), brake, bestDist > 1.6, yaw, 42.0F);
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, false, true, now);
        return SkillStatus.RUNNING;
    }

    private SkillStatus tickSellInventory(
            Minecraft mc, ModConfig cfg, FarmMotionController motion, FarmAdaptiveProfiler profiler,
            double floorY, double flyY, double maxFlyY, long lastShopChatSaleMs, long now
    ) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keySprint.setDown(false);
        if (!Double.isNaN(sellHoldX) && !Double.isNaN(sellHoldZ)) {
            motion.driveHorizontal4Way(mc, cfg, sellHoldX, sellHoldZ,
                    profiler.getBrakeTicks(cfg, mc.player.getAbilities().flying) * 0.9, false, mc.player.getYRot(), mc.player.getXRot());
        }
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, false, false, now);

        long minCd = profiler.getAdaptiveSellCooldownMs();
        if (sellSentMs == 0L) {
            if (now >= sellBackoffUntilMs && (now - lastSellCmdMs) >= minCd) {
                if (mc.player.connection != null) {
                    sellEmptyBefore = FarmCropTools.countEmptySlots(mc.player.getInventory());
                    sellFarmItemsBefore = FarmCropTools.countAllFarmItemsInventory(mc.player.getInventory());
                    mc.player.connection.sendCommand(sellCmd);
                    lastSellCmdMs = now;
                    sellSentMs = now;
                }
            }
            return SkillStatus.RUNNING;
        }

        Inventory inv = mc.player.getInventory();
        int empNow = FarmCropTools.countEmptySlots(inv);
        int farmNow = FarmCropTools.countAllFarmItemsInventory(inv);
        boolean chatOk = (lastShopChatSaleMs >= sellSentMs);
        if (empNow > sellEmptyBefore || farmNow < sellFarmItemsBefore || chatOk) {
            consecutiveSellFails = 0;
            sellBackoffUntilMs = 0L;
            profiler.recordSellSuccess();
            mode = SkillMode.NONE;
            return SkillStatus.COMPLETED;
        }

        if ((now - sellSentMs) > 3000L) {
            consecutiveSellFails++;
            profiler.recordSellCooldownMiss();
            if (consecutiveSellFails >= 6) {
                failureReason = "Jual gagal 6x berturut-turut (cek command jual / cooldown server)";
                mode = SkillMode.NONE;
                return SkillStatus.FAILED;
            }
            long backoff = AutoFarmLogic.computeSellRetryBackoffMs(consecutiveSellFails);
            sellBackoffUntilMs = now + backoff;
            sellSentMs = 0L;
        }
        return SkillStatus.RUNNING;
    }

    private SkillStatus tickTransitHorizontal(
            Minecraft mc, ModConfig cfg, FarmMotionController motion, FarmAdaptiveProfiler profiler,
            int floorBlockY, double floorY, double flyY, double maxFlyY, boolean enteringFarm, long now
    ) {
        List<AutoFarmLogic.FloorWaypoint> list = enteringFarm ? transitEnterWaypoints : transitWaypoints;
        if (list.isEmpty() || transitWpIdx >= list.size()) {
            motion.releaseKeys(mc, true, false);
            if (enteringFarm) {
                mode = SkillMode.NONE;
                return SkillStatus.COMPLETED;
            }
            transitLastProgressMs = now;
            transitBestDist = Double.POSITIVE_INFINITY;
            mode = SkillMode.TRANSIT_VERTICAL;
            return SkillStatus.RUNNING;
        }

        AutoFarmLogic.FloorWaypoint wp = list.get(transitWpIdx);
        double[] pt = motion.resolveDoorSafeTargetXZ(mc, wp.x(), wp.z(), floorBlockY);
        double tx = pt[0], tz = pt[1];
        if (motion.tryAutoOpenDoorHorizontal(mc, tx, tz, now)) {
            transitLastProgressMs = now;
            return SkillStatus.RUNNING;
        }

        double dist = Math.hypot(tx - mc.player.getX(), tz - mc.player.getZ());
        if (dist < transitBestDist - 0.22) {
            transitBestDist = dist;
            transitLastProgressMs = now;
        } else if ((now - transitLastProgressMs) > 6000L) {
            failureReason = "Tertahan saat pindah lantai menuju (" + wp.x() + "," + wp.z() + ")";
            mode = SkillMode.NONE;
            return SkillStatus.FAILED;
        }

        boolean isLast = (transitWpIdx == list.size() - 1);
        double hSp = Math.hypot(mc.player.getDeltaMovement().x, mc.player.getDeltaMovement().z);
        double tol = isLast ? (enteringFarm ? 0.40 : 0.24) : 0.70;
        if (dist <= tol && (!isLast || hSp <= 0.16 || (now - transitStartMs) > 4000L)) {
            transitWpIdx++;
            transitBestDist = Double.POSITIVE_INFINITY;
            transitLastProgressMs = now;
            if (transitWpIdx >= list.size()) {
                motion.releaseKeys(mc, true, false);
                if (enteringFarm) {
                    mode = SkillMode.NONE;
                    return SkillStatus.COMPLETED;
                }
                mode = SkillMode.TRANSIT_VERTICAL;
            }
            return SkillStatus.RUNNING;
        }

        float yaw = (float) Math.toDegrees(Math.atan2(-(tx - mc.player.getX()), (tz - mc.player.getZ())));
        double brake = profiler.getBrakeTicks(cfg, mc.player.getAbilities().flying) * (isLast ? 0.85 : 0.48);
        motion.driveHorizontal4Way(mc, cfg, tx, tz, brake, !isLast || dist > 3.0, yaw, 20.0F);
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, false, false, now);
        return SkillStatus.RUNNING;
    }

    private SkillStatus tickTransitVertical(Minecraft mc, FarmMotionController motion, long now) {
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.player.setSprinting(false);

        double curY = mc.player.getY();
        double errY = transitTargetFlyY - curY;
        boolean goingUp = errY > 0.0;
        double velY = mc.player.getDeltaMovement().y;

        if (motion.tryAutoOpenDoorVertical(mc, transitShaftX, transitShaftZ, goingUp, now)) {
            transitLastProgressMs = now;
            return SkillStatus.RUNNING;
        }

        double dx = (transitShaftX + 0.5) - mc.player.getX();
        double dz = (transitShaftZ + 0.5) - mc.player.getZ();
        double yawRad = Math.toRadians(mc.player.getYRot());
        double fwdX = -Math.sin(yawRad), fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad), rightZ = -Math.sin(yawRad);
        Vec3 vel = mc.player.getDeltaMovement();
        double predFwd = (dx * fwdX + dz * fwdZ) - (vel.x * fwdX + vel.z * fwdZ) * 2.0;
        double predRight = (dx * rightX + dz * rightZ) - (vel.x * rightX + vel.z * rightZ) * 2.0;
        mc.options.keyUp.setDown(predFwd > 0.08);
        mc.options.keyDown.setDown(predFwd < -0.08);
        mc.options.keyRight.setDown(predRight > 0.08);
        mc.options.keyLeft.setDown(predRight < -0.08);

        if (Math.abs(errY) <= 0.28 && Math.abs(velY) <= 0.16) {
            motion.releaseKeys(mc, true, false);
            transitWpIdx = 0;
            transitBestDist = Double.POSITIVE_INFINITY;
            transitLastProgressMs = now;
            if (!transitEnterWaypoints.isEmpty()) {
                mode = SkillMode.TRANSIT_ENTER_FARM;
                return SkillStatus.RUNNING;
            }
            mode = SkillMode.NONE;
            return SkillStatus.COMPLETED;
        }

        double absErr = Math.abs(errY);
        if (absErr < transitBestDist - 0.25) {
            transitBestDist = absErr;
            transitLastProgressMs = now;
        } else if ((now - transitLastProgressMs) > 6500L) {
            failureReason = "Tertahan saat naik/turun vertikal menuju Y=" + transitTargetFloorY;
            mode = SkillMode.NONE;
            return SkillStatus.FAILED;
        }

        double predY = curY + velY * 2.2;
        if (predY < transitTargetFlyY - 0.12) {
            mc.options.keyShift.setDown(false);
            motion.setJumpKeySafe(mc, true, now);
        } else if (predY > transitTargetFlyY + 0.12) {
            motion.setJumpKeySafe(mc, false, now);
            mc.options.keyShift.setDown(true);
        } else {
            motion.setJumpKeySafe(mc, false, now);
            mc.options.keyShift.setDown(false);
        }
        return SkillStatus.RUNNING;
    }

    private SkillStatus tickStandbyRegrow(
            Minecraft mc, FarmMotionController motion,
            double floorY, double flyY, double maxFlyY, long now
    ) {
        motion.releaseKeys(mc, false, false);
        motion.applyFlyAltitudeControl(mc, floorY, flyY, maxFlyY, false, false, now);
        if ((now - standbyStartMs) >= 2500L) {
            standbyStartMs = now;
            return SkillStatus.NEED_REPLAN;
        }
        return SkillStatus.RUNNING;
    }
}
