package com.tinymacgz.farm;

import com.tinymacgz.farm.FarmGoalPlanner.GoalType;
import com.tinymacgz.farm.FarmWorldSnapshot.FloorSummary;
import com.tinymacgz.farm.FarmWorldSnapshot.LootDrop;
import com.tinymacgz.farm.FarmWorldSnapshot.LootSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.RowCycleState;
import com.tinymacgz.farm.FarmWorldSnapshot.RowSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.WorldSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 pure Java unit test suite verifying all FarmGoalPlanner v2.2.6 hard invariants:
 * - ClearLag <= 32s hard block during seed restock
 * - HARVEST mode final sell before floor transition
 * - rawLoot unconditional floor-exit guard
 * - Strict UI Matang% enforcement on clean untouched floors vs mid-floor continuation & half-harvested contrast
 * - End-of-floor finalSellExhausted guard preventing infinite Farm:Jual$ loop & enabling floor transit
 */
public class FarmGoalPlannerTest {

    @Test
    void testClearLag32sHardLockEvenDuringSeedRestock() {
        RowSnapshot mature = new RowSnapshot(780, 96, 96, 0, 0, 0, 96, -4080.5, -3984.5, Double.NaN, Double.NaN, RowCycleState.UNTOUCHED);
        RowSnapshot empty = new RowSnapshot(781, 96, 0, 0, 96, 0, 0, Double.NaN, Double.NaN, -4080.5, -3984.5, RowCycleState.HARVESTED);
        WorldSnapshot s28 = makeSnap("FULL_MONEY", 28, true, false, 95, 50, false, true, 30, 0, 0, 96,
                List.of(mature, empty), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of(), false);
        GoalType g28 = FarmGoalPlanner.decide(s28).goal();
        assertNotEquals(GoalType.HARVEST_ROW, g28, "Expected no HARVEST_ROW at CL=28s during seed restock");
    }

    @Test
    void testHarvestModeSellsCropsBeforeFloorTransition() {
        FloorSummary cur = new FloorSummary(62, "CARROT", 4260, 0, 4260, 0, false, true);
        FloorSummary next = new FloorSummary(67, "CARROT", 4260, 4200, 0, 99, false, true);
        WorldSnapshot harvDone = makeSnap("HARVEST", -1, true, false, 95, 0, false, false, 20, 500, 500, 4260,
                List.of(), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of(cur, next), false);
        GoalType g = FarmGoalPlanner.decide(harvDone).goal();
        assertEquals(GoalType.SELL_INVENTORY, g, "Expected SELL_INVENTORY in HARVEST mode before transit");
    }

    @Test
    void testRawLootBlocksFloorTransitionWhenIgnored() {
        FloorSummary cur = new FloorSummary(62, "CARROT", 4260, 0, 0, 0, false, true);
        FloorSummary next = new FloorSummary(67, "CARROT", 4260, 4200, 0, 99, false, true);
        LootSnapshot ignoredEmpty = LootSnapshot.EMPTY;
        LootSnapshot rawHasDrop = new LootSnapshot(1, 64, 64, 1, List.of(new LootDrop(99, -4000.5, 63.1, 750.5, 64, true)));
        WorldSnapshot snap = makeSnap("FULL_MONEY", -1, true, false, 95, 0, false, false, 20, 0, 0, 0,
                List.of(), ignoredEmpty, rawHasDrop, List.of(cur, next), false);
        GoalType g = FarmGoalPlanner.decide(snap).goal();
        assertEquals(GoalType.VACUUM_LOOT, g, "Expected VACUUM_LOOT when rawLoot has drops");
    }

    @Test
    void testFinalSellExhaustedTransitsToNextReadyFloor() {
        FloorSummary cur = new FloorSummary(62, "CARROT", 4260, 0, 0, 0, false, true);
        FloorSummary next = new FloorSummary(67, "CARROT", 4260, 4180, 0, 98, false, true);
        // Floor finished, 188 hotbar carrots remain, finalSellExhausted=true -> MUST TRANSIT_FLOOR instead of looping Farm:Jual$!
        WorldSnapshot snap = makeSnap("FULL_MONEY", -1, true, true, 95, 0, false, false, 27, 188, 188, 0,
                List.of(), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of(cur, next), true);
        FarmGoalPlanner.AgentPlan plan = FarmGoalPlanner.decide(snap);
        assertEquals(GoalType.TRANSIT_FLOOR, plan.goal(), "Expected TRANSIT_FLOOR once final sell exhausted");
        assertEquals(67, plan.targetFloorY(), "Expected transition to ready floor Y=67");
    }

    @Test
    void testMinMaturePctStrictlyEnforcedOnCleanFloor() {
        RowSnapshot growing = new RowSnapshot(780, 96, 75, 21, 0, 0, 12, -4080.5, -3984.5, Double.NaN, Double.NaN, RowCycleState.UNTOUCHED);
        FloorSummary cur = new FloorSummary(62, "CARROT", 4260, 3320, 0, 78, false, true);
        FloorSummary readyNext = new FloorSummary(67, "CARROT", 4260, 4180, 0, 98, false, true);
        // Current floor is 78% < Matang% 95% (untouched, not half-harvested) -> MUST skip & transit to ready floor Y=67!
        WorldSnapshot snap = makeSnap("FULL_MONEY", -1, true, true, 95, 78, false, false, 28, 0, 0, 0,
                List.of(growing), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of(cur, readyNext), false);
        FarmGoalPlanner.AgentPlan plan = FarmGoalPlanner.decide(snap);
        assertEquals(GoalType.TRANSIT_FLOOR, plan.goal(), "Expected immature 78% floor to skip when Matang%=95%");
        assertEquals(67, plan.targetFloorY());

        // When no floor >= 95% and Auto-Loop ON -> MUST STANDBY_REGROW (NOT harvest at 78%!)
        FloorSummary alsoGrowing = new FloorSummary(67, "CARROT", 4260, 3400, 0, 80, false, true);
        WorldSnapshot waitSnap = makeSnap("FULL_MONEY", -1, true, true, 95, 78, false, false, 28, 0, 0, 0,
                List.of(growing), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of(cur, alsoGrowing), false);
        assertEquals(GoalType.STANDBY_REGROW, FarmGoalPlanner.decide(waitSnap).goal(), "Expected STANDBY_REGROW when all floors < 95%");

        // Mid-floor continuation: once at least 1 row is already PLANTED on this floor, MUST finish remaining mature rows even if floorPct < 95%!
        RowSnapshot alreadyPlanted = new RowSnapshot(779, 96, 0, 96, 0, 0, 0, Double.NaN, Double.NaN, Double.NaN, Double.NaN, RowCycleState.PLANTED);
        WorldSnapshot midFloorSnap = makeSnap("FULL_MONEY", -1, true, true, 95, 50, false, false, 28, 0, 0, 0,
                List.of(alreadyPlanted, growing), LootSnapshot.EMPTY, LootSnapshot.EMPTY, List.of(cur, alsoGrowing), false);
        assertEquals(GoalType.HARVEST_ROW, FarmGoalPlanner.decide(midFloorSnap).goal(), "Expected mid-floor harvest to continue once started");
    }

    @Test
    void testHalfHarvestedDistributionContrast() {
        // Normal growing floor: some rows >= 85% mature, 0 freshly replanted rows, 0 empty -> NOT half-harvested!
        assertFalse(FarmGoalPlanner.isHalfHarvestedFloorDistribution(3, 0, 0));
        // Interrupted floor: mature rows + freshly replanted rows -> half-harvested!
        assertTrue(FarmGoalPlanner.isHalfHarvestedFloorDistribution(3, 2, 0));
        // Interrupted floor: mature rows + empty farmland -> half-harvested!
        assertTrue(FarmGoalPlanner.isHalfHarvestedFloorDistribution(2, 0, 12));
    }

    @Test
    void testContiguousClusterAuditAndInlineSell() {
        RowSnapshot edgeMissed = new RowSnapshot(745, 96, 10, 86, 0, 0, 10, -4080.5, -4070.5, Double.NaN, Double.NaN, RowCycleState.PLANTED);
        RowSnapshot earlyRegrow = new RowSnapshot(746, 96, 3, 93, 0, 0, 1, -4050.5, -4010.5, Double.NaN, Double.NaN, RowCycleState.PLANTED);
        assertTrue(FarmGoalPlanner.isRowHarvestEligible(edgeMissed, 98, true), "Expected contiguous edge cluster eligible in audit");
        assertFalse(FarmGoalPlanner.isRowHarvestEligible(earlyRegrow, 98, true), "Expected scattered 1-block regrowth ignored");

        assertTrue(FarmGoalPlanner.shouldFireInlineBackgroundSell(false, false, false, false, 5, 1600, 96, true, -1, 0, 0), "Inline sell should fire at <=5 slots");
        assertFalse(FarmGoalPlanner.shouldFireInlineBackgroundSell(false, true, false, false, 1, 1600, 96, true, -1, 0, 0), "Inline sell must block during seed restock");
    }

    private static WorldSnapshot makeSnap(
            String mode, int clSec, boolean multiFloor, boolean autoLoop, int minMaturePct,
            int floorMaturePct, boolean halfCluster, boolean acquiringSeeds,
            int emptySlots, int activeCrops, int activeSeeds, int floorEmpty,
            List<RowSnapshot> rows, LootSnapshot loot, LootSnapshot rawLoot,
            List<FloorSummary> floors, boolean finalSellExhausted
    ) {
        return new WorldSnapshot(
                mode, "FLY", multiFloor, autoLoop, minMaturePct, 1, 5, 5, false, "carrot", "carrot",
                "/sellall inventory", true, -4000.0, 63.4, 780.5, true, 0.0, true, true,
                true, -4080.0, -3984.0, true, 30, emptySlots, activeCrops, activeSeeds, 0, 0, null, activeCrops,
                62, 4260, 0, floorEmpty, floorMaturePct, halfCluster, rows, loot, rawLoot, clSec, floors,
                2.2, false, acquiringSeeds, false, "", 2, false, finalSellExhausted
        );
    }
}
