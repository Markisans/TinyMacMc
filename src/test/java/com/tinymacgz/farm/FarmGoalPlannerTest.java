package com.tinymacgz.farm;

import com.tinymacgz.farm.FarmGoalPlanner.GoalType;
import com.tinymacgz.farm.FarmWorldSnapshot.FloorSummary;
import com.tinymacgz.farm.FarmWorldSnapshot.LootDrop;
import com.tinymacgz.farm.FarmWorldSnapshot.LootSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.RowCycleState;
import com.tinymacgz.farm.FarmWorldSnapshot.RowSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.WorldSnapshot;

import java.util.List;

/**
 * Pure Java unit test suite verifying all FarmGoalPlanner v2.2.0 hard invariants:
 * 1. ClearLag <= 32s hard harvest block even during seed acquisition (acquiringSeedsForPlant == true).
 * 2. HARVEST mode final sell before floor transition even when floorEmptyCount > 0.
 * 3. Unconditional rawLoot floor-exit guard so ignored loot never causes early floor transition.
 * 4. Zero-slot inline background sell safety & contiguous edge-cluster harvest recovery.
 */
public class FarmGoalPlannerTest {
    public static void main(String[] args) {
        testClearLag32sHardLockEvenDuringSeedRestock();
        testHarvestModeSellsCropsBeforeFloorTransition();
        testRawLootBlocksFloorTransitionWhenIgnored();
        testContiguousClusterAuditAndInlineSell();
        System.out.println("FarmGoalPlannerTest ALL PASSED");
    }

    private static void testClearLag32sHardLockEvenDuringSeedRestock() {
        RowSnapshot mature = new RowSnapshot(780, 96, 96, 0, 0, 0, 96, -4080.5, -3984.5, Double.NaN, Double.NaN, RowCycleState.UNTOUCHED);
        RowSnapshot empty = new RowSnapshot(781, 96, 0, 0, 96, 0, 0, Double.NaN, Double.NaN, -4080.5, -3984.5, RowCycleState.HARVESTED);
        // acquiringSeedsForPlant = true, 0 seeds in bag, 0 floor seeds, ClearLag = 28s -> MUST NOT start HARVEST_ROW!
        WorldSnapshot s28 = makeSnap("FULL_MONEY", 28, true, true, 30, 0, 0, 96, List.of(mature, empty), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of());
        GoalType g28 = FarmGoalPlanner.decide(s28).goal();
        assertTrue(g28 != GoalType.HARVEST_ROW, "Expected no HARVEST_ROW at CL=28s during seed restock, got " + g28);
    }

    private static void testHarvestModeSellsCropsBeforeFloorTransition() {
        FloorSummary cur = new FloorSummary(62, "CARROT", 4260, 0, 4260, 0, false, true);
        FloorSummary next = new FloorSummary(67, "CARROT", 4260, 4200, 0, 99, true, true);
        // HARVEST mode: floorEmptyCount == 4260, activeCropCount == 500 -> MUST SELL before TRANSIT_FLOOR!
        WorldSnapshot harvDone = makeSnap("HARVEST", -1, true, false, 20, 500, 500, 4260, List.of(), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of(cur, next));
        GoalType g = FarmGoalPlanner.decide(harvDone).goal();
        assertTrue(g == GoalType.SELL_INVENTORY, "Expected SELL_INVENTORY in HARVEST mode before transit, got " + g);
    }

    private static void testRawLootBlocksFloorTransitionWhenIgnored() {
        FloorSummary cur = new FloorSummary(62, "CARROT", 4260, 0, 0, 0, false, true);
        FloorSummary next = new FloorSummary(67, "CARROT", 4260, 4200, 0, 99, true, true);
        LootSnapshot ignoredEmpty = LootSnapshot.EMPTY;
        LootSnapshot rawHasDrop = new LootSnapshot(1, 64, 64, 1, List.of(new LootDrop(99, -4000.5, 63.1, 750.5, 64, true)));
        WorldSnapshot snap = makeSnap("FULL_MONEY", -1, true, false, 20, 0, 0, 0, List.of(), ignoredEmpty, rawHasDrop, List.of(cur, next));
        GoalType g = FarmGoalPlanner.decide(snap).goal();
        assertTrue(g == GoalType.VACUUM_LOOT, "Expected VACUUM_LOOT when rawLoot has drops, got " + g);
    }

    private static void testContiguousClusterAuditAndInlineSell() {
        RowSnapshot edgeMissed = new RowSnapshot(745, 96, 10, 86, 0, 0, 10, -4080.5, -4070.5, Double.NaN, Double.NaN, RowCycleState.PLANTED);
        RowSnapshot earlyRegrow = new RowSnapshot(746, 96, 3, 93, 0, 0, 1, -4050.5, -4010.5, Double.NaN, Double.NaN, RowCycleState.PLANTED);
        assertTrue(FarmGoalPlanner.isRowHarvestEligible(edgeMissed, 98, true), "Expected contiguous edge cluster eligible in audit");
        assertFalse(FarmGoalPlanner.isRowHarvestEligible(earlyRegrow, 98, true), "Expected scattered 1-block regrowth ignored");

        assertTrue(FarmGoalPlanner.shouldFireInlineBackgroundSell(false, false, false, false, 5, 1600, 96, true, -1, 0, 0), "Inline sell should fire at <=5 slots");
        assertFalse(FarmGoalPlanner.shouldFireInlineBackgroundSell(false, true, false, false, 1, 1600, 96, true, -1, 0, 0), "Inline sell must block during seed restock");
    }

    private static WorldSnapshot makeSnap(
            String mode, int clSec, boolean multiFloor, boolean acquiringSeeds,
            int emptySlots, int activeCrops, int activeSeeds, int floorEmpty,
            List<RowSnapshot> rows, LootSnapshot loot, LootSnapshot rawLoot, List<FloorSummary> floors
    ) {
        return new WorldSnapshot(
                mode, "FLY", multiFloor, false, 98, 1, 5, 5, false, "carrot", "carrot",
                "/sellall inventory", true, -4000.0, 63.4, 780.5, true, 0.0, true, true,
                true, -4080.0, -3984.0, true, 30, emptySlots, activeCrops, activeSeeds, 0, 0, null, activeCrops,
                62, 4260, 0, floorEmpty, 0, false, rows, loot, rawLoot, clSec, floors,
                2.2, false, acquiringSeeds, false, "", 2, false
        );
    }

    private static void assertTrue(boolean c, String msg) {
        if (!c) throw new AssertionError(msg);
    }

    private static void assertFalse(boolean c, String msg) {
        if (c) throw new AssertionError(msg);
    }
}
