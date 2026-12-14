package com.tinymacgz.preset;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure decision and math helpers for AutoFarmManager (no Minecraft dependencies).
 * Designed to be unit-tested standalone without launching the game.
 */
public final class AutoFarmLogic {
    private AutoFarmLogic() {
    }

    // CHANGED: Immutable 2D block waypoint for pure path simplification & multi-floor transit
    public record FloorWaypoint(int x, int z) {
    }

    /**
     * Hysteresis-based velocity-capped Sprint-Fly for 1x1 harvesting (~16.5-17.5 b/s):
     * - Turns sprint ON when velSweep < 0.80 blocks/tick
     * - Turns sprint OFF when velSweep >= 0.91 blocks/tick
     */
    public static boolean shouldSprintHarvest1x1(
            boolean revisitSlowMode,
            boolean obstacleAhead,
            double velSweep,
            boolean currentlySprinting
    ) {
        if (revisitSlowMode || obstacleAhead) {
            return false;
        }
        if (currentlySprinting) {
            return velSweep < 0.91;
        }
        return velSweep < 0.80;
    }

    public static boolean shouldSprintHarvest1x1(boolean revisitSlowMode, boolean obstacleAhead, double velSweep) {
        return shouldSprintHarvest1x1(revisitSlowMode, obstacleAhead, velSweep, false);
    }

    /**
     * Unified eligibility check shared by final layer audit recovery and task generation,
     * preventing partial-mature rows (e.g. 4..11 mature crops) from being dropped on recovery.
     */
    public static boolean isRowEligibleForHarvest(
            boolean harvestReady,
            int matureCount,
            double matureRatio,
            boolean unknownMaturity,
            boolean includePartialMature
    ) {
        if (harvestReady || unknownMaturity) {
            return true;
        }
        return includePartialMature && matureCount >= 4 && matureRatio >= 0.08;
    }

    /**
     * Prevents starting a new harvest strip right before ClearLag emergency panic triggers.
     */
    public static boolean shouldHoldNewHarvestBeforeClearLag(int clearLagSec, int emergencySec, int holdBufferSec) {
        return clearLagSec >= 0 && clearLagSec <= (emergencySec + holdBufferSec);
    }

    /**
     * Clamps the corridor average shift near the closest drop so Sprint-Fly (~21.6 b/s)
     * stays well inside the natural item pickup radius (~1.25 blocks) without camera wobble.
     */
    public static double computeCorridorTargetShift(double nearestShift, double avgCorridorShift, double maxOffset) {
        return Math.max(nearestShift - maxOffset, Math.min(nearestShift + maxOffset, avgCorridorShift));
    }

    /**
     * Returns temporary ignore duration (ms) for an unreachable stuck ItemEntity.
     */
    public static long computeVacuumBanMs(boolean panicClearLag) {
        return panicClearLag ? 10_000L : 12_000L;
    }

    // ==================== CHANGED: PURE DYNAMIC MULTI-FLOOR LOGIC ====================

    /**
     * Clusters adjacent/terrace Y levels (distance < 3 blocks) into distinct farm stories
     * by keeping the Y level with the highest farmland count in each cluster.
     * Supports arbitrary/irregular floor spacing (e.g., dY = 3, 4, 5, 6, 7, 8, 12, etc.).
     */
    public static List<Integer> clusterDetectedFloorYs(Map<Integer, Integer> farmlandCountsByY, int minSamplesRequired) {
        List<Integer> rawYs = new ArrayList<>();
        for (Map.Entry<Integer, Integer> e : farmlandCountsByY.entrySet()) {
            if (e.getValue() != null && e.getValue() >= minSamplesRequired) {
                rawYs.add(e.getKey());
            }
        }
        Collections.sort(rawYs);

        List<Integer> distinct = new ArrayList<>();
        int i = 0;
        while (i < rawYs.size()) {
            int bestY = rawYs.get(i);
            int bestCount = farmlandCountsByY.getOrDefault(bestY, 0);
            int j = i + 1;
            while (j < rawYs.size() && (rawYs.get(j) - rawYs.get(j - 1)) < 3) {
                int candY = rawYs.get(j);
                int candCount = farmlandCountsByY.getOrDefault(candY, 0);
                if (candCount > bestCount) {
                    bestCount = candCount;
                    bestY = candY;
                }
                j++;
            }
            distinct.add(bestY);
            i = j;
        }
        return distinct;
    }

    /**
     * Determines whether a dynamically detected floor has actionable work for the active cycle mode.
     */
    public static boolean isFloorWorkableForMode(
            String cycleMode,
            int matureSamples,
            int emptySamples,
            boolean hasSeedsInInventory
    ) {
        return isFloorWorkableForMode(cycleMode, Math.max(1, matureSamples + emptySamples), matureSamples, emptySamples, 1, hasSeedsInInventory);
    }

    /**
     * CHANGED: Enforces the UI Matang% threshold (minMaturePct) for multi-floor workability!
     * A floor is only considered harvest-ready if its sampled maturity >= minMaturePct.
     */
    public static boolean isFloorWorkableForMode(
            String cycleMode,
            int farmlandSamples,
            int matureSamples,
            int emptySamples,
            int minMaturePct,
            boolean hasSeedsInInventory
    ) {
        if ("PLANT".equals(cycleMode)) {
            return emptySamples > 0 && hasSeedsInInventory;
        }
        int matPct = computeMaturityPercent(matureSamples, farmlandSamples);
        boolean harvestReady = farmlandSamples > 0 && matureSamples > 0 && matPct >= Math.max(1, minMaturePct);
        if ("HARVEST".equals(cycleMode)) {
            return harvestReady;
        }
        // FULL or FULL_MONEY: ready if maturity >= Matang% OR unplanted farmland needs planting
        return harvestReady || (emptySamples > 0 && hasSeedsInInventory);
    }

    /**
     * Picks the nearest unvisited workable floor dynamically:
     * 1. Prefers continuing in preferredVerticalDir (+1 = UP first, -1 = DOWN).
     * 2. Automatically reverses direction if no workable floors remain in preferredVerticalDir.
     * Returns Integer.MIN_VALUE if no unvisited workable floor exists.
     */
    public static int chooseNextFloorY(
            List<Integer> workableFloorYs,
            Set<Integer> visitedFloorYs,
            int currentFloorY,
            int preferredVerticalDir
    ) {
        int dir = (preferredVerticalDir < 0) ? -1 : 1;
        int bestSame = findNearestFloorInDir(workableFloorYs, visitedFloorYs, currentFloorY, dir);
        if (bestSame != Integer.MIN_VALUE) {
            return bestSame;
        }
        return findNearestFloorInDir(workableFloorYs, visitedFloorYs, currentFloorY, -dir);
    }

    private static int findNearestFloorInDir(
            List<Integer> workableFloorYs,
            Set<Integer> visitedFloorYs,
            int currentFloorY,
            int dir
    ) {
        int bestY = Integer.MIN_VALUE;
        int bestDist = Integer.MAX_VALUE;
        for (int y : workableFloorYs) {
            if (Math.abs(y - currentFloorY) < 3) {
                continue;
            }
            if (visitedFloorYs != null && visitedFloorYs.contains(y)) {
                continue;
            }
            if ((dir > 0 && y > currentFloorY) || (dir < 0 && y < currentFloorY)) {
                int dist = Math.abs(y - currentFloorY);
                if (dist < bestDist) {
                    bestDist = dist;
                    bestY = y;
                }
            }
        }
        return bestY;
    }

    /**
     * Scores a reachable vertical shaft candidate (lower is better):
     * - Strongly favors shortest horizontal BFS distance from the player.
     * - Rewards wider shafts (>= 2 clear cardinal neighbors) so player hitbox never snags.
     * - Slightly rewards shafts inside the target farm footprint.
     */
    public static double scoreShaftCandidate(int bfsDistSteps, int clearCardinalNeighbors, boolean insideTargetFarm) {
        double score = bfsDistSteps;
        if (clearCardinalNeighbors >= 2) {
            score -= 3.0;
        } else if (clearCardinalNeighbors == 1) {
            score -= 1.2;
        }
        if (insideTargetFarm) {
            score -= 1.0;
        }
        return score;
    }

    /**
     * Simplifies a 2D grid path by collapsing collinear intermediate blocks into corner waypoints.
     */
    public static List<FloorWaypoint> simplifyWaypoints(List<FloorWaypoint> rawPath) {
        if (rawPath == null || rawPath.size() <= 2) {
            return (rawPath == null) ? new ArrayList<>() : new ArrayList<>(rawPath);
        }
        List<FloorWaypoint> out = new ArrayList<>();
        out.add(rawPath.get(0));
        for (int i = 1; i < rawPath.size() - 1; i++) {
            FloorWaypoint prev = out.get(out.size() - 1);
            FloorWaypoint cur = rawPath.get(i);
            FloorWaypoint next = rawPath.get(i + 1);
            int cross = (cur.x() - prev.x()) * (next.z() - cur.z())
                    - (cur.z() - prev.z()) * (next.x() - cur.x());
            if (cross != 0) {
                out.add(cur);
            }
        }
        out.add(rawPath.get(rawPath.size() - 1));
        return out;
    }

    // ==================== CHANGED: EDGE-FIRST SEQUENTIAL ROW SELECTION & STATS HELPERS ====================

    /**
     * Selects the outermost edge task strictly in sweep order (Row 1 -> Row 2 -> ...),
     * skipping rows already completed/young while preventing starting on Row 2 when Row 1 is still ready.
     * Works uniformly for 1x1 (Full Money), 3x3, 5x5, and after Multi-Floor transitions.
     */
    public static int pickEdgeFirstTaskIndex(
            int[] rowLows,
            int[] rowHighs,
            double[] endpointDists,
            boolean preferHighToLow
    ) {
        if (rowLows == null || rowLows.length == 0) {
            return -1;
        }
        int bestIdx = 0;
        int bestEdge = preferHighToLow ? rowHighs[0] : rowLows[0];
        double bestDist = endpointDists[0];
        for (int i = 1; i < rowLows.length; i++) {
            int edge = preferHighToLow ? rowHighs[i] : rowLows[i];
            boolean betterEdge = preferHighToLow ? (edge > bestEdge) : (edge < bestEdge);
            if (betterEdge || (edge == bestEdge && endpointDists[i] < bestDist)) {
                bestEdge = edge;
                bestDist = endpointDists[i];
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    /**
     * Computes hourly rate (units/hour) safely; returns 0 when elapsed time is under 1 second.
     */
    public static double computeRatePerHour(double total, long elapsedMs) {
        if (total <= 0.0 || elapsedMs < 1000L) {
            return 0.0;
        }
        return total * (3_600_000.0 / elapsedMs);
    }

    /**
     * Formats duration in milliseconds as HH:mm:ss or mm:ss.
     */
    public static String formatDuration(long elapsedMs) {
        long totalSec = Math.max(0L, elapsedMs / 1000L);
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0L) {
            return String.format("%02d:%02d:%02d", hours, mins, secs);
        }
        return String.format("%02d:%02d", mins, secs);
    }

    /**
     * Formats money compactly (e.g. $12.5k, $1.42M, $850).
     */
    public static String formatCompactMoney(double amount) {
        double abs = Math.abs(amount);
        String sign = amount < 0.0 ? "-" : "";
        if (abs >= 1_000_000_000.0) {
            return String.format(java.util.Locale.US, "%s$%.2fB", sign, abs / 1_000_000_000.0);
        }
        if (abs >= 1_000_000.0) {
            return String.format(java.util.Locale.US, "%s$%.2fM", sign, abs / 1_000_000.0);
        }
        if (abs >= 10_000.0) {
            return String.format(java.util.Locale.US, "%s$%.1fk", sign, abs / 1_000.0);
        }
        return String.format(java.util.Locale.US, "%s$%,.0f", sign, abs);
    }


    // ==================== CHANGED: MULTI-FARM AUTO-DETECT & 24/7 AUTO-LOOP PURE LOGIC ====================

    /**
     * Auto-detects which saved FarmProfile matches the player's current dimension and (px, pz).
     * Prefers an exact inside match (smallest area if nested), then falls back to near-perimeter
     * match within tolerance margin (closest center). Returns -1 if no profile matches.
     */
    public static int findMatchingFarmProfileIndex(
            double px,
            double pz,
            String currentDimensionKey,
            String[] profileDims,
            int[] minXs,
            int[] maxXs,
            int[] minZs,
            int[] maxZs,
            double perimeterMargin
    ) {
        if (minXs == null || minXs.length == 0) {
            return -1;
        }
        int bestExactIdx = -1;
        long bestExactArea = Long.MAX_VALUE;
        int bestNearIdx = -1;
        double bestNearDistSq = Double.POSITIVE_INFINITY;

        for (int i = 0; i < minXs.length; i++) {
            String pDim = (profileDims != null && i < profileDims.length && profileDims[i] != null) ? profileDims[i] : "";
            if (!pDim.isEmpty() && currentDimensionKey != null && !currentDimensionKey.isEmpty()
                    && !pDim.equals(currentDimensionKey)) {
                continue;
            }
            double xLo = minXs[i];
            double xHi = maxXs[i] + 1.0;
            double zLo = minZs[i];
            double zHi = maxZs[i] + 1.0;

            if (px >= xLo && px <= xHi && pz >= zLo && pz <= zHi) {
                long area = (long) (maxXs[i] - minXs[i] + 1) * (long) (maxZs[i] - minZs[i] + 1);
                if (area < bestExactArea) {
                    bestExactArea = area;
                    bestExactIdx = i;
                }
            } else if (px >= xLo - perimeterMargin && px <= xHi + perimeterMargin
                    && pz >= zLo - perimeterMargin && pz <= zHi + perimeterMargin) {
                double cx = (xLo + xHi) * 0.5;
                double cz = (zLo + zHi) * 0.5;
                double dSq = (px - cx) * (px - cx) + (pz - cz) * (pz - cz);
                if (dSq < bestNearDistSq) {
                    bestNearDistSq = dSq;
                    bestNearIdx = i;
                }
            }
        }
        return (bestExactIdx >= 0) ? bestExactIdx : bestNearIdx;
    }

    /**
     * Computes integer maturity percentage [0..100] safely.
     */
    public static int computeMaturityPercent(int matureSamples, int farmlandSamples) {
        if (farmlandSamples <= 0 || matureSamples <= 0) {
            return 0;
        }
        return Math.min(100, (int) Math.round((matureSamples * 100.0) / farmlandSamples));
    }

    /**
     * Pure readiness trigger for 24/7 Auto-Loop Smart Regrow Wait.
     */
    public static boolean isRegrowReadyForNextCycle(
            String cycleMode,
            int matureSamples,
            int emptySamples,
            int farmlandSamples,
            int minMaturePct,
            boolean hasSeeds
    ) {
        if (farmlandSamples <= 0) {
            return false;
        }
        if ("PLANT".equals(cycleMode)) {
            return emptySamples >= 3 && hasSeeds;
        }
        int pct = computeMaturityPercent(matureSamples, farmlandSamples);
        return pct >= Math.max(40, Math.min(100, minMaturePct));
    }


    // ==================== CHANGED: ANTI-STUCK EXCLUDE LIST, EXACT SEED BUDGET & BOTTOM-UP REGROW ====================

    public static boolean isBlockExcludedFromBreaking(String blockIdOrDesc, String excludeCsv) {
        if (blockIdOrDesc == null || blockIdOrDesc.isBlank()) {
            return true;
        }
        String low = blockIdOrDesc.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("bedrock") || low.contains("farmland") || low.contains("soul_sand")
                || low.contains("spawner") || low.contains("chest") || low.contains("water")) {
            return true;
        }
        if (excludeCsv == null || excludeCsv.isBlank()) {
            return false;
        }
        for (String tok : excludeCsv.split("[,;\\n\\r]+")) {
            String t = tok.trim().toLowerCase(java.util.Locale.ROOT);
            if (!t.isEmpty() && low.contains(t)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isSafeToSellActiveSeed(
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
        // CHANGED: Proportional reserve margin so small remaining rows do not needlessly deadlock selling
        int guaranteedFutureSeeds = (int) Math.floor(standingMatureCount * Math.max(1.25, conservativeYieldPerBlock));
        int safetyMargin = Math.min(96, Math.max(16, (curEmptyFarmland + standingMatureCount) / 4));
        int exactNeeded = (int) Math.ceil((curEmptyFarmland + standingMatureCount) * 1.15) + safetyMargin;
        return (guaranteedFutureSeeds + offhandSeedCount) >= exactNeeded;
    }

    public static int chooseBottomUpReadyFloorY(
            List<Integer> floorYs,
            Map<Integer, Integer> maturityPctByY,
            int minMaturePct
    ) {
        if (floorYs == null || floorYs.isEmpty() || maturityPctByY == null) {
            return Integer.MIN_VALUE;
        }
        int threshold = Math.max(40, Math.min(100, minMaturePct));
        List<Integer> sorted = new ArrayList<>(floorYs);
        Collections.sort(sorted);
        for (int y : sorted) {
            int pct = maturityPctByY.getOrDefault(y, 0);
            if (pct >= threshold) {
                return y;
            }
        }
        return Integer.MIN_VALUE;
    }


    // ==================== CHANGED: ANTI-FREEZE SHAFT BACKOFF & HAND-OPENABLE DOOR LOGIC ====================

    /**
     * Pure check for whether a door/trapdoor/fence gate can be opened by right-clicking (excludes iron variants).
     */
    public static boolean isOpenableByHand(boolean isDoor, boolean isTrapdoor, boolean isFenceGate, boolean isIronBlock) {
        return (isDoor || isTrapdoor || isFenceGate) && !isIronBlock;
    }

    /**
     * Progressive backoff delay (ms) after a multi-floor shaft search fails, preventing render-thread busy loops.
     */
    public static long computeNoShaftBackoffMs(int consecutiveFailures) {
        int clamped = Math.max(1, Math.min(5, consecutiveFailures));
        return clamped * 5_000L; // 5s, 10s, 15s, 20s, 25s
    }

    /**
     * Prevents infinite zero-work Auto-Loop cycling when the player is stranded on a non-farm floor (farmland == 0)
     * with no reachable passage to any farm floor.
     */
    public static boolean shouldStopUnreachableEmptyLoop(int currentFloorFarmland, int consecutiveNoShaftFailures) {
        return currentFloorFarmland <= 0 && consecutiveNoShaftFailures >= 2;
    }


    // ==================== CHANGED: NON-FARM STOP GUARD, MOVE-MODE ENFORCEMENT & DOOR AIM OFFSETS ====================

    /**
     * Strictly allows stopping for "Tas penuh oleh item non-farm!" ONLY when the inventory has
     * ZERO empty slots AND literally ZERO farm crop/seed items across all 36 slots.
     */
    public static boolean shouldStopForNonFarmFull(int emptySlots, int totalFarmItemsInInventory) {
        return emptySlots == 0 && totalFarmItemsInInventory <= 0;
    }

    public static boolean isMoveModeFly(String moveMode) {
        return moveMode == null || "FLY".equals(moveMode);
    }

    public static boolean isMoveModeGroundOnly(String moveMode) {
        return "SPRINT".equals(moveMode) || "WALK".equals(moveMode);
    }

    /**
     * Candidate aim offsets within a 1x1x1 block to reliably lock crosshair onto thin 3/16 doors,
     * top/bottom trapdoors, and fence gates regardless of facing orientation.
     */
    public static final double[][] DOOR_AIM_OFFSETS = {
            {0.50, 0.50, 0.50},
            {0.50, 0.12, 0.50},
            {0.50, 0.88, 0.50},
            {0.10, 0.50, 0.50},
            {0.90, 0.50, 0.50},
            {0.50, 0.50, 0.10},
            {0.50, 0.50, 0.90}
    };


    // ==================== CHANGED: v1.13.4 FULL AFK AUDIT PURE HELPERS ====================

    /**
     * CHANGED: Clean 12-tick rising-edge double-tap Space schedule:
     * Tick 0 = false (guarantees clean rising edge), Tick 1 = true (jump #1), Tick 2 = false (release),
     * Tick 3..4 = true (tap #2 engages abilities.flying while airborne BEFORE landing on farmland!), Ticks 5..11 = false.
     */
    public static boolean shouldPressJumpForFlyLiftoff(int liftoffTick) {
        int phase = Math.floorMod(liftoffTick, 12);
        return phase == 1 || phase == 3 || phase == 4;
    }

    /**
     * Computes optimal XZ passage coordinates through a single or double doorway so the player's
     * 0.60-block hitbox never snags on an open 3/16-thick door leaf.
     * For a double door, targets the shared open centerline between the two doors (+0.81 blk clearance on each side).
     */
    public static double[] computeDoorwayPassPoint(
            int wx,
            int wz,
            boolean doorPosX,
            boolean doorNegX,
            boolean doorPosZ,
            boolean doorNegZ
    ) {
        double tx = wx + 0.5;
        double tz = wz + 0.5;
        if (doorPosX && !doorNegX) {
            tx = wx + 0.96;
        } else if (doorNegX && !doorPosX) {
            tx = wx + 0.04;
        }
        if (doorPosZ && !doorNegZ) {
            tz = wz + 0.96;
        } else if (doorNegZ && !doorPosZ) {
            tz = wz + 0.04;
        }
        return new double[]{tx, tz};
    }

    /**
     * Simplifies collinear path points while strictly preserving protected indices (e.g. tiles right before,
     * inside, and right after a doorway) so high-speed flying never cuts corners into doorframes.
     */
    public static List<FloorWaypoint> simplifyWaypointsPreservingIndices(List<FloorWaypoint> rawPath, Set<Integer> keepIndices) {
        if (rawPath == null || rawPath.size() <= 2) {
            return (rawPath == null) ? new ArrayList<>() : new ArrayList<>(rawPath);
        }
        List<FloorWaypoint> out = new ArrayList<>();
        out.add(rawPath.get(0));
        for (int i = 1; i < rawPath.size() - 1; i++) {
            boolean mustKeep = (keepIndices != null && keepIndices.contains(i));
            FloorWaypoint prev = out.get(out.size() - 1);
            FloorWaypoint cur = rawPath.get(i);
            FloorWaypoint next = rawPath.get(i + 1);
            int cross = (cur.x() - prev.x()) * (next.z() - cur.z())
                    - (cur.z() - prev.z()) * (next.x() - cur.x());
            if (mustKeep || cross != 0) {
                out.add(cur);
            }
        }
        out.add(rawPath.get(rawPath.size() - 1));
        return out;
    }

    /**
     * Progressive sell retry backoff (ms) across up to 6 attempts so 5-10s server /sellall cooldowns never kill 24/7 AFK.
     */
    public static long computeSellRetryBackoffMs(int failedAttempt) {
        int clamped = Math.max(1, Math.min(6, failedAttempt));
        return switch (clamped) {
            case 1 -> 3_000L;
            case 2 -> 5_000L;
            case 3 -> 7_000L;
            case 4 -> 9_000L;
            default -> 10_000L;
        };
    }

    /**
     * Emergency 0-slot vacuum deadlock breaker:
     * Allows a single seed-crop sell ONLY when bag is 100% full (0 empty slots), no plantable row exists,
     * and floor loot + offhand seeds strictly guarantee enough seeds to replant all empty farmland (+16 margin).
     */
    public static boolean shouldAllowEmergencyVacuumSell(
            int emptySlots,
            int curEmptyFarmland,
            int floorSeedItems,
            int offhandSeeds,
            int invCropCount
    ) {
        if (emptySlots > 0 || invCropCount < 64) {
            return false;
        }
        if (curEmptyFarmland <= 0) {
            return true;
        }
        return (floorSeedItems + offhandSeeds) >= (curEmptyFarmland + 16);
    }

    /**
     * Pure check for whether a horizontal block is an openable door/gate (EXCLUDES flat TrapDoorBlock covering water!).
     */
    public static boolean isHorizontalDoorOrGate(boolean isDoor, boolean isFenceGate, boolean isIronBlock) {
        return (isDoor || isFenceGate) && !isIronBlock;
    }


    // ==================== CHANGED: GLOBAL MATANG% ROW/FLOOR THRESHOLDS & EDGE PLANTING ALIGNMENT ====================

    /**
     * CHANGED: Balanced per-row harvest threshold for unlocked rows (28%..42%, e.g. 39.2% at Matang%=98%).
     * Floor-level Matang% is strictly enforced at floor entry/transition & WAITING_REGROW, while completed rows
     * are locked by completedHarvestRowsThisFloor — so unlocked rows never get skipped at 45-63% maturity!
     */
    public static double computeRowHarvestMinRatio(int floorMinMaturePct) {
        int clamped = Math.max(40, Math.min(100, floorMinMaturePct));
        return Math.max(0.28, Math.min(0.42, (clamped / 100.0) * 0.40));
    }

    /**
     * Pure row harvest-readiness rule for unlocked rows: rejects scattered 1-10% regrowth
     * while guaranteeing partially harvested/replanted rows (>= ~39% mature) are NEVER left striped!
     */
    public static boolean isRowReadyForHarvest(
            int farmSpots,
            int matureCount,
            int youngCount,
            int emptyCount,
            int floorMinMaturePct
    ) {
        if (matureCount <= 0 || farmSpots <= 0) {
            return false;
        }
        double matRatio = matureCount / (double) farmSpots;
        if (matRatio >= computeRowHarvestMinRatio(floorMinMaturePct)) {
            return true;
        }
        if (emptyCount >= 8 && youngCount <= farmSpots * 0.45 && matureCount >= 4) {
            return true;
        }
        int planted = matureCount + youngCount;
        int minStandalone = Math.max(8, (int) Math.ceil(farmSpots * 0.18));
        return planted > 0 && (matureCount / (double) planted) >= 0.45 && matureCount >= minStandalone;
    }

    /**
     * Decides whether an initial floor start should wait for regrow (honoring UI Matang%)
     * instead of harvesting scattered early-grown crops. Still allows resuming a half-harvested
     * floor where untouched rows are >= 70% mature or empty farmland needs planting.
     */
    public static boolean shouldWaitRegrowOnFloorStart(
            String cycleMode,
            boolean autoLoopEnabled,
            int totalFarmland,
            int matureCrops,
            int emptyFarmland,
            double maxRowMatureRatio,
            int floorMinMaturePct
    ) {
        if (!autoLoopEnabled || "PLANT".equals(cycleMode) || totalFarmland <= 0 || emptyFarmland > 0) {
            return false;
        }
        int floorPct = computeMaturityPercent(matureCrops, totalFarmland);
        if (floorPct >= floorMinMaturePct) {
            return false;
        }
        return maxRowMatureRatio < 0.70;
    }

    /**
     * Keeps partial/edge planting bands centered strictly inside their actual empty rows [lowIdx..highIdx]
     * so edge rows (e.g. row 788) are never shifted 2 blocks inward over already-planted crops.
     */
    public static int computePartialPlantBandMidIndex(int lowIdx, int highIdx) {
        return (lowIdx + highIdx) / 2;
    }


    // ==================== CHANGED: STRICT PLANT-BEFORE-SELL & SEED RESTOCK PROTECTION ====================

    /**
     * CHANGED: High-speed Rolling 5x5 seed-sell rule!
     * Forbids selling the active seed item ONLY when:
     * 1. Actively restocking seeds after running out during PLANT (restockingSeedsForPlant == true), OR
     * 2. Currently in / launching a PLANT phase while empty farmland remains, OR
     * 3. Seed-lock zone (!safeToSellSeeds) where remaining standing mature crops can no longer replenish seeds!
     * During normal HARVEST with abundant standing mature crops (safeToSellSeeds == true), selling excess crops
     * IS ALLOWED so the bot completes all 5 consecutive harvest rows at full Sprint-Fly speed before 1x 5x5 PLANT!
     */
    public static boolean shouldForbidActiveSeedSell(
            boolean restockingSeedsForPlant,
            boolean isPlantPhase,
            boolean separateSeed,
            int curEmptyFarmland,
            boolean hasPlantableRows
    ) {
        return shouldForbidActiveSeedSell(restockingSeedsForPlant, isPlantPhase, separateSeed, curEmptyFarmland, hasPlantableRows, false);
    }

    public static boolean shouldForbidActiveSeedSell(
            boolean restockingSeedsForPlant,
            boolean isPlantPhase,
            boolean separateSeed,
            int curEmptyFarmland,
            boolean hasPlantableRows,
            boolean safeToSellSeeds
    ) {
        if (restockingSeedsForPlant) {
            return true;
        }
        if (isPlantPhase && curEmptyFarmland > 0) {
            return true;
        }
        return !separateSeed && curEmptyFarmland > 0 && hasPlantableRows && !safeToSellSeeds;
    }

    /**
     * CHANGED: During VACUUM_LOOT, interrupts to PLANT FIRST only when:
     * - Actively restocking seeds (restockingSeedsForPlant), OR
     * - In seed-lock zone (!safeToSellSeeds), OR
     * - A full Rolling 5x5 plant band is ready (hasFullPlantBand).
     * Prevents breaking 5x5 batching into slow 1-row plants when abundant mature crops remain!
     */
    public static boolean shouldPrioritizePlantOverVacuumSell(
            boolean restockingSeedsForPlant,
            boolean separateSeed,
            int emptySlots,
            int curEmptyFarmland,
            int seedsInInventory
    ) {
        return shouldPrioritizePlantOverVacuumSell(restockingSeedsForPlant, separateSeed, emptySlots, curEmptyFarmland, seedsInInventory, false, false);
    }

    public static boolean shouldPrioritizePlantOverVacuumSell(
            boolean restockingSeedsForPlant,
            boolean separateSeed,
            int emptySlots,
            int curEmptyFarmland,
            int seedsInInventory,
            boolean safeToSellSeeds,
            boolean hasFullPlantBand
    ) {
        if (emptySlots > 2 || curEmptyFarmland <= 0 || seedsInInventory < 16) {
            return false;
        }
        if (restockingSeedsForPlant) {
            return true;
        }
        return !separateSeed && (!safeToSellSeeds || hasFullPlantBand);
    }


    // ==================== CHANGED: UNIFIED CLEARLAG / VACUUM / PLANT ARBITER & SELF-FEEDING GUARD ====================

    /**
     * Identifies internal TinyMacGz HUD/overlay notifications so our own ClearLag or AFK Guard toasts
     * are NEVER fed back into onServerGameMessage().
     */
    public static boolean isInternalModNotification(String plainMessage) {
        if (plainMessage == null || plainMessage.isEmpty()) {
            return false;
        }
        String t = plainMessage.trim();
        return t.startsWith("✦")
                || t.startsWith("⚠")
                || t.startsWith("✔")
                || t.startsWith("[TinyMacGz]");
    }

    /**
     * Single arbiter deciding whether ClearLag Emergency Panic may interrupt the current farm task.
     * Prevents 20Hz VACUUM <-> PLANT ping-pong when the bag is 100% full (emptySlots == 0) during PLANT
     * or while a plant-override window is active!
     */
    public static boolean shouldTriggerClearLagPanicInterrupt(
            int clearLagSec,
            int emergencySec,
            int floorLootEntityCount,
            boolean isPlantPhase,
            int emptySlots,
            boolean withinPlantOverrideWindow
    ) {
        if (clearLagSec < 0 || clearLagSec > emergencySec || floorLootEntityCount <= 0) {
            return false;
        }
        if (isPlantPhase && (emptySlots <= 0 || withinPlantOverrideWindow)) {
            return false;
        }
        return true;
    }

    /**
     * Explicit arbitration inside VACUUM_LOOT when bag is critically full (emptySlots <= 1) during ClearLag Emergency:
     * - Returns true if we should SELL immediately (opens 30 slots in 0.2s to save floating loot before ClearLag wipes it)
     *   whenever curEmpty == 0 OR floor loot + offhand strictly covers curEmpty (+16 margin) OR standing mature crops cover it.
     * - Returns false if the bag holds the ONLY remaining seeds needed for empty farmland -> transition to PLANT with override lock.
     */
    public static boolean shouldEmergencySellInClearLagVacuum(
            boolean clearLagEmergencyActive,
            boolean restockingSeedsForPlant,
            boolean separateSeed,
            int emptySlots,
            int curEmptyFarmland,
            int floorSeedItems,
            int offhandSeeds,
            boolean safeToSellSeeds
    ) {
        if (!clearLagEmergencyActive || emptySlots > 1) {
            return false;
        }
        if (separateSeed || curEmptyFarmland <= 0) {
            return true;
        }
        if (restockingSeedsForPlant) {
            return false;
        }
        return safeToSellSeeds || (floorSeedItems + offhandSeeds) >= (curEmptyFarmland + 16);
    }


    // ==================== CHANGED: HARD ZERO-SLOT VACUUM INVARIANT (NEVER CHASE LOOT WITH FULL BAG!) ====================

    public enum ZeroSlotVacuumAction {
        SELL,
        PLANT,
        STOP_NON_FARM,
        EXIT_TO_PLANNER
    }

    /**
     * Hard invariant for VACUUM_LOOT when emptySlots == 0 (physically impossible to pick up full stacks):
     * Always resolves to SELL, PLANT, STOP_NON_FARM, or EXIT_TO_PLANNER — NEVER allows circling over loot with 0 empty slots!
     */
    public static ZeroSlotVacuumAction decideZeroSlotVacuumFallback(
            boolean restockingSeedsForPlant,
            boolean harvestOnlyMode,
            boolean separateSeed,
            boolean safeToSellSeeds,
            int curEmptyFarmland,
            int seedsInInventory,
            int totalFarmItemsInInventory,
            int floorSeedItems,
            int offhandSeeds
    ) {
        if (totalFarmItemsInInventory <= 0) {
            return ZeroSlotVacuumAction.STOP_NON_FARM;
        }
        if (!restockingSeedsForPlant && (curEmptyFarmland <= 0 || safeToSellSeeds || separateSeed)) {
            return ZeroSlotVacuumAction.SELL;
        }
        if (!harvestOnlyMode && curEmptyFarmland > 0 && seedsInInventory > 0) {
            return ZeroSlotVacuumAction.PLANT;
        }
        if (!restockingSeedsForPlant && (floorSeedItems + offhandSeeds) >= (curEmptyFarmland + 16)) {
            return ZeroSlotVacuumAction.SELL;
        }
        return ZeroSlotVacuumAction.EXIT_TO_PLANNER;
    }

}
