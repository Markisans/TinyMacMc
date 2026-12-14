package com.tinymacgz.preset;

import java.util.List;

/**
 * Pure decision & spatial math helpers for Autonomous Auto Trade (no Minecraft dependencies).
 * Designed for multi-floor trading halls: computes dynamic villager zone bounds, enforces the strict
 * 5-block container/loot radius from the outermost villagers of the trading hall, and prioritizes
 * floating loot (racing ClearLag) -> trading ready villagers -> restocking from accessible containers.
 */
public final class AutoTradeLogic {
    public static final double DEFAULT_HALL_CONTAINER_RADIUS = 5.0;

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
     * CHANGED (v2.3.1): Accepts canAcceptTargetItem (empty slots > 0 OR partial stack space for target item)
     * so full-emerald bags NEVER infinite-loop LOOT_CONTAINER, while partial stacks can still top up!
     */
    public static AutoTradeTask decideNextAutonomousTask(
            boolean hasReadyVillager,
            boolean hasFloatingTargetLoot,
            boolean canAcceptTargetItem,
            boolean hasTradableItems,
            boolean hasUncheckedAccessibleContainer
    ) {
        if (!hasReadyVillager) {
            return AutoTradeTask.DONE_ALL_LOCKED;
        }
        if (hasFloatingTargetLoot && canAcceptTargetItem) {
            return AutoTradeTask.VACUUM_LOOT;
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
}
