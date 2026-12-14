package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Automatic Villager Trade Gacha Engine v2.3.0:
 * - Protects neighboring employed/locked villagers' workstations (NEVER breaks another villager's workstation!).
 * - Prefers placing a fresh workstation from hotbar/inventory in front of an unemployed target villager.
 * - Multi-villager support: rotates automatically if one villager is slow to take a job, and claims any nearby
 *   unlocked villager that grabs the placed workstation first!
 * - Reliable packet-backed placement (useItemOn) & merchant open (interact) + paused timer freezing so gacha
 *   never stops randomly before reaching the target.
 * - Verified Auto-Lock (1x single trade via matched offer or cheapest affordable fallback, verified via offer.getUses()).
 * - No auto-looping; rings loud bell (SoundEvents.BELL_BLOCK) when target is obtained/locked.
 */
public class AutoGachaManager {
    private static final AutoGachaManager INSTANCE = new AutoGachaManager();
    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final double MULTI_VILLAGER_RADIUS = 10.0;

    private enum GachaState {
        IDLE,
        LOCATE_TARGETS,
        APPROACH_VILLAGER,
        PLACE_WORKSTATION,
        WAIT_PROFESSION,
        OPEN_MERCHANT,
        INSPECT_OFFERS,
        LOCK_TRADE,
        CLOSE_MERCHANT,
        BREAK_WORKSTATION,
        COLLECT_WORKSTATION,
        RETURN_TO_ANCHOR,
        WAIT_UNEMPLOYED
    }

    private record ActiveGachaTarget(
            VillagerTradeCatalog.GachaRule rule,
            int targetLevel,
            String customKeyword,
            String displayLabel
    ) {
    }

    private GachaState state = GachaState.IDLE;
    private boolean keysControlled = false;
    private boolean injectingClick = false;

    private int targetVillagerId = -1;
    private int workstationX = 0;
    private int workstationY = 0;
    private int workstationZ = 0;
    private boolean workstationOwnedByUs = false;
    private double anchorX = 0.0;
    private double anchorZ = 0.0;
    private boolean hasAnchor = false;
    private int attempts = 0;

    private long stateStartMs = 0L;
    private long nextActionMs = 0L;
    private long lastTickMs = 0L;
    private int lockOfferIndex = -1;
    private int lockUsesBefore = -1;
    private int lockAttempts = 0;
    private int lockReopenAttempts = 0;
    private boolean pendingLockReopen = false;
    private String matchedRuleLabel = "";
    private int matchedEmeraldCost = 0;

    private final Map<Integer, Integer> slowTimeoutCounts = new HashMap<>();
    private final Map<Integer, Long> slowCooldownUntil = new HashMap<>();
    // CHANGED (v2.3.1): Permanently skips villagers proven to be XP-locked (traded even at level 1) or unresettable in this session
    private final Set<Integer> unresettableVillagers = new HashSet<>();
    private boolean rotatingToAnotherVillager = false;
    private int lastRotatedOutVillagerId = -1;
    private int placeRetrySpotsTried = 0;

    private final BlockPos.MutableBlockPos mutPos = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos mutPos2 = new BlockPos.MutableBlockPos();

    public static AutoGachaManager getInstance() {
        return INSTANCE;
    }

    public boolean isActive() {
        return state != GachaState.IDLE || ModConfig.get().presetAutoGachaEnabled;
    }

    public boolean isInjectingClick() {
        return injectingClick;
    }

    public int getAttempts() {
        return attempts;
    }

    public String getHudLabel() {
        if (state == GachaState.IDLE) {
            return "Gacha";
        }
        String modeTag = "WITH_TELEPATHY".equals(ModConfig.get().presetAutoGachaTelepathyMode) ? "T" : "NT";
        return "Gacha[" + modeTag + "] #" + attempts;
    }

    public void onDisconnected(Minecraft mc) {
        releaseKeys(mc, true);
        state = GachaState.IDLE;
        targetVillagerId = -1;
        workstationOwnedByUs = false;
        hasAnchor = false;
        lockOfferIndex = -1;
        lockUsesBefore = -1;
        lockAttempts = 0;
        lockReopenAttempts = 0;
        pendingLockReopen = false;
        rotatingToAnotherVillager = false;
        lastRotatedOutVillagerId = -1;
        slowTimeoutCounts.clear();
        slowCooldownUntil.clear();
        unresettableVillagers.clear();
    }

    public void stop(Minecraft mc, String message, boolean ringBell) {
        releaseKeys(mc, true);
        state = GachaState.IDLE;
        targetVillagerId = -1;
        workstationOwnedByUs = false;
        hasAnchor = false;
        lockOfferIndex = -1;
        lockUsesBefore = -1;
        lockAttempts = 0;
        lockReopenAttempts = 0;
        pendingLockReopen = false;
        rotatingToAnotherVillager = false;
        lastRotatedOutVillagerId = -1;
        slowTimeoutCounts.clear();
        slowCooldownUntil.clear();
        unresettableVillagers.clear();

        ModConfig cfg = ModConfig.get();
        if (cfg.presetAutoGachaEnabled) {
            cfg.presetAutoGachaEnabled = false;
            ModConfig.save();
        }
        if (mc != null && mc.player != null && message != null && !message.isEmpty()) {
            mc.player.sendOverlayMessage(Component.literal(message));
        }
        if (ringBell && mc != null && mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BELL_BLOCK, 1.0F, 1.8F));
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BELL_BLOCK, 1.35F, 1.6F));
        }
    }

    public void tick(Minecraft mc, boolean pausedByEating) {
        if (mc == null || mc.player == null || mc.level == null) {
            onDisconnected(mc);
            return;
        }
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoGachaEnabled) {
            if (state != GachaState.IDLE || keysControlled) {
                releaseKeys(mc, true);
                state = GachaState.IDLE;
            }
            return;
        }

        long now = System.currentTimeMillis();
        if (pausedByEating || (mc.screen != null && !(mc.screen instanceof MerchantScreen))) {
            releaseKeys(mc, false);
            if (lastTickMs > 0L && now > lastTickMs) {
                long pausedDt = now - lastTickMs;
                stateStartMs += pausedDt;
                nextActionMs += pausedDt;
            }
            lastTickMs = now;
            return;
        }
        lastTickMs = now;

        if (state == GachaState.IDLE) {
            this.attempts = 0;
            this.targetVillagerId = -1;
            this.workstationOwnedByUs = false;
            this.hasAnchor = false;
            this.lockOfferIndex = -1;
            this.lockReopenAttempts = 0;
            this.pendingLockReopen = false;
            this.rotatingToAnotherVillager = false;
            this.lastRotatedOutVillagerId = -1;
            this.placeRetrySpotsTried = 0;
            this.slowTimeoutCounts.clear();
            this.slowCooldownUntil.clear();
            this.unresettableVillagers.clear();
            this.state = GachaState.LOCATE_TARGETS;
            this.stateStartMs = now;
            this.nextActionMs = now;
            debugLog(cfg, "=== GACHA v2.3.1 START | mode=" + cfg.presetAutoGachaTelepathyMode
                    + " prof=" + cfg.presetAutoGachaProfession
                    + " rules=" + cfg.presetAutoGachaTargetRules.size()
                    + " custom='" + cfg.presetAutoGachaCustomTargets + "'"
                    + " maxEm=" + cfg.presetAutoGachaMaxEmerald + " ===", true);
        }

        switch (state) {
            case LOCATE_TARGETS -> tickLocateTargets(mc, cfg, now);
            case APPROACH_VILLAGER -> tickApproachVillager(mc, cfg, now);
            case PLACE_WORKSTATION -> tickPlaceWorkstation(mc, cfg, now);
            case WAIT_PROFESSION -> tickWaitProfession(mc, cfg, now);
            case OPEN_MERCHANT -> tickOpenMerchant(mc, cfg, now);
            case INSPECT_OFFERS -> tickInspectOffers(mc, cfg, now);
            case LOCK_TRADE -> tickLockTrade(mc, cfg, now);
            case CLOSE_MERCHANT -> tickCloseMerchant(mc, cfg, now);
            case BREAK_WORKSTATION -> tickBreakWorkstation(mc, cfg, now);
            case COLLECT_WORKSTATION -> tickCollectWorkstation(mc, cfg, now);
            case RETURN_TO_ANCHOR -> tickReturnToAnchor(mc, cfg, now);
            case WAIT_UNEMPLOYED -> tickWaitUnemployed(mc, cfg, now);
            default -> {
            }
        }
    }

    private void tickLocateTargets(Minecraft mc, ModConfig cfg, long now) {
        List<ActiveGachaTarget> targets = collectActiveTargets(cfg);
        if (targets.isEmpty()) {
            stop(mc, "§c✦ Auto Gacha berhenti: Pilih minimal 1 target Vanilla/AE di menu Auto Gacha!", false);
            return;
        }

        List<Villager> allAdultVillagers = scanAdultVillagers(mc, MULTI_VILLAGER_RADIUS);
        List<AutoGachaLogic.VillagerSpot> spots = toVillagerSpots(allAdultVillagers);
        int crosshairId = (mc.crosshairPickEntity instanceof Villager cv && cv.isAlive() && !cv.isBaby()
                && cv.distanceToSqr(mc.player) <= 5.5 * 5.5 && getVillagerLevel(cv) <= 1)
                ? cv.getId()
                : -1;

        int chosenId = AutoGachaLogic.chooseNextMultiVillagerId(
                spots,
                cfg.presetAutoGachaProfession,
                rotatingToAnotherVillager ? lastRotatedOutVillagerId : -1,
                rotatingToAnotherVillager ? -1 : crosshairId,
                slowCooldownUntil,
                now,
                mc.player.getX(),
                mc.player.getY(),
                mc.player.getZ()
        );
        rotatingToAnotherVillager = false;

        Villager foundVillager = findVillagerById(allAdultVillagers, chosenId);
        if (foundVillager == null) {
            stop(mc, "§c✦ Auto Gacha berhenti: Tidak ada Villager dewasa yang belum terkunci dalam radius 10 blok!", false);
            return;
        }
        this.targetVillagerId = foundVillager.getId();
        this.placeRetrySpotsTried = 0;

        double distSq = foundVillager.distanceToSqr(mc.player);
        if (distSq > 3.3 * 3.3) {
            transitionState(GachaState.APPROACH_VILLAGER, now, 20L);
            return;
        }

        bindWorkstationForVillager(mc, cfg, foundVillager, spots, now);
    }

    private void tickApproachVillager(Minecraft mc, ModConfig cfg, long now) {
        Villager v = getTrackedVillager(mc);
        if (v == null) {
            transitionState(GachaState.LOCATE_TARGETS, now, 100L);
            return;
        }
        double dist = Math.hypot(v.getX() - mc.player.getX(), v.getZ() - mc.player.getZ());
        if (dist <= 2.9 || (now - stateStartMs) > 4500L) {
            releaseKeys(mc, false);
            List<AutoGachaLogic.VillagerSpot> spots = toVillagerSpots(scanAdultVillagers(mc, MULTI_VILLAGER_RADIUS));
            bindWorkstationForVillager(mc, cfg, v, spots, now);
            return;
        }
        moveHorizontallyToward(mc, v.getX(), v.getZ(), 2.6);
    }

    private void bindWorkstationForVillager(
            Minecraft mc,
            ModConfig cfg,
            Villager foundVillager,
            List<AutoGachaLogic.VillagerSpot> allSpots,
            long now
    ) {
        this.anchorX = mc.player.getX();
        this.anchorZ = mc.player.getZ();
        this.hasAnchor = true;

        Block targetBlock = VillagerTradeCatalog.getWorkstationBlock(cfg.presetAutoGachaProfession);
        Item targetItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        String targetProf = getVillagerProfession(foundVillager);
        boolean hasWsInBag = hasWorkstationInHotbarOrInv(mc.player.getInventory(), targetItem);

        BlockPos unprotectedExisting = findUnprotectedExistingWorkstationNear(mc, foundVillager, targetBlock, allSpots);
        boolean useFresh = AutoGachaLogic.shouldPlaceFreshWorkstation(targetProf, hasWsInBag, unprotectedExisting != null);

        BlockPos chosenPos = null;
        boolean alreadyPlaced = false;
        if (!useFresh && unprotectedExisting != null) {
            chosenPos = unprotectedExisting;
            alreadyPlaced = true;
            this.workstationOwnedByUs = true;
        } else {
            if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                BlockPos hitPos = bhr.getBlockPos();
                BlockPos placeCand = hitPos.relative(bhr.getDirection());
                double dxv = (placeCand.getX() + 0.5) - foundVillager.getX();
                double dyv = (placeCand.getY() + 0.5) - foundVillager.getY();
                double dzv = (placeCand.getZ() + 0.5) - foundVillager.getZ();
                if (isValidPlaceSpot(mc, placeCand, foundVillager) && (dxv * dxv + dyv * dyv + dzv * dzv) <= 3.2 * 3.2) {
                    chosenPos = placeCand;
                }
            }
            if (chosenPos == null) {
                chosenPos = findPlaceableSpotNearVillager(mc, foundVillager);
            }
            if (chosenPos != null) {
                alreadyPlaced = false;
                this.workstationOwnedByUs = true;
            } else if (unprotectedExisting != null) {
                chosenPos = unprotectedExisting;
                alreadyPlaced = true;
                this.workstationOwnedByUs = true;
            }
        }

        if (chosenPos == null) {
            List<Villager> others = scanUnlockedVillagers(mc, MULTI_VILLAGER_RADIUS);
            if (others.size() >= 2) {
                slowCooldownUntil.put(foundVillager.getId(), now + 20_000L);
                lastRotatedOutVillagerId = foundVillager.getId();
                rotatingToAnotherVillager = true;
                debugLog(cfg, "No empty spot near villagerId=" + foundVillager.getId() + " -> rotating to next villager.", false);
                transitionState(GachaState.LOCATE_TARGETS, now, 150L);
                return;
            }
            stop(mc, "§c✦ Auto Gacha berhenti: Tidak menemukan blok kosong untuk meletakkan "
                    + VillagerTradeCatalog.getWorkstationDisplayName(cfg.presetAutoGachaProfession) + "!", false);
            return;
        }

        this.workstationX = chosenPos.getX();
        this.workstationY = chosenPos.getY();
        this.workstationZ = chosenPos.getZ();

        if (!alreadyPlaced && !hasWsInBag) {
            stop(mc, "§c✦ Auto Gacha berhenti: Taruh " + VillagerTradeCatalog.getWorkstationDisplayName(cfg.presetAutoGachaProfession)
                    + " di hotbar/inventory!", false);
            return;
        }

        debugLog(cfg, "Locked villagerId=" + targetVillagerId + " prof=" + targetProf
                + " ws=(" + workstationX + "," + workstationY + "," + workstationZ
                + ") alreadyPlaced=" + alreadyPlaced, false);

        if (alreadyPlaced) {
            String wantProf = AutoGachaLogic.normalizeProfessionId(cfg.presetAutoGachaProfession);
            if (wantProf.equals(targetProf)) {
                transitionState(GachaState.OPEN_MERCHANT, now, 90L);
            } else {
                transitionState(GachaState.WAIT_PROFESSION, now, 120L);
            }
        } else {
            transitionState(GachaState.PLACE_WORKSTATION, now, 60L);
        }
    }

    private void tickPlaceWorkstation(Minecraft mc, ModConfig cfg, long now) {
        Villager villager = getTrackedVillager(mc);
        if (villager == null) {
            transitionState(GachaState.LOCATE_TARGETS, now, 100L);
            return;
        }

        Block targetBlock = VillagerTradeCatalog.getWorkstationBlock(cfg.presetAutoGachaProfession);
        mutPos.set(workstationX, workstationY, workstationZ);
        if (mc.level.getBlockState(mutPos).is(targetBlock)) {
            releaseKeys(mc, false);
            workstationOwnedByUs = true;
            attempts++;
            transitionState(GachaState.WAIT_PROFESSION, now, Math.max(120L, cfg.presetAutoGachaDelayMs));
            return;
        }

        if (!isValidPlaceSpot(mc, mutPos, villager) || (now - stateStartMs) > 3600L) {
            placeRetrySpotsTried++;
            if (placeRetrySpotsTried <= 2) {
                BlockPos alt = findAlternativePlaceSpot(mc, villager, mutPos);
                if (alt != null) {
                    workstationX = alt.getX();
                    workstationY = alt.getY();
                    workstationZ = alt.getZ();
                    stateStartMs = now;
                    nextActionMs = now + 80L;
                    debugLog(cfg, "Switching placement spot to (" + workstationX + "," + workstationY + "," + workstationZ + ")", false);
                    return;
                }
            }
            List<Villager> unlocked = scanUnlockedVillagers(mc, MULTI_VILLAGER_RADIUS);
            if (unlocked.size() >= 2) {
                slowCooldownUntil.put(villager.getId(), now + 15_000L);
                lastRotatedOutVillagerId = villager.getId();
                rotatingToAnotherVillager = true;
                transitionState(GachaState.LOCATE_TARGETS, now, 120L);
                return;
            }
            stateStartMs = now;
            nextActionMs = now + 250L;
            return;
        }

        Item wsItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        int wsSlot = findItemInHotbar(mc.player.getInventory(), wsItem);
        if (wsSlot < 0 && pullWorkstationFromInventoryToHotbar(mc, wsItem)) {
            nextActionMs = now + 140L;
            return;
        }
        if (wsSlot < 0) {
            if (findDroppedWorkstation(mc, wsItem) != null) {
                transitionState(GachaState.COLLECT_WORKSTATION, now, 40L);
                return;
            }
            if ((now - stateStartMs) > 2600L) {
                stop(mc, "§c✦ Auto Gacha berhenti: " + VillagerTradeCatalog.getWorkstationDisplayName(cfg.presetAutoGachaProfession)
                        + " habis di hotbar & inventory!", true);
            }
            return;
        }
        if (mc.player.getInventory().getSelectedSlot() != wsSlot) {
            mc.player.getInventory().setSelectedSlot(wsSlot);
        }

        BlockPos supportPos = new BlockPos(workstationX, workstationY - 1, workstationZ);
        aimAtPoint(mc, workstationX + 0.5, workstationY, workstationZ + 0.5);
        if (now >= nextActionMs) {
            if (mc.gameMode != null) {
                Vec3 hitVec = new Vec3(workstationX + 0.5, workstationY, workstationZ + 0.5);
                BlockHitResult bhr = new BlockHitResult(hitVec, Direction.UP, supportPos, false);
                mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, bhr);
            } else {
                triggerRightClick(mc);
            }
            nextActionMs = now + Math.max(180L, cfg.presetAutoGachaDelayMs);
        }
    }

    private void tickWaitProfession(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, false);
        Villager villager = getTrackedVillager(mc);
        if (villager == null) {
            transitionState(GachaState.LOCATE_TARGETS, now, 100L);
            return;
        }

        String wantProf = AutoGachaLogic.normalizeProfessionId(cfg.presetAutoGachaProfession);
        String curProf = getVillagerProfession(villager);
        if (wantProf.equals(curProf)) {
            slowTimeoutCounts.remove(villager.getId());
            transitionState(GachaState.OPEN_MERCHANT, now, Math.max(80L, cfg.presetAutoGachaDelayMs / 2L));
            return;
        }

        Villager claimant = findNearbyUnlockedClaimant(mc, wantProf, villager.getId());
        if (claimant != null) {
            debugLog(cfg, "Multi-villager: nearby unlocked villagerId=" + claimant.getId()
                    + " claimed '" + wantProf + "' -> inspecting immediately!", false);
            this.targetVillagerId = claimant.getId();
            slowTimeoutCounts.remove(claimant.getId());
            transitionState(GachaState.OPEN_MERCHANT, now, Math.max(80L, cfg.presetAutoGachaDelayMs / 2L));
            return;
        }

        if ((now - stateStartMs) > 5500L) {
            int timeouts = slowTimeoutCounts.getOrDefault(villager.getId(), 0) + 1;
            slowTimeoutCounts.put(villager.getId(), timeouts);
            int unlockedCount = scanUnlockedVillagers(mc, MULTI_VILLAGER_RADIUS).size();

            if (AutoGachaLogic.shouldRotateSlowVillager(timeouts, unlockedCount)) {
                slowCooldownUntil.put(villager.getId(), now + 22_000L);
                slowTimeoutCounts.put(villager.getId(), 0);
                lastRotatedOutVillagerId = villager.getId();
                rotatingToAnotherVillager = true;
                debugLog(cfg, "VillagerId=" + villager.getId() + " slow (" + timeouts
                        + "x) -> break our workstation & rotate to another unlocked villager!", false);
            } else {
                debugLog(cfg, "Timeout waiting for profession '" + wantProf + "' on villagerId=" + villager.getId()
                        + " (count=" + timeouts + ") -> break & retry.", false);
            }
            transitionState(GachaState.BREAK_WORKSTATION, now, 80L);
        }
    }

    private void tickOpenMerchant(Minecraft mc, ModConfig cfg, long now) {
        if (mc.screen instanceof MerchantScreen) {
            releaseKeys(mc, false);
            if (pendingLockReopen) {
                pendingLockReopen = false;
                transitionState(GachaState.LOCK_TRADE, now, Math.max(100L, cfg.presetAutoGachaDelayMs / 2L));
            } else {
                transitionState(GachaState.INSPECT_OFFERS, now, Math.max(100L, cfg.presetAutoGachaDelayMs / 2L));
            }
            return;
        }

        Villager villager = getTrackedVillager(mc);
        if (villager == null) {
            if (pendingLockReopen) {
                stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + " — §eKunci manual villager target!", true);
            } else {
                transitionState(GachaState.LOCATE_TARGETS, now, 100L);
            }
            return;
        }
        if (villager.distanceToSqr(mc.player) > 3.6 * 3.6) {
            moveHorizontallyToward(mc, villager.getX(), villager.getZ(), 2.8);
            return;
        }
        releaseKeys(mc, false);

        if ((now - stateStartMs) > 4500L) {
            if (pendingLockReopen) {
                stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + " — §eBuka villager untuk kunci manual!", true);
            } else {
                transitionState(GachaState.BREAK_WORKSTATION, now, 100L);
            }
            return;
        }

        double aimY = villager.getY() + 1.15;
        aimAtPoint(mc, villager.getX(), aimY, villager.getZ());
        if (now >= nextActionMs) {
            if (mc.gameMode != null) {
                Vec3 hitPos = new Vec3(villager.getX(), aimY, villager.getZ());
                EntityHitResult ehr = new EntityHitResult(villager, hitPos);
                mc.gameMode.interact(mc.player, villager, ehr, InteractionHand.MAIN_HAND);
            } else {
                triggerRightClick(mc);
            }
            nextActionMs = now + Math.max(240L, cfg.presetAutoGachaDelayMs);
        }
    }

    private void tickInspectOffers(Minecraft mc, ModConfig cfg, long now) {
        if (!(mc.screen instanceof MerchantScreen merchantScreen)) {
            transitionState(GachaState.OPEN_MERCHANT, now, 120L);
            return;
        }
        if (now < nextActionMs) {
            return;
        }

        MerchantMenu menu = merchantScreen.getMenu();
        MerchantOffers offers = menu.getOffers();
        if (offers == null || offers.isEmpty()) {
            if ((now - stateStartMs) > 2200L) {
                transitionState(GachaState.CLOSE_MERCHANT, now, 80L);
            }
            return;
        }

        List<ActiveGachaTarget> targets = collectActiveTargets(cfg);
        int matchIdx = -1;
        ActiveGachaTarget matchedTarget = null;
        int matchedPrice = 0;

        for (int i = 0; i < offers.size(); i++) {
            MerchantOffer offer = offers.get(i);
            if (offer == null || offer.isOutOfStock()) {
                continue;
            }
            for (ActiveGachaTarget target : targets) {
                if (offerMatchesTarget(offer, target, cfg.presetAutoGachaMaxEmerald)) {
                    matchIdx = i;
                    matchedTarget = target;
                    matchedPrice = extractEmeraldCost(offer);
                    break;
                }
            }
            if (matchIdx >= 0) {
                break;
            }
        }

        if (matchIdx >= 0 && matchedTarget != null) {
            this.matchedRuleLabel = matchedTarget.displayLabel();
            this.matchedEmeraldCost = matchedPrice;
            String priceStr = matchedPrice > 0 ? (" (" + matchedPrice + " Emerald)") : "";
            debugLog(cfg, "MATCH FOUND at #" + attempts + ": " + matchedRuleLabel + priceStr, false);

            if (!cfg.presetAutoGachaAutoLock) {
                stop(mc, "§a✔ GACHA DAPAT #" + attempts + ": " + matchedRuleLabel + priceStr + "!", true);
                return;
            }

            List<AutoGachaLogic.OfferLockCandidate> lockCands = new ArrayList<>();
            for (int i = 0; i < offers.size(); i++) {
                MerchantOffer off = offers.get(i);
                if (off == null || off.isOutOfStock()) continue;
                boolean aff = canAffordOffer(mc, menu, off);
                int weight = off.getCostA().getCount() + (off.getCostB().isEmpty() ? 0 : off.getCostB().getCount() * 4);
                lockCands.add(new AutoGachaLogic.OfferLockCandidate(i, aff, weight));
            }
            int chosenLockIdx = AutoGachaLogic.chooseLockOfferIndex(lockCands, matchIdx);
            if (chosenLockIdx < 0) {
                stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + priceStr + "! §e(Bahan kurang — beli manual utk kunci!)", true);
                return;
            }

            MerchantOffer lockOffer = offers.get(chosenLockIdx);
            this.lockOfferIndex = chosenLockIdx;
            this.lockUsesBefore = lockOffer.getUses();
            this.lockAttempts = 0;
            this.lockReopenAttempts = 0;
            this.pendingLockReopen = false;
            selectOffer(mc, menu, chosenLockIdx);
            transitionState(GachaState.LOCK_TRADE, now, Math.max(140L, cfg.presetAutoGachaDelayMs));
            return;
        }

        debugLog(cfg, "Roll #" + attempts + " miss (" + offers.size() + " offers) -> reroll.", false);
        transitionState(GachaState.CLOSE_MERCHANT, now, Math.max(60L, cfg.presetAutoGachaDelayMs / 2L));
    }

    private void tickLockTrade(Minecraft mc, ModConfig cfg, long now) {
        if (!(mc.screen instanceof MerchantScreen merchantScreen)) {
            Villager v = getTrackedVillager(mc);
            if (v != null && getVillagerLevel(v) > 1) {
                stop(mc, "§a✔ GACHA TERKUNCI #" + attempts + ": " + matchedRuleLabel + "!", true);
                return;
            }
            if (lockReopenAttempts < 3) {
                lockReopenAttempts++;
                pendingLockReopen = true;
                transitionState(GachaState.OPEN_MERCHANT, now, 180L);
                return;
            }
            stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + " — §eBeli 1x manual untuk memastikan terkunci!", true);
            return;
        }
        if (now < nextActionMs) {
            return;
        }

        MerchantMenu menu = merchantScreen.getMenu();
        MerchantOffers offers = menu.getOffers();
        if (offers == null || lockOfferIndex < 0 || lockOfferIndex >= offers.size()) {
            stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + " (cek layar trade)!", true);
            return;
        }

        MerchantOffer offer = offers.get(lockOfferIndex);
        if (offer.getUses() > lockUsesBefore) {
            String priceStr = matchedEmeraldCost > 0 ? (" (" + matchedEmeraldCost + " Em)") : "";
            debugLog(cfg, "LOCKED VERIFIED (uses " + lockUsesBefore + "->" + offer.getUses() + "): "
                    + matchedRuleLabel + priceStr + " after " + attempts + " rolls.", false);
            mc.player.closeContainer();
            stop(mc, "§a✔ GACHA TERKUNCI #" + attempts + ": " + matchedRuleLabel + priceStr + "!", true);
            return;
        }

        if (lockAttempts >= 6) {
            stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + " — §eKlik hasil trade untuk mengunci!", true);
            return;
        }

        ItemStack resultSlot = menu.getSlot(2).getItem();
        if (resultSlot.isEmpty()) {
            selectOffer(mc, menu, lockOfferIndex);
            nextActionMs = now + Math.max(140L, cfg.presetAutoGachaDelayMs);
            lockAttempts++;
            return;
        }

        try {
            int emptyMenuSlot = findEmptyPlayerSlotInMerchantMenu(menu);
            if (emptyMenuSlot >= 0) {
                mc.gameMode.handleContainerInput(menu.containerId, 2, 0, ContainerInput.PICKUP, mc.player);
                if (!menu.getCarried().isEmpty()) {
                    mc.gameMode.handleContainerInput(menu.containerId, emptyMenuSlot, 0, ContainerInput.PICKUP, mc.player);
                }
            } else {
                mc.gameMode.handleContainerInput(menu.containerId, 2, 0, ContainerInput.QUICK_MOVE, mc.player);
            }
        } catch (Exception ignored) {
        }
        lockAttempts++;
        nextActionMs = now + Math.max(200L, cfg.presetAutoGachaDelayMs);
    }

    private int findEmptyPlayerSlotInMerchantMenu(MerchantMenu menu) {
        int total = menu.slots.size();
        for (int i = 3; i < total; i++) {
            if (menu.getSlot(i).getItem().isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private void tickCloseMerchant(Minecraft mc, ModConfig cfg, long now) {
        if (mc.screen instanceof MerchantScreen) {
            mc.player.closeContainer();
            nextActionMs = now + Math.max(90L, cfg.presetAutoGachaDelayMs / 2L);
            return;
        }
        if (now >= nextActionMs) {
            transitionState(GachaState.BREAK_WORKSTATION, now, 50L);
        }
    }

    private void tickBreakWorkstation(Minecraft mc, ModConfig cfg, long now) {
        Block targetBlock = VillagerTradeCatalog.getWorkstationBlock(cfg.presetAutoGachaProfession);
        mutPos.set(workstationX, workstationY, workstationZ);
        BlockState st = mc.level.getBlockState(mutPos);
        if (!workstationOwnedByUs || st.isAir() || !st.is(targetBlock)) {
            releaseKeys(mc, false);
            boolean withTelepathy = "WITH_TELEPATHY".equals(cfg.presetAutoGachaTelepathyMode);
            if (withTelepathy) {
                if (rotatingToAnotherVillager) {
                    transitionState(GachaState.LOCATE_TARGETS, now, 120L);
                } else {
                    transitionState(GachaState.WAIT_UNEMPLOYED, now, Math.max(150L, cfg.presetAutoGachaDelayMs));
                }
            } else {
                transitionState(GachaState.COLLECT_WORKSTATION, now, 100L);
            }
            return;
        }

        if ((now - stateStartMs) > 8500L) {
            releaseKeys(mc, false);
            debugLog(cfg, "Break workstation timeout -> re-locating.", false);
            transitionState(GachaState.LOCATE_TARGETS, now, 200L);
            return;
        }

        int toolSlot = findBestBreakToolSlot(mc.player.getInventory(), AutoGachaLogic.isWoodWorkstation(cfg.presetAutoGachaProfession));
        if (toolSlot >= 0 && mc.player.getInventory().getSelectedSlot() != toolSlot) {
            mc.player.getInventory().setSelectedSlot(toolSlot);
        }

        aimAtPoint(mc, workstationX + 0.5, workstationY + 0.5, workstationZ + 0.5);
        mc.options.keyUse.setDown(false);
        mc.options.keyAttack.setDown(true);
        keysControlled = true;
        if (mc.gameMode != null) {
            BlockPos bp = new BlockPos(workstationX, workstationY, workstationZ);
            if (!mc.gameMode.isDestroying()) {
                mc.gameMode.startDestroyBlock(bp, Direction.UP);
            } else {
                mc.gameMode.continueDestroyBlock(bp, Direction.UP);
            }
        }
    }

    private void tickCollectWorkstation(Minecraft mc, ModConfig cfg, long now) {
        Item wsItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        if (findItemInHotbar(mc.player.getInventory(), wsItem) < 0) {
            pullWorkstationFromInventoryToHotbar(mc, wsItem);
        }
        boolean inHotbar = findItemInHotbar(mc.player.getInventory(), wsItem) >= 0;
        ItemEntity drop = findDroppedWorkstation(mc, wsItem);

        if (inHotbar && drop == null) {
            releaseKeys(mc, false);
            if (rotatingToAnotherVillager) {
                transitionState(GachaState.LOCATE_TARGETS, now, 80L);
            } else if (hasAnchor && Math.hypot(anchorX - mc.player.getX(), anchorZ - mc.player.getZ()) > 0.45) {
                transitionState(GachaState.RETURN_TO_ANCHOR, now, 40L);
            } else {
                transitionState(GachaState.WAIT_UNEMPLOYED, now, 90L);
            }
            return;
        }

        if ((now - stateStartMs) > 4500L) {
            releaseKeys(mc, false);
            if (inHotbar) {
                transitionState(rotatingToAnotherVillager ? GachaState.LOCATE_TARGETS : GachaState.RETURN_TO_ANCHOR, now, 40L);
            } else {
                stop(mc, "§c✦ Auto Gacha (No-Telepathy) berhenti: Gagal memungut workstation!", true);
            }
            return;
        }

        double tx = (drop != null) ? drop.getX() : (workstationX + 0.5);
        double tz = (drop != null) ? drop.getZ() : (workstationZ + 0.5);
        moveHorizontallyToward(mc, tx, tz, 0.35);
    }

    private void tickReturnToAnchor(Minecraft mc, ModConfig cfg, long now) {
        if (!hasAnchor || rotatingToAnotherVillager) {
            releaseKeys(mc, false);
            transitionState(rotatingToAnotherVillager ? GachaState.LOCATE_TARGETS : GachaState.WAIT_UNEMPLOYED, now, 60L);
            return;
        }
        double dist = Math.hypot(anchorX - mc.player.getX(), anchorZ - mc.player.getZ());
        if (dist <= 0.40 || (now - stateStartMs) > 3000L) {
            releaseKeys(mc, false);
            transitionState(GachaState.WAIT_UNEMPLOYED, now, 70L);
            return;
        }
        moveHorizontallyToward(mc, anchorX, anchorZ, 0.25);
    }

    private void tickWaitUnemployed(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, false);
        if (now < nextActionMs) {
            return;
        }

        Villager villager = getTrackedVillager(mc);
        if (villager == null) {
            transitionState(GachaState.LOCATE_TARGETS, now, 80L);
            return;
        }

        Item wsItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        if (findItemInHotbar(mc.player.getInventory(), wsItem) < 0) {
            pullWorkstationFromInventoryToHotbar(mc, wsItem);
        }
        boolean hasWsItem = findItemInHotbar(mc.player.getInventory(), wsItem) >= 0;
        String curProf = getVillagerProfession(villager);

        if (hasWsItem && "none".equals(curProf)) {
            placeRetrySpotsTried = 0;
            transitionState(GachaState.PLACE_WORKSTATION, now, Math.max(70L, cfg.presetAutoGachaDelayMs / 2L));
            return;
        }

        if (!hasWsItem && findDroppedWorkstation(mc, wsItem) != null) {
            transitionState(GachaState.COLLECT_WORKSTATION, now, 40L);
            return;
        }

        // CHANGED (v2.3.1): If villager still keeps its profession 3.2s after breaking our workstation, it is already
        // XP-locked (traded at level 1) or bound to a protected workstation -> mark unresettable & rotate!
        if ((now - stateStartMs) > 3200L) {
            if (!hasWsItem) {
                if ((now - stateStartMs) > 4500L) {
                    stop(mc, "§c✦ Auto Gacha berhenti: Workstation belum terpungut kembali ke hotbar!", true);
                }
                return;
            }
            if (!"none".equals(curProf)) {
                unresettableVillagers.add(villager.getId());
                lastRotatedOutVillagerId = villager.getId();
                rotatingToAnotherVillager = true;
                debugLog(cfg, "VillagerId=" + villager.getId() + " did not reset profession ('" + curProf
                        + "') -> marked locked/unresettable, rotating to next villager!", false);
                transitionState(GachaState.LOCATE_TARGETS, now, 120L);
                return;
            }
            placeRetrySpotsTried = 0;
            transitionState(GachaState.PLACE_WORKSTATION, now, 90L);
        }
    }

    // ==================== MULTI-VILLAGER & WORKSTATION PROTECTION HELPERS ====================

    private List<Villager> scanAdultVillagers(Minecraft mc, double radius) {
        List<Villager> out = new ArrayList<>();
        double rSq = radius * radius;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof Villager v) || !v.isAlive() || v.isRemoved() || v.isBaby()) continue;
            if (Math.abs(v.getY() - mc.player.getY()) > 3.5) continue;
            if (v.distanceToSqr(mc.player) <= rSq) {
                out.add(v);
            }
        }
        return out;
    }

    private List<Villager> scanUnlockedVillagers(Minecraft mc, double radius) {
        List<Villager> out = new ArrayList<>();
        for (Villager v : scanAdultVillagers(mc, radius)) {
            if (getVillagerLevel(v) <= 1 && !unresettableVillagers.contains(v.getId())) {
                out.add(v);
            }
        }
        return out;
    }

    private List<AutoGachaLogic.VillagerSpot> toVillagerSpots(List<Villager> villagers) {
        List<AutoGachaLogic.VillagerSpot> out = new ArrayList<>(villagers.size());
        for (Villager v : villagers) {
            int effLevel = unresettableVillagers.contains(v.getId()) ? Math.max(2, getVillagerLevel(v)) : getVillagerLevel(v);
            out.add(new AutoGachaLogic.VillagerSpot(
                    v.getId(), v.getX(), v.getY(), v.getZ(),
                    getVillagerProfession(v), effLevel));
        }
        return out;
    }

    private Villager findVillagerById(List<Villager> list, int id) {
        if (id < 0) return null;
        for (Villager v : list) {
            if (v.getId() == id) return v;
        }
        return null;
    }

    private Villager findNearbyUnlockedClaimant(Minecraft mc, String wantProf, int excludeId) {
        Villager best = null;
        double bestDistSq = 5.5 * 5.5;
        for (Villager v : scanUnlockedVillagers(mc, 7.5)) {
            if (v.getId() == excludeId) continue;
            if (!wantProf.equals(getVillagerProfession(v))) continue;
            double dSq = v.distanceToSqr(workstationX + 0.5, workstationY + 0.5, workstationZ + 0.5);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = v;
            }
        }
        return best;
    }

    private BlockPos findUnprotectedExistingWorkstationNear(
            Minecraft mc,
            Villager villager,
            Block targetBlock,
            List<AutoGachaLogic.VillagerSpot> allSpots
    ) {
        int vx = villager.getBlockX();
        int vy = villager.getBlockY();
        int vz = villager.getBlockZ();
        double eyeX = mc.player.getX();
        double eyeY = mc.player.getEyeY();
        double eyeZ = mc.player.getZ();
        BlockPos best = null;
        double bestDistSq = 4.2 * 4.2;

        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    mutPos.set(vx + dx, vy + dy, vz + dz);
                    if (!mc.level.hasChunkAt(mutPos)) continue;
                    if (!mc.level.getBlockState(mutPos).is(targetBlock)) continue;
                    double wx = mutPos.getX() + 0.5;
                    double wy = mutPos.getY() + 0.5;
                    double wz = mutPos.getZ() + 0.5;
                    if (AutoGachaLogic.isProtectedWorkstation(
                            wx, wy, wz, villager.getId(), villager.getX(), villager.getY(), villager.getZ(), allSpots)) {
                        continue;
                    }
                    double dSq = (wx - eyeX) * (wx - eyeX) + (wy - eyeY) * (wy - eyeY) + (wz - eyeZ) * (wz - eyeZ);
                    if (dSq < bestDistSq) {
                        bestDistSq = dSq;
                        best = mutPos.immutable();
                    }
                }
            }
        }
        return best;
    }

    private BlockPos findPlaceableSpotNearVillager(Minecraft mc, Villager villager) {
        return findAlternativePlaceSpot(mc, villager, null);
    }

    private BlockPos findAlternativePlaceSpot(Minecraft mc, Villager villager, BlockPos excludePos) {
        int vx = villager.getBlockX();
        int vy = villager.getBlockY();
        int vz = villager.getBlockZ();
        double eyeX = mc.player.getX();
        double eyeY = mc.player.getEyeY();
        double eyeZ = mc.player.getZ();
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) continue;
                    mutPos.set(vx + dx, vy + dy, vz + dz);
                    if (excludePos != null && mutPos.equals(excludePos)) continue;
                    if (!isValidPlaceSpot(mc, mutPos, villager)) continue;
                    double wx = mutPos.getX() + 0.5;
                    double wy = mutPos.getY() + 0.5;
                    double wz = mutPos.getZ() + 0.5;
                    double dPlayerSq = (wx - eyeX) * (wx - eyeX) + (wy - eyeY) * (wy - eyeY) + (wz - eyeZ) * (wz - eyeZ);
                    if (dPlayerSq > 4.0 * 4.0) continue;
                    double dVil = Math.sqrt((wx - villager.getX()) * (wx - villager.getX())
                            + (wy - villager.getY()) * (wy - villager.getY())
                            + (wz - villager.getZ()) * (wz - villager.getZ()));
                    double score = dVil * 1.6 + Math.sqrt(dPlayerSq) * 0.5 + Math.abs(dy) * 1.2;
                    if (score < bestScore) {
                        bestScore = score;
                        best = mutPos.immutable();
                    }
                }
            }
        }
        return best;
    }

    private boolean isValidPlaceSpot(Minecraft mc, BlockPos pos, Villager villager) {
        if (mc == null || mc.level == null || !mc.level.hasChunkAt(pos)) return false;
        if (!mc.level.getBlockState(pos).isAir()) return false;
        if (pos.getX() == mc.player.getBlockX() && pos.getZ() == mc.player.getBlockZ()
                && (pos.getY() == mc.player.getBlockY() || pos.getY() == mc.player.getBlockY() + 1)) {
            return false;
        }
        if (villager != null && pos.getX() == villager.getBlockX() && pos.getZ() == villager.getBlockZ()
                && (pos.getY() == villager.getBlockY() || pos.getY() == villager.getBlockY() + 1)) {
            return false;
        }
        mutPos2.set(pos.getX(), pos.getY() - 1, pos.getZ());
        BlockState below = mc.level.getBlockState(mutPos2);
        return !below.isAir() && below.blocksMotion();
    }

    // ==================== TARGET MATCHING ====================

    private List<ActiveGachaTarget> collectActiveTargets(ModConfig cfg) {
        List<ActiveGachaTarget> out = new ArrayList<>();
        String activeProf = AutoGachaLogic.normalizeProfessionId(cfg.presetAutoGachaProfession);

        for (String rawTok : cfg.presetAutoGachaTargetRules) {
            if (rawTok == null || rawTok.isBlank()) continue;
            int at = rawTok.lastIndexOf('@');
            String baseId = (at > 0) ? rawTok.substring(0, at) : rawTok;
            VillagerTradeCatalog.GachaRule gr = VillagerTradeCatalog.getGachaRule(baseId);
            if (gr == null) continue;
            if (gr.category() == VillagerTradeCatalog.GachaCategory.VANILLA && !activeProf.equals(gr.professionId())) {
                continue;
            }
            AutoGachaLogic.EncodedTarget enc = AutoGachaLogic.parseTargetToken(rawTok, gr.maxLevel());
            String lbl = gr.hasLevel()
                    ? (gr.baseName() + " " + VillagerTradeCatalog.toRoman(enc.level()))
                    : gr.baseName();
            out.add(new ActiveGachaTarget(gr, enc.level(), null, lbl));
        }

        if (cfg.presetAutoGachaCustomTargets != null && !cfg.presetAutoGachaCustomTargets.isBlank()) {
            for (String part : cfg.presetAutoGachaCustomTargets.split("[,;\\n\\r]+")) {
                String t = part.trim();
                if (!t.isEmpty()) {
                    out.add(new ActiveGachaTarget(null, 1, t, t));
                }
            }
        }
        return out;
    }

    private boolean offerMatchesTarget(MerchantOffer offer, ActiveGachaTarget target, int maxEmerald) {
        ItemStack result = offer.getResult();
        if (result == null || result.isEmpty()) {
            return false;
        }
        int emCost = extractEmeraldCost(offer);
        String hoverName = result.getHoverName().getString();
        List<String> loreLines = extractLoreStrings(result);

        if (target.rule() == null) {
            return AutoGachaLogic.matchesAeItemText(hoverName, loreLines, target.customKeyword(), emCost, maxEmerald);
        }

        VillagerTradeCatalog.GachaRule gr = target.rule();
        return switch (gr.category()) {
            case VANILLA -> {
                VillagerTradeCatalog.TradeRule tr = VillagerTradeCatalog.getRule(gr.tradeRuleId());
                if (tr == null) yield false;
                ItemStack costA = offer.getCostA();
                boolean pairMatch = costA.is(tr.inputItem()) && result.is(tr.outputItem());
                if (!tr.isEnchantedBookRule()) {
                    yield AutoGachaLogic.matchesTargetOffer(false, null, 0, pairMatch, emCost, maxEmerald, null, 0);
                }
                ItemEnchantments stored = result.get(DataComponents.STORED_ENCHANTMENTS);
                if (stored != null && !stored.isEmpty()) {
                    for (var entry : stored.entrySet()) {
                        Holder<Enchantment> holder = entry.getKey();
                        int lvl = entry.getIntValue();
                        if (AutoGachaLogic.matchesTargetOffer(
                                true, tr.enchantmentId(), target.targetLevel(),
                                pairMatch, emCost, maxEmerald, holder.getRegisteredName(), lvl)) {
                            yield true;
                        }
                    }
                }
                yield result.is(Items.ENCHANTED_BOOK) && AutoGachaLogic.matchesAeBookText(
                        hoverName, loreLines, gr.baseName(), target.targetLevel(), emCost, maxEmerald);
            }
            case AE_BOOK -> AutoGachaLogic.matchesAeBookText(
                    hoverName, loreLines, gr.baseName(), target.targetLevel(), emCost, maxEmerald);
            case AE_SCROLL -> AutoGachaLogic.matchesAeItemText(
                    hoverName, loreLines, gr.matchKeyword(), emCost, maxEmerald);
        };
    }

    private List<String> extractLoreStrings(ItemStack st) {
        List<String> out = new ArrayList<>();
        ItemLore lore = st.get(DataComponents.LORE);
        if (lore != null && !lore.lines().isEmpty()) {
            for (Component c : lore.lines()) {
                if (c != null) out.add(c.getString());
            }
        }
        return out;
    }

    // ==================== MOVEMENT & WORLD HELPERS ====================

    private void moveHorizontallyToward(Minecraft mc, double tx, double tz, double stopTol) {
        double dx = tx - mc.player.getX();
        double dz = tz - mc.player.getZ();
        double dist = Math.hypot(dx, dz);
        if (dist <= stopTol) {
            releaseKeys(mc, false);
            return;
        }
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        mc.player.setYRot(yaw);
        mc.player.setXRot(22.0F);
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        mc.options.keyUp.setDown(true);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        keysControlled = true;
    }

    private ItemEntity findDroppedWorkstation(Minecraft mc, Item wsItem) {
        ItemEntity best = null;
        double bestDistSq = 6.5 * 6.5;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity ie) || ie.isRemoved() || !ie.isAlive()) continue;
            ItemStack st = ie.getItem();
            if (st.isEmpty() || !st.is(wsItem)) continue;
            double dSq = ie.distanceToSqr(mc.player);
            if (dSq < bestDistSq) {
                bestDistSq = dSq;
                best = ie;
            }
        }
        return best;
    }

    private void transitionState(GachaState next, long now, long delayMs) {
        this.state = next;
        this.stateStartMs = now;
        this.nextActionMs = now + Math.max(0L, delayMs);
    }

    private void aimAtPoint(Minecraft mc, double tx, double ty, double tz) {
        AutoGachaLogic.AimAngles ang = AutoGachaLogic.computeAimAngles(
                mc.player.getX(), mc.player.getEyeY(), mc.player.getZ(), tx, ty, tz);
        mc.player.setYRot(ang.yaw());
        mc.player.setXRot(ang.pitch());
    }

    private void triggerRightClick(Minecraft mc) {
        boolean mouseGrabbed = (mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed());
        if (mouseGrabbed && mc.getWindow() != null) {
            long handle = mc.getWindow().handle();
            MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
            injectingClick = true;
            try {
                invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(GLFW.GLFW_MOUSE_BUTTON_RIGHT, 0), GLFW.GLFW_PRESS);
                invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(GLFW.GLFW_MOUSE_BUTTON_RIGHT, 0), GLFW.GLFW_RELEASE);
            } finally {
                injectingClick = false;
            }
        } else {
            mc.options.keyUse.setDown(true);
            keysControlled = true;
        }
    }

    private void releaseKeys(Minecraft mc, boolean force) {
        if (!force && !keysControlled) return;
        keysControlled = false;
        if (mc != null && mc.options != null) {
            mc.options.keyAttack.setDown(false);
            mc.options.keyUse.setDown(false);
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
        }
    }

    private Villager getTrackedVillager(Minecraft mc) {
        if (mc == null || mc.level == null || targetVillagerId < 0) return null;
        Entity e = mc.level.getEntity(targetVillagerId);
        if (e instanceof Villager v && v.isAlive() && !v.isRemoved() && v.distanceToSqr(mc.player) <= 12.0 * 12.0) {
            return v;
        }
        return null;
    }

    private String getVillagerProfession(Villager v) {
        if (v == null) return "none";
        try {
            return AutoGachaLogic.normalizeProfessionId(v.getVillagerData().profession().getRegisteredName());
        } catch (Exception e) {
            return "none";
        }
    }

    private int getVillagerLevel(Villager v) {
        if (v == null) return 1;
        try {
            return v.getVillagerData().level();
        } catch (Exception e) {
            return 1;
        }
    }

    private int extractEmeraldCost(MerchantOffer offer) {
        int total = 0;
        if (offer.getCostA().is(Items.EMERALD)) total += offer.getCostA().getCount();
        if (offer.getCostB().is(Items.EMERALD)) total += offer.getCostB().getCount();
        return total;
    }

    private boolean canAffordOffer(Minecraft mc, MerchantMenu menu, MerchantOffer offer) {
        if (offer == null || offer.isOutOfStock()) return false;
        ItemStack costA = offer.getCostA();
        ItemStack costB = offer.getCostB();
        if (!costA.isEmpty() && countItemInPlayerAndMerchant(mc, menu, costA.getItem()) < costA.getCount()) return false;
        if (!costB.isEmpty()) {
            int needB = costB.getCount();
            if (!costA.isEmpty() && costA.is(costB.getItem())) needB += costA.getCount();
            if (countItemInPlayerAndMerchant(mc, menu, costB.getItem()) < needB) return false;
        }
        return true;
    }

    private int countItemInPlayerAndMerchant(Minecraft mc, MerchantMenu menu, Item target) {
        int total = 0;
        Inventory inv = mc.player.getInventory();
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(target)) total += st.getCount();
        }
        for (int s = 0; s <= 1; s++) {
            ItemStack st = menu.getSlot(s).getItem();
            if (!st.isEmpty() && st.is(target)) total += st.getCount();
        }
        return total;
    }

    private void selectOffer(Minecraft mc, MerchantMenu menu, int offerIndex) {
        menu.setSelectionHint(offerIndex);
        menu.tryMoveItems(offerIndex);
        if (mc.player != null && mc.player.connection != null) {
            mc.player.connection.send(new ServerboundSelectTradePacket(offerIndex));
        }
    }

    private boolean hasWorkstationInHotbarOrInv(Inventory inv, Item wsItem) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(wsItem)) return true;
        }
        return false;
    }

    private boolean pullWorkstationFromInventoryToHotbar(Minecraft mc, Item wsItem) {
        if (mc == null || mc.player == null || mc.gameMode == null || mc.player.inventoryMenu == null) {
            return false;
        }
        Inventory inv = mc.player.getInventory();
        int srcInvSlot = -1;
        for (int i = 9; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(wsItem)) {
                srcInvSlot = i;
                break;
            }
        }
        if (srcInvSlot < 0) {
            return false;
        }
        int targetHotbar = -1;
        for (int h = 0; h < 9; h++) {
            if (inv.getItem(h).isEmpty()) {
                targetHotbar = h;
                break;
            }
        }
        if (targetHotbar < 0) {
            int toolSlot = findBestBreakToolSlot(inv, AutoGachaLogic.isWoodWorkstation(ModConfig.get().presetAutoGachaProfession));
            targetHotbar = (toolSlot == 8) ? 7 : 8;
        }
        int containerId = mc.player.inventoryMenu.containerId;
        int hotbarMenuSlot = 36 + targetHotbar;
        try {
            mc.gameMode.handleContainerInput(containerId, srcInvSlot, 0, ContainerInput.PICKUP, mc.player);
            mc.gameMode.handleContainerInput(containerId, hotbarMenuSlot, 0, ContainerInput.PICKUP, mc.player);
            if (!mc.player.inventoryMenu.getCarried().isEmpty()) {
                mc.gameMode.handleContainerInput(containerId, srcInvSlot, 0, ContainerInput.PICKUP, mc.player);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private int findItemInHotbar(Inventory inv, Item target) {
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(target)) return i;
        }
        return -1;
    }

    private int findBestBreakToolSlot(Inventory inv, boolean wantAxe) {
        int bestSlot = -1;
        int bestTier = -1;
        for (int i = 0; i < 9; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            Item it = st.getItem();
            int tier = wantAxe ? getAxeTier(it) : getPickaxeTier(it);
            if (tier > bestTier) {
                bestTier = tier;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    private int getAxeTier(Item it) {
        if (it == Items.NETHERITE_AXE) return 6;
        if (it == Items.DIAMOND_AXE) return 5;
        if (it == Items.IRON_AXE) return 4;
        if (it == Items.GOLDEN_AXE) return 3;
        if (it == Items.STONE_AXE) return 2;
        if (it == Items.WOODEN_AXE) return 1;
        return -1;
    }

    private int getPickaxeTier(Item it) {
        if (it == Items.NETHERITE_PICKAXE) return 6;
        if (it == Items.DIAMOND_PICKAXE) return 5;
        if (it == Items.IRON_PICKAXE) return 4;
        if (it == Items.GOLDEN_PICKAXE) return 3;
        if (it == Items.STONE_PICKAXE) return 2;
        if (it == Items.WOODEN_PICKAXE) return 1;
        return -1;
    }

    private void debugLog(ModConfig cfg, String msg, boolean isStart) {
        if (cfg == null || !cfg.presetAutoGachaDebugLog) return;
        String line = "[" + LocalTime.now().format(LOG_TIME_FMT) + "] " + msg;
        try {
            Path logFile = ModConfig.getConfigDir().resolve("autogacha.log");
            Files.createDirectories(logFile.getParent());
            if (isStart && Files.exists(logFile) && Files.size(logFile) > 131_072L) {
                Files.writeString(logFile, line + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } else {
                Files.writeString(logFile, line + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (Exception ignored) {
        }
    }
}
