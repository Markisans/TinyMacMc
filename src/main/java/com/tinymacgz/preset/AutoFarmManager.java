package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.farm.FarmAgentEngine;
import com.tinymacgz.farm.FarmCropTools;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Locale;

/**
 * CHANGED: v2.0.0 Modular Facade delegating autonomous 24/7 farming to com.tinymacgz.farm.FarmAgentEngine
 * (Priority Rule-Based Planner + 3D FloorAtlas + Self-Healing Watchdog) while preserving Setup Gold, Motion Calibration,
 * CE Radius Test, and all existing cross-module APIs.
 */
public class AutoFarmManager {
    private static final AutoFarmManager INSTANCE = new AutoFarmManager();

    public enum CropKind {
        CARROT("Carrot", Items.CARROT, Items.CARROT, "carrot", "carrot", false),
        POTATO("Potato", Items.POTATO, Items.POTATO, "potato", "potato", false),
        WHEAT("Wheat", Items.WHEAT, Items.WHEAT_SEEDS, "wheat", "wheat_seeds", true),
        BEETROOT("Beetroot", Items.BEETROOT, Items.BEETROOT_SEEDS, "beetroot", "beetroot_seeds", true),
        NETHER_WART("Nether Wart", Items.NETHER_WART, Items.NETHER_WART, "nether_wart", "nether_wart", false);

        public final String displayName;
        public final Item cropItem;
        public final Item seedItem;
        public final String cropSellName;
        public final String seedSellName;
        public final boolean separateSeed;

        CropKind(String displayName, Item cropItem, Item seedItem, String cropSellName, String seedSellName, boolean separateSeed) {
            this.displayName = displayName;
            this.cropItem = cropItem;
            this.seedItem = seedItem;
            this.cropSellName = cropSellName;
            this.seedSellName = seedSellName;
            this.separateSeed = separateSeed;
        }
    }

    private enum ToolMode {
        NONE,
        CALIBRATING_MOTION,
        TESTING_RADIUS
    }

    private enum CalibStage {
        NONE, WALK_PREP, WALK_MOVE, WALK_BRAKE, SPRINT_PREP, SPRINT_MOVE, SPRINT_BRAKE, FLY_PREP, FLY_MOVE, FLY_BRAKE
    }

    private enum RadiusStage {
        NONE, HARVEST_CLICK, HARVEST_WAIT, PLANT_CLICK, PLANT_WAIT
    }

    private final FarmAgentEngine engine = new FarmAgentEngine();

    private ToolMode toolMode = ToolMode.NONE;
    private CalibStage calibStage = CalibStage.NONE;
    private RadiusStage radiusStage = RadiusStage.NONE;
    private boolean toolKeysControlled = false;
    private volatile boolean toolInjectingClick = false;

    private float calibYaw = 0.0F;
    private double calibStartX = 0.0;
    private double calibStartZ = 0.0;
    private double calibBrakeStartX = 0.0;
    private double calibBrakeStartZ = 0.0;
    private double calibMeasuredSpeed = 0.0;
    private double calibPeakSpeedBps = 0.0;
    private long calibStageStartMs = 0L;

    private BlockPos radiusCenterPos = BlockPos.ZERO;
    private long radiusWaitUntilMs = 0L;
    private final boolean[][] radiusBeforeCrop = new boolean[11][11];

    private boolean setupSessionSetP1 = false;
    private boolean setupSessionSetP2 = false;
    private long lastSetupClickMs = 0L;
    private long lastWrongItemHintMs = 0L;
    private long lastNoShiftHintMs = 0L;
    private boolean prevAttackDown = false;
    private boolean prevUseDown = false;

    public static AutoFarmManager getInstance() {
        return INSTANCE;
    }

    public AutoFarmStats getStats() {
        return engine.getStats();
    }

    public CropKind getActiveCrop() {
        return engine.getActiveCrop();
    }

    public int getLockedFloorBlockY() {
        return engine.getLockedFloorBlockY();
    }

    public int getCompletedFloorsCount() {
        return engine.getCompletedFloorsCount();
    }

    public void resetSessionStats() {
        engine.getStats().resetSession();
    }

    public void resetLifetimeStats() {
        engine.getStats().resetLifetime();
    }

    public boolean isRunning() {
        return engine.isRunning();
    }

    public boolean isInjectingClick() {
        return engine.isInjectingClick() || toolInjectingClick;
    }

    public boolean isManagingSelling() {
        return ModConfig.get().presetAutoFarmEnabled || engine.isRunning();
    }

    public static boolean isSellCommandItemSafe(String rawCmd) {
        if (rawCmd == null || rawCmd.isBlank()) {
            return true;
        }
        String clean = rawCmd.trim().toLowerCase(Locale.ROOT);
        if (clean.startsWith("/")) {
            clean = clean.substring(1).trim();
        }
        return clean.equals("sellall inventory") || clean.contains("{item}");
    }

    public static int countCurrentUsableSlots(Minecraft mc) {
        if (mc == null || mc.player == null) return 30;
        return FarmCropTools.countUsableCropSlots(mc.player.getInventory(), INSTANCE.getActiveCrop());
    }

    public boolean isCalibrating() {
        return toolMode != ToolMode.NONE;
    }

    public boolean isSetupIngotActive() {
        return ModConfig.get().presetAutoFarmSetupIngot;
    }

    public void onSetupIngotToggled(boolean enabled) {
        this.setupSessionSetP1 = false;
        this.setupSessionSetP2 = false;
        this.prevAttackDown = false;
        this.prevUseDown = false;
        if (enabled) {
            engine.showHudToast("Setup Gold (Ingot/Nugget) ON: Shift+Klik Kiri=P1, Kanan=P2", 0xFFFFCC44, 4500L);
        } else {
            engine.showHudToast("Setup Gold (Ingot/Nugget) dimatikan.", 0xFFAAAAAA, 2500L);
        }
    }

    public String getSetupHudBanner() {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoFarmSetupIngot) {
            return "";
        }
        String p1 = cfg.presetAutoFarmHasP1
                ? "P1(" + cfg.presetAutoFarmP1X + "," + cfg.presetAutoFarmP1Z + ")✓"
                : "P1:✗";
        String p2 = cfg.presetAutoFarmHasP2
                ? "P2(" + cfg.presetAutoFarmP2X + "," + cfg.presetAutoFarmP2Z + ")✓"
                : "P2:✗";
        return "✦ SETUP GOLD (Ingot/Nugget): Shift+Kiri=P1, Kanan=P2 | " + p1 + " " + p2;
    }

    public String getActiveHudToast() {
        return engine.getActiveHudToast();
    }

    public int getActiveHudToastAccent() {
        return engine.getActiveHudToastAccent();
    }

    public String getHudLabel() {
        if (toolMode == ToolMode.CALIBRATING_MOTION) return "Farm:Kalibrasi";
        if (toolMode == ToolMode.TESTING_RADIUS) return "Farm:TesRadius";
        return engine.getHudLabel();
    }

    public boolean isFullMoneyMode(ModConfig cfg) {
        return cfg != null && "FULL_MONEY".equals(cfg.presetAutoFarmCycleMode);
    }

    public String getFullMoneyToolPreview(Minecraft mc) {
        return FarmCropTools.getFullMoneyToolPreview(mc, engine.getActiveCrop());
    }

    public void onServerGameMessage(Component message) {
        engine.onServerGameMessage(message, false);
    }

    public void onServerGameMessage(Component message, boolean overlay) {
        engine.onServerGameMessage(message, overlay);
    }

    public int[] sampleCurrentFloorForGuard(Minecraft mc) {
        return engine.sampleCurrentFloorForGuard(mc);
    }

    public int getTotalStripClicksCounter() {
        return engine.getTotalClicksCounter();
    }

    public boolean isInAfkGuardCleanState() {
        return engine.isInAfkGuardCleanState();
    }

    public boolean enterAfkGuardCleanAndSecure(Minecraft mc, long now) {
        return engine.enterAfkGuardCleanAndSecure(mc, now);
    }

    public void pauseForAfkGuard(Minecraft mc) {
        engine.pauseForAfkGuard(mc);
    }

    public void onContextualTeleportDetected(Minecraft mc, long now) {
        engine.onContextualTeleportDetected(mc, now);
    }

    public void stop(Minecraft mc, String reasonMessage, boolean ringBell) {
        releaseToolKeys(mc, true);
        toolMode = ToolMode.NONE;
        calibStage = CalibStage.NONE;
        radiusStage = RadiusStage.NONE;
        engine.stopByUser(mc, reasonMessage, ringBell);
    }

    public void onDisconnected(Minecraft mc) {
        releaseToolKeys(mc, true);
        toolMode = ToolMode.NONE;
        calibStage = CalibStage.NONE;
        radiusStage = RadiusStage.NONE;
        engine.onDisconnected(mc);
    }

    public void tick(Minecraft mc, boolean pausedByEating) {
        if (mc == null || mc.player == null || mc.level == null) {
            return;
        }
        long now = System.currentTimeMillis();
        tickGoldIngotSetupBackup(mc, now);

        if (toolMode == ToolMode.CALIBRATING_MOTION) {
            if (mc.screen != null || pausedByEating) {
                releaseToolKeys(mc, true);
                return;
            }
            tickMotionCalibration(mc, now);
            return;
        }
        if (toolMode == ToolMode.TESTING_RADIUS) {
            if (mc.screen != null || pausedByEating) {
                releaseToolKeys(mc, true);
                return;
            }
            tickRadiusTest(mc, now);
            return;
        }

        engine.tick(mc, pausedByEating);
    }

    // ==================== GOLD INGOT SETUP (SHIFT + CLICK) ====================

    public boolean handleGoldIngotSetupClick(long window, int button, int modifiers) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoFarmSetupIngot) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.player == null || mc.level == null || mc.screen != null) return false;
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT && button != GLFW.GLFW_MOUSE_BUTTON_RIGHT) return false;

        long now = System.currentTimeMillis();
        if (!isHoldingGoldIngot(mc)) {
            if (isShiftHeldReliable(mc, window, modifiers) && now - lastWrongItemHintMs > 1800L) {
                lastWrongItemHintMs = now;
                ItemStack held = mc.player.getMainHandItem();
                String heldName = held.isEmpty() ? "Tangan Kosong" : held.getHoverName().getString();
                engine.showHudToast("⚠ Pegang GOLD INGOT / NUGGET untuk set P1/P2! (Sekarang: " + heldName + ")", 0xFFFFAA44, 4000L);
            }
            return false;
        }
        if (!isShiftHeldReliable(mc, window, modifiers)) {
            if (now - lastNoShiftHintMs > 1800L) {
                lastNoShiftHintMs = now;
                engine.showHudToast("⚠ Tahan SHIFT saat klik Gold Ingot/Nugget! (Kiri=P1, Kanan=P2)", 0xFFFFAA44, 3000L);
                mc.player.sendOverlayMessage(Component.literal("§e✦ Tahan SHIFT + Klik Kiri (P1) / Kanan (P2) dengan Gold Ingot/Nugget!"));
            }
            return false;
        }
        if (now - lastSetupClickMs < 200L) return true;
        lastSetupClickMs = now;

        BlockPos pos = (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK)
                ? bhr.getBlockPos()
                : mc.player.blockPosition();
        applySetupCornerPoint(mc, button == GLFW.GLFW_MOUSE_BUTTON_LEFT, pos);
        return true;
    }

    private void tickGoldIngotSetupBackup(Minecraft mc, long now) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoFarmSetupIngot || mc.screen != null) {
            prevAttackDown = false;
            prevUseDown = false;
            return;
        }
        boolean atk = mc.options.keyAttack.isDown();
        boolean use = mc.options.keyUse.isDown();
        boolean atkPressed = atk && !prevAttackDown;
        boolean usePressed = use && !prevUseDown;
        prevAttackDown = atk;
        prevUseDown = use;

        if ((!atkPressed && !usePressed) || (now - lastSetupClickMs) < 250L || !isHoldingGoldIngot(mc)) return;
        long handle = (mc.getWindow() != null) ? mc.getWindow().handle() : 0L;
        if (!isShiftHeldReliable(mc, handle, 0)) return;

        lastSetupClickMs = now;
        BlockPos pos = (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK)
                ? bhr.getBlockPos()
                : mc.player.blockPosition();
        applySetupCornerPoint(mc, atkPressed, pos);
    }

    public void setPointAtPlayerPosition(Minecraft mc, boolean isP1) {
        if (mc == null || mc.player == null) return;
        applySetupCornerPoint(mc, isP1, mc.player.blockPosition());
    }

    private boolean isHoldingGoldIngot(Minecraft mc) {
        ItemStack main = mc.player.getMainHandItem();
        ItemStack off = mc.player.getOffhandItem();
        return main.is(Items.GOLD_INGOT) || main.is(Items.GOLD_NUGGET)
                || off.is(Items.GOLD_INGOT) || off.is(Items.GOLD_NUGGET);
    }

    private boolean isShiftHeldReliable(Minecraft mc, long window, int modifiers) {
        if ((modifiers & GLFW.GLFW_MOD_SHIFT) != 0) return true;
        if (mc.options.keyShift.isDown() || mc.player.isShiftKeyDown()) return true;
        long handle = (window != 0L) ? window : (mc.getWindow() != null ? mc.getWindow().handle() : 0L);
        return handle != 0L && (GLFW.glfwGetKey(handle, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS
                || GLFW.glfwGetKey(handle, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS);
    }

    private void applySetupCornerPoint(Minecraft mc, boolean isP1, BlockPos pos) {
        ModConfig cfg = ModConfig.get();
        if (isP1) {
            cfg.presetAutoFarmHasP1 = true;
            cfg.presetAutoFarmP1X = pos.getX();
            cfg.presetAutoFarmP1Z = pos.getZ();
            setupSessionSetP1 = true;
        } else {
            cfg.presetAutoFarmHasP2 = true;
            cfg.presetAutoFarmP2X = pos.getX();
            cfg.presetAutoFarmP2Z = pos.getZ();
            setupSessionSetP2 = true;
        }

        boolean finishedBoth = setupSessionSetP1 && setupSessionSetP2 && cfg.hasAutoFarmArea();
        String savedProf = cfg.hasAutoFarmArea() ? upsertFarmProfileFromCurrentArea(mc, cfg) : "";
        if (finishedBoth && cfg.presetAutoFarmSetupIngot) {
            cfg.presetAutoFarmSetupIngot = false;
            setupSessionSetP1 = false;
            setupSessionSetP2 = false;
        }
        ModConfig.save();

        mc.getSoundManager().play(SimpleSoundInstance.forUI(
                SoundEvents.BELL_BLOCK, finishedBoth ? 1.35F : (isP1 ? 1.00F : 1.18F), 1.4F));

        BlockState clicked = (mc.level != null) ? mc.level.getBlockState(pos) : null;
        boolean onFarm = clicked != null && (clicked.is(Blocks.FARMLAND) || clicked.is(Blocks.SOUL_SAND) || isCropBlock(clicked));
        if (!onFarm && mc.level != null) {
            BlockState below = mc.level.getBlockState(pos.below());
            onFarm = below.is(Blocks.FARMLAND) || below.is(Blocks.SOUL_SAND) || isCropBlock(below);
        }
        String warn = (!onFarm && clicked != null) ? (" [⚠ BUKAN Farmland: " + clicked.getBlock().getName().getString() + "!]") : "";
        String pt = isP1 ? "P1" : "P2";

        if (finishedBoth) {
            int wX = cfg.getAutoFarmWidthX(), lZ = cfg.getAutoFarmLengthZ();
            int sec = estimateSectorCount(cfg, countCurrentUsableSlots(mc));
            String tag = savedProf.isEmpty() ? "" : (" [" + savedProf + "]");
            String toast = "✔ " + pt + tag + " (" + pos.getX() + ", " + pos.getZ() + ") | " + wX + "×" + lZ + " (" + (wX * lZ) + " blk, " + sec + " sek)" + warn;
            engine.notifyFarm(mc, (onFarm ? "§a" : "§e") + toast, onFarm ? 0xFF44FF66 : 0xFFFFAA44, 6000L);
        } else {
            String toast = "✦ " + pt + " diset (X=" + pos.getX() + ", Z=" + pos.getZ() + ")" + warn + (isP1 ? " — Shift+Kanan=P2" : " — Shift+Kiri=P1");
            engine.notifyFarm(mc, (onFarm ? "§a" : "§e") + toast, onFarm ? 0xFF66EEFF : 0xFFFFAA44, 5500L);
        }
    }

    // ==================== MOTION CALIBRATION & CE RADIUS TEST ====================

    public void startMotionCalibration(Minecraft mc) {
        if (mc == null || mc.player == null) return;
        stop(mc, "", false);
        toolMode = ToolMode.CALIBRATING_MOTION;
        calibStage = CalibStage.WALK_PREP;
        float w = ((mc.player.getYRot() % 360.0F) + 360.0F) % 360.0F;
        calibYaw = (Math.round(w / 90.0F) & 3) * 90.0F;
        calibStageStartMs = System.currentTimeMillis();
        engine.notifyFarm(mc, "§b✦ Kalibrasi Gerak dimulai (Jalan -> Lari -> Fly)...", 0xFF66EEFF, 4000L);
    }

    private void tickMotionCalibration(Minecraft mc, long now) {
        ModConfig cfg = ModConfig.get();
        mc.player.setYRot(calibYaw);
        mc.player.setXRot(20.0F);
        switch (calibStage) {
            case WALK_PREP -> {
                releaseToolKeys(mc, true);
                if (mc.player.getAbilities().flying) {
                    calibStage = CalibStage.FLY_PREP;
                    calibStageStartMs = now;
                    return;
                }
                calibStartX = mc.player.getX();
                calibStartZ = mc.player.getZ();
                calibPeakSpeedBps = 0.0;
                calibStageStartMs = now;
                calibStage = CalibStage.WALK_MOVE;
            }
            case WALK_MOVE -> {
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(false);
                mc.player.setSprinting(false);
                toolKeysControlled = true;
                Vec3 v = mc.player.getDeltaMovement();
                calibPeakSpeedBps = Math.max(calibPeakSpeedBps, Math.hypot(v.x, v.z) * 20.0);
                double d = Math.hypot(mc.player.getX() - calibStartX, mc.player.getZ() - calibStartZ);
                long el = now - calibStageStartMs;
                if (d >= 3.5 || el >= 1500L || mc.player.horizontalCollision) {
                    calibMeasuredSpeed = Math.max((el > 100L) ? (d / (el / 1000.0)) : 4.3, calibPeakSpeedBps);
                    releaseToolKeys(mc, true);
                    calibBrakeStartX = mc.player.getX();
                    calibBrakeStartZ = mc.player.getZ();
                    calibStageStartMs = now;
                    calibStage = CalibStage.WALK_BRAKE;
                }
            }
            case WALK_BRAKE -> {
                if (now - calibStageStartMs >= 320L) {
                    double drift = Math.hypot(mc.player.getX() - calibBrakeStartX, mc.player.getZ() - calibBrakeStartZ);
                    cfg.presetAutoFarmWalkSpeed = Math.max(1.5, Math.min(25.0, calibMeasuredSpeed));
                    cfg.presetAutoFarmWalkStopMargin = Math.max(0.08, Math.min(2.5, drift + 0.08));
                    calibStage = CalibStage.SPRINT_PREP;
                    calibStageStartMs = now;
                }
            }
            case SPRINT_PREP -> {
                calibYaw = (calibYaw + 180.0F) % 360.0F;
                calibStartX = mc.player.getX();
                calibStartZ = mc.player.getZ();
                calibPeakSpeedBps = 0.0;
                calibStageStartMs = now;
                calibStage = CalibStage.SPRINT_MOVE;
            }
            case SPRINT_MOVE -> {
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(true);
                mc.player.setSprinting(true);
                toolKeysControlled = true;
                Vec3 v = mc.player.getDeltaMovement();
                calibPeakSpeedBps = Math.max(calibPeakSpeedBps, Math.hypot(v.x, v.z) * 20.0);
                double d = Math.hypot(mc.player.getX() - calibStartX, mc.player.getZ() - calibStartZ);
                long el = now - calibStageStartMs;
                if (d >= 4.8 || el >= 1400L || mc.player.horizontalCollision) {
                    calibMeasuredSpeed = Math.max((el > 100L) ? (d / (el / 1000.0)) : 7.2, calibPeakSpeedBps);
                    releaseToolKeys(mc, true);
                    calibBrakeStartX = mc.player.getX();
                    calibBrakeStartZ = mc.player.getZ();
                    calibStageStartMs = now;
                    calibStage = CalibStage.SPRINT_BRAKE;
                }
            }
            case SPRINT_BRAKE -> {
                if (now - calibStageStartMs >= 360L) {
                    double drift = Math.hypot(mc.player.getX() - calibBrakeStartX, mc.player.getZ() - calibBrakeStartZ);
                    cfg.presetAutoFarmSprintSpeed = Math.max(2.0, Math.min(35.0, calibMeasuredSpeed));
                    cfg.presetAutoFarmSprintStopMargin = Math.max(0.14, Math.min(3.0, drift + 0.12));
                    if (mc.player.getAbilities().flying) {
                        calibStage = CalibStage.FLY_PREP;
                        calibStageStartMs = now;
                    } else {
                        finishCalibration(mc, cfg, false);
                    }
                }
            }
            case FLY_PREP -> {
                calibYaw = (calibYaw + 180.0F) % 360.0F;
                calibStartX = mc.player.getX();
                calibStartZ = mc.player.getZ();
                calibPeakSpeedBps = 0.0;
                calibStageStartMs = now;
                calibStage = CalibStage.FLY_MOVE;
            }
            case FLY_MOVE -> {
                mc.options.keyUp.setDown(true);
                mc.options.keySprint.setDown(true);
                mc.player.setSprinting(true);
                toolKeysControlled = true;
                Vec3 v = mc.player.getDeltaMovement();
                calibPeakSpeedBps = Math.max(calibPeakSpeedBps, Math.hypot(v.x, v.z) * 20.0);
                double d = Math.hypot(mc.player.getX() - calibStartX, mc.player.getZ() - calibStartZ);
                long el = now - calibStageStartMs;
                if (d >= 7.5 || el >= 1100L || mc.player.horizontalCollision) {
                    calibMeasuredSpeed = Math.max((el > 100L) ? (d / (el / 1000.0)) : 21.6, calibPeakSpeedBps);
                    releaseToolKeys(mc, true);
                    calibBrakeStartX = mc.player.getX();
                    calibBrakeStartZ = mc.player.getZ();
                    calibStageStartMs = now;
                    calibStage = CalibStage.FLY_BRAKE;
                }
            }
            case FLY_BRAKE -> {
                if (now - calibStageStartMs >= 550L) {
                    double drift = Math.hypot(mc.player.getX() - calibBrakeStartX, mc.player.getZ() - calibBrakeStartZ);
                    cfg.presetAutoFarmFlySpeed = Math.max(4.0, Math.min(45.0, calibMeasuredSpeed));
                    cfg.presetAutoFarmFlyStopMargin = Math.max(0.25, Math.min(9.0, drift + 0.15));
                    finishCalibration(mc, cfg, true);
                }
            }
            default -> {
                releaseToolKeys(mc, true);
                toolMode = ToolMode.NONE;
            }
        }
    }

    private void finishCalibration(Minecraft mc, ModConfig cfg, boolean includedFly) {
        releaseToolKeys(mc, true);
        cfg.presetAutoFarmMotionCalibrated = true;
        ModConfig.save();
        toolMode = ToolMode.NONE;
        calibStage = CalibStage.NONE;
        String msg = includedFly
                ? String.format("§a✔ Kalibrasi Fly OK! Speed=%.1f b/s, Rem=%.2f blk", cfg.presetAutoFarmFlySpeed, cfg.presetAutoFarmFlyStopMargin)
                : String.format("§a✔ Kalibrasi Jalan/Lari OK! Lari=%.1f b/s", cfg.presetAutoFarmSprintSpeed);
        engine.notifyFarm(mc, msg, 0xFF44FF66, 6000L);
    }

    public void startRadiusTest(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return;
        stop(mc, "", false);
        if (!(mc.hitResult instanceof BlockHitResult bhr) || bhr.getType() != HitResult.Type.BLOCK) {
            engine.notifyFarm(mc, "§c✦ Bidik tanaman atau farmland dulu untuk Tes Radius!", 0xFFFF5555, 4500L);
            return;
        }
        BlockPos pos = bhr.getBlockPos();
        BlockState st = mc.level.getBlockState(pos);
        radiusCenterPos = pos;
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                BlockPos p = pos.offset(dx, 0, dz);
                radiusBeforeCrop[dx + 5][dz + 5] = isCropBlock(mc.level.getBlockState(p)) || isCropBlock(mc.level.getBlockState(p.above()));
            }
        }
        toolMode = ToolMode.TESTING_RADIUS;
        if (isCropBlock(st)) {
            radiusStage = RadiusStage.HARVEST_CLICK;
        } else if (st.is(Blocks.FARMLAND) || st.is(Blocks.SOUL_SAND)) {
            radiusStage = RadiusStage.PLANT_CLICK;
        } else {
            toolMode = ToolMode.NONE;
            engine.notifyFarm(mc, "§c✦ Bidik tanaman dewasa atau farmland kosong!", 0xFFFF5555, 4500L);
        }
    }

    private void tickRadiusTest(Minecraft mc, long now) {
        ModConfig cfg = ModConfig.get();
        long pingMs = 100L;
        if (mc.player.connection != null) {
            PlayerInfo info = mc.player.connection.getPlayerInfo(mc.player.getUUID());
            if (info != null) pingMs = Math.max(0L, Math.min(2000L, info.getLatency()));
        }
        switch (radiusStage) {
            case HARVEST_CLICK -> {
                pulseToolClick(mc, GLFW.GLFW_MOUSE_BUTTON_LEFT, 0);
                radiusWaitUntilMs = now + Math.max(650L, pingMs + 550L);
                radiusStage = RadiusStage.HARVEST_WAIT;
            }
            case HARVEST_WAIT -> {
                if (now < radiusWaitUntilMs) return;
                int maxD = 0;
                for (int dx = -5; dx <= 5; dx++) {
                    for (int dz = -5; dz <= 5; dz++) {
                        if (!radiusBeforeCrop[dx + 5][dz + 5]) continue;
                        BlockPos p = radiusCenterPos.offset(dx, 0, dz);
                        if (!isCropBlock(mc.level.getBlockState(p)) && !isCropBlock(mc.level.getBlockState(p.above()))) {
                            maxD = Math.max(maxD, Math.max(Math.abs(dx), Math.abs(dz)));
                        }
                    }
                }
                if (maxD > 0) {
                    cfg.presetAutoFarmHarvestStep = ModConfig.normalizeOddStep(maxD * 2 + 1);
                    ModConfig.save();
                    engine.notifyFarm(mc, "§a✔ Radius Panen: " + cfg.presetAutoFarmHarvestStep + "×" + cfg.presetAutoFarmHarvestStep, 0xFF44FF66, 5000L);
                } else {
                    engine.notifyFarm(mc, "§e✦ Radius Panen terbaca 1×1.", 0xFFFFAA44, 4500L);
                }
                toolMode = ToolMode.NONE;
                radiusStage = RadiusStage.NONE;
            }
            case PLANT_CLICK -> {
                mc.options.keyShift.setDown(true);
                toolKeysControlled = true;
                pulseToolClick(mc, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_MOD_SHIFT);
                radiusWaitUntilMs = now + Math.max(650L, pingMs + 600L);
                radiusStage = RadiusStage.PLANT_WAIT;
            }
            case PLANT_WAIT -> {
                releaseToolKeys(mc, true);
                if (now < radiusWaitUntilMs) return;
                int maxD = 0;
                for (int dx = -5; dx <= 5; dx++) {
                    for (int dz = -5; dz <= 5; dz++) {
                        if (radiusBeforeCrop[dx + 5][dz + 5]) continue;
                        BlockPos p = radiusCenterPos.offset(dx, 0, dz);
                        if (isCropBlock(mc.level.getBlockState(p)) || isCropBlock(mc.level.getBlockState(p.above()))) {
                            maxD = Math.max(maxD, Math.max(Math.abs(dx), Math.abs(dz)));
                        }
                    }
                }
                if (maxD > 0) {
                    cfg.presetAutoFarmPlantStep = ModConfig.normalizeOddStep(maxD * 2 + 1);
                    ModConfig.save();
                    engine.notifyFarm(mc, "§a✔ Radius Tanam: " + cfg.presetAutoFarmPlantStep + "×" + cfg.presetAutoFarmPlantStep, 0xFF44FF66, 5000L);
                } else {
                    engine.notifyFarm(mc, "§e✦ Radius Tanam terbaca 1×1.", 0xFFFFAA44, 4500L);
                }
                toolMode = ToolMode.NONE;
                radiusStage = RadiusStage.NONE;
            }
            default -> toolMode = ToolMode.NONE;
        }
    }

    private void pulseToolClick(Minecraft mc, int btn, int mods) {
        if (mc.getWindow() == null || mc.mouseHandler == null || !mc.mouseHandler.isMouseGrabbed()) return;
        toolInjectingClick = true;
        try {
            MouseHandlerInvoker inv = (MouseHandlerInvoker) mc.mouseHandler;
            inv.tinymacgz$invokeOnButton(mc.getWindow().handle(), new MouseButtonInfo(btn, mods), GLFW.GLFW_PRESS);
            inv.tinymacgz$invokeOnButton(mc.getWindow().handle(), new MouseButtonInfo(btn, mods), GLFW.GLFW_RELEASE);
        } finally {
            toolInjectingClick = false;
        }
    }

    private void releaseToolKeys(Minecraft mc, boolean force) {
        if (!force && !toolKeysControlled) return;
        toolKeysControlled = false;
        if (mc != null && mc.options != null) {
            mc.options.keyUp.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(false);
            mc.options.keyAttack.setDown(false);
            mc.options.keyUse.setDown(false);
            if (mc.player != null) mc.player.setSprinting(false);
        }
    }

    private boolean isCropBlock(BlockState st) {
        if (st == null) return false;
        Block b = st.getBlock();
        return b instanceof CropBlock || b instanceof NetherWartBlock;
    }

    // ==================== MULTI-FARM PROFILES & SECTOR ESTIMATE ====================

    public static int estimateSectorCount(ModConfig cfg, int usableSlots) {
        if (!cfg.hasAutoFarmArea()) return 0;
        int wX = cfg.getAutoFarmWidthX(), lZ = cfg.getAutoFarmLengthZ();
        int longLen = Math.max(wX, lZ), shortLen = Math.min(wX, lZ);
        int pStep = Math.max(1, cfg.presetAutoFarmPlantStep);
        int maxSeeds = (int) Math.floor(Math.max(6, usableSlots) * 64.0 * 0.70);
        int maxW = Math.max(pStep, (int) Math.floor(maxSeeds / Math.max(1.0, longLen * 1.08)));
        return Math.max(1, (int) Math.ceil(shortLen / (double) Math.min(shortLen, maxW)));
    }

    private String getDimKey(Minecraft mc) {
        try {
            return (mc != null && mc.level != null) ? mc.level.dimension().toString() : "";
        } catch (Exception e) {
            return "";
        }
    }

    public boolean autoDetectAndBindFarmProfileInternal(Minecraft mc, ModConfig cfg) {
        int idx = findDetectedFarmProfileIndex(mc, cfg);
        if (idx < 0 || idx >= cfg.presetAutoFarmProfiles.size()) return false;
        ModConfig.FarmProfile prof = cfg.presetAutoFarmProfiles.get(idx);
        cfg.presetAutoFarmHasP1 = true;
        cfg.presetAutoFarmHasP2 = true;
        cfg.presetAutoFarmP1X = prof.p1X;
        cfg.presetAutoFarmP1Z = prof.p1Z;
        cfg.presetAutoFarmP2X = prof.p2X;
        cfg.presetAutoFarmP2Z = prof.p2Z;
        if (prof.cropOverride != null && !"AUTO".equals(prof.cropOverride)) {
            cfg.presetAutoFarmCropOverride = prof.cropOverride;
        }
        return true;
    }

    public int findDetectedFarmProfileIndex(Minecraft mc, ModConfig cfg) {
        if (mc == null || mc.player == null || cfg == null
                || cfg.presetAutoFarmProfiles == null || cfg.presetAutoFarmProfiles.isEmpty()) {
            return -1;
        }
        int n = cfg.presetAutoFarmProfiles.size();
        String[] dims = new String[n];
        int[] minXs = new int[n], maxXs = new int[n], minZs = new int[n], maxZs = new int[n];
        for (int i = 0; i < n; i++) {
            ModConfig.FarmProfile fp = cfg.presetAutoFarmProfiles.get(i);
            dims[i] = fp.dimensionKey;
            minXs[i] = fp.minX();
            maxXs[i] = fp.maxX();
            minZs[i] = fp.minZ();
            maxZs[i] = fp.maxZ();
        }
        return AutoFarmLogic.findMatchingFarmProfileIndex(
                mc.player.getX(), mc.player.getZ(), getDimKey(mc), dims, minXs, maxXs, minZs, maxZs, 18.0);
    }

    public String getDetectedFarmSummary(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        int total = (cfg.presetAutoFarmProfiles == null) ? 0 : cfg.presetAutoFarmProfiles.size();
        if (total == 0) return "Ladang Tersimpan: 0 (set P1 & P2 dulu)";
        int idx = findDetectedFarmProfileIndex(mc, cfg);
        if (idx >= 0) {
            ModConfig.FarmProfile fp = cfg.presetAutoFarmProfiles.get(idx);
            return "Auto-Detect ✓: " + fp.name + " (" + fp.widthX() + "×" + fp.lengthZ() + ") [" + (idx + 1) + "/" + total + "]";
        }
        return "Tersimpan: " + total + " ladang (berdiri di ladang utk auto)";
    }

    private String upsertFarmProfileFromCurrentArea(Minecraft mc, ModConfig cfg) {
        if (!cfg.hasAutoFarmArea()) return "";
        if (cfg.presetAutoFarmProfiles == null) cfg.presetAutoFarmProfiles = new ArrayList<>();
        String dimKey = getDimKey(mc);
        int newMinX = cfg.getAutoFarmMinX(), newMaxX = cfg.getAutoFarmMaxX();
        int newMinZ = cfg.getAutoFarmMinZ(), newMaxZ = cfg.getAutoFarmMaxZ();

        for (ModConfig.FarmProfile fp : cfg.presetAutoFarmProfiles) {
            boolean sameDim = fp.dimensionKey.isEmpty() || dimKey.isEmpty() || fp.dimensionKey.equals(dimKey);
            if (!sameDim) continue;
            boolean overlaps = !(newMaxX < fp.minX() - 2 || newMinX > fp.maxX() + 2
                    || newMaxZ < fp.minZ() - 2 || newMinZ > fp.maxZ() + 2);
            if (overlaps) {
                fp.p1X = cfg.presetAutoFarmP1X;
                fp.p1Z = cfg.presetAutoFarmP1Z;
                fp.p2X = cfg.presetAutoFarmP2X;
                fp.p2Z = cfg.presetAutoFarmP2Z;
                if (fp.dimensionKey.isEmpty() && !dimKey.isEmpty()) fp.dimensionKey = dimKey;
                fp.cropOverride = cfg.presetAutoFarmCropOverride;
                return fp.name;
            }
        }
        String name = "Ladang " + (cfg.presetAutoFarmProfiles.size() + 1);
        cfg.presetAutoFarmProfiles.add(new ModConfig.FarmProfile(
                name, dimKey, cfg.presetAutoFarmP1X, cfg.presetAutoFarmP1Z,
                cfg.presetAutoFarmP2X, cfg.presetAutoFarmP2Z, cfg.presetAutoFarmCropOverride));
        return name;
    }

    public void prepareNewFarmProfileSetup() {
        ModConfig cfg = ModConfig.get();
        cfg.presetAutoFarmHasP1 = false;
        cfg.presetAutoFarmHasP2 = false;
        cfg.presetAutoFarmSetupIngot = true;
        setupSessionSetP1 = false;
        setupSessionSetP2 = false;
        ModConfig.save();
    }

    public boolean deleteDetectedOrLastFarmProfile(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (cfg.presetAutoFarmProfiles == null || cfg.presetAutoFarmProfiles.isEmpty()) return false;
        int idx = findDetectedFarmProfileIndex(mc, cfg);
        if (idx < 0) idx = cfg.presetAutoFarmProfiles.size() - 1;
        cfg.presetAutoFarmProfiles.remove(idx);
        if (cfg.presetAutoFarmProfiles.isEmpty()) {
            cfg.presetAutoFarmHasP1 = false;
            cfg.presetAutoFarmHasP2 = false;
        } else {
            ModConfig.FarmProfile next = cfg.presetAutoFarmProfiles.get(0);
            cfg.presetAutoFarmHasP1 = true;
            cfg.presetAutoFarmHasP2 = true;
            cfg.presetAutoFarmP1X = next.p1X;
            cfg.presetAutoFarmP1Z = next.p1Z;
            cfg.presetAutoFarmP2X = next.p2X;
            cfg.presetAutoFarmP2Z = next.p2Z;
        }
        ModConfig.save();
        return true;
    }
}
