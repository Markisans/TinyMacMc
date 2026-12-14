package com.tinymacgz.farm;

import java.util.List;

/**
 * Layer 1 (Perception) — Pure immutable snapshot of the farm world state for the deterministic rule-based planner.
 * Zero Minecraft dependencies so the entire brain can be unit-tested offline.
 */
public final class FarmWorldSnapshot {
    private FarmWorldSnapshot() {
    }

    public enum RowCycleState {
        UNTOUCHED,
        HARVESTED,
        PLANTED,
        EXHAUSTED
    }

    public record RowSnapshot(
            int rowBlk,
            int farmSpots,
            int matureCount,
            int youngCount,
            int emptyCount,
            int unloadedSpots,
            // CHANGED: Longest consecutive run of mature crops in this row (catches half-harvested & edge patches!)
            int maxContiguousMature,
            double minMatureSweep,
            double maxMatureSweep,
            double minEmptySweep,
            double maxEmptySweep,
            RowCycleState cycleState
    ) {
        public double matureRatio() {
            return (farmSpots <= 0) ? 0.0 : (matureCount / (double) farmSpots);
        }

        public boolean isHarvestLocked() {
            return cycleState == RowCycleState.HARVESTED
                    || cycleState == RowCycleState.PLANTED
                    || cycleState == RowCycleState.EXHAUSTED;
        }
    }

    public record FloorSummary(
            int floorY,
            String cropId,
            int totalFarmland,
            int matureCount,
            int emptyCount,
            int maturePct,
            boolean hasHalfHarvestedCluster,
            boolean reachable
    ) {
    }

    public record LootDrop(
            int entityId,
            double x,
            double y,
            double z,
            int count,
            boolean isSeed
    ) {
    }

    public record LootSnapshot(
            int entityCount,
            int totalItems,
            int seedItems,
            int estimatedStacks,
            List<LootDrop> drops
    ) {
        public static final LootSnapshot EMPTY = new LootSnapshot(0, 0, 0, 0, List.of());
    }

    public record WorldSnapshot(
            // Mode & configuration context
            String cycleMode,          // FULL_MONEY, FULL, HARVEST, PLANT
            String moveMode,           // FLY, SPRINT, WALK
            boolean multiFloorEnabled,
            boolean autoLoopEnabled,
            int minMaturePct,
            int harvestStep,
            int plantStep,
            int safeEmptySlots,
            boolean separateSeed,
            String cropSellToken,
            String seedSellToken,
            String baseSellCommand,
            boolean sellCommandItemSafe,
            // Player state
            double playerX,
            double playerY,
            double playerZ,
            boolean insideFarm,
            double distOutsideFarm,
            boolean isFlying,
            boolean mayFly,
            boolean sweepAlongX,
            double sweepMin,
            double sweepMax,
            boolean preferHighToLow,
            // Inventory state
            int usableSlots,
            int emptySlots,
            int activeCropCount,
            int activeSeedCount,
            int offhandSeedCount,
            int nonSeedFarmItemCount,
            String nonSeedSellCommand,
            int totalFarmItems,
            // Active floor state
            int currentFloorY,
            int floorTotalFarmland,
            int floorMatureCount,
            int floorEmptyCount,
            int floorMaturePct,
            boolean floorHasHalfHarvestedCluster,
            List<RowSnapshot> rows,
            // Loot & ClearLag state (loot = active targets; rawLoot = 100% unignored drops on floor so floor transitions NEVER leave loot behind!)
            LootSnapshot loot,
            LootSnapshot rawLoot,
            int clearLagSec,           // -1 if unknown
            // Multi-floor atlas
            List<FloorSummary> allFloors,
            // Adaptive profiler & external signals
            double conservativeYieldPerBlock,
            boolean afkGuardCleanRequested,
            boolean acquiringSeedsForPlant,
            boolean activeSkillRunning,
            String activeGoalName,
            int currentFloorAuditsDone,
            // CHANGED: True right after finishing a PLANT_BAND so FULL_MONEY banks loot via fast Corridor Sprint-Fly!
            boolean justFinishedPlantBand,
            // CHANGED: True after end-of-floor sell already ran/exhausted unsellable leftovers (e.g. hotbar-only crops) so bot transitions floors instead of looping Farm:Jual$!
            boolean finalSellExhausted
    ) {
        public double playerSweep() {
            return sweepAlongX ? playerX : playerZ;
        }

        public double playerShift() {
            return sweepAlongX ? playerZ : playerX;
        }
    }
}
