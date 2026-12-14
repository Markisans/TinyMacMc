package com.tinymacgz.preset;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 pure Java unit tests verifying AutoGachaLogic & AutoTradeLogic (v2.3.3):
 * - Neighbor employed/locked villager workstation protection & forced fresh placement for unemployed villagers
 * - Multi-villager slow-job rotation & fallback lock-offer selection
 * - Trading hall multi-floor zone bounding box & strict 5-block container/loot radius
 * - Stick <= 30 threshold triggering Lime Shulker Emerald deposit BEFORE stick restocking
 * - Autonomous Auto Trade task prioritization including DEPOSIT_EMERALD & DONE_BAG_FULL
 * - Sunken floor chest stand offsets & top-face aim Y
 */
public class AutoGachaAndTradeLogicTest {

    @Test
    void testProtectsNeighborEmployedVillagerWorkstationAndForcesFreshForUnemployed() {
        AutoGachaLogic.VillagerSpot employedV1 = new AutoGachaLogic.VillagerSpot(1, 10.5, 64.0, 10.5, "librarian", 2);
        AutoGachaLogic.VillagerSpot unemployedV2 = new AutoGachaLogic.VillagerSpot(2, 12.5, 64.0, 10.5, "none", 1);

        assertTrue(AutoGachaLogic.isProtectedWorkstation(
                10.5, 64.5, 11.5, 2, 12.5, 64.0, 10.5, List.of(employedV1, unemployedV2)));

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
        assertEquals(3, chosen);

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
    void testStickThresholdAndEmeraldLimeShulkerDepositBeforeRestock() {
        // <= 30 sticks is NOT enough for a 31-32 stick Fletcher trade
        assertFalse(AutoTradeLogic.hasEnoughInputItemsToTrade(true, 0, 0, false));
        assertFalse(AutoTradeLogic.hasEnoughInputItemsToTrade(true, 30, 0, false));
        assertTrue(AutoTradeLogic.hasEnoughInputItemsToTrade(true, 31, 0, false));
        assertTrue(AutoTradeLogic.hasEnoughInputItemsToTrade(true, 64, 0, false));

        // Sticks <= 30 (hasTradable=false), Emeralds in bag, Lime Shulker available, restock chest available -> DEPOSIT_EMERALD FIRST!
        assertEquals(AutoTradeLogic.AutoTradeTask.DEPOSIT_EMERALD,
                AutoTradeLogic.decideNextAutonomousTask(true, false, true, false, true, true, true));

        // After depositing Emeralds (hasEmeraldsToDeposit=false) -> LOOT_CONTAINER to restock sticks!
        assertEquals(AutoTradeLogic.AutoTradeTask.LOOT_CONTAINER,
                AutoTradeLogic.decideNextAutonomousTask(true, false, true, false, true, false, true));

        // After restocking sticks (hasTradable=true) -> TRADE_VILLAGER!
        assertEquals(AutoTradeLogic.AutoTradeTask.TRADE_VILLAGER,
                AutoTradeLogic.decideNextAutonomousTask(true, false, true, true, true, false, true));

        // While still trading sticks (hasTradable=true, bag has space) -> keep trading, do NOT interrupt for deposit yet!
        assertEquals(AutoTradeLogic.AutoTradeTask.TRADE_VILLAGER,
                AutoTradeLogic.decideNextAutonomousTask(true, false, true, true, true, true, true));

        // All villagers locked but Emeralds still in bag & Lime Shulker available -> deposit final Emeralds before stopping!
        assertEquals(AutoTradeLogic.AutoTradeTask.DEPOSIT_EMERALD,
                AutoTradeLogic.decideNextAutonomousTask(false, false, true, false, false, true, true));

        // Floating loot + bag space -> VACUUM_LOOT first to beat ClearLag
        assertEquals(AutoTradeLogic.AutoTradeTask.VACUUM_LOOT,
                AutoTradeLogic.decideNextAutonomousTask(true, true, true, true, true, true, true));

        // Bag full & NO Lime Shulker available -> DONE_BAG_FULL (never infinite loop!)
        assertEquals(AutoTradeLogic.AutoTradeTask.DONE_BAG_FULL,
                AutoTradeLogic.decideNextAutonomousTask(true, false, false, false, true, true, false));
    }

    @Test
    void testSunkenFloorChestStandOffsetsAndAimY() {
        assertTrue(AutoTradeLogic.isAllowedContainerStandOffset(-1, 1, 0));
        assertTrue(AutoTradeLogic.isAllowedContainerStandOffset(0, 1, 0));
        assertFalse(AutoTradeLogic.isAllowedContainerStandOffset(0, 0, 0));
        assertFalse(AutoTradeLogic.isAllowedContainerStandOffset(0, -1, 0));
        assertEquals(0.92, AutoTradeLogic.preferredContainerAimYOffset(62, 63), 1e-6);
        assertEquals(0.50, AutoTradeLogic.preferredContainerAimYOffset(63, 63), 1e-6);
    }

    @Test
    void testRestockBufferPreventsFullBagMerchantLockup() {
        // Already have Emerald slot + tradable sticks -> MUST stop pulling full stacks when only 1 empty buffer slot remains!
        assertTrue(AutoTradeLogic.shouldPullMoreRestockStacks(2, false, true, true));
        assertFalse(AutoTradeLogic.shouldPullMoreRestockStacks(1, false, true, true));
        // No Emerald slot yet + tradable sticks -> MUST preserve 2 empty slots (1 Emerald + 1 tryMoveItems buffer)!
        assertTrue(AutoTradeLogic.shouldPullMoreRestockStacks(3, false, false, true));
        assertFalse(AutoTradeLogic.shouldPullMoreRestockStacks(2, false, false, true));
        // Partial stack top-up ALWAYS allowed even at 0 empty slots (consumes 0 slots!)
        assertTrue(AutoTradeLogic.shouldPullMoreRestockStacks(0, true, true, true));
        // Starting from 0 sticks with 2 free slots & no Emerald yet -> allowed to pull first stack!
        assertTrue(AutoTradeLogic.shouldPullMoreRestockStacks(2, false, false, false));
    }

    @Test
    void testMultiFloorVerticalTransitThresholds() {
        // Floor 1 (Y=63) -> Floor 2 (Y=66) MUST require vertical transit
        assertTrue(AutoTradeLogic.needsVerticalFloorTransit(63.0, 66.0));
        // Even 2-block mezzanine MUST require vertical transit
        assertTrue(AutoTradeLogic.needsVerticalFloorTransit(63.0, 65.0));
        // Same floor slight bobbing MUST NOT trigger vertical transit
        assertFalse(AutoTradeLogic.needsVerticalFloorTransit(63.0, 63.8));
        // Must NOT exit transit below floor ledge (Y=65.70 slams feet into Y=65 Stone Brick!)
        assertFalse(AutoTradeLogic.hasReachedTransitAltitude(65.70, 66.0, 0.02));
        // Must NOT exit transit too high (Y=66.30 slams head into Y=68 ceiling because 66.30+1.8=68.10!)
        assertFalse(AutoTradeLogic.hasReachedTransitAltitude(66.30, 66.0, 0.02));
        // Must exit cleanly inside safe 2-block corridor window [65.98..66.19] with settled velY
        assertTrue(AutoTradeLogic.hasReachedTransitAltitude(66.08, 66.0, 0.05));
        assertFalse(AutoTradeLogic.hasReachedTransitAltitude(66.08, 66.0, 0.25));
        // Tight flight altitude controller keeps hover inside [66.04..66.13]
        assertEquals(1, AutoTradeLogic.computeFlightVerticalControl(65.85, 0.0, 66.0));
        assertEquals(-1, AutoTradeLogic.computeFlightVerticalControl(66.22, 0.0, 66.0));
        assertEquals(0, AutoTradeLogic.computeFlightVerticalControl(66.08, 0.0, 66.0));
    }

    @Test
    void testVillagerClickRayAllowsTrapdoorWindowButBlocksSolidWalls() {
        // Top-mounted Spruce Trapdoor over Fletching Table MUST NOT block clicking the villager!
        assertFalse(AutoTradeLogic.blocksVillagerClickRay(false, true, false, false, false, false, false, true));
        // Slab / Stair / Carpet in window MUST NOT block
        assertFalse(AutoTradeLogic.blocksVillagerClickRay(false, false, true, false, false, false, false, true));
        assertFalse(AutoTradeLogic.blocksVillagerClickRay(false, false, false, true, false, false, false, true));
        assertFalse(AutoTradeLogic.blocksVillagerClickRay(false, false, false, false, true, false, false, true));
        // Full solid wall (Stone Bricks / Glass) MUST still block
        assertTrue(AutoTradeLogic.blocksVillagerClickRay(false, false, false, false, false, false, false, true));
        // Closed door MUST block; open door MUST pass
        assertTrue(AutoTradeLogic.blocksVillagerClickRay(false, false, false, false, false, true, false, true));
        assertFalse(AutoTradeLogic.blocksVillagerClickRay(false, false, false, false, false, true, true, true));
    }
}
