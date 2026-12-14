package com.tinymacgz.farm;

import com.tinymacgz.farm.FarmWorldSnapshot.FloorSummary;
import com.tinymacgz.farm.FarmWorldSnapshot.RowSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.WorldSnapshot;

import java.util.ArrayList;
import java.util.List;

/**
 * CHANGED: Layer 2 (Deterministic Priority Rule-Based Planner) — Pure Java planner mapping an immutable WorldSnapshot
 * to the next FarmPlan. Zero Minecraft dependencies so every priority rule and edge case can be unit-tested offline.
 *
 * Hard invariants:
 * 1. NEVER chases floating loot when emptySlots == 0 (resolves via SELL or PLANT first).
 * 2. NEVER sells the last seeds required for remaining empty farmland.
 * 3. NEVER leaves a floor (TRANSIT_FLOOR / STANDBY / STOP) while floating farm loot remains.
 * 4. NEVER starts a new harvest row during ClearLag pre-hold (<= 32s) so 0 newly dropped loot is wiped.
 * 5. Preserves high-speed Rolling 5x5 batching (5 full harvest rows with inline selling -> 1x 5x5 plant -> 1x fast corridor vacuum).
 */
public final class FarmGoalPlanner {

    public static final int CLEARLAG_EMERGENCY_SEC = 22;
    // CHANGED: Hard cutoff — never launch a new harvest row within 32s of ClearLag (gives full margin to vacuum/plant/sell cleanly!)
    public static final int CLEARLAG_NO_NEW_HARVEST_SEC = 32;
    public static final int CLEARLAG_CAUTION_SEC = 38;

    private FarmGoalPlanner() {
    }

    public enum GoalType {
        ENSURE_MOVE_MODE,
        APPROACH_FARM_ENTRY,
        AFK_GUARD_CLEAN,
        CLEARLAG_VACUUM,
        SELL_INVENTORY,
        PLANT_BAND,
        VACUUM_LOOT,
        HARVEST_ROW,
        TRANSIT_FLOOR,
        STANDBY_REGROW,
        STOP_COMPLETE,
        STOP_ERROR
    }

    public record AgentPlan(
            GoalType goal,
            double utility,
            String reason,
            int rowLowBlk,
            int rowHighBlk,
            double plannedShift,
            double segLow,
            double segHigh,
            int estimatedBlocks,
            boolean isFullBand,
            int targetFloorY,
            String sellCommand,
            boolean seedProtected,
            boolean urgentClearLag
    ) {
        public static AgentPlan simple(GoalType goal, double utility, String reason) {
            return new AgentPlan(goal, utility, reason, 0, 0, Double.NaN, Double.NaN, Double.NaN, 0, false,
                    Integer.MIN_VALUE, null, false, false);
        }

        public static AgentPlan sell(double utility, String reason, String cmd, boolean urgent) {
            return new AgentPlan(GoalType.SELL_INVENTORY, utility, reason, 0, 0, Double.NaN, Double.NaN, Double.NaN, 0, false,
                    Integer.MIN_VALUE, cmd, false, urgent);
        }

        public static AgentPlan transit(double utility, String reason, int targetFloorY) {
            return new AgentPlan(GoalType.TRANSIT_FLOOR, utility, reason, 0, 0, Double.NaN, Double.NaN, Double.NaN, 0, false,
                    targetFloorY, null, false, false);
        }

        public static AgentPlan vacuum(GoalType goal, double utility, String reason, boolean seedProtected, boolean urgent) {
            return new AgentPlan(goal, utility, reason, 0, 0, Double.NaN, Double.NaN, Double.NaN, 0, false,
                    Integer.MIN_VALUE, null, seedProtected, urgent);
        }
    }

    public record BandCandidate(
            int rowLowBlk,
            int rowHighBlk,
            double plannedShift,
            double segLow,
            double segHigh,
            int estimatedBlocks,
            boolean fullBand
    ) {
        public double nearestEndpointDist(double curSweep, double curShift) {
            double dShift = Math.abs(plannedShift - curShift);
            double dSweep = Math.min(Math.abs(segLow - curSweep), Math.abs(segHigh - curSweep));
            return Math.hypot(dSweep, dShift);
        }
    }

    // ==================== PURE ROW & FLOOR READINESS RULES ====================

    public static double computeUnlockedRowMinRatio(int floorMinMaturePct) {
        int clamped = Math.max(40, Math.min(100, floorMinMaturePct));
        return Math.max(0.28, Math.min(0.42, (clamped / 100.0) * 0.40));
    }

    // CHANGED: Pure row eligibility with contiguous cluster detection (catches edge patches & half-planted rows; rejects 1-2 random regrowth!)
    public static boolean isRowHarvestEligible(RowSnapshot r, int floorMinMaturePct, boolean auditRecovery) {
        if (r == null || r.farmSpots() <= 0) {
            return false;
        }
        if (auditRecovery) {
            if (r.cycleState() == FarmWorldSnapshot.RowCycleState.EXHAUSTED) {
                return false;
            }
            if (r.isHarvestLocked()) {
                return r.maxContiguousMature() >= 4;
            }
            return r.matureCount() >= 3 && (r.maxContiguousMature() >= 3 || r.matureRatio() >= 0.05 || r.emptyCount() >= 4);
        }
        if (r.isHarvestLocked()) {
            return false;
        }
        if (r.matureCount() <= 0) {
            return r.unloadedSpots() > 0;
        }
        if (r.maxContiguousMature() >= 5) {
            return true;
        }
        double ratio = r.matureRatio();
        if (ratio >= computeUnlockedRowMinRatio(floorMinMaturePct)) {
            return true;
        }
        if (r.emptyCount() >= 8 && r.youngCount() <= r.farmSpots() * 0.45 && r.matureCount() >= 4) {
            return true;
        }
        int planted = r.matureCount() + r.youngCount();
        int minStandalone = Math.max(8, (int) Math.ceil(r.farmSpots() * 0.18));
        return planted > 0 && (r.matureCount() / (double) planted) >= 0.45 && r.matureCount() >= minStandalone;
    }

    /**
     * CHANGED: True ONLY when a floor genuinely has half-harvested work (interrupted mid-floor):
     * requires BOTH strongly mature untouched rows (>= 85% mature) AND freshly replanted/harvested rows
     * (empty farmland >= 8 OR rows with >= 75% young crops and <= 15% mature).
     * Prevents a normally growing floor at ~80% maturity from bypassing the UI Matang% setting!
     */
    public static boolean isHalfHarvestedFloorDistribution(
            int strongMatureRows,
            int freshlyReplantedRows,
            int totalEmptyFarmland
    ) {
        return strongMatureRows > 0 && (freshlyReplantedRows > 0 || totalEmptyFarmland >= 8);
    }

    /**
     * Unified floor readiness rule honoring UI Matang% while allowing immediate continuation
     * of any half-harvested floor (e.g. interrupted by AFK Guard or disconnect).
     */
    public static boolean isFloorReadyToWork(
            FloorSummary floor,
            String cycleMode,
            int minMaturePct,
            boolean hasAnySeed
    ) {
        if (floor == null || floor.totalFarmland() <= 0) {
            return false;
        }
        if ("PLANT".equals(cycleMode)) {
            return floor.emptyCount() > 0 && hasAnySeed;
        }
        boolean harvestReady = floor.matureCount() > 0
                && (floor.maturePct() >= minMaturePct || floor.hasHalfHarvestedCluster());
        if ("HARVEST".equals(cycleMode)) {
            return harvestReady;
        }
        return harvestReady || (floor.emptyCount() > 0 && hasAnySeed);
    }

    /**
     * Exact seed-safety calculation: true ONLY if guaranteed future seeds from standing mature rows
     * + offhand backup cover all current empty farmland + all standing mature rows (+ proportional safety margin).
     */
    public static boolean isSafeToSellActiveSeeds(
            int standingMatureCount,
            int curEmptyFarmland,
            int offhandSeedCount,
            double conservativeYieldPerBlock
    ) {
        if (curEmptyFarmland <= 0 && standingMatureCount <= 0) {
            return true;
        }
        if (standingMatureCount <= 0 && curEmptyFarmland > 0) {
            return false;
        }
        int guaranteedFuture = (int) Math.floor(standingMatureCount * Math.max(1.25, conservativeYieldPerBlock));
        int margin = Math.min(96, Math.max(16, (curEmptyFarmland + standingMatureCount) / 4));
        int needed = (int) Math.ceil((curEmptyFarmland + standingMatureCount) * 1.15) + margin;
        return (guaranteedFuture + offhandSeedCount) >= needed;
    }

    /**
     * CHANGED: Pure decision rule for zero-stop inline background selling during HARVEST or VACUUM_LOOT!
     */
    public static boolean shouldFireInlineBackgroundSell(
            boolean isVacuum,
            boolean acquiringSeedsForPlant,
            boolean harvestOnlyMode,
            boolean separateSeed,
            int emptySlots,
            int activeCropCount,
            int curEmptyFarmland,
            boolean safeToSellSeeds,
            int clearLagSec,
            int floorSeedItems,
            int offhandSeedCount
    ) {
        if (activeCropCount <= 0 || acquiringSeedsForPlant) {
            return false;
        }
        int threshold = isVacuum ? 4 : 5;
        if (emptySlots > threshold) {
            return false;
        }
        if (harvestOnlyMode || separateSeed || curEmptyFarmland <= 0 || safeToSellSeeds) {
            return true;
        }
        if (isVacuum && clearLagSec >= 0 && clearLagSec <= CLEARLAG_EMERGENCY_SEC) {
            return (floorSeedItems + offhandSeedCount) >= (curEmptyFarmland + 16);
        }
        return false;
    }

    /**
     * Picks the best floor to work next:
     * 1. Any reachable other floor that is ready to work (closest vertically first, preferring going UP from bottom or continuing cleanly).
     * Returns Integer.MIN_VALUE if none ready.
     */
    public static int chooseNextReadyFloorY(
            List<FloorSummary> floors,
            int currentFloorY,
            String cycleMode,
            int minMaturePct,
            boolean hasAnySeed
    ) {
        if (floors == null || floors.isEmpty()) {
            return Integer.MIN_VALUE;
        }
        int bestY = Integer.MIN_VALUE;
        int bestDist = Integer.MAX_VALUE;
        int bestPct = -1;
        for (FloorSummary f : floors) {
            if (Math.abs(f.floorY() - currentFloorY) < 3 || !f.reachable()) {
                continue;
            }
            if (!isFloorReadyToWork(f, cycleMode, minMaturePct, hasAnySeed)) {
                continue;
            }
            int dist = Math.abs(f.floorY() - currentFloorY);
            // Prefer highest-maturity ready floor when close, otherwise nearest ready floor
            if (bestY == Integer.MIN_VALUE || dist < bestDist || (dist == bestDist && f.maturePct() > bestPct)) {
                bestY = f.floorY();
                bestDist = dist;
                bestPct = f.maturePct();
            }
        }
        return bestY;
    }

    /**
     * Standby regrow target selector (User's hybrid rule #3):
     * Moves to whichever reachable floor currently has the HIGHEST maturity % to wait there,
     * while immediately jumping to any floor that hits >= Matang% first!
     */
    public static int chooseStandbyHighestMaturityFloorY(List<FloorSummary> floors, int currentFloorY) {
        if (floors == null || floors.isEmpty()) {
            return currentFloorY;
        }
        int curPct = -1;
        for (FloorSummary f : floors) {
            if (Math.abs(f.floorY() - currentFloorY) < 3) {
                curPct = f.maturePct();
                break;
            }
        }
        int bestY = currentFloorY;
        int bestPct = curPct;
        for (FloorSummary f : floors) {
            if (!f.reachable() || f.totalFarmland() <= 0) {
                continue;
            }
            if (f.maturePct() > bestPct + 4) {
                bestPct = f.maturePct();
                bestY = f.floorY();
            }
        }
        return bestY;
    }

    // ==================== PRIORITY RULE-BASED PLANNER ====================

    public static AgentPlan decide(WorldSnapshot s) {
        boolean fullMoney = "FULL_MONEY".equals(s.cycleMode());
        boolean harvestOnly = "HARVEST".equals(s.cycleMode());
        boolean plantOnly = "PLANT".equals(s.cycleMode());

        // 0. HARD PREREQUISITE #1: Approach farm if started outside P1–P2
        if (!s.insideFarm()) {
            if (s.distOutsideFarm() > 24.0) {
                return AgentPlan.simple(GoalType.STOP_ERROR, 1000.0,
                        "Terlalu jauh dari ladang P1–P2 (" + String.format("%.0f", s.distOutsideFarm()) + " blk)");
            }
            return AgentPlan.simple(GoalType.APPROACH_FARM_ENTRY, 990.0, "Masuk ke area ladang melalui pintu");
        }

        // 1. HARD PREREQUISITE #2: Enforce chosen Move Mode (FLY / SPRINT / WALK)
        boolean wantFly = s.moveMode() == null || "FLY".equals(s.moveMode());
        boolean wantGround = "SPRINT".equals(s.moveMode()) || "WALK".equals(s.moveMode());
        if ((wantFly && !s.isFlying()) || (wantGround && s.isFlying())) {
            return AgentPlan.simple(GoalType.ENSURE_MOVE_MODE, 980.0,
                    wantFly ? "Aktifkan /fly & lepas landas aman" : "Mendarat sesuai mode " + s.moveMode());
        }

        // 2. AFK GUARD CLEAN-AND-SECURE OVERRIDE
        if (s.afkGuardCleanRequested()) {
            return planAfkGuardClean(s);
        }

        // Build exact harvest & plant band candidates from current immutable row snapshot
        List<BandCandidate> harvestBands = plantOnly
                ? List.of()
                : buildHarvestBands(s, false);
        List<BandCandidate> fullPlantBands = harvestOnly
                ? List.of()
                : buildPlantBands(s, true, plantOnly);
        List<BandCandidate> allPlantBands = harvestOnly
                ? List.of()
                : buildPlantBands(s, false, plantOnly);

        int remMature = 0;
        int curEmpty = 0;
        for (RowSnapshot r : s.rows()) {
            if (isRowHarvestEligible(r, s.minMaturePct(), false)) {
                remMature += r.matureCount();
            }
            if (r.cycleState() != FarmWorldSnapshot.RowCycleState.EXHAUSTED) {
                curEmpty += r.emptyCount();
            }
        }

        boolean safeToSellSeeds = isSafeToSellActiveSeeds(
                remMature, curEmpty, s.offhandSeedCount(), s.conservativeYieldPerBlock());
        int floorLootCount = s.loot().entityCount();
        int floorLootItems = s.loot().totalItems();
        int floorSeedItems = s.loot().seedItems();
        int floorLootStacks = s.loot().estimatedStacks();

        // Always sell safe non-seed leftover items (e.g. poisonous_potato, crops from another floor) when bag <= 4 slots
        if (s.emptySlots() <= 4 && s.nonSeedSellCommand() != null) {
            return AgentPlan.sell(960.0, "Jual item sampingan non-bibit", s.nonSeedSellCommand(), false);
        }

        // 3. HARD INVARIANT: 0 empty slots & 0 farm items -> stop cleanly (never misreport carrots as non-farm!)
        if (s.emptySlots() == 0 && s.totalFarmItems() <= 0) {
            return AgentPlan.simple(GoalType.STOP_ERROR, 950.0, "Tas penuh oleh item non-farm!");
        }

        // 4. DYNAMIC CLEARLAG PROFIT-MAXIMIZING AI (FULL_MONEY)
        if (fullMoney && s.clearLagSec() >= 0 && s.clearLagSec() <= CLEARLAG_EMERGENCY_SEC) {
            AgentPlan clPlan = planClearLagEmergency(s, allPlantBands, remMature, curEmpty, safeToSellSeeds);
            if (clPlan != null) {
                return clPlan;
            }
        }

        // 5. ACTIVE SEED ACQUISITION (when planting ran out of seeds -> NEVER sell harvested seeds, and NEVER harvest during ClearLag <= 32s!)
        if (!harvestOnly && s.acquiringSeedsForPlant()) {
            List<BandCandidate> targetPlantList = !fullPlantBands.isEmpty() ? fullPlantBands : allPlantBands;
            if (s.activeSeedCount() >= Math.min(64, Math.max(16, curEmpty)) && !targetPlantList.isEmpty()) {
                BandCandidate bestP = pickEdgeFirst(targetPlantList, s.preferHighToLow(), s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.PLANT_BAND, 920.0, "Bibit terisi -> langsung prioritas TANAM", bestP, true, false);
            }
            if (fullMoney && floorSeedItems > 0 && s.emptySlots() > 0) {
                return AgentPlan.vacuum(GoalType.VACUUM_LOOT, 915.0, "Sedot bibit lantai (jual dikunci)", true, false);
            }
            if (s.activeSeedCount() > 0 && !allPlantBands.isEmpty()) {
                BandCandidate bestP = pickEdgeFirst(allPlantBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.PLANT_BAND, 910.0, "Gunakan bibit yang ada untuk tanam dulu", bestP, true, false);
            }
            // CHANGED: Hard ClearLag <= 32s guard — NEVER start a new restock harvest within 32s of ClearLag!
            if (fullMoney && s.clearLagSec() >= 0 && s.clearLagSec() <= CLEARLAG_NO_NEW_HARVEST_SEC) {
                return AgentPlan.vacuum(GoalType.CLEARLAG_VACUUM, 908.0,
                        "Tahan panen bibit baru (CL " + s.clearLagSec() + "s <= 32s)", false, true);
            }
            List<BandCandidate> restockHarvest = !harvestBands.isEmpty() ? harvestBands : buildHarvestBands(s, true);
            if (!restockHarvest.isEmpty()) {
                BandCandidate nearestH = pickNearest(restockHarvest, s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.HARVEST_ROW, 905.0, "Panen baris penuh untuk isi bibit", nearestH, true, false);
            }
        }

        // 6. FULL BAG / LOW SLOT RESOLUTION (PRECONDITION FOR HARVEST & VACUUM)
        if (s.emptySlots() <= Math.max(2, Math.min(s.safeEmptySlots(), s.usableSlots() / 3))) {
            // 6a. Separate-seed crop (Wheat/Beetroot): sell main crop freely anytime!
            if (s.separateSeed() && s.activeCropCount() > 0 && s.sellCommandItemSafe()) {
                return AgentPlan.sell(890.0, "Jual hasil panen (bibit aman terpisah)",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
            }
            // 6b. High-speed Rolling 5x5 rule: during HARVEST with abundant standing mature crops (safeToSellSeeds),
            //     if NO full 5x5 plant band is ready yet -> SELL immediately (0.2s) so we NEVER cut rows into 1-row planting!
            boolean canSellActive = !s.separateSeed() && s.activeCropCount() > 0
                    && (harvestOnly || (safeToSellSeeds && fullPlantBands.isEmpty()));
            if (canSellActive) {
                return AgentPlan.sell(885.0, "Jual cepat untuk lanjut panen penuh 5 baris",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
            }
            // 6c. Full 5x5 plant band is ready & bag is getting full -> PLANT 5x5 band!
            if (!harvestOnly && !fullPlantBands.isEmpty() && s.activeSeedCount() >= 32) {
                BandCandidate band5 = pickEdgeFirst(fullPlantBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.PLANT_BAND, 880.0, "Pita 5x5 siap & tas penuh -> tanam 5 baris sekaligus", band5, true, false);
            }
            // 6d. Critical 0-slot bag in seed-lock zone (!safeToSellSeeds) -> plant partial rows to free slots!
            if (s.emptySlots() <= 1 && !harvestOnly && !allPlantBands.isEmpty() && s.activeSeedCount() > 0) {
                BandCandidate largestP = pickLargest(allPlantBands);
                return toBandPlan(GoalType.PLANT_BAND, 875.0, "Tas 0-1 slot & kunci bibit -> tanam untuk buka slot", largestP, true, false);
            }
            // 6e. Last resort 0-slot sell if curEmpty == 0 or floor+offhand strictly guarantees replanting
            if (s.emptySlots() == 0 && s.activeCropCount() > 0
                    && (curEmpty == 0 || safeToSellSeeds || (floorSeedItems + s.offhandSeedCount()) >= curEmpty + 16)) {
                return AgentPlan.sell(870.0, "Tas 0 slot -> jual aman",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
            }
        }

        // 7. CHANGED: Strictly enforce UI Matang% on clean untouched floors (0 empty, 0 loot, no rows already worked, not half-harvested)!
        boolean anyRowTouchedOnFloor = false;
        for (RowSnapshot r : s.rows()) {
            if (r.cycleState() != FarmWorldSnapshot.RowCycleState.UNTOUCHED) {
                anyRowTouchedOnFloor = true;
                break;
            }
        }
        int totalUnignoredLootCount = Math.max(floorLootCount, s.rawLoot() != null ? s.rawLoot().entityCount() : 0);
        boolean floorImmatureSkip = !plantOnly && s.floorTotalFarmland() > 0 && curEmpty == 0
                && (!fullMoney || totalUnignoredLootCount == 0)
                && !anyRowTouchedOnFloor
                && !s.floorHasHalfHarvestedCluster()
                && s.floorMaturePct() < s.minMaturePct();
        if (floorImmatureSkip) {
            return planFloorCompleteOrTransition(s, false);
        }

        // 8. PRIORITY-ORDERED NORMAL WORKFLOW (ALL 4 MODES)
        // 8a. PLANT-ONLY mode
        if (plantOnly) {
            if (!allPlantBands.isEmpty()) {
                if (s.activeSeedCount() <= 0) {
                    return AgentPlan.simple(GoalType.STOP_ERROR, 800.0, "Bibit habis di mode Tanam!");
                }
                BandCandidate b = pickEdgeFirst(allPlantBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.PLANT_BAND, 800.0, "Tanam berurutan dari baris tepi", b, true, false);
            }
            return planFloorCompleteOrTransition(s, true);
        }

        // 8b. HARVEST-ONLY mode
        if (harvestOnly) {
            if (!harvestBands.isEmpty()) {
                BandCandidate b = pickEdgeFirst(harvestBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.HARVEST_ROW, 800.0, "Panen berurutan dari baris tepi", b, false, false);
            }
            return planFloorCompleteOrTransition(s, true);
        }

        // 8c. CHANGED: Deterministic priority workflow for FULL & FULL_MONEY (honest priority order — zero loot wiped by ClearLag!)
        //     1) ClearLag Caution & Pre-Hold (23..38s): vacuum all loot -> plant empty -> if <= 32s, sell or HOLD (never start new harvest!)
        if (fullMoney && s.clearLagSec() > CLEARLAG_EMERGENCY_SEC && s.clearLagSec() <= CLEARLAG_CAUTION_SEC) {
            if (floorLootCount > 0 && s.emptySlots() > 0) {
                return AgentPlan.vacuum(GoalType.VACUUM_LOOT, 95.0,
                        "ClearLag " + s.clearLagSec() + "s -> sedot " + floorLootItems + " loot dulu", false, false);
            }
            if (!allPlantBands.isEmpty() && s.activeSeedCount() > 0) {
                BandCandidate nearP = pickNearest(allPlantBands, s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.PLANT_BAND, 92.0,
                        "ClearLag " + s.clearLagSec() + "s & lantai bersih -> sambil tanam", nearP, true, false);
            }
            if (s.clearLagSec() <= CLEARLAG_NO_NEW_HARVEST_SEC) {
                if (curEmpty == 0 && s.emptySlots() <= Math.max(s.safeEmptySlots() + 2, s.usableSlots() / 2)
                        && s.activeCropCount() > 0 && (s.separateSeed() || safeToSellSeeds)) {
                    return AgentPlan.sell(91.0, "ClearLag " + s.clearLagSec() + "s -> jual proaktif sambil tunggu",
                            formatSellCommand(s.baseSellCommand(), s.cropSellToken()), true);
                }
                return AgentPlan.vacuum(GoalType.CLEARLAG_VACUUM, 90.0,
                        "Tahan panen baru (CL " + s.clearLagSec() + "s, lantai aman 0 loot)", false, true);
            }
        }

        //     2) Full 5x5 Plant Band ALWAYS takes priority over post-plant vacuum so 5-row harvest -> 1x 5x5 plant stays unbroken!
        if (!fullPlantBands.isEmpty()) {
            BandCandidate outer5 = pickEdgeFirst(fullPlantBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
            int minSeedNeed = Math.min(64, Math.max(16, outer5.estimatedBlocks() / 3));
            if (fullMoney && s.activeSeedCount() < minSeedNeed && floorSeedItems > 0 && s.emptySlots() > 0) {
                return AgentPlan.vacuum(GoalType.VACUUM_LOOT, 102.0, "Sedot bibit untuk pita tanam 5x5", true, false);
            }
            if (s.activeSeedCount() > 0) {
                return toBandPlan(GoalType.PLANT_BAND, 100.0, "Pita 5x5 penuh siap -> tanam optimal 5 baris", outer5, true, false);
            }
        }

        //     3) Fast Corridor Sprint-Fly loot banking right after PLANT_BAND (or emergency entity cap >= 6500 items)
        if (fullMoney && floorLootCount > 0 && s.emptySlots() > 0
                && ((s.justFinishedPlantBand() && floorLootItems >= 32) || floorLootItems >= 6500)) {
            return AgentPlan.vacuum(GoalType.VACUUM_LOOT, 96.0,
                    "Amankan profit: sedot " + floorLootItems + " loot lantai (Corridor Sprint-Fly)", false, false);
        }

        if (!harvestBands.isEmpty()) {
            // CHANGED: Only pre-sell before a new harvest row when bag is <= 6 empty slots (eliminates back-to-back double-sells!)
            int preSellCap = Math.max(4, Math.min(6, s.safeEmptySlots()));
            if (s.emptySlots() <= preSellCap && s.activeCropCount() > 0 && (s.separateSeed() || safeToSellSeeds)) {
                return AgentPlan.sell(84.0, "Pre-sell bersih sebelum baris panen baru",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
            }
            BandCandidate nextH = pickEdgeFirst(harvestBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
            return toBandPlan(GoalType.HARVEST_ROW, 80.0, "Panen baris matang berikutnya (urut tepi)", nextH, false, false);
        }

        // All mature rows on floor harvested -> finish remaining empty farmland!
        if (!allPlantBands.isEmpty()) {
            if (s.activeSeedCount() <= 0) {
                if (fullMoney && floorSeedItems > 0 && s.emptySlots() > 0) {
                    return AgentPlan.vacuum(GoalType.VACUUM_LOOT, 78.0, "Sedot sisa bibit lantai untuk tanam akhir", true, false);
                }
                List<BandCandidate> partialH = buildHarvestBands(s, true);
                if (!partialH.isEmpty()) {
                    BandCandidate pH = pickNearest(partialH, s.playerSweep(), s.playerShift());
                    return toBandPlan(GoalType.HARVEST_ROW, 76.0, "Panen sisa matang untuk bibit", pH, true, false);
                }
                // Cross-floor seed rescue if multi-floor is ON
                if (s.multiFloorEnabled()) {
                    int donorY = chooseNextReadyFloorY(s.allFloors(), s.currentFloorY(), "HARVEST", 50, true);
                    if (donorY != Integer.MIN_VALUE) {
                        return AgentPlan.transit(74.0, "Pinjam bibit dari lantai Y=" + donorY, donorY);
                    }
                }
                return AgentPlan.simple(GoalType.STOP_ERROR, 70.0, "Bibit habis & tidak ada tanaman matang tersisa!");
            }
            BandCandidate remP = pickEdgeFirst(allPlantBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
            return toBandPlan(GoalType.PLANT_BAND, 75.0, "Tuntaskan sisa farmland kosong di lantai", remP, true, false);
        }

        // 9. END-OF-FLOOR 3-STAGE AUDIT: (1) Remaining partial mature -> (2) Floating loot -> (3) Final sell -> (4) Next floor / Standby
        if (s.currentFloorAuditsDone() < 2) {
            List<BandCandidate> auditH = buildHarvestBands(s, true);
            if (!auditH.isEmpty()) {
                BandCandidate aH = pickNearest(auditH, s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.HARVEST_ROW, 68.0, "Audit akhir: sapu sisa tanaman matang", aH, false, false);
            }
        }
        if (fullMoney && floorLootCount > 0) {
            if (s.emptySlots() > 0) {
                return AgentPlan.vacuum(GoalType.VACUUM_LOOT, 66.0, "Audit akhir: sedot 100% sisa loot lantai (" + floorLootItems + ")", false, false);
            }
            if (s.activeCropCount() > 0) {
                return AgentPlan.sell(67.0, "Jual penuh agar bisa sedot sisa loot akhir",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
            }
        }
        if (!s.finalSellExhausted() && curEmpty == 0 && s.activeCropCount() > 0 && (!s.separateSeed() || s.sellCommandItemSafe())) {
            return AgentPlan.sell(62.0, "Lantai 100% tertanam -> jual seluruh sisa hasil panen",
                    formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
        }

        return planFloorCompleteOrTransition(s, true);
    }

    /**
     * ClearLag Emergency Planner (<= 22s):
     * Evaluates bag free space vs floating loot vs empty farmland seed needs and synthesizes the highest-profit safe sequence:
     * - Bag fits all loot -> VACUUM ALL -> PLANT -> SELL
     * - Loot exceeds bag -> if floor/standing seeds guarantee replant: VACUUM/SELL -> VACUUM remainder -> PLANT -> SELL
     * - Bag holds only replant seeds -> PLANT to open space -> VACUUM -> SELL
     */
    private static AgentPlan planClearLagEmergency(
            WorldSnapshot s,
            List<BandCandidate> allPlantBands,
            int remMature,
            int curEmpty,
            boolean safeToSellSeeds
    ) {
        int lootEntities = s.loot().entityCount();
        int lootItems = s.loot().totalItems();
        int floorSeeds = s.loot().seedItems();
        int lootStacks = s.loot().estimatedStacks();

        if (lootEntities > 0) {
            // Case A: Bag has space right now!
            if (s.emptySlots() > 1 || (s.emptySlots() == 1 && lootStacks <= 1)) {
                return AgentPlan.vacuum(GoalType.CLEARLAG_VACUUM, 945.0,
                        "ClearLag " + s.clearLagSec() + "s: amankan " + lootItems + " loot dulu!", false, true);
            }
            // Case B: Bag is critically full (<= 1 slot) while loot is still on floor!
            boolean replantGuaranteedAfterSell = s.separateSeed()
                    || curEmpty <= 0
                    || safeToSellSeeds
                    || (floorSeeds + s.offhandSeedCount()) >= (curEmpty + 16);
            if (!s.acquiringSeedsForPlant() && replantGuaranteedAfterSell && s.activeCropCount() > 0) {
                return AgentPlan.sell(942.0,
                        "ClearLag " + s.clearLagSec() + "s: jual cepat utk buka 30 slot & selamatkan " + lootItems + " loot",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), true);
            }
            // Case C: Bag holds the ONLY seeds for empty farmland -> plant immediately to open slots & protect seeds!
            if (!allPlantBands.isEmpty() && s.activeSeedCount() > 0) {
                BandCandidate nearP = pickNearest(allPlantBands, s.playerSweep(), s.playerShift());
                return toBandPlan(GoalType.PLANT_BAND, 940.0,
                        "ClearLag " + s.clearLagSec() + "s: tanam dulu utk buka slot & jaga bibit", nearP, true, true);
            }
            // Fallback sell if no plantable rows exist
            if (s.activeCropCount() > 0) {
                return AgentPlan.sell(938.0, "ClearLag darurat: jual utk buka slot sedot",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), true);
            }
            return null;
        }

        // Floor is clean during ClearLag emergency window (0..22s): NEVER harvest new drops that would be wiped!
        // Instead, productively plant empty farmland or proactively sell excess if safe!
        if (!allPlantBands.isEmpty() && s.activeSeedCount() > 0) {
            BandCandidate nearP = pickNearest(allPlantBands, s.playerSweep(), s.playerShift());
            return toBandPlan(GoalType.PLANT_BAND, 935.0,
                    "Lantai bersih (CL " + s.clearLagSec() + "s) -> tanam lahan kosong dulu!", nearP, true, true);
        }
        if (curEmpty == 0 && s.emptySlots() <= Math.max(s.safeEmptySlots() + 2, s.usableSlots() / 2)
                && s.activeCropCount() > 0 && (s.separateSeed() || safeToSellSeeds)) {
            return AgentPlan.sell(932.0, "Lantai bersih (CL " + s.clearLagSec() + "s) -> jual sisa panen",
                    formatSellCommand(s.baseSellCommand(), s.cropSellToken()), true);
        }
        // Hold safely on clean floor until ClearLag finishes
        return AgentPlan.vacuum(GoalType.CLEARLAG_VACUUM, 930.0,
                "Tunggu ClearLag selesai (" + s.clearLagSec() + "s, lantai aman 0 loot)", false, true);
    }

    private static AgentPlan planAfkGuardClean(WorldSnapshot s) {
        if ("FULL_MONEY".equals(s.cycleMode()) && s.loot().entityCount() > 0 && s.emptySlots() > 0) {
            return AgentPlan.vacuum(GoalType.AFK_GUARD_CLEAN, 975.0, "AFK Guard: sedot sisa loot", false, false);
        }
        List<BandCandidate> pBands = buildPlantBands(s, false, true);
        if (!pBands.isEmpty() && s.activeSeedCount() > 0) {
            BandCandidate b = pickEdgeFirst(pBands, s.preferHighToLow(), s.playerSweep(), s.playerShift());
            return toBandPlan(GoalType.PLANT_BAND, 972.0, "AFK Guard: tanam farmland kosong", b, true, false);
        }
        if (s.activeCropCount() > 0 && (s.floorEmptyCount() == 0 || s.separateSeed())) {
            return AgentPlan.sell(970.0, "AFK Guard: jual hasil panen",
                    formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
        }
        return AgentPlan.simple(GoalType.STOP_COMPLETE, 968.0, "AFK Guard: lahan bersih & aman!");
    }

    private static AgentPlan planFloorCompleteOrTransition(WorldSnapshot s, boolean floorFinished) {
        // CHANGED: HARD INVARIANT #1 — Check rawLoot (100% unignored drops) so NO loot is ever left behind on floor transition!
        FarmWorldSnapshot.LootSnapshot checkLoot = (s.rawLoot() != null && s.rawLoot().entityCount() > s.loot().entityCount())
                ? s.rawLoot()
                : s.loot();
        if ("FULL_MONEY".equals(s.cycleMode()) && checkLoot.entityCount() > 0) {
            if (s.emptySlots() > 0) {
                return AgentPlan.vacuum(GoalType.VACUUM_LOOT, 66.0,
                        "Wajib sedot " + checkLoot.totalItems() + " loot sebelum pindah lantai!", false, false);
            }
            if (s.nonSeedSellCommand() != null) {
                return AgentPlan.sell(67.0, "Jual item sampingan agar bisa sedot sisa loot", s.nonSeedSellCommand(), false);
            }
            if (s.activeCropCount() > 0) {
                return AgentPlan.sell(67.0, "Jual penuh agar bisa sedot sisa loot sebelum pindah lantai",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
            }
            if (s.totalFarmItems() <= 0) {
                return AgentPlan.simple(GoalType.STOP_ERROR, 67.0, "Tas penuh oleh item non-farm saat audit loot!");
            }
        }
        // CHANGED: HARD INVARIANT #2 — Sell remaining harvest before leaving floor in BOTH HARVEST mode and FULL/FULL_MONEY,
        //          while respecting finalSellExhausted so unsellable hotbar leftovers NEVER trap the bot in Farm:Jual$!
        boolean harvestModeExit = "HARVEST".equals(s.cycleMode());
        if (!s.finalSellExhausted() && (harvestModeExit || s.floorEmptyCount() == 0) && (!s.separateSeed() || s.sellCommandItemSafe())) {
            if (s.activeCropCount() > 0) {
                return AgentPlan.sell(62.0, "Jual seluruh sisa panen sebelum pindah lantai",
                        formatSellCommand(s.baseSellCommand(), s.cropSellToken()), false);
            }
            if (harvestModeExit && s.separateSeed() && s.activeSeedCount() > 0) {
                return AgentPlan.sell(61.0, "Jual sisa bibit mode Panen sebelum pindah lantai",
                        formatSellCommand(s.baseSellCommand(), s.seedSellToken()), false);
            }
        }
        boolean hasAnySeed = s.activeSeedCount() > 0 || s.offhandSeedCount() > 0 || s.totalFarmItems() > 0;
        if (s.multiFloorEnabled()) {
            int nextReadyY = chooseNextReadyFloorY(
                    s.allFloors(), s.currentFloorY(), s.cycleMode(), s.minMaturePct(), hasAnySeed);
            if (nextReadyY != Integer.MIN_VALUE) {
                return AgentPlan.transit(55.0, "Pindah ke lantai siap Y=" + nextReadyY, nextReadyY);
            }
        }
        if (s.autoLoopEnabled()) {
            if (s.multiFloorEnabled()) {
                int standbyY = chooseStandbyHighestMaturityFloorY(s.allFloors(), s.currentFloorY());
                if (standbyY != s.currentFloorY() && Math.abs(standbyY - s.currentFloorY()) >= 3) {
                    return AgentPlan.transit(45.0, "Standby ke lantai paling cepat matang Y=" + standbyY, standbyY);
                }
            }
            return AgentPlan.simple(GoalType.STANDBY_REGROW, 40.0,
                    "Menunggu regrow >= " + s.minMaturePct() + "% (pantau semua lantai)");
        }
        String doneMsg = floorFinished
                ? "Semua lantai selesai terverifikasi!"
                : (s.floorMaturePct() < s.minMaturePct()
                        ? ("Lantai belum mencapai Matang% >= " + s.minMaturePct() + "% (saat ini " + s.floorMaturePct() + "%).")
                        : "Tidak ada pekerjaan tersisa.");
        return AgentPlan.simple(GoalType.STOP_COMPLETE, 10.0, doneMsg);
    }

    // ==================== BAND PACKAGING HELPERS ====================

    public static List<BandCandidate> buildHarvestBands(WorldSnapshot s, boolean auditRecovery) {
        List<RowSnapshot> rows = s.rows();
        int n = rows.size();
        List<BandCandidate> out = new ArrayList<>();
        if (n == 0) return out;

        int stepH = Math.max(1, s.harvestStep());
        int rad = stepH / 2;
        boolean[] elig = new boolean[n];
        for (int i = 0; i < n; i++) {
            elig[i] = isRowHarvestEligible(rows.get(i), s.minMaturePct(), auditRecovery);
        }

        int i = 0;
        while (i < n) {
            if (!elig[i]) {
                i++;
                continue;
            }
            int a = i;
            while (i < n && elig[i]) i++;
            int b = i - 1;
            int w = b - a + 1;

            List<int[]> chunks = splitRun(a, b, w, stepH, rad, s.preferHighToLow(), false, false, false);
            for (int[] ch : chunks) {
                BandCandidate cand = createBand(rows, ch[0], ch[1], ch[2], stepH, true, s.sweepMin(), s.sweepMax());
                if (cand != null) out.add(cand);
            }
        }
        return out;
    }

    public static List<BandCandidate> buildPlantBands(WorldSnapshot s, boolean fullBandsOnly, boolean plantOnlyMode) {
        List<RowSnapshot> rows = s.rows();
        int n = rows.size();
        List<BandCandidate> out = new ArrayList<>();
        if (n == 0) return out;

        int stepP = Math.max(1, s.plantStep());
        int rad = stepP / 2;
        boolean[] harvReady = new boolean[n];
        boolean[] plantable = new boolean[n];
        for (int i = 0; i < n; i++) {
            RowSnapshot r = rows.get(i);
            harvReady[i] = !plantOnlyMode && isRowHarvestEligible(r, s.minMaturePct(), false);
            plantable[i] = r.emptyCount() > 0 && !harvReady[i]
                    && r.cycleState() != FarmWorldSnapshot.RowCycleState.EXHAUSTED;
        }

        int i = 0;
        while (i < n) {
            if (!plantable[i]) {
                i++;
                continue;
            }
            int a = i;
            while (i < n && plantable[i]) i++;
            int b = i - 1;
            int w = b - a + 1;
            if (fullBandsOnly && w < stepP) continue;

            boolean harvBelow = (a - 1 >= 0 && harvReady[a - 1]);
            boolean harvAbove = (b + 1 < n && harvReady[b + 1]);
            List<int[]> chunks = splitRun(a, b, w, stepP, rad, s.preferHighToLow(), fullBandsOnly, harvBelow, harvAbove);
            for (int[] ch : chunks) {
                BandCandidate cand = createBand(rows, ch[0], ch[1], ch[2], stepP, false, s.sweepMin(), s.sweepMax());
                if (cand != null) out.add(cand);
            }
        }
        return out;
    }

    private static List<int[]> splitRun(
            int a, int b, int w, int step, int rad,
            boolean preferHighToLow, boolean fullOnly,
            boolean harvBelow, boolean harvAbove
    ) {
        List<int[]> chunks = new ArrayList<>();
        boolean fromHigh = fullOnly
                ? ((harvBelow && !harvAbove) ? true : ((harvAbove && !harvBelow) ? false : preferHighToLow))
                : preferHighToLow;

        if (fullOnly) {
            int count = w / step;
            if (fromHigh) {
                int hi = b;
                for (int k = 0; k < count; k++) {
                    int lo = hi - step + 1;
                    chunks.add(new int[]{lo, hi, hi - rad});
                    hi = lo - 1;
                }
            } else {
                int lo = a;
                for (int k = 0; k < count; k++) {
                    int hi = lo + step - 1;
                    chunks.add(new int[]{lo, hi, lo + rad});
                    lo = hi + 1;
                }
            }
            return chunks;
        }

        if (w <= step) {
            chunks.add(new int[]{a, b, (a + b) / 2});
        } else if (fromHigh) {
            int hi = b;
            while (hi - step + 1 > a) {
                int lo = hi - step + 1;
                chunks.add(new int[]{lo, hi, hi - rad});
                hi = lo - 1;
            }
            chunks.add(new int[]{a, hi, (a + hi) / 2});
        } else {
            int lo = a;
            while (lo + step - 1 < b) {
                int hi = lo + step - 1;
                chunks.add(new int[]{lo, hi, lo + rad});
                lo = hi + 1;
            }
            chunks.add(new int[]{lo, b, (lo + b) / 2});
        }
        return chunks;
    }

    private static BandCandidate createBand(
            List<RowSnapshot> rows, int lo, int hi, int mid, int step,
            boolean forHarvest, double sweepMin, double sweepMax
    ) {
        int est = 0;
        boolean anyUnloaded = false;
        boolean fullFreshHarvest = forHarvest;
        double minSw = Double.POSITIVE_INFINITY;
        double maxSw = Double.NEGATIVE_INFINITY;
        for (int k = lo; k <= hi; k++) {
            RowSnapshot r = rows.get(k);
            if (r.unloadedSpots() > 0) anyUnloaded = true;
            if (forHarvest && (r.emptyCount() > 0 || r.cycleState() != FarmWorldSnapshot.RowCycleState.UNTOUCHED)) {
                fullFreshHarvest = false;
            }
            if (forHarvest) {
                est += r.matureCount();
                if (!Double.isNaN(r.minMatureSweep())) {
                    minSw = Math.min(minSw, r.minMatureSweep());
                    maxSw = Math.max(maxSw, r.maxMatureSweep());
                }
            } else {
                est += r.emptyCount();
                if (!Double.isNaN(r.minEmptySweep())) {
                    minSw = Math.min(minSw, r.minEmptySweep());
                    maxSw = Math.max(maxSw, r.maxEmptySweep());
                }
            }
        }
        if (est <= 0 && !anyUnloaded) return null;

        double segLow = (anyUnloaded || fullFreshHarvest || Double.isInfinite(minSw))
                ? (sweepMin + 0.50)
                : Math.max(sweepMin + 0.50, minSw - 1.5);
        double segHigh = (anyUnloaded || fullFreshHarvest || Double.isInfinite(maxSw))
                ? (sweepMax - 0.50)
                : Math.min(sweepMax - 0.50, maxSw + 1.5);
        return new BandCandidate(
                rows.get(lo).rowBlk(),
                rows.get(hi).rowBlk(),
                rows.get(mid).rowBlk() + 0.5,
                segLow, segHigh, est, (hi - lo + 1) == step
        );
    }

    private static BandCandidate pickEdgeFirst(List<BandCandidate> list, boolean preferHighToLow, double curSw, double curSh) {
        BandCandidate best = list.get(0);
        int bestEdge = preferHighToLow ? best.rowHighBlk() : best.rowLowBlk();
        double bestDist = best.nearestEndpointDist(curSw, curSh);
        for (int i = 1; i < list.size(); i++) {
            BandCandidate c = list.get(i);
            int edge = preferHighToLow ? c.rowHighBlk() : c.rowLowBlk();
            boolean better = preferHighToLow ? (edge > bestEdge) : (edge < bestEdge);
            double d = c.nearestEndpointDist(curSw, curSh);
            if (better || (edge == bestEdge && d < bestDist)) {
                best = c;
                bestEdge = edge;
                bestDist = d;
            }
        }
        return best;
    }

    private static BandCandidate pickNearest(List<BandCandidate> list, double curSw, double curSh) {
        BandCandidate best = list.get(0);
        double bestDist = best.nearestEndpointDist(curSw, curSh);
        for (int i = 1; i < list.size(); i++) {
            double d = list.get(i).nearestEndpointDist(curSw, curSh);
            if (d < bestDist) {
                bestDist = d;
                best = list.get(i);
            }
        }
        return best;
    }

    private static BandCandidate pickLargest(List<BandCandidate> list) {
        BandCandidate best = list.get(0);
        for (int i = 1; i < list.size(); i++) {
            if (list.get(i).estimatedBlocks() > best.estimatedBlocks()) {
                best = list.get(i);
            }
        }
        return best;
    }

    private static AgentPlan toBandPlan(GoalType g, double utility, String reason, BandCandidate b, boolean seedProt, boolean urgent) {
        return new AgentPlan(g, utility, reason, b.rowLowBlk(), b.rowHighBlk(), b.plannedShift(),
                b.segLow(), b.segHigh(), b.estimatedBlocks(), b.fullBand(), Integer.MIN_VALUE, null, seedProt, urgent);
    }

    public static String formatSellCommand(String baseCmd, String itemToken) {
        String clean = (baseCmd == null || baseCmd.isBlank()) ? "sellall inventory" : baseCmd.trim();
        if (clean.startsWith("/")) {
            clean = clean.substring(1).trim();
        }
        if (clean.toLowerCase(java.util.Locale.ROOT).contains("{item}")) {
            String rep = (itemToken != null) ? itemToken : "";
            return clean.replaceAll("(?i)\\{item\\}", java.util.regex.Matcher.quoteReplacement(rep))
                    .replaceAll("\\s+", " ").trim();
        }
        if (clean.equalsIgnoreCase("sellall inventory") && itemToken != null && !itemToken.isBlank()) {
            return clean + " " + itemToken;
        }
        return clean;
    }
}
