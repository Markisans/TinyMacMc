package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.sounds.SoundEvents;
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
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * Automatic Villager Trade Gacha Engine v2 (TinyMacGz v1.13.0):
 * - Two workstation modes: WITH_TELEPATHY (fast in-place) & WITHOUT_TELEPATHY (auto-walks to collect dropped workstation & returns to anchor).
 * - Full Vanilla level-aware rules + AdvancedEnchantments (AE) Custom Enchant Books (e.g. Carrot Planter III)
 *   + AE Scrolls/Trackers (Ultimate/Elite/Black/White Scroll, BlockTrak, etc.) + Custom Keyword Targets.
 */
public class AutoGachaManager {
    private static final AutoGachaManager INSTANCE = new AutoGachaManager();
    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private enum GachaState {
        IDLE,
        LOCATE_TARGETS,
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
    private double anchorX = 0.0;
    private double anchorZ = 0.0;
    private boolean hasAnchor = false;
    private int attempts = 0;

    private long stateStartMs = 0L;
    private long nextActionMs = 0L;
    private int lockOfferIndex = -1;
    private int lockUsesBefore = -1;
    private int lockAttempts = 0;
    private String matchedRuleLabel = "";
    private int matchedEmeraldCost = 0;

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
        hasAnchor = false;
        lockOfferIndex = -1;
        lockUsesBefore = -1;
        lockAttempts = 0;
    }

    public void stop(Minecraft mc, String message, boolean ringBell) {
        releaseKeys(mc, true);
        state = GachaState.IDLE;
        targetVillagerId = -1;
        hasAnchor = false;
        lockOfferIndex = -1;
        lockUsesBefore = -1;
        lockAttempts = 0;

        ModConfig cfg = ModConfig.get();
        if (cfg.presetAutoGachaEnabled) {
            cfg.presetAutoGachaEnabled = false;
            ModConfig.save();
        }
        if (mc != null && mc.player != null && message != null && !message.isEmpty()) {
            mc.player.sendOverlayMessage(Component.literal(message));
        }
        if (ringBell && mc != null && mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BELL_BLOCK, 1.15F, 2.0F));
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

        if (pausedByEating || (mc.screen != null && !(mc.screen instanceof MerchantScreen))) {
            releaseKeys(mc, false);
            return;
        }

        long now = System.currentTimeMillis();
        if (state == GachaState.IDLE) {
            this.attempts = 0;
            this.targetVillagerId = -1;
            this.hasAnchor = false;
            this.lockOfferIndex = -1;
            this.state = GachaState.LOCATE_TARGETS;
            this.stateStartMs = now;
            this.nextActionMs = now;
            debugLog(cfg, "=== GACHA v2 START | mode=" + cfg.presetAutoGachaTelepathyMode
                    + " prof=" + cfg.presetAutoGachaProfession
                    + " rules=" + cfg.presetAutoGachaTargetRules.size()
                    + " custom='" + cfg.presetAutoGachaCustomTargets + "'"
                    + " maxEm=" + cfg.presetAutoGachaMaxEmerald + " ===", true);
        }

        switch (state) {
            case LOCATE_TARGETS -> tickLocateTargets(mc, cfg, now);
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

        this.anchorX = mc.player.getX();
        this.anchorZ = mc.player.getZ();
        this.hasAnchor = true;

        Villager foundVillager = null;
        if (mc.crosshairPickEntity instanceof Villager v && v.isAlive() && !v.isBaby()
                && v.distanceToSqr(mc.player) <= 4.5 * 4.5) {
            foundVillager = v;
        } else {
            double bestDistSq = 4.5 * 4.5;
            for (Entity e : mc.level.entitiesForRendering()) {
                if (!(e instanceof Villager v) || !v.isAlive() || v.isRemoved() || v.isBaby()) {
                    continue;
                }
                double dSq = v.distanceToSqr(mc.player);
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    foundVillager = v;
                }
            }
        }
        if (foundVillager == null) {
            stop(mc, "§c✦ Auto Gacha berhenti: Tidak ada Villager dewasa dalam radius 4.5 blok!", false);
            return;
        }
        this.targetVillagerId = foundVillager.getId();

        Block targetBlock = VillagerTradeCatalog.getWorkstationBlock(cfg.presetAutoGachaProfession);
        Item targetItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        BlockPos foundWsPos = findExistingWorkstationNear(mc, foundVillager, targetBlock);

        if (foundWsPos == null) {
            if (mc.hitResult instanceof BlockHitResult bhr && bhr.getType() == HitResult.Type.BLOCK) {
                BlockPos hitPos = bhr.getBlockPos();
                BlockState hitSt = mc.level.getBlockState(hitPos);
                if (hitSt.is(targetBlock)) {
                    foundWsPos = hitPos;
                } else {
                    BlockPos placeCand = hitPos.relative(bhr.getDirection());
                    if (isValidPlaceSpot(mc, placeCand)) {
                        foundWsPos = placeCand;
                    }
                }
            }
        }
        if (foundWsPos == null) {
            foundWsPos = findPlaceableSpotNearVillager(mc, foundVillager);
        }
        if (foundWsPos == null) {
            stop(mc, "§c✦ Auto Gacha berhenti: Tidak menemukan blok kosong untuk meletakkan "
                    + VillagerTradeCatalog.getWorkstationDisplayName(cfg.presetAutoGachaProfession) + "!", false);
            return;
        }

        this.workstationX = foundWsPos.getX();
        this.workstationY = foundWsPos.getY();
        this.workstationZ = foundWsPos.getZ();

        mutPos.set(workstationX, workstationY, workstationZ);
        boolean wsAlreadyPlaced = mc.level.getBlockState(mutPos).is(targetBlock);
        if (!wsAlreadyPlaced && findItemInHotbar(mc.player.getInventory(), targetItem) < 0) {
            stop(mc, "§c✦ Auto Gacha berhenti: Taruh " + VillagerTradeCatalog.getWorkstationDisplayName(cfg.presetAutoGachaProfession)
                    + " di hotbar (slot 1–9)!", false);
            return;
        }

        debugLog(cfg, "Locked villagerId=" + targetVillagerId + " ws=(" + workstationX + "," + workstationY + "," + workstationZ
                + ") anchor=(" + String.format("%.2f,%.2f", anchorX, anchorZ) + ") targets=" + targets.size(), false);

        if (wsAlreadyPlaced) {
            String curProf = getVillagerProfession(foundVillager);
            if (curProf.equals(AutoGachaLogic.normalizeProfessionId(cfg.presetAutoGachaProfession))) {
                transitionState(GachaState.OPEN_MERCHANT, now, 100L);
            } else {
                transitionState(GachaState.WAIT_PROFESSION, now, 100L);
            }
        } else {
            transitionState(GachaState.PLACE_WORKSTATION, now, 80L);
        }
    }

    private void tickPlaceWorkstation(Minecraft mc, ModConfig cfg, long now) {
        Villager villager = getTrackedVillager(mc);
        if (villager == null) {
            stop(mc, "§c✦ Auto Gacha berhenti: Villager target hilang / menjauh!", true);
            return;
        }

        Block targetBlock = VillagerTradeCatalog.getWorkstationBlock(cfg.presetAutoGachaProfession);
        mutPos.set(workstationX, workstationY, workstationZ);
        if (mc.level.getBlockState(mutPos).is(targetBlock)) {
            releaseKeys(mc, false);
            attempts++;
            transitionState(GachaState.WAIT_PROFESSION, now, Math.max(120L, cfg.presetAutoGachaDelayMs));
            return;
        }

        if ((now - stateStartMs) > 4500L) {
            stop(mc, "§c✦ Auto Gacha berhenti: Gagal meletakkan workstation (terhalang / di luar jangkauan)!", true);
            return;
        }

        Item wsItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        int wsSlot = findItemInHotbar(mc.player.getInventory(), wsItem);
        if (wsSlot < 0 && pullWorkstationFromInventoryToHotbar(mc, wsItem)) {
            nextActionMs = now + 150L;
            return;
        }
        if (wsSlot < 0) {
            // In WITHOUT_TELEPATHY mode, try collecting dropped workstation first before giving up!
            if ("WITHOUT_TELEPATHY".equals(cfg.presetAutoGachaTelepathyMode)
                    && findDroppedWorkstation(mc, wsItem) != null) {
                transitionState(GachaState.COLLECT_WORKSTATION, now, 50L);
                return;
            }
            if ((now - stateStartMs) > 2200L) {
                stop(mc, "§c✦ Auto Gacha berhenti: " + VillagerTradeCatalog.getWorkstationDisplayName(cfg.presetAutoGachaProfession)
                        + " habis di hotbar!", true);
            }
            return;
        }
        if (mc.player.getInventory().getSelectedSlot() != wsSlot) {
            mc.player.getInventory().setSelectedSlot(wsSlot);
        }

        aimAtPoint(mc, workstationX + 0.5, workstationY - 0.02, workstationZ + 0.5);
        if (now >= nextActionMs) {
            triggerRightClick(mc);
            nextActionMs = now + Math.max(180L, cfg.presetAutoGachaDelayMs);
        }
    }

    private void tickWaitProfession(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, false);
        Villager villager = getTrackedVillager(mc);
        if (villager == null) {
            stop(mc, "§c✦ Auto Gacha berhenti: Villager target hilang!", true);
            return;
        }

        String wantProf = AutoGachaLogic.normalizeProfessionId(cfg.presetAutoGachaProfession);
        String curProf = getVillagerProfession(villager);
        if (wantProf.equals(curProf)) {
            transitionState(GachaState.OPEN_MERCHANT, now, Math.max(80L, cfg.presetAutoGachaDelayMs / 2L));
            return;
        }

        if ((now - stateStartMs) > 4500L) {
            debugLog(cfg, "Timeout waiting for profession '" + wantProf + "' (current='" + curProf + "') -> break & retry.", false);
            transitionState(GachaState.BREAK_WORKSTATION, now, 100L);
        }
    }

    private void tickOpenMerchant(Minecraft mc, ModConfig cfg, long now) {
        if (mc.screen instanceof MerchantScreen) {
            releaseKeys(mc, false);
            transitionState(GachaState.INSPECT_OFFERS, now, Math.max(100L, cfg.presetAutoGachaDelayMs / 2L));
            return;
        }

        Villager villager = getTrackedVillager(mc);
        if (villager == null) {
            stop(mc, "§c✦ Auto Gacha berhenti: Villager target hilang!", true);
            return;
        }
        if ((now - stateStartMs) > 4000L) {
            transitionState(GachaState.BREAK_WORKSTATION, now, 100L);
            return;
        }

        aimAtPoint(mc, villager.getX(), villager.getY() + 1.15, villager.getZ());
        if (now >= nextActionMs) {
            triggerRightClick(mc);
            nextActionMs = now + Math.max(220L, cfg.presetAutoGachaDelayMs);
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
            if ((now - stateStartMs) > 2000L) {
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
            this.lockOfferIndex = matchIdx;
            this.matchedRuleLabel = matchedTarget.displayLabel();
            this.matchedEmeraldCost = matchedPrice;
            String priceStr = matchedPrice > 0 ? (" (" + matchedPrice + " Emerald)") : "";
            debugLog(cfg, "MATCH FOUND at #" + attempts + ": " + matchedRuleLabel + priceStr, false);

            if (!cfg.presetAutoGachaAutoLock) {
                stop(mc, "§a✔ GACHA DAPAT #" + attempts + ": " + matchedRuleLabel + priceStr + "!", true);
                return;
            }

            MerchantOffer offer = offers.get(matchIdx);
            if (!canAffordOffer(mc, menu, offer)) {
                stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + priceStr + "! §e(Bahan kurang — beli manual utk kunci!)", true);
                return;
            }

            this.lockUsesBefore = offer.getUses();
            this.lockAttempts = 0;
            selectOffer(mc, menu, matchIdx);
            transitionState(GachaState.LOCK_TRADE, now, Math.max(120L, cfg.presetAutoGachaDelayMs));
            return;
        }

        debugLog(cfg, "Roll #" + attempts + " miss (" + offers.size() + " offers) -> reroll.", false);
        transitionState(GachaState.CLOSE_MERCHANT, now, Math.max(60L, cfg.presetAutoGachaDelayMs / 2L));
    }

    private void tickLockTrade(Minecraft mc, ModConfig cfg, long now) {
        if (!(mc.screen instanceof MerchantScreen merchantScreen)) {
            stop(mc, "§a✔ GACHA TERKUNCI #" + attempts + ": " + matchedRuleLabel + "!", true);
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
            debugLog(cfg, "LOCKED SUCCESS: " + matchedRuleLabel + priceStr + " after " + attempts + " rolls.", false);
            mc.player.closeContainer();
            stop(mc, "§a✔ GACHA TERKUNCI #" + attempts + ": " + matchedRuleLabel + priceStr + "!", true);
            return;
        }

        if (lockAttempts >= 5) {
            stop(mc, "§a✔ GACHA DAPAT: " + matchedRuleLabel + " — §eKlik hasil trade untuk mengunci!", true);
            return;
        }

        ItemStack resultSlot = menu.getSlot(2).getItem();
        if (resultSlot.isEmpty()) {
            selectOffer(mc, menu, lockOfferIndex);
            nextActionMs = now + Math.max(120L, cfg.presetAutoGachaDelayMs);
            lockAttempts++;
            return;
        }

        try {
            mc.gameMode.handleContainerInput(menu.containerId, 2, 0, ContainerInput.QUICK_MOVE, mc.player);
        } catch (Exception ignored) {
        }
        lockAttempts++;
        nextActionMs = now + Math.max(180L, cfg.presetAutoGachaDelayMs);
    }

    private void tickCloseMerchant(Minecraft mc, ModConfig cfg, long now) {
        if (mc.screen instanceof MerchantScreen) {
            mc.player.closeContainer();
            nextActionMs = now + Math.max(100L, cfg.presetAutoGachaDelayMs / 2L);
            return;
        }
        if (now >= nextActionMs) {
            transitionState(GachaState.BREAK_WORKSTATION, now, 60L);
        }
    }

    private void tickBreakWorkstation(Minecraft mc, ModConfig cfg, long now) {
        Block targetBlock = VillagerTradeCatalog.getWorkstationBlock(cfg.presetAutoGachaProfession);
        mutPos.set(workstationX, workstationY, workstationZ);
        BlockState st = mc.level.getBlockState(mutPos);
        if (st.isAir() || !st.is(targetBlock)) {
            releaseKeys(mc, false);
            boolean withTelepathy = "WITH_TELEPATHY".equals(cfg.presetAutoGachaTelepathyMode);
            if (withTelepathy) {
                transitionState(GachaState.WAIT_UNEMPLOYED, now, Math.max(160L, cfg.presetAutoGachaDelayMs));
            } else {
                // WITHOUT_TELEPATHY: walk/move to collect the dropped workstation ItemEntity then return to anchor!
                transitionState(GachaState.COLLECT_WORKSTATION, now, 120L);
            }
            return;
        }

        if ((now - stateStartMs) > 8000L) {
            stop(mc, "§c✦ Auto Gacha berhenti: Gagal menghancurkan workstation terlalu lama!", true);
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
    }

    /**
     * WITHOUT_TELEPATHY mode: moves toward the dropped workstation ItemEntity until collected into hotbar.
     */
    private void tickCollectWorkstation(Minecraft mc, ModConfig cfg, long now) {
        Item wsItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        if (findItemInHotbar(mc.player.getInventory(), wsItem) < 0) {
            pullWorkstationFromInventoryToHotbar(mc, wsItem);
        }
        boolean inHotbar = findItemInHotbar(mc.player.getInventory(), wsItem) >= 0;
        ItemEntity drop = findDroppedWorkstation(mc, wsItem);

        if (inHotbar && drop == null) {
            releaseKeys(mc, false);
            if (hasAnchor && Math.hypot(anchorX - mc.player.getX(), anchorZ - mc.player.getZ()) > 0.45) {
                transitionState(GachaState.RETURN_TO_ANCHOR, now, 40L);
            } else {
                transitionState(GachaState.WAIT_UNEMPLOYED, now, 100L);
            }
            return;
        }

        if ((now - stateStartMs) > 4500L) {
            releaseKeys(mc, false);
            if (inHotbar) {
                transitionState(GachaState.RETURN_TO_ANCHOR, now, 40L);
            } else {
                stop(mc, "§c✦ Auto Gacha (No-Telepathy) berhenti: Gagal memungut workstation!", true);
            }
            return;
        }

        double tx = (drop != null) ? drop.getX() : (workstationX + 0.5);
        double tz = (drop != null) ? drop.getZ() : (workstationZ + 0.5);
        moveHorizontallyToward(mc, tx, tz, 0.35);
    }

    /**
     * WITHOUT_TELEPATHY mode: glides cleanly back to the original anchor standing spot before placing workstation.
     */
    private void tickReturnToAnchor(Minecraft mc, ModConfig cfg, long now) {
        if (!hasAnchor) {
            releaseKeys(mc, false);
            transitionState(GachaState.WAIT_UNEMPLOYED, now, 60L);
            return;
        }
        double dist = Math.hypot(anchorX - mc.player.getX(), anchorZ - mc.player.getZ());
        if (dist <= 0.38 || (now - stateStartMs) > 3200L) {
            releaseKeys(mc, false);
            transitionState(GachaState.WAIT_UNEMPLOYED, now, 80L);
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
            stop(mc, "§c✦ Auto Gacha berhenti: Villager target hilang!", true);
            return;
        }

        Item wsItem = VillagerTradeCatalog.getWorkstationItem(cfg.presetAutoGachaProfession);
        if (findItemInHotbar(mc.player.getInventory(), wsItem) < 0) {
            pullWorkstationFromInventoryToHotbar(mc, wsItem);
        }
        boolean hasWsItem = findItemInHotbar(mc.player.getInventory(), wsItem) >= 0;
        String curProf = getVillagerProfession(villager);

        if (hasWsItem && ("none".equals(curProf) || (now - stateStartMs) > 2200L)) {
            transitionState(GachaState.PLACE_WORKSTATION, now, Math.max(80L, cfg.presetAutoGachaDelayMs / 2L));
            return;
        }

        if (!hasWsItem && "WITHOUT_TELEPATHY".equals(cfg.presetAutoGachaTelepathyMode)
                && findDroppedWorkstation(mc, wsItem) != null) {
            transitionState(GachaState.COLLECT_WORKSTATION, now, 40L);
            return;
        }

        if ((now - stateStartMs) > 4500L) {
            if (!hasWsItem) {
                stop(mc, "§c✦ Auto Gacha berhenti: Workstation belum terpungut kembali ke hotbar!", true);
            } else {
                transitionState(GachaState.PLACE_WORKSTATION, now, 100L);
            }
        }
    }

    // ==================== TARGET MATCHING (VANILLA + AE BOOKS + AE SCROLLS + CUSTOM) ====================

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

        // Optional user-typed custom targets (comma-separated, e.g. "Carrot Planter III, Ultimate Scroll")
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
            // Custom user keyword match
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
                // Fallback if server encodes vanilla book name in HoverName/Lore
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
        mc.player.setXRot(25.0F);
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
        if (e instanceof Villager v && v.isAlive() && !v.isRemoved() && v.distanceToSqr(mc.player) <= 8.0 * 8.0) {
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

    private BlockPos findExistingWorkstationNear(Minecraft mc, Villager villager, Block targetBlock) {
        int vx = villager.getBlockX();
        int vy = villager.getBlockY();
        int vz = villager.getBlockZ();
        double eyeX = mc.player.getX();
        double eyeY = mc.player.getEyeY();
        double eyeZ = mc.player.getZ();
        BlockPos best = null;
        double bestDistSq = 4.2 * 4.2;

        for (int dx = -3; dx <= 3; dx++) {
            for (int dy = -1; dy <= 2; dy++) {
                for (int dz = -3; dz <= 3; dz++) {
                    mutPos.set(vx + dx, vy + dy, vz + dz);
                    if (!mc.level.hasChunkAt(mutPos)) continue;
                    if (!mc.level.getBlockState(mutPos).is(targetBlock)) continue;
                    double px = mutPos.getX() + 0.5 - eyeX;
                    double py = mutPos.getY() + 0.5 - eyeY;
                    double pz = mutPos.getZ() + 0.5 - eyeZ;
                    double dSq = px * px + py * py + pz * pz;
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
        int vx = villager.getBlockX();
        int vy = villager.getBlockY();
        int vz = villager.getBlockZ();
        double eyeX = mc.player.getX();
        double eyeY = mc.player.getEyeY();
        double eyeZ = mc.player.getZ();
        BlockPos best = null;
        double bestDistSq = 3.9 * 3.9;

        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (dx == 0 && dz == 0) continue;
                mutPos.set(vx + dx, vy, vz + dz);
                if (!isValidPlaceSpot(mc, mutPos)) continue;
                double px = mutPos.getX() + 0.5 - eyeX;
                double py = mutPos.getY() + 0.5 - eyeY;
                double pz = mutPos.getZ() + 0.5 - eyeZ;
                double dSq = px * px + py * py + pz * pz;
                if (dSq < bestDistSq) {
                    bestDistSq = dSq;
                    best = mutPos.immutable();
                }
            }
        }
        return best;
    }

    private boolean isValidPlaceSpot(Minecraft mc, BlockPos pos) {
        if (mc == null || mc.level == null || !mc.level.hasChunkAt(pos)) return false;
        if (!mc.level.getBlockState(pos).isAir()) return false;
        mutPos2.set(pos.getX(), pos.getY() - 1, pos.getZ());
        BlockState below = mc.level.getBlockState(mutPos2);
        return !below.isAir() && below.blocksMotion();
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

    // CHANGED: If dropped workstation was picked up into upper inventory (slots 9..35), move it to a non-tool hotbar slot automatically!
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
        // Choose an empty hotbar slot first, otherwise slot 8 (avoiding axe/pickaxe slots)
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
        // In player InventoryMenu: slots 9..35 map directly to 9..35, hotbar 0..8 map to 36..44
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
