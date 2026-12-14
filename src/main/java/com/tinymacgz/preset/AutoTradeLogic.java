package com.tinymacgz.preset;

import java.util.List;

/**
 * Pure decision & spatial math helpers for Autonomous Auto Trade v2.3.3 (no Minecraft dependencies).
 * Designed for multi-floor trading halls: computes dynamic villager zone bounds, enforces the strict
 * 5-block container/loot radius from outermost villagers, prioritizes ClearLag floating loot,
 * deposits Emeralds into dynamically-detected Lime Shulker Boxes when sticks drop to <= 30 before restocking,
 * and handles floor-sunken containers cleanly.
 */
public final class AutoTradeLogic {
    public static final double DEFAULT_HALL_CONTAINER_RADIUS = 5.0;
    public static final double LIME_SHULKER_SEARCH_RADIUS = 6.0;
    // Fletcher accepts 31-32 sticks per Emerald trade; <= 30 sticks triggers Emerald deposit + restock immediately
    public static final int STICK_MIN_TRADABLE_COUNT = 31;

    private AutoTradeLogic() {
    }

    public record HallPoint(double x, double y, double z) {
    }

    public record TradingHallZone(
            double minX,
            double maxX,
            double minY,
            double maxY,
            double minZ,
            double maxZ,
            int villagerCount
    ) {
        public boolean isEmpty() {
            return villagerCount <= 0;
        }
    }

    public enum AutoTradeTask {
        VACUUM_LOOT,
        DEPOSIT_EMERALD,
        TRADE_VILLAGER,
        LOOT_CONTAINER,
        DONE_ALL_LOCKED,
        DONE_NO_ITEMS,
        DONE_BAG_FULL
    }

    public static TradingHallZone computeTradingHallZone(List<HallPoint> villagerPositions) {
        if (villagerPositions == null || villagerPositions.isEmpty()) {
            return new TradingHallZone(0, 0, 0, 0, 0, 0, 0);
        }
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        int cnt = 0;
        for (HallPoint p : villagerPositions) {
            if (p == null) continue;
            if (p.x() < minX) minX = p.x();
            if (p.x() > maxX) maxX = p.x();
            if (p.y() < minY) minY = p.y();
            if (p.y() > maxY) maxY = p.y();
            if (p.z() < minZ) minZ = p.z();
            if (p.z() > maxZ) maxZ = p.z();
            cnt++;
        }
        if (cnt == 0) {
            return new TradingHallZone(0, 0, 0, 0, 0, 0, 0);
        }
        return new TradingHallZone(minX, maxX, minY, maxY, minZ, maxZ, cnt);
    }

    public static boolean isWithinHallRadius(
            double x,
            double y,
            double z,
            TradingHallZone zone,
            double maxRadius
    ) {
        if (zone == null || zone.isEmpty()) {
            return false;
        }
        if (y < zone.minY() - 2.5 || y > zone.maxY() + 4.5) {
            return false;
        }
        double dx = 0.0;
        if (x < zone.minX()) dx = zone.minX() - x;
        else if (x > zone.maxX()) dx = x - zone.maxX();

        double dz = 0.0;
        if (z < zone.minZ()) dz = zone.minZ() - z;
        else if (z > zone.maxZ()) dz = z - zone.maxZ();

        return (dx * dx + dz * dz) <= (maxRadius * maxRadius) + 1e-6;
    }

    /**
     * CHANGED (v2.3.3): Checks whether inventory holds enough input items to trade.
     * For Fletcher Stick trades, sticks <= 30 (below STICK_MIN_TRADABLE_COUNT = 31) immediately count as
     * insufficient so the bot deposits Emeralds into the Lime Shulker Box and restocks sticks without wasting a trip!
     */
    public static boolean hasEnoughInputItemsToTrade(
            boolean stickRuleActive,
            int stickCount,
            int otherTargetInputCount,
            boolean flaggedInsufficientAfterCheck
    ) {
        if (flaggedInsufficientAfterCheck) {
            return false;
        }
        if (otherTargetInputCount > 0) {
            return true;
        }
        if (stickRuleActive) {
            return stickCount >= STICK_MIN_TRADABLE_COUNT;
        }
        return false;
    }

    /**
     * CHANGED (v2.3.3): Deterministic task priority with dynamic Lime Shulker Emerald deposit:
     * 1. If floating target loot exists & bag can accept it & villagers ready -> VACUUM_LOOT (race ClearLag).
     * 2. If Emeralds need banking into an available Lime Shulker Box AND either:
     *    - input items are exhausted/insufficient (e.g. sticks <= 30 -> empty bag BEFORE restock!), OR
     *    - bag cannot accept more items, OR
     *    - all villagers are locked (bank final Emeralds cleanly before stopping!)
     *    -> DEPOSIT_EMERALD.
     * 3. If no ready villagers left -> DONE_ALL_LOCKED.
     * 4. If player has enough tradable items -> TRADE_VILLAGER.
     * 5. If accessible restock container exists -> LOOT_CONTAINER (or DONE_BAG_FULL if bag is still full).
     * 6. Otherwise -> DONE_NO_ITEMS (or DONE_BAG_FULL if floating loot couldn't fit).
     */
    public static AutoTradeTask decideNextAutonomousTask(
            boolean hasReadyVillager,
            boolean hasFloatingTargetLoot,
            boolean canAcceptTargetItem,
            boolean hasTradableItems,
            boolean hasUncheckedAccessibleContainer,
            boolean hasEmeraldsToDeposit,
            boolean hasAvailableLimeShulker
    ) {
        if (hasReadyVillager && hasFloatingTargetLoot && canAcceptTargetItem) {
            return AutoTradeTask.VACUUM_LOOT;
        }
        if (hasEmeraldsToDeposit && hasAvailableLimeShulker
                && (!hasTradableItems || !canAcceptTargetItem || !hasReadyVillager)) {
            return AutoTradeTask.DEPOSIT_EMERALD;
        }
        if (!hasReadyVillager) {
            return AutoTradeTask.DONE_ALL_LOCKED;
        }
        if (hasTradableItems) {
            return AutoTradeTask.TRADE_VILLAGER;
        }
        if (hasUncheckedAccessibleContainer) {
            if (!canAcceptTargetItem) {
                return AutoTradeTask.DONE_BAG_FULL;
            }
            return AutoTradeTask.LOOT_CONTAINER;
        }
        if (hasFloatingTargetLoot && !canAcceptTargetItem) {
            return AutoTradeTask.DONE_BAG_FULL;
        }
        return AutoTradeTask.DONE_NO_ITEMS;
    }

    public static double scoreMultiFloorDistance(double px, double py, double pz, double tx, double ty, double tz) {
        double hDist = Math.hypot(tx - px, tz - pz);
        double dy = Math.abs(ty - py);
        double floorPenalty = (dy <= 2.2) ? 0.0 : (14.0 + dy * 2.5);
        return hDist + floorPenalty;
    }

    public static boolean isAllowedContainerStandOffset(int dx, int dy, int dz) {
        if (dx < -2 || dx > 2 || dz < -2 || dz > 2 || dy < -1 || dy > 1) {
            return false;
        }
        return !(dx == 0 && dz == 0 && dy != 1);
    }

    public static double preferredContainerAimYOffset(int containerY, int playerFeetY) {
        return (containerY < playerFeetY) ? 0.92 : 0.50;
    }

    /**
     * CHANGED (v2.3.4): Determines whether Auto Trade may pull ANOTHER stack from a restock container.
     * Reserves a 1-slot buffer (or 2 slots if no output/Emerald slot exists yet) once the bag already holds
     * tradable input items, preventing 36/36 full-bag lockups in Vanilla MerchantMenu.tryMoveItems()!
     * Always allows topping up an existing partial stack of the item (which consumes 0 empty slots).
     */
    public static boolean shouldPullMoreRestockStacks(
            int emptyBagSlots,
            boolean hasPartialStackOfItem,
            boolean alreadyHasOutputSlot,
            boolean alreadyHasTradableInput
    ) {
        if (hasPartialStackOfItem) {
            return true;
        }
        int minReserve = alreadyHasOutputSlot ? 1 : 2;
        if (!alreadyHasTradableInput) {
            // Need at least 1 input stack to trade (still need 1 free slot for output if no output slot exists)
            return emptyBagSlots >= (alreadyHasOutputSlot ? 1 : 2);
        }
        return emptyBagSlots > minReserve;
    }

    /**
     * CHANGED (v2.3.7): Precision altitude control for 2-block-tall stacked trading hall floors!
     * A Minecraft player hitbox is 1.80 blocks tall, so entering a 2.0-block-tall corridor [floorY .. floorY+2.0]
     * requires feet strictly inside [floorY + 0.01 .. floorY + 0.18] (hover target = floorY + 0.08).
     * - Below floorY: feet slam into the upper floor's Stone Brick / Froglight ledge!
     * - Above floorY + 0.20: head (Y + 1.80) slams into the next floor's ceiling!
     */
    public static final double FLIGHT_CORRIDOR_HOVER_OFFSET = 0.08;

    public static boolean needsVerticalFloorTransit(double playerY, double targetY) {
        return Math.abs(targetY - playerY) > 1.25;
    }

    public static boolean hasReachedTransitAltitude(double playerY, double targetY, double velY) {
        // Must clear the floor ledge (>= targetY - 0.02 when resting on floor, or +0.01..+0.18 when hovering)
        // and stay strictly under the 2-block ceiling (<= targetY + 0.19) with settled vertical velocity!
        double rel = playerY - targetY;
        return rel >= -0.02 && rel <= 0.19 && Math.abs(velY) <= 0.14;
    }

    /**
     * Computes tight flight vertical control for a 2-block-tall corridor:
     * returns +1 (press Jump), -1 (press Shift), or 0 (hold steady).
     */
    public static int computeFlightVerticalControl(double playerY, double velY, double floorY) {
        double targetHoverY = floorY + FLIGHT_CORRIDOR_HOVER_OFFSET;
        double predY = playerY + velY * 2.0;
        if (predY < targetHoverY - 0.04) return 1;
        if (predY > targetHoverY + 0.05) return -1;
        return 0;
    }

    /**
     * CHANGED (v2.3.6): Pure line-of-sight rule for clicking a Villager inside a trading-hall stall.
     * Partial window blocks (top Trapdoors, Slabs, Stairs, Carpets) and open Doors/Gates leave a clickable gap
     * to interact with the villager, while full solid blocks (Stone Bricks, Glass, closed Doors) still block!
     */
    public static boolean blocksVillagerClickRay(
            boolean isAir,
            boolean isTrapdoor,
            boolean isSlab,
            boolean isStair,
            boolean isCarpet,
            boolean isDoorOrGate,
            boolean doorOrGateOpen,
            boolean blocksMotion
    ) {
        if (isAir || isTrapdoor || isSlab || isStair || isCarpet) {
            return false;
        }
        if (isDoorOrGate) {
            return !doorOrGateOpen;
        }
        return blocksMotion;
    }
}
