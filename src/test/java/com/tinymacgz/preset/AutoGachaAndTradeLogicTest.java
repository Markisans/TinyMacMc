package com.tinymacgz.preset;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 pure Java unit tests verifying AutoGachaLogic & AutoTradeLogic (v2.3.1):
 * - Neighbor employed/locked villager workstation protection
 * - Unemployed villager ALWAYS places fresh workstation even if an unprotected workstation sits nearby
 * - Multi-villager slow-job rotation & fallback lock-offer selection
 * - Trading hall multi-floor zone bounding box & strict 5-block container/loot radius
 * - Autonomous Auto Trade task prioritization including DONE_BAG_FULL & insufficient-stack restocking
 */
public class AutoGachaAndTradeLogicTest {

    @Test
    void testProtectsNeighborEmployedVillagerWorkstationAndForcesFreshForUnemployed() {
        AutoGachaLogic.VillagerSpot employedV1 = new AutoGachaLogic.VillagerSpot(1, 10.5, 64.0, 10.5, "librarian", 2);
        AutoGachaLogic.VillagerSpot unemployedV2 = new AutoGachaLogic.VillagerSpot(2, 12.5, 64.0, 10.5, "none", 1);

        // Workstation right in front of V1 MUST be protected when targeting V2!
        assertTrue(AutoGachaLogic.isProtectedWorkstation(
                10.5, 64.5, 11.5, 2, 12.5, 64.0, 10.5, List.of(employedV1, unemployedV2)));

        // Unemployed V2 with lectern in bag MUST ALWAYS place fresh lectern (even if an unprotected lectern sits nearby!)
        assertTrue(AutoGachaLogic.shouldPlaceFreshWorkstation("none", true, false));
        assertTrue(AutoGachaLogic.shouldPlaceFreshWorkstation("none", true, true));
    }

    @Test
    void testMultiVillagerRotationAndFallbackLockOffer() {
        AutoGachaLogic.VillagerSpot vLocked = new AutoGachaLogic.VillagerSpot(1, 10.5, 64.0, 10.5, "librarian", 2);
        AutoGachaLogic.VillagerSpot vSlow = new AutoGachaLogic.VillagerSpot(2, 12.5, 64.0, 10.5, "none", 1);
        AutoGachaLogic.VillagerSpot vFresh = new AutoGachaLogic.VillagerSpot(3, 14.5, 64.0, 10.5, "none", 1);

        assertTrue(AutoGachaLogic.shouldRotateSlowVillager(2, 2));
        Map<Integer, Long> cd = new HashMap<>();
        cd.put(2, 100_000L);
        int chosen = AutoGachaLogic.chooseNextMultiVillagerId(
                List.of(vLocked, vSlow, vFresh), "librarian", 2, -1, cd, 50_000L, 12.0, 64.0, 12.0);
        assertEquals(3, chosen, "Should rotate away from locked V1 & slow-cooldown V2 to unlocked V3");

        // Matched offer #1 (expensive book) unaffordable, offer #0 (Paper -> Emerald) affordable -> lock via #0!
        List<AutoGachaLogic.OfferLockCandidate> cands = List.of(
                new AutoGachaLogic.OfferLockCandidate(0, true, 24),
                new AutoGachaLogic.OfferLockCandidate(1, false, 45)
        );
        assertEquals(0, AutoGachaLogic.chooseLockOfferIndex(cands, 1));
    }

    @Test
    void testTradingHallZoneAndStrict5BlockRadius() {
        List<AutoTradeLogic.HallPoint> villagers = List.of(
                new AutoTradeLogic.HallPoint(0.5, 64.0, 0.5),
                new AutoTradeLogic.HallPoint(10.5, 64.0, 0.5),
                new AutoTradeLogic.HallPoint(10.5, 69.0, 6.5)
        );
        AutoTradeLogic.TradingHallZone zone = AutoTradeLogic.computeTradingHallZone(villagers);
        assertEquals(3, zone.villagerCount());
        assertTrue(AutoTradeLogic.isWithinHallRadius(15.0, 64.5, 0.5, zone, 5.0));
        assertFalse(AutoTradeLogic.isWithinHallRadius(17.0, 64.5, 0.5, zone, 5.0));
        assertTrue(AutoTradeLogic.isWithinHallRadius(10.5, 69.5, 11.0, zone, 5.0));
    }

    @Test
    void testAutonomousAutoTradeTaskPrioritiesAndFullBagSafety() {
        // Floating loot always beats trading & container looting when bag can accept items (race ClearLag)
        assertEquals(AutoTradeLogic.AutoTradeTask.VACUUM_LOOT,
                AutoTradeLogic.decideNextAutonomousTask(true, true, true, true, true));
        // No floating loot, player has tradable items -> TRADE_VILLAGER
        assertEquals(AutoTradeLogic.AutoTradeTask.TRADE_VILLAGER,
                AutoTradeLogic.decideNextAutonomousTask(true, false, true, true, true));
        // Partial stack insufficient -> hasTradableItems=false, accessible container available -> LOOT_CONTAINER
        assertEquals(AutoTradeLogic.AutoTradeTask.LOOT_CONTAINER,
                AutoTradeLogic.decideNextAutonomousTask(true, false, true, false, true));
        // Bag 100% full (canAccept=false) and no tradable items, container available -> DONE_BAG_FULL (NO infinite chest loop!)
        assertEquals(AutoTradeLogic.AutoTradeTask.DONE_BAG_FULL,
                AutoTradeLogic.decideNextAutonomousTask(true, false, false, false, true));
        // All villagers restock-locked -> DONE_ALL_LOCKED
        assertEquals(AutoTradeLogic.AutoTradeTask.DONE_ALL_LOCKED,
                AutoTradeLogic.decideNextAutonomousTask(false, true, true, true, true));
        // No items anywhere -> DONE_NO_ITEMS
        assertEquals(AutoTradeLogic.AutoTradeTask.DONE_NO_ITEMS,
                AutoTradeLogic.decideNextAutonomousTask(true, false, true, false, false));
    }
}
