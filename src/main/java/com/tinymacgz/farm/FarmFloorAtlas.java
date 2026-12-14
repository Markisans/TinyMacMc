package com.tinymacgz.farm;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.farm.FarmWorldSnapshot.FloorSummary;
import com.tinymacgz.farm.FarmWorldSnapshot.LootDrop;
import com.tinymacgz.farm.FarmWorldSnapshot.LootSnapshot;
import com.tinymacgz.farm.FarmWorldSnapshot.RowCycleState;
import com.tinymacgz.farm.FarmWorldSnapshot.RowSnapshot;
import com.tinymacgz.preset.AutoFarmLogic;
import com.tinymacgz.preset.AutoFarmManager.CropKind;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Layer 1b (3D Floor Atlas & Perimeter Shaft Finder)
 */
public final class FarmFloorAtlas {
    // CHANGED: Wider vertical scan (96 blocks) and higher BFS budget (40ms) for reliable multi-floor shaft discovery
    private static final int MULTI_FLOOR_SCAN_RANGE_Y = 96;
    private static final int BFS_MARGIN = 10;
    private static final long BFS_BUDGET_NS = 40_000_000L;

    public record FloorTransitionPlan(
            int shaftX,
            int shaftZ,
            List<AutoFarmLogic.FloorWaypoint> toShaftWaypoints,
            List<AutoFarmLogic.FloorWaypoint> enterFarmWaypoints
    ) {
    }

    public record BandVerifyScan(
            int count,
            int totalFarmSpots,
            double minSweep,
            double maxSweep,
            double bestRowShift,
            int centerRowCount,
            int bestRowCount
    ) {
        public double recommendedFlightShift(double plannedShift) {
            if (count <= 0 || Double.isNaN(bestRowShift)) return plannedShift;
            if (centerRowCount >= 2 && bestRowCount <= centerRowCount * 3) return plannedShift;
            return bestRowShift;
        }
    }

    private final BlockPos.MutableBlockPos mutA = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos mutB = new BlockPos.MutableBlockPos();

    private byte[] obstacleGrid = null;
    private int gridOriginX = 0;
    private int gridOriginZ = 0;
    private int gridWidthX = 0;
    private int gridLengthZ = 0;
    private int obstacleMappedFloorY = Integer.MIN_VALUE;

    private final Map<Integer, RowCycleState> rowStates = new HashMap<>();
    private List<FloorSummary> cachedFloors = new ArrayList<>();
    private long lastAtlasScanMs = 0L;
    private final Map<Integer, Long> unreachableShaftBackoffUntil = new HashMap<>();

    public void resetAll() {
        obstacleGrid = null;
        obstacleMappedFloorY = Integer.MIN_VALUE;
        rowStates.clear();
        cachedFloors = new ArrayList<>();
        lastAtlasScanMs = 0L;
        unreachableShaftBackoffUntil.clear();
    }

    public void resetForFloor(int floorY) {
        obstacleGrid = null;
        obstacleMappedFloorY = Integer.MIN_VALUE;
        rowStates.clear();
        lastAtlasScanMs = 0L;
    }

    public void invalidateAtlasCache() {
        lastAtlasScanMs = 0L;
    }

    public RowCycleState getRowState(int rowBlk) {
        return rowStates.getOrDefault(rowBlk, RowCycleState.UNTOUCHED);
    }

    public void markRowState(int rowBlk, RowCycleState st) {
        rowStates.put(rowBlk, st);
    }

    public void markRowsRange(int lowBlk, int highBlk, RowCycleState st) {
        for (int r = lowBlk; r <= highBlk; r++) {
            rowStates.put(r, st);
        }
    }

    public void clearExhaustedPlantStates() {
        rowStates.entrySet().removeIf(e -> e.getValue() == RowCycleState.EXHAUSTED);
    }

    public double findFloorSurfaceY(Minecraft mc, int minX, int maxX, int minZ, int maxZ) {
        int px = mc.player.getBlockX();
        int py = mc.player.getBlockY();
        int pz = mc.player.getBlockZ();
        int cx = Math.max(minX, Math.min(maxX, px));
        int cz = Math.max(minZ, Math.min(maxZ, pz));

        for (int r = 0; r <= 6; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (r > 0 && Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int x = cx + dx;
                    int z = cz + dz;
                    if (x < minX || x > maxX || z < minZ || z > maxZ) continue;
                    for (int dy = 0; dy >= -4; dy--) {
                        mutA.set(x, py + dy, z);
                        if (!mc.level.hasChunkAt(mutA)) continue;
                        if (FarmCropTools.isFarmlandBase(mc.level.getBlockState(mutA))) {
                            return (py + dy) + 1.0;
                        }
                    }
                }
            }
        }
        return Math.floor(mc.player.getY());
    }

    public double findCeilingClearanceY(Minecraft mc, int minX, int maxX, int minZ, int maxZ, int floorBlockY) {
        int cx = Math.max(minX, Math.min(maxX, mc.player.getBlockX()));
        int cz = Math.max(minZ, Math.min(maxZ, mc.player.getBlockZ()));
        double lowest = floorBlockY + 5.0;
        for (int dx = -4; dx <= 4; dx += 2) {
            for (int dz = -4; dz <= 4; dz += 2) {
                int x = Math.max(minX, Math.min(maxX, cx + dx));
                int z = Math.max(minZ, Math.min(maxZ, cz + dz));
                for (int dy = 2; dy <= 5; dy++) {
                    mutA.set(x, floorBlockY + dy, z);
                    if (!mc.level.hasChunkAt(mutA)) continue;
                    BlockState st = mc.level.getBlockState(mutA);
                    if (!st.isAir() && !FarmCropTools.isCropState(st) && st.blocksMotion()) {
                        lowest = Math.min(lowest, floorBlockY + dy);
                        break;
                    }
                }
            }
        }
        return lowest;
    }

    public CropKind detectFloorCrop(Minecraft mc, ModConfig cfg, int minX, int maxX, int minZ, int maxZ, int floorBlockY) {
        if (cfg != null && cfg.presetAutoFarmCropOverride != null && !"AUTO".equals(cfg.presetAutoFarmCropOverride)) {
            for (CropKind k : CropKind.values()) {
                if (k.name().equals(cfg.presetAutoFarmCropOverride)) {
                    return k;
                }
            }
        }
        CropKind[] kinds = CropKind.values();
        int[] counts = new int[kinds.length];
        int stepX = Math.max(1, (maxX - minX + 1) / 20);
        int stepZ = Math.max(1, (maxZ - minZ + 1) / 20);
        int cropY = floorBlockY + 1;
        boolean sawSoulSand = false;

        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                mutA.set(x, cropY, z);
                if (!mc.level.hasChunkAt(mutA)) continue;
                CropKind ck = FarmCropTools.cropFromBlockState(mc.level.getBlockState(mutA));
                if (ck != null) {
                    counts[ck.ordinal()]++;
                } else {
                    mutB.set(x, floorBlockY, z);
                    if (mc.level.getBlockState(mutB).is(Blocks.SOUL_SAND)) {
                        sawSoulSand = true;
                    }
                }
            }
        }
        CropKind best = null;
        int bestCnt = 0;
        for (int i = 0; i < kinds.length; i++) {
            if (counts[i] > bestCnt) {
                bestCnt = counts[i];
                best = kinds[i];
            }
        }
        if (best != null) return best;
        if (sawSoulSand) return CropKind.NETHER_WART;

        if (mc.player != null) {
            ItemStack off = mc.player.getOffhandItem();
            for (CropKind k : kinds) {
                if (!off.isEmpty() && off.is(k.seedItem)) return k;
            }
            CropKind bagBest = CropKind.CARROT;
            int bagMax = 0;
            for (CropKind k : kinds) {
                int c = FarmCropTools.countItemInventoryAndHotbar(mc.player.getInventory(), k.seedItem);
                if (c > bagMax) {
                    bagMax = c;
                    bagBest = k;
                }
            }
            return bagBest;
        }
        return CropKind.CARROT;
    }

    // CHANGED: 3-state obstacle grid (0=UNKNOWN/unloaded, 1=FARMLAND, 2=TRUE_OBSTACLE) — NEVER locks unloaded/EmptyLevelChunk air as obstacle!
    private static final byte CELL_UNKNOWN = 0;
    private static final byte CELL_FARMLAND = 1;
    private static final byte CELL_OBSTACLE = 2;

    public void ensureObstacleMap(Minecraft mc, int minX, int maxX, int minZ, int maxZ, int floorBlockY) {
        if (obstacleGrid != null && obstacleMappedFloorY == floorBlockY
                && gridOriginX == minX && gridOriginZ == minZ
                && gridWidthX == (maxX - minX + 1) && gridLengthZ == (maxZ - minZ + 1)) {
            return;
        }
        gridOriginX = minX;
        gridOriginZ = minZ;
        gridWidthX = Math.max(1, maxX - minX + 1);
        gridLengthZ = Math.max(1, maxZ - minZ + 1);
        obstacleGrid = new byte[gridWidthX * gridLengthZ];
        obstacleMappedFloorY = floorBlockY;

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                obstacleGrid[(x - minX) + (z - minZ) * gridWidthX] = classifyCellLive(mc, x, z, floorBlockY);
            }
        }
    }

    private byte classifyCellLive(Minecraft mc, int x, int z, int floorBlockY) {
        mutA.set(x, floorBlockY, z);
        if (!mc.level.hasChunkAt(mutA)) {
            return CELL_UNKNOWN;
        }
        BlockState fst = mc.level.getBlockState(mutA);
        mutB.set(x, floorBlockY + 1, z);
        BlockState ast = mc.level.getBlockState(mutB);
        // EmptyLevelChunk / unloaded chunk returns AIR for both floor and crop -> keep UNKNOWN, NEVER mark as obstacle!
        if (fst.isAir() && ast.isAir()) {
            return CELL_UNKNOWN;
        }
        if (FarmCropTools.isCropState(ast)) {
            return CELL_FARMLAND;
        }
        if (FarmCropTools.isWaterCoverState(fst) || FarmCropTools.isWaterCoverState(ast)) {
            return CELL_OBSTACLE;
        }
        if (FarmCropTools.isFarmlandBase(fst)) {
            return (!ast.isAir() && ast.blocksMotion()) ? CELL_OBSTACLE : CELL_FARMLAND;
        }
        return CELL_OBSTACLE;
    }

    public void markCellFarmland(int bx, int bz) {
        if (obstacleGrid == null) return;
        int lx = bx - gridOriginX;
        int lz = bz - gridOriginZ;
        if (lx >= 0 && lx < gridWidthX && lz >= 0 && lz < gridLengthZ) {
            obstacleGrid[lx + lz * gridWidthX] = CELL_FARMLAND;
        }
    }

    public boolean isObstacleTile(int bx, int bz) {
        if (obstacleGrid == null) return false;
        int lx = bx - gridOriginX;
        int lz = bz - gridOriginZ;
        if (lx < 0 || lx >= gridWidthX || lz < 0 || lz >= gridLengthZ) return false;
        return obstacleGrid[lx + lz * gridWidthX] == CELL_OBSTACLE;
    }

    // CHANGED: Look-ahead water/slab/obstacle detector so 1x1 Sprint-Fly slows gently around water holes & catches every crop
    public boolean hasObstacleAheadOnRow(boolean sweepAlongX, double curSweep, int sweepDir, double shiftCoord, double minAhead, double maxAhead) {
        int shBlk = (int) Math.floor(shiftCoord);
        int sA = (int) Math.floor(curSweep + sweepDir * minAhead);
        int sB = (int) Math.floor(curSweep + sweepDir * maxAhead);
        int lo = Math.min(sA, sB);
        int hi = Math.max(sA, sB);
        for (int s = lo; s <= hi; s++) {
            int bx = sweepAlongX ? s : shBlk;
            int bz = sweepAlongX ? shBlk : s;
            if (isObstacleTile(bx, bz)) return true;
        }
        return false;
    }

    public boolean isEmptyFarmlandColumn(Minecraft mc, int bx, int bz, int floorBlockY) {
        mutA.set(bx, floorBlockY, bz);
        if (!mc.level.hasChunkAt(mutA)) return false;
        if (!FarmCropTools.isFarmlandBase(mc.level.getBlockState(mutA))) return false;
        mutB.set(bx, floorBlockY + 1, bz);
        return mc.level.getBlockState(mutB).isAir();
    }

    public List<RowSnapshot> scanAllRows(
            Minecraft mc,
            int minX, int maxX, int minZ, int maxZ,
            int floorBlockY,
            boolean sweepAlongX
    ) {
        ensureObstacleMap(mc, minX, maxX, minZ, maxZ, floorBlockY);
        int shMin = sweepAlongX ? minZ : minX;
        int shMax = sweepAlongX ? maxZ : maxX;
        int swMin = sweepAlongX ? minX : minZ;
        int swMax = sweepAlongX ? maxX : maxZ;
        int cropY = floorBlockY + 1;

        List<RowSnapshot> out = new ArrayList<>(shMax - shMin + 1);
        for (int rowBlk = shMin; rowBlk <= shMax; rowBlk++) {
            int farm = 0, mature = 0, young = 0, empty = 0, unloaded = 0;
            int curMatRun = 0, maxMatRun = 0;
            double minMat = Double.POSITIVE_INFINITY, maxMat = Double.NEGATIVE_INFINITY;
            double minEmp = Double.POSITIVE_INFINITY, maxEmp = Double.NEGATIVE_INFINITY;

            for (int s = swMin; s <= swMax; s++) {
                int bx = sweepAlongX ? s : rowBlk;
                int bz = sweepAlongX ? rowBlk : s;
                mutA.set(bx, floorBlockY, bz);
                if (!mc.level.hasChunkAt(mutA)) {
                    unloaded++;
                    continue;
                }
                BlockState fst = mc.level.getBlockState(mutA);
                mutB.set(bx, cropY, bz);
                BlockState cst = mc.level.getBlockState(mutB);
                // CHANGED: Treat EmptyLevelChunk (air floor + air crop) as unloaded so full-row sweep runs all the way to the wall!
                if (fst.isAir() && cst.isAir()) {
                    unloaded++;
                    continue;
                }
                boolean liveCrop = FarmCropTools.isCropState(cst);
                if (liveCrop || FarmCropTools.isFarmlandBase(fst)) {
                    markCellFarmland(bx, bz);
                }
                if (!liveCrop && isObstacleTile(bx, bz)) continue;
                if (!liveCrop && !FarmCropTools.isFarmlandBase(fst)) continue;

                farm++;
                double swC = s + 0.5;
                if (liveCrop) {
                    if (FarmCropTools.isMatureCropState(cst)) {
                        mature++;
                        curMatRun++;
                        if (curMatRun > maxMatRun) maxMatRun = curMatRun;
                        if (swC < minMat) minMat = swC;
                        if (swC > maxMat) maxMat = swC;
                    } else {
                        young++;
                        curMatRun = 0;
                    }
                } else if (cst.isAir()) {
                    empty++;
                    curMatRun = 0;
                    if (swC < minEmp) minEmp = swC;
                    if (swC > maxEmp) maxEmp = swC;
                } else {
                    curMatRun = 0;
                }
            }
            out.add(new RowSnapshot(
                    rowBlk, farm, mature, young, empty, unloaded, maxMatRun,
                    mature > 0 ? minMat : Double.NaN,
                    mature > 0 ? maxMat : Double.NaN,
                    empty > 0 ? minEmp : Double.NaN,
                    empty > 0 ? maxEmp : Double.NaN,
                    getRowState(rowBlk)
            ));
        }
        return out;
    }

    public BandVerifyScan scanBandExact(
            Minecraft mc,
            int rowLowBlk, int rowHighBlk,
            double plannedShift,
            int swMin, int swMax,
            int floorBlockY,
            boolean sweepAlongX,
            boolean countMature
    ) {
        int cropY = floorBlockY + 1;
        int centerRowBlk = (int) Math.floor(plannedShift);
        int totalFound = 0;
        int totalFarm = 0;
        int centerCount = 0;
        int bestRowCount = 0;
        double bestRowShift = Double.NaN;
        double minSw = Double.POSITIVE_INFINITY;
        double maxSw = Double.NEGATIVE_INFINITY;

        for (int rb = rowLowBlk; rb <= rowHighBlk; rb++) {
            int rowCnt = 0;
            for (int s = swMin; s <= swMax; s++) {
                int bx = sweepAlongX ? s : rb;
                int bz = sweepAlongX ? rb : s;
                mutA.set(bx, floorBlockY, bz);
                if (!mc.level.hasChunkAt(mutA)) continue;
                if (!FarmCropTools.isFarmlandBase(mc.level.getBlockState(mutA))) continue;
                totalFarm++;
                mutB.set(bx, cropY, bz);
                BlockState cst = mc.level.getBlockState(mutB);
                boolean hit = countMature
                        ? FarmCropTools.isMatureCropState(cst)
                        : cst.isAir();
                if (hit) {
                    rowCnt++;
                    totalFound++;
                    double swC = s + 0.5;
                    if (swC < minSw) minSw = swC;
                    if (swC > maxSw) maxSw = swC;
                }
            }
            if (rb == centerRowBlk) centerCount = rowCnt;
            if (rowCnt > bestRowCount) {
                bestRowCount = rowCnt;
                bestRowShift = rb + 0.5;
            }
        }
        return new BandVerifyScan(
                totalFound, totalFarm,
                totalFound > 0 ? minSw : Double.NaN,
                totalFound > 0 ? maxSw : Double.NaN,
                bestRowShift, centerCount, bestRowCount
        );
    }

    public LootSnapshot scanFloorLoot(
            Minecraft mc,
            int minX, int maxX, int minZ, int maxZ,
            double lockedFloorY,
            CropKind activeCrop,
            Map<Integer, Long> ignoredEntities,
            long now
    ) {
        if (mc == null || mc.level == null) return LootSnapshot.EMPTY;
        double loX = minX - 2.0, hiX = maxX + 3.0;
        double loZ = minZ - 2.0, hiZ = maxZ + 3.0;
        double loY = lockedFloorY - 2.0, hiY = lockedFloorY + 4.0;

        List<LootDrop> drops = new ArrayList<>();
        int totalItems = 0;
        int seedItems = 0;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity ie) || ie.isRemoved() || !ie.isAlive()) continue;
            if (ignoredEntities != null) {
                Long banUntil = ignoredEntities.get(ie.getId());
                if (banUntil != null && now < banUntil) continue;
            }
            ItemStack st = ie.getItem();
            if (st.isEmpty() || !FarmCropTools.isFarmLootItem(st.getItem())) continue;
            double ex = ie.getX(), ey = ie.getY(), ez = ie.getZ();
            if (ex < loX || ex > hiX || ez < loZ || ez > hiZ || ey < loY || ey > hiY) continue;
            int cnt = st.getCount();
            boolean isSeed = activeCrop != null && st.is(activeCrop.seedItem);
            totalItems += cnt;
            if (isSeed) seedItems += cnt;
            drops.add(new LootDrop(ie.getId(), ex, ey, ez, cnt, isSeed));
        }
        int estStacks = (totalItems <= 0) ? 0 : (int) Math.ceil(totalItems / 64.0);
        return new LootSnapshot(drops.size(), totalItems, seedItems, estStacks, drops);
    }

    public List<FloorSummary> getOrScanFloorAtlas(
            Minecraft mc,
            ModConfig cfg,
            int minX, int maxX, int minZ, int maxZ,
            int currentFloorY,
            long now,
            boolean forceRefresh
    ) {
        if (!forceRefresh && !cachedFloors.isEmpty() && (now - lastAtlasScanMs) < 2000L) {
            return cachedFloors;
        }
        lastAtlasScanMs = now;
        if (mc == null || mc.level == null) return cachedFloors;

        int stepX = Math.max(1, (maxX - minX + 1) / 14);
        int stepZ = Math.max(1, (maxZ - minZ + 1) / 14);
        List<int[]> cols = new ArrayList<>();
        for (int x = minX; x <= maxX; x += stepX) {
            for (int z = minZ; z <= maxZ; z += stepZ) {
                mutA.set(x, currentFloorY, z);
                if (mc.level.hasChunkAt(mutA)) {
                    cols.add(new int[]{x, z});
                }
            }
        }
        if (cols.isEmpty()) return cachedFloors;

        int yMin = Math.max(-64, currentFloorY - MULTI_FLOOR_SCAN_RANGE_Y);
        int yMax = Math.min(319, currentFloorY + MULTI_FLOOR_SCAN_RANGE_Y);
        Map<Integer, Integer> farmByY = new HashMap<>();
        Map<Integer, Integer> matByY = new HashMap<>();
        Map<Integer, Integer> empByY = new HashMap<>();

        for (int y = yMin; y <= yMax; y++) {
            int fCnt = 0, mCnt = 0, eCnt = 0;
            for (int[] c : cols) {
                mutA.set(c[0], y, c[1]);
                if (!FarmCropTools.isFarmlandBase(mc.level.getBlockState(mutA))) continue;
                fCnt++;
                mutB.set(c[0], y + 1, c[1]);
                BlockState cst = mc.level.getBlockState(mutB);
                if (FarmCropTools.isCropState(cst)) {
                    if (FarmCropTools.isMatureCropState(cst)) mCnt++;
                } else if (cst.isAir()) {
                    eCnt++;
                }
            }
            if (fCnt > 0) {
                farmByY.put(y, fCnt);
                matByY.put(y, mCnt);
                empByY.put(y, eCnt);
            }
        }

        int minSamples = Math.max(3, cols.size() / 8);
        List<Integer> floorYs = AutoFarmLogic.clusterDetectedFloorYs(farmByY, minSamples);
        List<FloorSummary> out = new ArrayList<>();

        for (int fy : floorYs) {
            int farm = farmByY.getOrDefault(fy, 0);
            int mat = matByY.getOrDefault(fy, 0);
            int emp = empByY.getOrDefault(fy, 0);
            int pct = AutoFarmLogic.computeMaturityPercent(mat, farm);
            boolean halfCluster = hasStrongMatureRowSample(mc, minX, maxX, minZ, maxZ, fy);
            Long backUntil = unreachableShaftBackoffUntil.get(fy);
            boolean reachable = (Math.abs(fy - currentFloorY) < 3) || (backUntil == null || now >= backUntil);
            CropKind ck = detectFloorCrop(mc, cfg, minX, maxX, minZ, maxZ, fy);
            out.add(new FloorSummary(fy, ck.name(), farm, mat, emp, pct, halfCluster, reachable));
        }
        cachedFloors = out;
        return out;
    }

    // CHANGED: Detect true half-harvested contrast (mature rows + freshly replanted/empty rows) so Matang% is strictly respected!
    private boolean hasStrongMatureRowSample(Minecraft mc, int minX, int maxX, int minZ, int maxZ, int floorY) {
        boolean sweepX = (maxX - minX) >= (maxZ - minZ);
        int shMin = sweepX ? minZ : minX;
        int shMax = sweepX ? maxZ : maxX;
        int swMin = sweepX ? minX : minZ;
        int swMax = sweepX ? maxX : maxZ;
        int shStep = Math.max(1, (shMax - shMin + 1) / 10);
        int swStep = Math.max(1, (swMax - swMin + 1) / 12);

        int strongMatureRows = 0;
        int freshlyReplantedRows = 0;
        int totalEmpty = 0;
        for (int r = shMin; r <= shMax; r += shStep) {
            int f = 0, m = 0, y = 0, emp = 0;
            for (int s = swMin; s <= swMax; s += swStep) {
                int bx = sweepX ? s : r;
                int bz = sweepX ? r : s;
                mutA.set(bx, floorY, bz);
                if (!mc.level.hasChunkAt(mutA)) continue;
                if (!FarmCropTools.isFarmlandBase(mc.level.getBlockState(mutA))) continue;
                f++;
                mutB.set(bx, floorY + 1, bz);
                BlockState cst = mc.level.getBlockState(mutB);
                if (FarmCropTools.isCropState(cst)) {
                    if (FarmCropTools.isMatureCropState(cst)) m++;
                    else y++;
                } else if (cst.isAir()) {
                    emp++;
                }
            }
            totalEmpty += emp;
            if (f >= 4) {
                double matRatio = m / (double) f;
                double youngRatio = y / (double) f;
                if (matRatio >= 0.85) strongMatureRows++;
                if (matRatio <= 0.15 && youngRatio >= 0.75) freshlyReplantedRows++;
            }
        }
        return FarmGoalPlanner.isHalfHarvestedFloorDistribution(strongMatureRows, freshlyReplantedRows, totalEmpty);
    }

    public boolean isPassableHorizontal(Minecraft mc, int x, int y, int z) {
        mutA.set(x, y, z);
        if (!mc.level.hasChunkAt(mutA)) return false;
        BlockState st = mc.level.getBlockState(mutA);
        if (st.isAir() || FarmCropTools.isCropState(st) || !st.blocksMotion()) return true;
        Block b = st.getBlock();
        return AutoFarmLogic.isHorizontalDoorOrGate(b instanceof DoorBlock, b instanceof FenceGateBlock, st.is(Blocks.IRON_DOOR));
    }

    public boolean isPassableVertical(Minecraft mc, int x, int y, int z) {
        mutA.set(x, y, z);
        if (!mc.level.hasChunkAt(mutA)) return false;
        BlockState st = mc.level.getBlockState(mutA);
        if (st.isAir() || FarmCropTools.isCropState(st) || !st.blocksMotion()) return true;
        Block b = st.getBlock();
        boolean isDoor = b instanceof DoorBlock;
        boolean isTrap = b instanceof TrapDoorBlock;
        boolean isGate = b instanceof FenceGateBlock;
        boolean isIron = st.is(Blocks.IRON_DOOR) || st.is(Blocks.IRON_TRAPDOOR);
        if (AutoFarmLogic.isOpenableByHand(isDoor, isTrap, isGate, isIron)) {
            if (isTrap) {
                mutB.set(x, y - 1, z);
                BlockState below = mc.level.getBlockState(mutB);
                if (below.is(Blocks.WATER) || !below.getFluidState().isEmpty()) return false;
            }
            return true;
        }
        return false;
    }

    public boolean isWalkableOnFloor(Minecraft mc, int x, int z, int floorY) {
        return isPassableHorizontal(mc, x, floorY + 1, z)
                && isPassableHorizontal(mc, x, floorY + 2, z);
    }

    public boolean isVerticalShaftClear(Minecraft mc, int x, int z, int curFloorY, int tgtFloorY) {
        int fastY = (tgtFloorY < curFloorY) ? curFloorY : (curFloorY + 3);
        if (!isPassableVertical(mc, x, fastY, z)) return false;
        int yLo = Math.min(curFloorY, tgtFloorY) + 1;
        int yHi = Math.max(curFloorY, tgtFloorY) + 2;
        for (int y = yLo; y <= yHi; y++) {
            if (y == fastY) continue;
            if (!isPassableVertical(mc, x, y, z)) return false;
        }
        return true;
    }

    public FloorTransitionPlan findFloorTransitionPath(
            Minecraft mc,
            int minX, int maxX, int minZ, int maxZ,
            int curFloorY, int tgtFloorY
    ) {
        int px = mc.player.getBlockX();
        int pz = mc.player.getBlockZ();

        FloorTransitionPlan fastPerim = findNearestPerimeterGapPlan(mc, minX, maxX, minZ, maxZ, curFloorY, tgtFloorY, px, pz);
        if (fastPerim != null) {
            return fastPerim;
        }

        int gridMinX = minX - BFS_MARGIN;
        int gridMaxX = maxX + BFS_MARGIN;
        int gridMinZ = minZ - BFS_MARGIN;
        int gridMaxZ = maxZ + BFS_MARGIN;
        int gridW = gridMaxX - gridMinX + 1;
        int gridH = gridMaxZ - gridMinZ + 1;
        if (gridW * gridH > 65_536) {
            gridMinX = minX - 3;
            gridMaxX = maxX + 3;
            gridMinZ = minZ - 3;
            gridMaxZ = maxZ + 3;
            gridW = gridMaxX - gridMinX + 1;
            gridH = gridMaxZ - gridMinZ + 1;
        }

        int totalCells = gridW * gridH;
        int sx = Math.max(gridMinX, Math.min(gridMaxX, px));
        int sz = Math.max(gridMinZ, Math.min(gridMaxZ, pz));
        int[] dist = new int[totalCells];
        int[] parent = new int[totalCells];
        Arrays.fill(dist, -1);
        Arrays.fill(parent, -1);

        int startIdx = (sx - gridMinX) + (sz - gridMinZ) * gridW;
        ArrayDeque<Integer> q = new ArrayDeque<>();
        dist[startIdx] = 0;
        q.add(startIdx);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};
        int bestIdx = -1;
        double bestScore = Double.POSITIVE_INFINITY;
        List<AutoFarmLogic.FloorWaypoint> bestEntry = null;
        int visited = 0;
        long t0 = System.nanoTime();

        while (!q.isEmpty() && visited < 24_000) {
            if ((visited & 255) == 0 && (System.nanoTime() - t0) > BFS_BUDGET_NS) break;
            int idx = q.poll();
            int curD = dist[idx];
            if (bestIdx >= 0 && curD > bestScore + 5.0) break;
            visited++;
            int cx = gridMinX + (idx % gridW);
            int cz = gridMinZ + (idx / gridW);

            if (isVerticalShaftClear(mc, cx, cz, curFloorY, tgtFloorY)) {
                boolean inside = (cx >= minX && cx <= maxX && cz >= minZ && cz <= maxZ);
                int clearN = 0;
                for (int k = 0; k < 4; k++) {
                    if (isVerticalShaftClear(mc, cx + dx4[k], cz + dz4[k], curFloorY, tgtFloorY)) clearN++;
                }
                double sc = AutoFarmLogic.scoreShaftCandidate(curD, clearN, inside);
                if (sc < bestScore) {
                    List<AutoFarmLogic.FloorWaypoint> entry = inside
                            ? new ArrayList<>()
                            : findEntryPathIntoFarm(mc, cx, cz, tgtFloorY, minX, maxX, minZ, maxZ,
                            gridMinX, gridMaxX, gridMinZ, gridMaxZ);
                    if (entry != null) {
                        bestScore = sc;
                        bestIdx = idx;
                        bestEntry = entry;
                    }
                }
            }

            for (int k = 0; k < 4; k++) {
                int nx = cx + dx4[k];
                int nz = cz + dz4[k];
                if (nx < gridMinX || nx > gridMaxX || nz < gridMinZ || nz > gridMaxZ) continue;
                int nIdx = (nx - gridMinX) + (nz - gridMinZ) * gridW;
                if (dist[nIdx] != -1) continue;
                if (!isWalkableOnFloor(mc, nx, nz, curFloorY)) continue;
                dist[nIdx] = curD + 1;
                parent[nIdx] = idx;
                q.add(nIdx);
            }
        }

        if (bestIdx < 0 || bestEntry == null) {
            unreachableShaftBackoffUntil.put(tgtFloorY, System.currentTimeMillis() + 8000L);
            return null;
        }
        List<AutoFarmLogic.FloorWaypoint> rawTo = new ArrayList<>();
        int trace = bestIdx;
        while (trace >= 0) {
            rawTo.add(new AutoFarmLogic.FloorWaypoint(gridMinX + (trace % gridW), gridMinZ + (trace / gridW)));
            trace = parent[trace];
        }
        Collections.reverse(rawTo);
        List<AutoFarmLogic.FloorWaypoint> toShaft = simplifyKeepingDoors(mc, rawTo, curFloorY);
        if (toShaft.size() > 1) toShaft.remove(0);

        int shaftX = gridMinX + (bestIdx % gridW);
        int shaftZ = gridMinZ + (bestIdx / gridW);
        return new FloorTransitionPlan(shaftX, shaftZ, toShaft, bestEntry);
    }

    private FloorTransitionPlan findNearestPerimeterGapPlan(
            Minecraft mc,
            int minX, int maxX, int minZ, int maxZ,
            int curFloorY, int tgtFloorY,
            int px, int pz
    ) {
        int clampedX = Math.max(minX, Math.min(maxX, px));
        int clampedZ = Math.max(minZ, Math.min(maxZ, pz));
        int[][] primary = {
                {minX - 1, clampedZ, minX, clampedZ},
                {maxX + 1, clampedZ, maxX, clampedZ},
                {clampedX, minZ - 1, clampedX, minZ},
                {clampedX, maxZ + 1, clampedX, maxZ}
        };

        int bestSx = Integer.MIN_VALUE, bestSz = 0, bestInX = 0, bestInZ = 0;
        double bestDist = Double.POSITIVE_INFINITY;

        for (int[] c : primary) {
            double d = Math.hypot(c[0] - px, c[1] - pz);
            if (d < bestDist && isValidPerimeterGap(mc, c[0], c[1], c[2], c[3], curFloorY, tgtFloorY)) {
                bestDist = d;
                bestSx = c[0];
                bestSz = c[1];
                bestInX = c[2];
                bestInZ = c[3];
            }
        }
        // CHANGED: Scan step=1 across perimeter offsets 1, 2, and inside edge 0 so 1-block gaps at odd coords are NEVER missed!
        if (bestSx == Integer.MIN_VALUE) {
            int[] offsets = {1, 2, 0};
            for (int off : offsets) {
                for (int x = minX; x <= maxX; x++) {
                    int[][] pair = {
                            {x, minZ - off, x, minZ},
                            {x, maxZ + off, x, maxZ}
                    };
                    for (int[] c : pair) {
                        double d = Math.hypot(c[0] - px, c[1] - pz);
                        if (d < bestDist && isValidPerimeterGapWithOffset(mc, c[0], c[1], c[2], c[3], off, curFloorY, tgtFloorY)) {
                            bestDist = d;
                            bestSx = c[0];
                            bestSz = c[1];
                            bestInX = c[2];
                            bestInZ = c[3];
                        }
                    }
                }
                for (int z = minZ; z <= maxZ; z++) {
                    int[][] pair = {
                            {minX - off, z, minX, z},
                            {maxX + off, z, maxX, z}
                    };
                    for (int[] c : pair) {
                        double d = Math.hypot(c[0] - px, c[1] - pz);
                        if (d < bestDist && isValidPerimeterGapWithOffset(mc, c[0], c[1], c[2], c[3], off, curFloorY, tgtFloorY)) {
                            bestDist = d;
                            bestSx = c[0];
                            bestSz = c[1];
                            bestInX = c[2];
                            bestInZ = c[3];
                        }
                    }
                }
                if (bestSx != Integer.MIN_VALUE) {
                    break;
                }
            }
        }
        if (bestSx == Integer.MIN_VALUE) {
            return null;
        }
        if (!isStraightLineWalkable(mc, px, pz, bestInX, bestInZ, curFloorY)) {
            return null;
        }
        List<AutoFarmLogic.FloorWaypoint> toShaft = new ArrayList<>();
        if (px != bestInX || pz != bestInZ) {
            toShaft.add(new AutoFarmLogic.FloorWaypoint(bestInX, bestInZ));
        }
        if (bestSx != bestInX || bestSz != bestInZ) {
            toShaft.add(new AutoFarmLogic.FloorWaypoint(bestSx, bestSz));
        }

        List<AutoFarmLogic.FloorWaypoint> enterFarm = new ArrayList<>();
        if (bestSx != bestInX || bestSz != bestInZ) {
            enterFarm.add(new AutoFarmLogic.FloorWaypoint(bestInX, bestInZ));
        }
        return new FloorTransitionPlan(bestSx, bestSz, toShaft, enterFarm);
    }

    private boolean isValidPerimeterGap(
            Minecraft mc,
            int sx, int sz, int inX, int inZ,
            int curFloorY, int tgtFloorY
    ) {
        return isWalkableOnFloor(mc, inX, inZ, curFloorY)
                && isWalkableOnFloor(mc, inX, inZ, tgtFloorY)
                && isVerticalShaftClear(mc, sx, sz, curFloorY, tgtFloorY);
    }

    private boolean isValidPerimeterGapWithOffset(
            Minecraft mc,
            int sx, int sz, int inX, int inZ,
            int offset,
            int curFloorY, int tgtFloorY
    ) {
        if (!isValidPerimeterGap(mc, sx, sz, inX, inZ, curFloorY, tgtFloorY)) {
            return false;
        }
        if (offset == 2) {
            int midX = (sx + inX) / 2;
            int midZ = (sz + inZ) / 2;
            return isWalkableOnFloor(mc, midX, midZ, curFloorY)
                    && isWalkableOnFloor(mc, midX, midZ, tgtFloorY);
        }
        return true;
    }

    private boolean isStraightLineWalkable(Minecraft mc, int x0, int z0, int x1, int z1, int floorY) {
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0));
        if (steps <= 0) return true;
        for (int i = 1; i <= steps; i++) {
            int cx = (int) Math.round(x0 + (x1 - x0) * (i / (double) steps));
            int cz = (int) Math.round(z0 + (z1 - z0) * (i / (double) steps));
            if (!isWalkableOnFloor(mc, cx, cz, floorY)) return false;
        }
        return true;
    }

    public List<AutoFarmLogic.FloorWaypoint> findEntryPathIntoFarm(
            Minecraft mc,
            int sx, int sz,
            int floorY,
            int minX, int maxX, int minZ, int maxZ,
            int gridMinX, int gridMaxX, int gridMinZ, int gridMaxZ
    ) {
        if (sx >= minX && sx <= maxX && sz >= minZ && sz <= maxZ) {
            return new ArrayList<>();
        }
        int gridW = gridMaxX - gridMinX + 1;
        int startIdx = (sx - gridMinX) + (sz - gridMinZ) * gridW;
        Map<Integer, Integer> parent = new HashMap<>();
        ArrayDeque<Integer> q = new ArrayDeque<>();
        parent.put(startIdx, -1);
        q.add(startIdx);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};
        int goalIdx = -1;
        int expanded = 0;

        while (!q.isEmpty() && expanded < 3000) {
            int idx = q.poll();
            expanded++;
            int cx = gridMinX + (idx % gridW);
            int cz = gridMinZ + (idx / gridW);
            if (cx >= minX && cx <= maxX && cz >= minZ && cz <= maxZ) {
                goalIdx = idx;
                break;
            }
            for (int k = 0; k < 4; k++) {
                int nx = cx + dx4[k];
                int nz = cz + dz4[k];
                if (nx < gridMinX || nx > gridMaxX || nz < gridMinZ || nz > gridMaxZ) continue;
                int nIdx = (nx - gridMinX) + (nz - gridMinZ) * gridW;
                if (parent.containsKey(nIdx)) continue;
                if (!isWalkableOnFloor(mc, nx, nz, floorY)) continue;
                parent.put(nIdx, idx);
                q.add(nIdx);
            }
        }
        if (goalIdx < 0) return null;

        List<AutoFarmLogic.FloorWaypoint> raw = new ArrayList<>();
        int trace = goalIdx;
        while (trace >= 0) {
            raw.add(new AutoFarmLogic.FloorWaypoint(gridMinX + (trace % gridW), gridMinZ + (trace / gridW)));
            trace = parent.getOrDefault(trace, -1);
        }
        Collections.reverse(raw);
        List<AutoFarmLogic.FloorWaypoint> simp = simplifyKeepingDoors(mc, raw, floorY);
        if (simp.size() > 1) simp.remove(0);
        return simp;
    }

    private List<AutoFarmLogic.FloorWaypoint> simplifyKeepingDoors(
            Minecraft mc,
            List<AutoFarmLogic.FloorWaypoint> raw,
            int floorY
    ) {
        Set<Integer> keep = new HashSet<>();
        for (int i = 0; i < raw.size(); i++) {
            AutoFarmLogic.FloorWaypoint w = raw.get(i);
            mutA.set(w.x(), floorY + 1, w.z());
            if (mc.level.hasChunkAt(mutA)) {
                Block b = mc.level.getBlockState(mutA).getBlock();
                if (b instanceof DoorBlock || b instanceof FenceGateBlock) {
                    if (i > 0) keep.add(i - 1);
                    keep.add(i);
                    if (i + 1 < raw.size()) keep.add(i + 1);
                }
            }
        }
        return AutoFarmLogic.simplifyWaypointsPreservingIndices(raw, keep);
    }
}
