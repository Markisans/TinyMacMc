package com.tinymacgz.farm;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import com.tinymacgz.preset.AutoFarmLogic;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.Map;

/**
 * Low-level movement, hover altitude, camera smoothing, double-door passage, and safe click injector.
 */
public final class FarmMotionController {
    private boolean keysControlled = false;
    private volatile boolean injectingClick = false;

    private boolean wasJumpDown = false;
    private long lastJumpReleaseMs = 0L;

    private long lastDoorClickMs = 0L;
    private int doorAimOffsetIdx = 0;
    private int doorAimX = Integer.MIN_VALUE;
    private int doorAimY = 0;
    private int doorAimZ = 0;
    private int doorClickAttempts = 0;
    private final Map<Long, Long> doorSkipUntilMs = new HashMap<>();

    private long lastHarvestClickMs = 0L;
    private BlockPos lastHarvestPos = null;
    private long lastPlantClickMs = 0L;
    private int totalClicksCounter = 0;

    private final BlockPos.MutableBlockPos mutPos = new BlockPos.MutableBlockPos();

    public boolean isInjectingClick() {
        return injectingClick;
    }

    public int getTotalClicksCounter() {
        return totalClicksCounter;
    }

    public void resetTransientState(Minecraft mc) {
        this.wasJumpDown = (mc != null && mc.options != null && mc.options.keyJump.isDown());
        this.lastJumpReleaseMs = 0L;
        this.doorAimX = Integer.MIN_VALUE;
        this.doorAimOffsetIdx = 0;
        this.doorClickAttempts = 0;
        this.doorSkipUntilMs.clear();
        this.lastHarvestPos = null;
    }

    public void releaseKeys(Minecraft mc, boolean force, boolean preserveUseKey) {
        if (!force && !keysControlled) return;
        keysControlled = false;
        if (mc != null && mc.options != null) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(false);
            setJumpKeySafe(mc, false, System.currentTimeMillis());
            mc.options.keyAttack.setDown(false);
            if (!preserveUseKey) {
                mc.options.keyUse.setDown(false);
            }
            if (mc.player != null) {
                mc.player.setSprinting(false);
            }
        }
    }

    public boolean setJumpKeySafe(Minecraft mc, boolean wantDown, long now) {
        if (wantDown) {
            if (!wasJumpDown && (now - lastJumpReleaseMs) < 550L) {
                mc.options.keyJump.setDown(false);
                return false;
            }
            mc.options.keyJump.setDown(true);
            wasJumpDown = true;
            return true;
        } else {
            if (wasJumpDown) {
                lastJumpReleaseMs = now;
                wasJumpDown = false;
            }
            mc.options.keyJump.setDown(false);
            return false;
        }
    }

    public void applyFlyAltitudeControl(
            Minecraft mc,
            double lockedFloorY,
            double lockedFlyY,
            double lockedMaxFlyY,
            boolean needSneakForPlant,
            boolean lowPickupGuard,
            long now
    ) {
        boolean isFlying = mc.player.getAbilities().flying;
        if (needSneakForPlant || isFlying) {
            keysControlled = true;
        }
        if (!isFlying) {
            mc.options.keyShift.setDown(needSneakForPlant);
            setJumpKeySafe(mc, false, now);
            return;
        }

        double curY = mc.player.getY();
        double velY = mc.player.getDeltaMovement().y;
        double predY = curY + velY * 1.5;

        double safeMinHover = lockedFloorY + 0.36;
        double targetY = lowPickupGuard
                ? Math.max(safeMinHover, Math.min(lockedMaxFlyY, lockedFloorY + 0.42))
                : Math.max(lockedFloorY + 0.40, lockedFlyY);

        if (needSneakForPlant) {
            if (curY < lockedFloorY + 0.28) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
                return;
            }
            double maxUpTol = lowPickupGuard ? 0.32 : 0.38;
            if ((predY > targetY + maxUpTol || curY > lockedMaxFlyY + 0.10) && curY > lockedFloorY + 0.50) {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(true);
                return;
            }
            boolean jumpActive = setJumpKeySafe(mc, true, now);
            mc.options.keyShift.setDown(jumpActive);
        } else {
            double tol = 0.18;
            double minDescendY = lockedFloorY + 0.44;
            if (predY < targetY - tol || curY < safeMinHover) {
                mc.options.keyShift.setDown(false);
                setJumpKeySafe(mc, true, now);
            } else if (predY > targetY + tol && curY > minDescendY) {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(true);
            } else {
                setJumpKeySafe(mc, false, now);
                mc.options.keyShift.setDown(false);
            }
        }
    }

    public void smoothLook(Minecraft mc, float targetYaw, float targetPitch, float alpha) {
        float curYaw = mc.player.getYRot();
        float curPitch = mc.player.getXRot();
        float dYaw = wrapDegrees180(targetYaw - curYaw);
        float dPitch = targetPitch - curPitch;
        mc.player.setYRot(curYaw + dYaw * alpha);
        mc.player.setXRot(Math.max(-88.0F, Math.min(88.0F, curPitch + dPitch * alpha)));
    }

    public void driveHorizontal4Way(
            Minecraft mc,
            ModConfig cfg,
            double tx, double tz,
            double brakeTicks,
            boolean allowSprint,
            float cameraYaw,
            float cameraPitch
    ) {
        double dx = tx - mc.player.getX();
        double dz = tz - mc.player.getZ();
        smoothLook(mc, cameraYaw, cameraPitch, 0.72F);

        double yawRad = Math.toRadians(mc.player.getYRot());
        double fwdX = -Math.sin(yawRad);
        double fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad);
        double rightZ = -Math.sin(yawRad);

        Vec3 vel = mc.player.getDeltaMovement();
        double errFwd = dx * fwdX + dz * fwdZ;
        double errRight = dx * rightX + dz * rightZ;
        double predFwd = errFwd - (vel.x * fwdX + vel.z * fwdZ) * brakeTicks;
        double predRight = errRight - (vel.x * rightX + vel.z * rightZ) * brakeTicks;

        boolean pressUp = predFwd > 0.08;
        boolean sprint = pressUp && allowSprint && !"WALK".equals(cfg.presetAutoFarmMoveMode) && Math.abs(errRight) < 0.85;

        mc.options.keyUp.setDown(pressUp);
        mc.options.keyDown.setDown(predFwd < -0.10);
        mc.options.keyRight.setDown(predRight > 0.08);
        mc.options.keyLeft.setDown(predRight < -0.08);
        mc.options.keySprint.setDown(sprint);
        mc.player.setSprinting(sprint);
        keysControlled = true;
    }

    public double[] resolveDoorSafeTargetXZ(Minecraft mc, int wx, int wz, int floorY) {
        int dy = floorY + 1;
        if (!isDoorAt(mc, wx, dy, wz)) {
            return new double[]{wx + 0.5, wz + 0.5};
        }
        boolean posX = isDoorAt(mc, wx + 1, dy, wz);
        boolean negX = isDoorAt(mc, wx - 1, dy, wz);
        boolean posZ = isDoorAt(mc, wx, dy, wz + 1);
        boolean negZ = isDoorAt(mc, wx, dy, wz - 1);
        return AutoFarmLogic.computeDoorwayPassPoint(wx, wz, posX, negX, posZ, negZ);
    }

    private boolean isDoorAt(Minecraft mc, int x, int y, int z) {
        mutPos.set(x, y, z);
        if (!mc.level.hasChunkAt(mutPos)) return false;
        return mc.level.getBlockState(mutPos).getBlock() instanceof DoorBlock;
    }

    public boolean isDoorOrGateTile(Minecraft mc, int x, int z, int floorY) {
        for (int dy = 1; dy <= 2; dy++) {
            mutPos.set(x, floorY + dy, z);
            if (!mc.level.hasChunkAt(mutPos)) continue;
            Block b = mc.level.getBlockState(mutPos).getBlock();
            if (b instanceof DoorBlock || b instanceof FenceGateBlock) return true;
        }
        return false;
    }

    private boolean isClosedHorizontalDoorOrGate(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        if (!AutoFarmLogic.isHorizontalDoorOrGate(b instanceof DoorBlock, b instanceof FenceGateBlock, st.is(Blocks.IRON_DOOR))) {
            return false;
        }
        if (b instanceof DoorBlock) {
            return st.hasProperty(DoorBlock.OPEN) && !st.getValue(DoorBlock.OPEN);
        }
        return st.hasProperty(FenceGateBlock.OPEN) && !st.getValue(FenceGateBlock.OPEN);
    }

    private boolean isClosedHandOpenableAny(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        boolean isIron = st.is(Blocks.IRON_DOOR) || st.is(Blocks.IRON_TRAPDOOR);
        if (!AutoFarmLogic.isOpenableByHand(b instanceof DoorBlock, b instanceof TrapDoorBlock, b instanceof FenceGateBlock, isIron)) {
            return false;
        }
        if (b instanceof DoorBlock) return st.hasProperty(DoorBlock.OPEN) && !st.getValue(DoorBlock.OPEN);
        if (b instanceof TrapDoorBlock) return st.hasProperty(TrapDoorBlock.OPEN) && !st.getValue(TrapDoorBlock.OPEN);
        return st.hasProperty(FenceGateBlock.OPEN) && !st.getValue(FenceGateBlock.OPEN);
    }

    public boolean tryAutoOpenDoorHorizontal(Minecraft mc, double destX, double destZ, long now) {
        double px = mc.player.getX(), pz = mc.player.getZ();
        double dx = destX - px, dz = destZ - pz;
        double len = Math.hypot(dx, dz);
        double ux = (len >= 0.05) ? (dx / len) : 0.0;
        double uz = (len >= 0.05) ? (dz / len) : 0.0;
        int pbx = mc.player.getBlockX(), pbz = mc.player.getBlockZ();
        int baseY = (int) Math.floor(mc.player.getY());

        int bestX = Integer.MIN_VALUE, bestY = 0, bestZ = 0;
        double bestDSq = 2.8 * 2.8;
        for (int ox = -2; ox <= 2; ox++) {
            for (int oz = -2; oz <= 2; oz++) {
                int bx = pbx + ox, bz = pbz + oz;
                double rx = (bx + 0.5) - px, rz = (bz + 0.5) - pz;
                double dSq = rx * rx + rz * rz;
                if (dSq > bestDSq) continue;
                if (dSq > 1.3 * 1.3 && (rx * ux + rz * uz) < 0.15) continue;
                for (int dy = 0; dy <= 1; dy++) {
                    long key = BlockPos.asLong(bx, baseY + dy, bz);
                    Long skip = doorSkipUntilMs.get(key);
                    if (skip != null && now < skip) continue;
                    mutPos.set(bx, baseY + dy, bz);
                    if (!mc.level.hasChunkAt(mutPos)) continue;
                    if (isClosedHorizontalDoorOrGate(mc.level.getBlockState(mutPos))) {
                        bestDSq = dSq;
                        bestX = bx;
                        bestY = baseY + dy;
                        bestZ = bz;
                        break;
                    }
                }
            }
        }
        if (bestX != Integer.MIN_VALUE) {
            interactOpenDoorAt(mc, bestX, bestY, bestZ, now);
            return true;
        }
        return false;
    }

    public boolean tryAutoOpenDoorVertical(Minecraft mc, int shaftX, int shaftZ, boolean goingUp, long now) {
        int baseY = (int) Math.floor(mc.player.getY());
        int start = goingUp ? 1 : 0;
        int end = goingUp ? 3 : -3;
        int step = goingUp ? 1 : -1;
        for (int dy = start; goingUp ? (dy <= end) : (dy >= end); dy += step) {
            long key = BlockPos.asLong(shaftX, baseY + dy, shaftZ);
            Long skip = doorSkipUntilMs.get(key);
            if (skip != null && now < skip) continue;
            mutPos.set(shaftX, baseY + dy, shaftZ);
            if (!mc.level.hasChunkAt(mutPos)) continue;
            if (isClosedHandOpenableAny(mc.level.getBlockState(mutPos))) {
                interactOpenDoorAt(mc, shaftX, baseY + dy, shaftZ, now);
                return true;
            }
        }
        return false;
    }

    private void interactOpenDoorAt(Minecraft mc, int bx, int by, int bz, long now) {
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyAttack.setDown(false);
        mc.player.setSprinting(false);
        keysControlled = true;

        if (bx != doorAimX || by != doorAimY || bz != doorAimZ) {
            doorAimX = bx;
            doorAimY = by;
            doorAimZ = bz;
            doorAimOffsetIdx = 0;
            doorClickAttempts = 0;
        }
        if (doorClickAttempts >= 5) {
            doorSkipUntilMs.put(BlockPos.asLong(bx, by, bz), now + 10_000L);
            doorClickAttempts = 0;
            doorAimX = Integer.MIN_VALUE;
            return;
        }

        boolean onDoor = false;
        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            if (hp.getX() == bx && hp.getZ() == bz && Math.abs(hp.getY() - by) <= 1
                    && isClosedHandOpenableAny(mc.level.getBlockState(hp))) {
                onDoor = true;
            }
        }
        if (onDoor && !mc.player.isShiftKeyDown()) {
            if ((now - lastDoorClickMs) >= 320L) {
                if (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed()) {
                    mc.options.keyUse.setDown(false);
                    pulseRealMouseClick(mc, GLFW.GLFW_MOUSE_BUTTON_RIGHT, 0);
                } else {
                    mc.options.keyUse.setDown(true);
                }
                lastDoorClickMs = now;
                doorClickAttempts++;
            } else {
                mc.options.keyUse.setDown(false);
            }
            return;
        }

        mc.options.keyUse.setDown(false);
        double[] off = AutoFarmLogic.DOOR_AIM_OFFSETS[doorAimOffsetIdx % AutoFarmLogic.DOOR_AIM_OFFSETS.length];
        doorAimOffsetIdx++;
        double dx = (bx + off[0]) - mc.player.getX();
        double dy = (by + off[1]) - mc.player.getEyeY();
        double dz = (bz + off[2]) - mc.player.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.max(-88.0, Math.min(88.0, Math.toDegrees(-Math.atan2(dy, Math.max(0.02, Math.hypot(dx, dz))))));
        mc.player.setYRot(yaw);
        mc.player.setXRot(pitch);
    }

    public boolean tryFireHarvestClick(
            Minecraft mc,
            ModConfig cfg,
            FarmFloorAtlas atlas,
            int effHStep,
            int floorBlockY,
            boolean sweepAlongX,
            int sweepDir,
            int rowLowBlk,
            int rowHighBlk,
            double activeShift,
            long intervalMs,
            long now
    ) {
        mc.options.keyUse.setDown(false);
        BlockPos cropPos = null;
        Direction face = Direction.UP;
        boolean usedRowAssist = false;

        if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
            BlockPos hp = bhr.getBlockPos();
            BlockState st = mc.level.getBlockState(hp);
            // CHANGED: Live mature crop block in world is ALWAYS harvestable (self-heals obstacle cache!)
            if (FarmCropTools.isMatureCropState(st) && !FarmCropTools.isWaterCoverState(st)) {
                atlas.markCellFarmland(hp.getX(), hp.getZ());
                cropPos = hp;
                face = bhr.getDirection();
            } else if (FarmCropTools.isFarmlandBase(st)) {
                BlockPos above = hp.above();
                if (FarmCropTools.isMatureCropState(mc.level.getBlockState(above))) {
                    cropPos = above;
                    face = Direction.UP;
                }
            }
        }
        if (cropPos == null && effHStep <= 1) {
            cropPos = findRowAssistMatureCrop(mc, atlas, floorBlockY, sweepAlongX, sweepDir, rowLowBlk, rowHighBlk, activeShift, now);
            usedRowAssist = (cropPos != null);
        }
        if (cropPos == null) {
            mc.options.keyAttack.setDown(false);
            return false;
        }

        boolean newBlock = !cropPos.equals(lastHarvestPos);
        long elapsed = now - lastHarvestClickMs;
        long sameRetry = (effHStep <= 1) ? 105L : (intervalMs + 65L);
        boolean ready = (newBlock && elapsed >= intervalMs) || elapsed >= sameRetry;
        if (!ready) {
            mc.options.keyAttack.setDown(false);
            return false;
        }

        boolean grabbed = (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed());
        if (effHStep <= 1 && mc.gameMode != null) {
            mc.options.keyAttack.setDown(false);
            mc.gameMode.startDestroyBlock(cropPos, face);
            mc.player.swing(InteractionHand.MAIN_HAND);
        } else if (grabbed && !usedRowAssist) {
            mc.options.keyAttack.setDown(false);
            pulseRealMouseClick(mc, GLFW.GLFW_MOUSE_BUTTON_LEFT, 0);
        } else if (mc.gameMode != null) {
            mc.options.keyAttack.setDown(false);
            mc.gameMode.startDestroyBlock(cropPos, face);
            mc.player.swing(InteractionHand.MAIN_HAND);
        } else {
            mc.options.keyAttack.setDown(true);
        }
        lastHarvestClickMs = now;
        lastHarvestPos = cropPos;
        totalClicksCounter++;
        return true;
    }

    // CHANGED: Trailing-to-front (-1..+4) scan with 105ms lastHarvestPos ack skip so high-speed 1x1 Sprint-Fly catches 100% of crops including both walls!
    private BlockPos findRowAssistMatureCrop(
            Minecraft mc,
            FarmFloorAtlas atlas,
            int floorBlockY,
            boolean sweepAlongX,
            int sweepDir,
            int rowLowBlk,
            int rowHighBlk,
            double activeShift,
            long now
    ) {
        int cropY = floorBlockY + 1;
        double px = mc.player.getX(), py = mc.player.getEyeY(), pz = mc.player.getZ();
        int rowBlk = Math.max(rowLowBlk, Math.min(rowHighBlk, (int) Math.floor(activeShift)));
        int pSw = (int) Math.floor(sweepAlongX ? px : pz);
        double maxReachSq = 4.05 * 4.05;

        for (int d = -1; d <= 4; d++) {
            int s = pSw + d * sweepDir;
            int bx = sweepAlongX ? s : rowBlk;
            int bz = sweepAlongX ? rowBlk : s;
            mutPos.set(bx, cropY, bz);
            if (!mc.level.hasChunkAt(mutPos)) continue;
            BlockState ast = mc.level.getBlockState(mutPos);
            if (!FarmCropTools.isMatureCropState(ast) || FarmCropTools.isWaterCoverState(ast)) continue;
            if (lastHarvestPos != null
                    && lastHarvestPos.getX() == bx
                    && lastHarvestPos.getY() == cropY
                    && lastHarvestPos.getZ() == bz
                    && (now - lastHarvestClickMs) < 105L) {
                continue;
            }
            double dx = (bx + 0.5) - px;
            double dy = (cropY + 0.25) - py;
            double dz = (bz + 0.5) - pz;
            if ((dx * dx + dy * dy + dz * dz) <= maxReachSq) {
                atlas.markCellFarmland(bx, bz);
                return mutPos.immutable();
            }
        }
        return null;
    }

    public boolean tryFirePlantClick(Minecraft mc, ModConfig cfg, int plantStep, long intervalMs, long now) {
        mc.options.keyAttack.setDown(false);
        boolean shiftReady = mc.options.keyShift.isDown() && mc.player.isShiftKeyDown();
        if (!shiftReady || !isCrosshairSafeForPlanting(mc, Math.max(0, plantStep / 2))) {
            mc.options.keyUse.setDown(false);
            return false;
        }
        if ((now - lastPlantClickMs) < intervalMs) {
            mc.options.keyUse.setDown(false);
            return false;
        }
        boolean grabbed = (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed());
        if (grabbed) {
            mc.options.keyUse.setDown(false);
            pulseRealMouseClick(mc, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_MOD_SHIFT);
        } else {
            mc.options.keyUse.setDown(true);
        }
        lastPlantClickMs = now;
        totalClicksCounter++;
        return true;
    }

    private boolean isCrosshairSafeForPlanting(Minecraft mc, int plantRadius) {
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            return false;
        }
        BlockPos hp = bhr.getBlockPos();
        BlockState st = mc.level.getBlockState(hp);
        if (FarmCropTools.isWaterCoverState(st)) return false;
        if (FarmCropTools.isFarmlandBase(st)) {
            if (mc.level.getBlockState(hp.above()).isAir()) return true;
            return hasEmptyFarmlandNear(mc, hp, plantRadius);
        }
        if (FarmCropTools.isCropState(st)) {
            BlockPos below = hp.below();
            if (FarmCropTools.isFarmlandBase(mc.level.getBlockState(below))) {
                return hasEmptyFarmlandNear(mc, below, plantRadius);
            }
        }
        return false;
    }

    private boolean hasEmptyFarmlandNear(Minecraft mc, BlockPos center, int radius) {
        int r = Math.min(2, Math.max(0, radius));
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                mutPos.set(center.getX() + dx, center.getY(), center.getZ() + dz);
                if (!mc.level.hasChunkAt(mutPos)) continue;
                if (FarmCropTools.isFarmlandBase(mc.level.getBlockState(mutPos))) {
                    mutPos.setY(center.getY() + 1);
                    if (mc.level.getBlockState(mutPos).isAir()) return true;
                }
            }
        }
        return false;
    }

    public void pulseRealMouseClick(Minecraft mc, int glfwButton, int modifiers) {
        if (mc == null || mc.getWindow() == null || mc.mouseHandler == null || !mc.mouseHandler.isMouseGrabbed()) {
            return;
        }
        long handle = mc.getWindow().handle();
        MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
        injectingClick = true;
        try {
            invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(glfwButton, modifiers), GLFW.GLFW_PRESS);
            invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(glfwButton, modifiers), GLFW.GLFW_RELEASE);
        } finally {
            injectingClick = false;
        }
    }

    // CHANGED: Direct rail-locked movement helper for high-speed Corridor Sprint-Fly Vacuum (zero camera wobble!)
    public void applyRawMovementKeys(Minecraft mc, boolean up, boolean down, boolean left, boolean right, boolean sprint) {
        mc.options.keyUp.setDown(up);
        mc.options.keyDown.setDown(down);
        mc.options.keyLeft.setDown(left);
        mc.options.keyRight.setDown(right);
        mc.options.keySprint.setDown(sprint);
        if (mc.player != null) {
            mc.player.setSprinting(sprint);
        }
        keysControlled = true;
    }

    public static float getSweepYaw(boolean sweepAlongX, int sweepDir) {
        if (sweepAlongX) {
            return (sweepDir >= 0) ? -90.0F : 90.0F;
        }
        return (sweepDir >= 0) ? 0.0F : 180.0F;
    }

    public static float wrapDegrees180(float deg) {
        float res = deg % 360.0F;
        if (res >= 180.0F) res -= 360.0F;
        if (res < -180.0F) res += 360.0F;
        return res;
    }
}
