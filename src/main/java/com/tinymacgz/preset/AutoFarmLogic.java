package com.tinymacgz.preset;

/**
 * Pure decision and math helpers for AutoFarmManager (no Minecraft dependencies).
 * Designed to be unit-tested standalone without launching the game.
 */
public final class AutoFarmLogic {
    private AutoFarmLogic() {
    }

    /**
     * Adaptive velocity-capped Sprint-Fly for 1x1 harvesting:
     * keeps movement below 0.94 blocks/tick so every crop block is visited at 20 TPS.
     */
    public static boolean shouldSprintHarvest1x1(boolean revisitSlowMode, boolean obstacleAhead, double velSweep) {
        return !revisitSlowMode && !obstacleAhead && velSweep < 0.94;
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
     * Prevents starting a new harvest strip right before ClearLag emergency panic triggers,
     * avoiding wasted mid-strip aborts and extra vacuum round-trips.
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
}
