package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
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
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Dual-mode Auto Trade Villager engine v2.3.0:
 * - MANUAL mode: Player walks & opens Villager GUI manually; mod auto-trades configured target rules (and supports manual offer click).
 * - AUTO (Otomatis) mode: Full autonomous multi-floor trading hall engine:
 *   1. Detects all target-profession villagers across current floor + upper/lower floors (+-24 Y, 32 XZ).
 *   2. Races ClearLag to vacuum floating target input items inside the hall zone (within 5 blocks of outermost villagers).
 *   3. Restocks target input items from accessible hall containers (Chest/Trapped Chest/Barrel/Shulker Box within 5 blocks of outermost villagers),
 *      automatically ignoring containers blocked by walls or closed doors.
 *   4. Traverses floors to trade with every ready villager until no target items remain or all villagers are restock-locked, then rings completion bell.
 */
public class AutoTradeManager {
    private static final AutoTradeManager INSTANCE = new AutoTradeManager();
    private static final double HALL_SCAN_XZ = 32.0;
    private static final double HALL_SCAN_Y = 24.0;

    private enum AutoState {
        IDLE,
        DECIDE,
        VACUUM_LOOT,
        MOVE_TO_CONTAINER,
        OPEN_CONTAINER,
        LOOT_CONTAINER,
        MOVE_TO_EMERALD_SHULKER,
        OPEN_EMERALD_SHULKER,
        DEPOSIT_EMERALD_SHULKER,
        MOVE_TO_VILLAGER,
        OPEN_VILLAGER,
        TRADE_IN_MERCHANT,
        TRANSIT_VERTICAL
    }

    private final Random random = new Random();

    private MerchantScreen trackedScreen = null;
    private String openedVillagerProfessionId = null;
    private boolean selectingInternally = false;
    private int activeOfferIndex = -1;
    private boolean awaitingQuickMove = false;
    private boolean autoFinishedScreen = false;
    private long nextActionMs = 0L;

    private int totalTradesExecuted = 0;
    private int sessionTotalTrades = 0;
    private int lastObservedUses = -1;
    private int unchangedAttempts = 0;
    // CHANGED (v2.3.4): Counts consecutive empty Result-slot ticks to trigger direct Slot-0 top-up & prevent infinite freeze
    private int emptyResultRetries = 0;
    private final Set<Integer> blockedOffers = new HashSet<>();
    private int manualClickedOfferIndex = -1;

    private AutoState autoState = AutoState.IDLE;
    private boolean keysControlled = false;
    private long autoStateStartMs = 0L;
    private long autoActionCooldownMs = 0L;
    private long lastProgressMs = 0L;
    private double bestProgressDist = Double.POSITIVE_INFINITY;

    private int targetLootEntityId = -1;
    private BlockPos targetContainerPos = null;
    private BlockPos targetStandPos = null;
    private int targetVillagerId = -1;

    private BlockPos transitShaftPos = null;
    private double transitTargetY = 0.0;
    private double transitDestX = 0.0;
    private double transitDestZ = 0.0;
    private AutoState transitReturnState = AutoState.DECIDE;
    // CHANGED (v2.3.5): Auto /fly activation & liftoff ticks for multi-floor trading halls
    private int flyCmdAttempts = 0;
    private long lastFlyCmdMs = 0L;
    private int flyLiftoffTicks = 0;
    private boolean transitAlignedToShaft = false;
    // CHANGED (v2.3.7): Lightweight 2D BFS waypoints so player walks cleanly around Lime Shulker Boxes & corridor obstacles
    private final List<BlockPos> corridorWaypoints = new ArrayList<>();
    private int corridorWpIdx = 0;

    private final Set<Long> exhaustedContainers = new HashSet<>();
    private final Set<Long> inaccessibleContainers = new HashSet<>();
    // CHANGED (v2.3.3): Tracks Lime Shulker Boxes that are already full of Emeralds
    private final Set<Long> fullEmeraldShulkers = new HashSet<>();
    private int depositNoChangeTicks = 0;
    private final Set<Integer> restockLockedVillagers = new HashSet<>();
    // CHANGED (v2.3.5): Short cooldown for temporarily unreachable villagers (NEVER falsely marks them restock-locked!)
    private final Map<Integer, Long> tempSkippedVillagersUntil = new HashMap<>();
    private final Map<Integer, Long> skippedLootUntil = new HashMap<>();
    // CHANGED (v2.3.1): Prevents infinite open-close loop when bag only holds a partial stack (e.g. 10 sticks < 32 needed)
    private boolean needRestockBecauseInsufficient = false;
    private int inventoryTargetCountBeforeRestock = 0;

    private final BlockPos.MutableBlockPos mutA = new BlockPos.MutableBlockPos();
    private final BlockPos.MutableBlockPos mutB = new BlockPos.MutableBlockPos();

    public static AutoTradeManager getInstance() {
        return INSTANCE;
    }

    public boolean isAutonomousActive() {
        ModConfig cfg = ModConfig.get();
        return cfg.presetAutoTradeEnabled && "AUTO".equals(cfg.presetAutoTradeMode) && autoState != AutoState.IDLE;
    }

    public boolean isExpectingContainerScreen() {
        return isAutonomousActive() && (autoState == AutoState.OPEN_CONTAINER
                || autoState == AutoState.LOOT_CONTAINER
                || autoState == AutoState.OPEN_EMERALD_SHULKER
                || autoState == AutoState.DEPOSIT_EMERALD_SHULKER);
    }

    public String getHudLabel() {
        ModConfig cfg = ModConfig.get();
        if (!"AUTO".equals(cfg.presetAutoTradeMode)) {
            return "Trade:Manual";
        }
        return switch (autoState) {
            case VACUUM_LOOT -> "Trade:Sedot";
            case MOVE_TO_CONTAINER, OPEN_CONTAINER, LOOT_CONTAINER -> "Trade:Peti";
            case MOVE_TO_EMERALD_SHULKER, OPEN_EMERALD_SHULKER, DEPOSIT_EMERALD_SHULKER -> "Trade:SimpanEm";
            case MOVE_TO_VILLAGER, OPEN_VILLAGER, TRADE_IN_MERCHANT -> "Trade:Auto(" + sessionTotalTrades + ")";
            case TRANSIT_VERTICAL -> "Trade:Lantai";
            default -> "Trade:Auto";
        };
    }

    public void onManualOfferSelected(int offerIndex) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoTradeEnabled || selectingInternally) {
            return;
        }
        if (!"MANUAL".equals(cfg.presetAutoTradeMode)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.screen instanceof MerchantScreen)) {
            return;
        }
        this.manualClickedOfferIndex = offerIndex;
        this.activeOfferIndex = offerIndex;
        this.awaitingQuickMove = true;
        this.autoFinishedScreen = false;
        this.totalTradesExecuted = 0;
        this.lastObservedUses = -1;
        this.unchangedAttempts = 0;
        this.emptyResultRetries = 0;
        this.nextActionMs = System.currentTimeMillis() + Math.max(25L, computeTradeDelay(cfg));
    }

    public void onDisconnected() {
        Minecraft mc = Minecraft.getInstance();
        releaseKeys(mc, true);
        resetScreenState();
        resetAutonomousState();
    }

    public void stopAutonomous(Minecraft mc, String message, boolean ringBell) {
        boolean wasAuto = isAutonomousActive();
        releaseKeys(mc, true);
        if (wasAuto && mc != null && mc.player != null
                && (mc.screen instanceof MerchantScreen || mc.screen instanceof AbstractContainerScreen<?>)) {
            mc.player.closeContainer();
        }
        resetScreenState();
        resetAutonomousState();

        ModConfig cfg = ModConfig.get();
        if (cfg.presetAutoTradeEnabled && "AUTO".equals(cfg.presetAutoTradeMode)) {
            cfg.presetAutoTradeEnabled = false;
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

    public void tick(Minecraft mc) {
        tick(mc, false);
    }

    public void tick(Minecraft mc, boolean pausedByEating) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoTradeEnabled || mc == null || mc.player == null || mc.level == null || mc.gameMode == null) {
            releaseKeys(mc, false);
            resetScreenState();
            resetAutonomousState();
            return;
        }

        if ("AUTO".equals(cfg.presetAutoTradeMode)) {
            if (pausedByEating) {
                releaseKeys(mc, false);
                return;
            }
            tickAutonomous(mc, cfg);
        } else {
            if (autoState != AutoState.IDLE) {
                releaseKeys(mc, true);
                resetAutonomousState();
            }
            update(mc);
        }
    }

    public void update(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoTradeEnabled || mc == null || mc.player == null || mc.gameMode == null) {
            resetScreenState();
            return;
        }

        if (!(mc.screen instanceof MerchantScreen merchantScreen)) {
            resetScreenState();
            return;
        }

        long now = System.currentTimeMillis();
        if (trackedScreen != merchantScreen) {
            resetScreenState();
            trackedScreen = merchantScreen;
            openedVillagerProfessionId = detectOpenedVillagerProfession(mc, merchantScreen);
            nextActionMs = now + Math.max(70L, computeTradeDelay(cfg));
            return;
        }

        if (now < nextActionMs) {
            return;
        }

        MerchantMenu menu = merchantScreen.getMenu();
        MerchantOffers offers = menu.getOffers();
        if (offers == null || offers.isEmpty()) {
            return;
        }

        if ("MANUAL".equals(cfg.presetAutoTradeMode) && manualClickedOfferIndex >= 0 && manualClickedOfferIndex < offers.size()) {
            MerchantOffer offer = offers.get(manualClickedOfferIndex);
            recordUsesProgress(offer);

            if (canExecuteOffer(mc, menu, offer) && unchangedAttempts < 3) {
                executeSingleStep(mc, menu, manualClickedOfferIndex, offer, cfg, now);
                return;
            }

            boolean tradedSomething = totalTradesExecuted > 0;
            manualClickedOfferIndex = -1;
            activeOfferIndex = -1;
            awaitingQuickMove = false;
            unchangedAttempts = 0;
            emptyResultRetries = 0;
            lastObservedUses = -1;
            totalTradesExecuted = 0;

            if (cfg.presetAutoTradeAutoClose && tradedSomething) {
                mc.player.closeContainer();
                resetScreenState();
            }
            return;
        }

        if (autoFinishedScreen) {
            return;
        }

        List<VillagerTradeCatalog.TradeRule> activeRules = collectActiveRules(cfg, openedVillagerProfessionId);
        if (activeRules.isEmpty()) {
            autoFinishedScreen = true;
            return;
        }

        if (awaitingQuickMove && activeOfferIndex >= 0 && activeOfferIndex < offers.size()) {
            MerchantOffer cur = offers.get(activeOfferIndex);
            recordUsesProgress(cur);

            if (canExecuteOffer(mc, menu, cur) && unchangedAttempts < 3) {
                executeSingleStep(mc, menu, activeOfferIndex, cur, cfg, now);
                return;
            }

            if (unchangedAttempts >= 3) {
                blockedOffers.add(activeOfferIndex);
            }
            awaitingQuickMove = false;
            activeOfferIndex = -1;
            unchangedAttempts = 0;
            emptyResultRetries = 0;
            lastObservedUses = -1;
        }

        int nextIdx = findNextMatchingOffer(mc, menu, offers, activeRules);
        if (nextIdx >= 0) {
            activeOfferIndex = nextIdx;
            awaitingQuickMove = true;
            lastObservedUses = offers.get(nextIdx).getUses();
            unchangedAttempts = 0;
            emptyResultRetries = 0;
            selectOfferInternal(mc, menu, nextIdx);
            nextActionMs = now + Math.max(25L, computeTradeDelay(cfg) / 2L);
            return;
        }

        autoFinishedScreen = true;
        boolean inAutonomous = "AUTO".equals(cfg.presetAutoTradeMode) && autoState == AutoState.TRADE_IN_MERCHANT;

        if (inAutonomous && targetVillagerId >= 0) {
            boolean hasAnyMatchingOffer = false;
            boolean allMatchingOutOfStock = true;
            for (VillagerTradeCatalog.TradeRule rule : activeRules) {
                for (MerchantOffer off : offers) {
                    if (matchesRule(off, rule)) {
                        hasAnyMatchingOffer = true;
                        if (!off.isOutOfStock()) {
                            allMatchingOutOfStock = false;
                        }
                    }
                }
            }
            if (!hasAnyMatchingOffer || allMatchingOutOfStock) {
                restockLockedVillagers.add(targetVillagerId);
            } else {
                // Villager still has in-stock matching offers, so we ran out of enough items (partial stack leftover) -> restock first!
                needRestockBecauseInsufficient = true;
                inventoryTargetCountBeforeRestock = countTotalTargetItems(mc.player.getInventory(), collectTargetInputItems(activeRules));
            }
            mc.player.closeContainer();
            resetScreenState();
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        if (cfg.presetAutoTradeAutoClose && totalTradesExecuted > 0) {
            mc.player.closeContainer();
            resetScreenState();
        }
    }

    // ==================== AUTONOMOUS MULTI-FLOOR TRADING HALL ENGINE ====================

    private void tickAutonomous(Minecraft mc, ModConfig cfg) {
        long now = System.currentTimeMillis();
        List<VillagerTradeCatalog.TradeRule> allRules = collectAllConfiguredRules(cfg);
        if (allRules.isEmpty()) {
            stopAutonomous(mc, "§c✦ Auto Trade (Otomatis) berhenti: Pilih minimal 1 target trade dulu!", false);
            return;
        }

        if (autoState == AutoState.IDLE) {
            resetAutonomousState();
            sessionTotalTrades = 0;
            transitionAuto(AutoState.DECIDE, now);
        }

        if (mc.screen != null
                && !(mc.screen instanceof MerchantScreen)
                && !(mc.screen instanceof AbstractContainerScreen<?> && isExpectingContainerScreen())) {
            releaseKeys(mc, false);
            return;
        }

        switch (autoState) {
            case DECIDE -> tickAutoDecide(mc, cfg, allRules, now);
            case VACUUM_LOOT -> tickAutoVacuumLoot(mc, cfg, allRules, now);
            case MOVE_TO_CONTAINER -> tickAutoMoveToContainer(mc, cfg, now, AutoState.OPEN_CONTAINER);
            case OPEN_CONTAINER -> tickAutoOpenContainer(mc, cfg, now, AutoState.LOOT_CONTAINER);
            case LOOT_CONTAINER -> tickAutoLootContainer(mc, cfg, allRules, now);
            case MOVE_TO_EMERALD_SHULKER -> tickAutoMoveToContainer(mc, cfg, now, AutoState.OPEN_EMERALD_SHULKER);
            case OPEN_EMERALD_SHULKER -> tickAutoOpenContainer(mc, cfg, now, AutoState.DEPOSIT_EMERALD_SHULKER);
            case DEPOSIT_EMERALD_SHULKER -> tickAutoDepositEmeraldShulker(mc, cfg, now);
            case MOVE_TO_VILLAGER -> tickAutoMoveToVillager(mc, cfg, now);
            case OPEN_VILLAGER -> tickAutoOpenVillager(mc, cfg, now);
            case TRADE_IN_MERCHANT -> tickAutoTradeInMerchant(mc, now);
            case TRANSIT_VERTICAL -> tickAutoTransitVertical(mc, now);
            default -> {
            }
        }
    }

    private void tickAutoDecide(Minecraft mc, ModConfig cfg, List<VillagerTradeCatalog.TradeRule> allRules, long now) {
        releaseKeys(mc, false);
        if (mc.screen instanceof MerchantScreen || mc.screen instanceof AbstractContainerScreen<?>) {
            mc.player.closeContainer();
            return;
        }

        Set<String> targetProfs = collectTargetProfessions(cfg, allRules);
        Set<Item> targetInputItems = collectTargetInputItems(allRules);

        List<Villager> hallVillagers = scanHallTargetVillagers(mc, targetProfs);
        if (hallVillagers.isEmpty()) {
            stopAutonomous(mc, "§c✦ Auto Trade (Otomatis): Tidak ada villager target di sekitar trading hall!", true);
            return;
        }

        List<AutoTradeLogic.HallPoint> vPoints = new ArrayList<>(hallVillagers.size());
        List<Villager> readyVillagers = new ArrayList<>();
        List<Villager> fallbackReadyVillagers = new ArrayList<>();
        for (Villager v : hallVillagers) {
            vPoints.add(new AutoTradeLogic.HallPoint(v.getX(), v.getY(), v.getZ()));
            if (!restockLockedVillagers.contains(v.getId())) {
                Long skipUntil = tempSkippedVillagersUntil.get(v.getId());
                if (skipUntil == null || now >= skipUntil) {
                    readyVillagers.add(v);
                } else {
                    fallbackReadyVillagers.add(v);
                }
            }
        }
        if (readyVillagers.isEmpty() && !fallbackReadyVillagers.isEmpty()) {
            tempSkippedVillagersUntil.clear();
            readyVillagers.addAll(fallbackReadyVillagers);
        }
        AutoTradeLogic.TradingHallZone zone = AutoTradeLogic.computeTradingHallZone(vPoints);

        Inventory inv = mc.player.getInventory();
        int curTargetTotal = countTotalTargetItems(inv, targetInputItems);
        if (needRestockBecauseInsufficient && curTargetTotal > inventoryTargetCountBeforeRestock) {
            needRestockBecauseInsufficient = false;
        }

        boolean stickRuleActive = targetInputItems.contains(Items.STICK);
        int stickCount = stickRuleActive ? countSpecificItem(inv, Items.STICK) : 0;
        int otherInputCount = curTargetTotal - stickCount;
        boolean hasTradableItems = AutoTradeLogic.hasEnoughInputItemsToTrade(
                stickRuleActive, stickCount, otherInputCount, needRestockBecauseInsufficient);

        ItemEntity bestLoot = findNearestHallFloatingLoot(mc, zone, targetInputItems, now);
        boolean canAcceptItem = canAcceptAnyTargetItem(inv, targetInputItems);
        boolean hasOutSlot = hasAnySlotWithItems(inv, collectTargetOutputItems(allRules));
        boolean canRestockMore = canAcceptRestockForAny(inv, targetInputItems, hasOutSlot, hasTradableItems);

        // CHANGED (v2.3.3): Deposit Emeralds into dynamically-detected Lime Shulker Box when sticks <= 30 (before restocking!)
        // Only deposit Emeralds if Emeralds are NOT an input item of any active trade rule!
        boolean hasEmeraldsToDeposit = !targetInputItems.contains(Items.EMERALD) && countSpecificItem(inv, Items.EMERALD) > 0;
        BlockPos bestLimeShulker = null;
        BlockPos bestLimeStand = null;
        if (hasEmeraldsToDeposit && (!hasTradableItems || !canAcceptItem || readyVillagers.isEmpty())) {
            BlockPos[] shulkerPair = findBestAccessibleLimeShulker(mc, zone);
            if (shulkerPair != null) {
                bestLimeShulker = shulkerPair[0];
                bestLimeStand = shulkerPair[1];
            }
        }

        BlockPos bestContainer = null;
        BlockPos bestContainerStand = null;
        if (!hasTradableItems && bestLimeShulker == null && !(bestLoot != null && canAcceptItem) && !readyVillagers.isEmpty()) {
            BlockPos[] cPair = findBestAccessibleHallContainer(mc, zone);
            if (cPair != null) {
                bestContainer = cPair[0];
                bestContainerStand = cPair[1];
            }
        }

        AutoTradeLogic.AutoTradeTask task = AutoTradeLogic.decideNextAutonomousTask(
                !readyVillagers.isEmpty(),
                bestLoot != null,
                (bestLoot != null) ? canAcceptItem : canRestockMore,
                hasTradableItems,
                bestContainer != null,
                hasEmeraldsToDeposit,
                bestLimeShulker != null
        );

        switch (task) {
            case DONE_ALL_LOCKED -> stopAutonomous(mc,
                    "§a✔ Auto Trade selesai (" + sessionTotalTrades + "x trade): Semua villager sudah terkunci/belum restock!", true);
            case DONE_NO_ITEMS -> stopAutonomous(mc,
                    "§a✔ Auto Trade selesai (" + sessionTotalTrades + "x trade): Item target di hall & peti sudah habis!", true);
            case DONE_BAG_FULL -> stopAutonomous(mc,
                    "§a✔ Auto Trade selesai (" + sessionTotalTrades + "x trade): Inventory penuh (kosongkan Emerald dulu)!", true);
            case DEPOSIT_EMERALD -> {
                targetContainerPos = bestLimeShulker;
                targetStandPos = bestLimeStand;
                depositNoChangeTicks = 0;
                resetProgress(now);
                if (needsVerticalTransit(mc, bestLimeStand.getY())) {
                    startVerticalTransit(mc, bestLimeStand.getX() + 0.5, bestLimeStand.getY(), bestLimeStand.getZ() + 0.5,
                            AutoState.MOVE_TO_EMERALD_SHULKER, now);
                } else {
                    transitionAuto(AutoState.MOVE_TO_EMERALD_SHULKER, now);
                }
            }
            case VACUUM_LOOT -> {
                targetLootEntityId = bestLoot.getId();
                resetProgress(now);
                if (needsVerticalTransit(mc, bestLoot.getY())) {
                    startVerticalTransit(mc, bestLoot.getX(), bestLoot.getY(), bestLoot.getZ(), AutoState.VACUUM_LOOT, now);
                } else {
                    transitionAuto(AutoState.VACUUM_LOOT, now);
                }
            }
            case TRADE_VILLAGER -> {
                Villager bestV = pickBestReadyVillager(mc, readyVillagers);
                if (bestV == null) {
                    stopAutonomous(mc, "§a✔ Auto Trade selesai (" + sessionTotalTrades + "x trade): Semua villager terkunci!", true);
                    return;
                }
                targetVillagerId = bestV.getId();
                resetProgress(now);
                if (needsVerticalTransit(mc, bestV.getY())) {
                    startVerticalTransit(mc, bestV.getX(), bestV.getY(), bestV.getZ(), AutoState.MOVE_TO_VILLAGER, now);
                } else {
                    transitionAuto(AutoState.MOVE_TO_VILLAGER, now);
                }
            }
            case LOOT_CONTAINER -> {
                targetContainerPos = bestContainer;
                targetStandPos = bestContainerStand;
                resetProgress(now);
                if (needsVerticalTransit(mc, bestContainerStand.getY())) {
                    startVerticalTransit(mc, bestContainerStand.getX() + 0.5, bestContainerStand.getY(), bestContainerStand.getZ() + 0.5,
                            AutoState.MOVE_TO_CONTAINER, now);
                } else {
                    transitionAuto(AutoState.MOVE_TO_CONTAINER, now);
                }
            }
        }
    }

    private void tickAutoVacuumLoot(Minecraft mc, ModConfig cfg, List<VillagerTradeCatalog.TradeRule> allRules, long now) {
        if (!canAcceptAnyTargetItem(mc.player.getInventory(), collectTargetInputItems(allRules))) {
            releaseKeys(mc, false);
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        Entity e = mc.level.getEntity(targetLootEntityId);
        if (!(e instanceof ItemEntity ie) || !ie.isAlive() || ie.isRemoved()) {
            releaseKeys(mc, false);
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        double dist = Math.hypot(ie.getX() - mc.player.getX(), ie.getZ() - mc.player.getZ());
        if (dist < bestProgressDist - 0.25) {
            bestProgressDist = dist;
            lastProgressMs = now;
        } else if ((now - lastProgressMs) > 2600L) {
            skippedLootUntil.put(targetLootEntityId, now + 15_000L);
            releaseKeys(mc, false);
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        driveFastToward(mc, ie.getX(), ie.getY(), ie.getZ(), true);
    }

    private void tickAutoMoveToContainer(Minecraft mc, ModConfig cfg, long now, AutoState nextOpenState) {
        if (targetContainerPos == null || targetStandPos == null) {
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        double tx = targetStandPos.getX() + 0.5;
        double ty = targetStandPos.getY();
        double tz = targetStandPos.getZ() + 0.5;

        if (needsVerticalTransit(mc, ty)) {
            releaseKeys(mc, false);
            AutoState ret = (nextOpenState == AutoState.OPEN_EMERALD_SHULKER)
                    ? AutoState.MOVE_TO_EMERALD_SHULKER : AutoState.MOVE_TO_CONTAINER;
            startVerticalTransit(mc, tx, ty, tz, ret, now);
            return;
        }

        double cDistSq = mc.player.distanceToSqr(targetContainerPos.getX() + 0.5, targetContainerPos.getY() + 0.5, targetContainerPos.getZ() + 0.5);
        if (cDistSq <= 3.6 * 3.6 && Math.abs(mc.player.getY() - ty) <= 1.5 && hasClearLineOfSightToBlock(mc, targetContainerPos)) {
            releaseKeys(mc, false);
            corridorWaypoints.clear();
            transitionAuto(nextOpenState, now);
            return;
        }

        double dist = Math.hypot(tx - mc.player.getX(), tz - mc.player.getZ());
        if (dist < bestProgressDist - 0.22) {
            bestProgressDist = dist;
            lastProgressMs = now;
        } else if ((now - lastProgressMs) > 4000L) {
            inaccessibleContainers.add(targetContainerPos.asLong());
            releaseKeys(mc, false);
            corridorWaypoints.clear();
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        ensureCorridorPathTo(mc, (int) Math.floor(ty), targetStandPos.getX(), targetStandPos.getZ());
        driveAlongCorridorOrDirect(mc, tx, ty, tz, dist > 2.4);
    }

    private void tickAutoOpenContainer(Minecraft mc, ModConfig cfg, long now, AutoState nextMenuState) {
        releaseKeys(mc, false);
        if (mc.screen instanceof AbstractContainerScreen<?> && !(mc.screen instanceof MerchantScreen)) {
            transitionAuto(nextMenuState, now);
            autoActionCooldownMs = now + 120L;
            return;
        }
        if (targetContainerPos == null || !hasClearLineOfSightToBlock(mc, targetContainerPos)) {
            if (targetContainerPos != null) inaccessibleContainers.add(targetContainerPos.asLong());
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        if ((now - autoStateStartMs) > 2200L) {
            inaccessibleContainers.add(targetContainerPos.asLong());
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        // CHANGED (v2.3.7): Never right-click a container while sneaking (Shift would try placing held block instead of opening!)
        if (mc.player.isShiftKeyDown()) {
            mc.options.keyShift.setDown(false);
            return;
        }
        double aimYOff = AutoTradeLogic.preferredContainerAimYOffset(targetContainerPos.getY(), mc.player.getBlockY());
        double aimY = targetContainerPos.getY() + aimYOff;
        aimAtPoint(mc, targetContainerPos.getX() + 0.5, aimY, targetContainerPos.getZ() + 0.5);
        if (now >= autoActionCooldownMs) {
            Vec3 hitVec = new Vec3(targetContainerPos.getX() + 0.5, aimY, targetContainerPos.getZ() + 0.5);
            Direction face = (targetContainerPos.getY() < mc.player.getBlockY())
                    ? Direction.UP
                    : pickFacingTowardPlayer(mc, targetContainerPos);
            BlockHitResult bhr = new BlockHitResult(hitVec, face, targetContainerPos, false);
            mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, bhr);
            autoActionCooldownMs = now + 350L;
        }
    }

    private void tickAutoLootContainer(Minecraft mc, ModConfig cfg, List<VillagerTradeCatalog.TradeRule> allRules, long now) {
        releaseKeys(mc, false);
        if (!(mc.screen instanceof AbstractContainerScreen<?> cs) || cs instanceof MerchantScreen) {
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        if (now < autoActionCooldownMs) {
            return;
        }
        AbstractContainerMenu menu = cs.getMenu();
        int containerSlots = Math.max(0, menu.slots.size() - 36);
        Set<Item> wantItems = collectTargetInputItems(allRules);

        Inventory inv = mc.player.getInventory();
        Set<Item> outputItems = collectTargetOutputItems(allRules);
        boolean hasOutSlot = hasAnySlotWithItems(inv, outputItems);
        boolean hasTradableNow = hasEnoughInputForRules(inv, allRules, wantItems);

        if (!canAcceptRestockForAny(inv, wantItems, hasOutSlot, hasTradableNow)) {
            mc.player.closeContainer();
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        // CHANGED (v2.3.1): Wait up to 550ms if container slots are completely empty (server packet sync on high ping!)
        boolean containerHasAnyStack = false;
        for (int i = 0; i < containerSlots; i++) {
            if (!menu.getSlot(i).getItem().isEmpty()) {
                containerHasAnyStack = true;
                break;
            }
        }
        if (!containerHasAnyStack && (now - autoStateStartMs) < 550L) {
            return;
        }

        // CHANGED (v2.3.4): Pull stacks while preserving 1-2 empty buffer slots so MerchantMenu.tryMoveItems() NEVER jams!
        int pulled = 0;
        boolean anyRemainingMatch = false;
        for (int i = 0; i < containerSlots; i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (st.isEmpty() || !wantItems.contains(st.getItem())) continue;
            boolean canPullThis = canAcceptRestockForItem(inv, st.getItem(), hasOutSlot,
                    hasEnoughInputForRules(inv, allRules, wantItems));
            if (pulled < 4 && canPullThis) {
                try {
                    mc.gameMode.handleContainerInput(menu.containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
                    pulled++;
                } catch (Exception ignored) {
                }
            } else {
                anyRemainingMatch = true;
            }
        }

        if (pulled > 0) {
            needRestockBecauseInsufficient = false;
            autoActionCooldownMs = now + 100L;
            return;
        }

        if (!anyRemainingMatch && targetContainerPos != null) {
            exhaustedContainers.add(targetContainerPos.asLong());
        }
        mc.player.closeContainer();
        transitionAuto(AutoState.DECIDE, now);
    }

    // CHANGED (v2.3.3): Deposits all Emeralds from player inventory (main + hotbar) into the open Lime Shulker Box!
    private void tickAutoDepositEmeraldShulker(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, false);
        if (!(mc.screen instanceof AbstractContainerScreen<?> cs) || cs instanceof MerchantScreen) {
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        if (now < autoActionCooldownMs) {
            return;
        }
        AbstractContainerMenu menu = cs.getMenu();
        int containerSlots = Math.max(0, menu.slots.size() - 36);

        int emeraldCount = countSpecificItem(mc.player.getInventory(), Items.EMERALD);
        if (emeraldCount <= 0) {
            mc.player.closeContainer();
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        if (!canContainerAcceptItem(menu, containerSlots, Items.EMERALD)) {
            if (targetContainerPos != null) {
                fullEmeraldShulkers.add(targetContainerPos.asLong());
            }
            mc.player.closeContainer();
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        int pushed = 0;
        for (int i = containerSlots; i < menu.slots.size(); i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (st.isEmpty() || !st.is(Items.EMERALD)) continue;
            if (!canContainerAcceptItem(menu, containerSlots, Items.EMERALD)) {
                break;
            }
            if (pushed < 6) {
                try {
                    mc.gameMode.handleContainerInput(menu.containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
                    pushed++;
                } catch (Exception ignored) {
                }
            }
        }

        int emeraldAfter = countSpecificItem(mc.player.getInventory(), Items.EMERALD);
        if (pushed > 0 && emeraldAfter < emeraldCount) {
            depositNoChangeTicks = 0;
            autoActionCooldownMs = now + 90L;
            return;
        }

        depositNoChangeTicks++;
        if (depositNoChangeTicks < 2 && pushed > 0) {
            autoActionCooldownMs = now + 120L;
            return;
        }

        // Still have Emeralds but shulker stopped accepting -> mark Lime Shulker full & close cleanly
        if (emeraldAfter > 0 && targetContainerPos != null) {
            fullEmeraldShulkers.add(targetContainerPos.asLong());
        }
        mc.player.closeContainer();
        transitionAuto(AutoState.DECIDE, now);
    }

    private boolean canContainerAcceptItem(AbstractContainerMenu menu, int containerSlots, Item item) {
        for (int i = 0; i < containerSlots; i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (st.isEmpty()) return true;
            if (st.is(item) && st.getCount() < st.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private void tickAutoMoveToVillager(Minecraft mc, ModConfig cfg, long now) {
        Entity e = mc.level.getEntity(targetVillagerId);
        if (!(e instanceof Villager v) || !v.isAlive() || v.isRemoved()) {
            releaseKeys(mc, false);
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        // CHANGED (v2.3.5): If player is on a different floor than target villager, perform clean vertical transit first!
        if (needsVerticalTransit(mc, v.getY())) {
            releaseKeys(mc, false);
            startVerticalTransit(mc, v.getX(), v.getY(), v.getZ(), AutoState.MOVE_TO_VILLAGER, now);
            return;
        }

        BlockPos frontSpot = findOpenSpotInFrontOfVillager(mc, v);
        double navX = (frontSpot != null) ? (frontSpot.getX() + 0.5) : v.getX();
        double navY = Math.floor(v.getY());
        double navZ = (frontSpot != null) ? (frontSpot.getZ() + 0.5) : v.getZ();

        double distSq = v.distanceToSqr(mc.player);
        boolean sameFloorClose = Math.abs(v.getY() - mc.player.getY()) <= 1.25;
        if (distSq <= 3.6 * 3.6 && sameFloorClose && hasClearLineOfSightToVillager(mc, v)) {
            releaseKeys(mc, false);
            corridorWaypoints.clear();
            transitionAuto(AutoState.OPEN_VILLAGER, now);
            return;
        }

        double dist = Math.hypot(navX - mc.player.getX(), navZ - mc.player.getZ());
        if (dist < bestProgressDist - 0.22) {
            bestProgressDist = dist;
            lastProgressMs = now;
        } else if ((now - lastProgressMs) > 4500L) {
            tempSkippedVillagersUntil.put(targetVillagerId, now + 10_000L);
            releaseKeys(mc, false);
            corridorWaypoints.clear();
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        if (frontSpot != null) {
            ensureCorridorPathTo(mc, (int) Math.floor(navY), frontSpot.getX(), frontSpot.getZ());
        }
        driveAlongCorridorOrDirect(mc, navX, navY, navZ, dist > 3.0);
    }

    private void tickAutoOpenVillager(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, false);
        if (mc.screen instanceof MerchantScreen) {
            transitionAuto(AutoState.TRADE_IN_MERCHANT, now);
            return;
        }
        Entity e = mc.level.getEntity(targetVillagerId);
        if (!(e instanceof Villager v) || !v.isAlive() || v.isRemoved()) {
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        if (needsVerticalTransit(mc, v.getY())) {
            startVerticalTransit(mc, v.getX(), v.getY(), v.getZ(), AutoState.MOVE_TO_VILLAGER, now);
            return;
        }
        if ((now - autoStateStartMs) > 2600L) {
            tempSkippedVillagersUntil.put(targetVillagerId, now + 10_000L);
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        // CHANGED (v2.3.7): Never press Shift during villager click tick (use tight Jump-only hover if slightly low; wait 1 tick if shifting)
        if (mc.player.isShiftKeyDown()) {
            mc.options.keyShift.setDown(false);
            return;
        }
        if (mc.player.getAbilities().flying) {
            int vCtrl = AutoTradeLogic.computeFlightVerticalControl(mc.player.getY(), mc.player.getDeltaMovement().y, Math.floor(v.getY()));
            mc.options.keyJump.setDown(vCtrl > 0);
            mc.options.keyShift.setDown(false);
            keysControlled = true;
        }
        double aimY = v.getY() + 1.25;
        aimAtPoint(mc, v.getX(), aimY, v.getZ());
        if (now >= autoActionCooldownMs) {
            Vec3 hitPos = new Vec3(v.getX(), aimY, v.getZ());
            mc.gameMode.interact(mc.player, v, new EntityHitResult(v, hitPos), InteractionHand.MAIN_HAND);
            autoActionCooldownMs = now + 320L;
        }
    }

    private void tickAutoTradeInMerchant(Minecraft mc, long now) {
        releaseKeys(mc, false);
        if (!(mc.screen instanceof MerchantScreen)) {
            transitionAuto(AutoState.DECIDE, now);
            return;
        }
        update(mc);
    }

    private void startVerticalTransit(Minecraft mc, double tx, double ty, double tz, AutoState returnState, long now) {
        int curFloorY = (int) Math.floor(mc.player.getY());
        int tgtFloorY = (int) Math.floor(ty);
        corridorWaypoints.clear();
        corridorWpIdx = 0;

        BlockPos shaft = findClearVerticalShaftBfs(mc, tx, tz, curFloorY, tgtFloorY);
        if (shaft == null) {
            if (isColumnVerticallyClear(mc, mc.player.getBlockX(), mc.player.getBlockZ(), curFloorY, tgtFloorY)) {
                shaft = new BlockPos(mc.player.getBlockX(), curFloorY, mc.player.getBlockZ());
            } else {
                if (returnState == AutoState.MOVE_TO_VILLAGER && targetVillagerId >= 0) {
                    tempSkippedVillagersUntil.put(targetVillagerId, now + 10_000L);
                }
                transitionAuto(AutoState.DECIDE, now);
                return;
            }
        }
        this.transitShaftPos = shaft;
        this.transitTargetY = tgtFloorY;
        this.transitDestX = tx;
        this.transitDestZ = tz;
        this.transitReturnState = returnState;
        this.flyCmdAttempts = 0;
        this.lastFlyCmdMs = 0L;
        this.flyLiftoffTicks = 0;
        this.transitAlignedToShaft = false;
        resetProgress(now);
        transitionAuto(AutoState.TRANSIT_VERTICAL, now);
    }

    /**
     * CHANGED (v2.3.7): Precision multi-floor vertical transit for 2-block-tall stacked trading halls:
     * 1. Follows 2D BFS waypoints around obstacles (Lime Shulker Box, stalls) to the open vertical shaft.
     * 2. Automatically sends /fly (if !mayfly) + double-tap Jump liftoff inside the open shaft.
     * 3. Uses tight altitude control (target = floorY + 0.08, exit strictly inside [floorY - 0.02 .. floorY + 0.19])
     *    so player feet ALWAYS clear the upper-floor ledge AND head NEVER hits the 2-block ceiling!
     */
    private void tickAutoTransitVertical(Minecraft mc, long now) {
        if (transitShaftPos == null) {
            transitionAuto(transitReturnState, now);
            return;
        }
        double sx = transitShaftPos.getX() + 0.5;
        double sz = transitShaftPos.getZ() + 0.5;
        double hDist = Math.hypot(sx - mc.player.getX(), sz - mc.player.getZ());
        double errY = transitTargetY - mc.player.getY();
        double velY = mc.player.getDeltaMovement().y;

        if (transitAlignedToShaft && AutoTradeLogic.hasReachedTransitAltitude(mc.player.getY(), transitTargetY, velY)) {
            releaseKeys(mc, false);
            corridorWaypoints.clear();
            resetProgress(now);
            transitionAuto(transitReturnState, now);
            return;
        }
        if ((now - autoStateStartMs) > 10_000L) {
            releaseKeys(mc, false);
            corridorWaypoints.clear();
            if (transitReturnState == AutoState.MOVE_TO_VILLAGER && targetVillagerId >= 0) {
                tempSkippedVillagersUntil.put(targetVillagerId, now + 10_000L);
            }
            transitionAuto(AutoState.DECIDE, now);
            return;
        }

        // Phase 1: Walk/fly around any corridor obstacles (e.g. Lime Shulker Box) into the vertical shaft
        if (!transitAlignedToShaft && hDist > 0.52) {
            driveAlongCorridorOrDirect(mc, sx, Math.floor(mc.player.getY()), sz, hDist > 2.4);
            return;
        }
        transitAlignedToShaft = true;
        corridorWaypoints.clear();

        // Phase 2: Ensure flight mode is active when going UP
        if (!mc.player.getAbilities().flying && errY > 0.45) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(false);
            if (!mc.player.getAbilities().mayfly) {
                mc.options.keyJump.setDown(false);
                if (flyCmdAttempts == 0 || (flyCmdAttempts < 3 && (now - lastFlyCmdMs) >= 1500L)) {
                    if (mc.player.connection != null) {
                        mc.player.connection.sendCommand("fly");
                        lastFlyCmdMs = now;
                        flyCmdAttempts++;
                    }
                }
                keysControlled = true;
                return;
            }
            mc.options.keyJump.setDown(AutoFarmLogic.shouldPressJumpForFlyLiftoff(flyLiftoffTicks));
            flyLiftoffTicks++;
            keysControlled = true;
            return;
        }

        // Phase 3: Velocity-damped horizontal centering inside shaft + tight 2-block-corridor vertical lock!
        double dx = sx - mc.player.getX();
        double dz = sz - mc.player.getZ();
        double yawRad = Math.toRadians(mc.player.getYRot());
        double fwdX = -Math.sin(yawRad), fwdZ = Math.cos(yawRad);
        double rightX = -Math.cos(yawRad), rightZ = -Math.sin(yawRad);
        Vec3 vel = mc.player.getDeltaMovement();
        double predFwd = (dx * fwdX + dz * fwdZ) - (vel.x * fwdX + vel.z * fwdZ) * 2.0;
        double predRight = (dx * rightX + dz * rightZ) - (vel.x * rightX + vel.z * rightZ) * 2.0;

        mc.options.keyUp.setDown(predFwd > 0.10);
        mc.options.keyDown.setDown(predFwd < -0.10);
        mc.options.keyRight.setDown(predRight > 0.10);
        mc.options.keyLeft.setDown(predRight < -0.10);
        mc.options.keySprint.setDown(false);
        mc.player.setSprinting(false);

        if (mc.player.getAbilities().flying) {
            int vCtrl = AutoTradeLogic.computeFlightVerticalControl(mc.player.getY(), velY, transitTargetY);
            mc.options.keyJump.setDown(vCtrl > 0);
            mc.options.keyShift.setDown(vCtrl < 0);
        } else {
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
        }
        keysControlled = true;
    }

    // ==================== 2D BFS CORRIDOR & VERTICAL SHAFT FINDER (v2.3.7) ====================

    private boolean needsVerticalTransit(Minecraft mc, double targetY) {
        return AutoTradeLogic.needsVerticalFloorTransit(mc.player.getY(), targetY);
    }

    /**
     * CHANGED (v2.3.7): True 2D BFS vertical shaft finder!
     * 1. Runs 2D BFS on curFloorY from player -> discovers EVERY reachable column around Lime Shulker Boxes & dividers
     *    (NEVER crosses glass/solid walls!).
     * 2. For each vertically-clear column, verifies target-floor connectivity via a quick 2D BFS on tgtFloorY
     *    (NEVER defeated by diagonal Fletching Tables or neighbor stalls!).
     * 3. Populates corridorWaypoints to walk cleanly from player to the chosen shaft!
     */
    private BlockPos findClearVerticalShaftBfs(Minecraft mc, double tx, double tz, int curY, int tgtY) {
        int startX = mc.player.getBlockX();
        int startZ = mc.player.getBlockZ();
        int range = 20;
        int minX = startX - range, maxX = startX + range;
        int minZ = startZ - range, maxZ = startZ + range;

        Map<Long, Long> parent = new HashMap<>();
        ArrayDeque<Long> q = new ArrayDeque<>();
        long startKey = BlockPos.asLong(startX, curY, startZ);
        parent.put(startKey, Long.MIN_VALUE);
        q.add(startKey);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};
        int visited = 0;

        BlockPos bestShaft = null;
        long bestShaftKey = Long.MIN_VALUE;
        double bestScore = Double.POSITIVE_INFINITY;
        int goalX = (int) Math.floor(tx);
        int goalZ = (int) Math.floor(tz);

        while (!q.isEmpty() && visited < 1200) {
            long curKey = q.poll();
            visited++;
            int cx = BlockPos.getX(curKey);
            int cz = BlockPos.getZ(curKey);

            if (isColumnVerticallyClear(mc, cx, cz, curY, tgtY)) {
                double distFromPlayer = Math.hypot((cx + 0.5) - mc.player.getX(), (cz + 0.5) - mc.player.getZ());
                double distToTarget = Math.hypot((cx + 0.5) - tx, (cz + 0.5) - tz);
                double sc = distFromPlayer * 1.4 + distToTarget * 0.45;
                if (sc < bestScore && canReachNearOnFloorBfs(mc, cx, cz, tgtY, goalX, goalZ, 3)) {
                    bestScore = sc;
                    bestShaft = new BlockPos(cx, curY, cz);
                    bestShaftKey = curKey;
                }
            }

            for (int k = 0; k < 4; k++) {
                int nx = cx + dx4[k];
                int nz = cz + dz4[k];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                long nKey = BlockPos.asLong(nx, curY, nz);
                if (parent.containsKey(nKey)) continue;
                if (!isTwoBlockAirPassable(mc, nx, curY, nz)) continue;
                parent.put(nKey, curKey);
                q.add(nKey);
            }
        }

        if (bestShaft != null && bestShaftKey != Long.MIN_VALUE) {
            List<BlockPos> path = new ArrayList<>();
            long trace = bestShaftKey;
            while (trace != Long.MIN_VALUE) {
                path.add(BlockPos.of(trace));
                trace = parent.getOrDefault(trace, Long.MIN_VALUE);
            }
            Collections.reverse(path);
            if (path.size() > 1) path.remove(0);
            corridorWaypoints.clear();
            corridorWaypoints.addAll(path);
            corridorWpIdx = 0;
        }
        return bestShaft;
    }

    /**
     * Quick 2D BFS on tgtFloorY checking whether (sx, sz) is on the same connected corridor as (goalX, goalZ)
     * within approachRadius blocks (so stall walls around a villager don't fail the connectivity test).
     */
    private boolean canReachNearOnFloorBfs(Minecraft mc, int sx, int sz, int floorY, int goalX, int goalZ, int approachRadius) {
        if (Math.abs(sx - goalX) <= approachRadius && Math.abs(sz - goalZ) <= approachRadius) {
            return true;
        }
        Set<Long> seen = new HashSet<>();
        ArrayDeque<Long> q = new ArrayDeque<>();
        long sk = BlockPos.asLong(sx, floorY, sz);
        seen.add(sk);
        q.add(sk);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};
        int minX = Math.min(sx, goalX) - 6, maxX = Math.max(sx, goalX) + 6;
        int minZ = Math.min(sz, goalZ) - 6, maxZ = Math.max(sz, goalZ) + 6;
        int expanded = 0;

        while (!q.isEmpty() && expanded < 900) {
            long k = q.poll();
            expanded++;
            int cx = BlockPos.getX(k);
            int cz = BlockPos.getZ(k);
            if (Math.abs(cx - goalX) <= approachRadius && Math.abs(cz - goalZ) <= approachRadius) {
                return true;
            }
            for (int d = 0; d < 4; d++) {
                int nx = cx + dx4[d];
                int nz = cz + dz4[d];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                long nk = BlockPos.asLong(nx, floorY, nz);
                if (seen.contains(nk)) continue;
                if (!isTwoBlockAirPassable(mc, nx, floorY, nz)) continue;
                seen.add(nk);
                q.add(nk);
            }
        }
        return false;
    }

    private void ensureCorridorPathTo(Minecraft mc, int floorY, int goalX, int goalZ) {
        if (!corridorWaypoints.isEmpty()) {
            BlockPos last = corridorWaypoints.get(corridorWaypoints.size() - 1);
            if (last.getX() == goalX && last.getZ() == goalZ && last.getY() == floorY && corridorWpIdx < corridorWaypoints.size()) {
                return;
            }
        }
        corridorWaypoints.clear();
        corridorWpIdx = 0;

        int sx = mc.player.getBlockX();
        int sz = mc.player.getBlockZ();
        if (Math.hypot(goalX - sx, goalZ - sz) <= 2.2) {
            return;
        }
        Map<Long, Long> parent = new HashMap<>();
        ArrayDeque<Long> q = new ArrayDeque<>();
        long sk = BlockPos.asLong(sx, floorY, sz);
        parent.put(sk, Long.MIN_VALUE);
        q.add(sk);

        int[] dx4 = {1, -1, 0, 0};
        int[] dz4 = {0, 0, 1, -1};
        int minX = Math.min(sx, goalX) - 6, maxX = Math.max(sx, goalX) + 6;
        int minZ = Math.min(sz, goalZ) - 6, maxZ = Math.max(sz, goalZ) + 6;
        int expanded = 0;
        long foundKey = Long.MIN_VALUE;

        while (!q.isEmpty() && expanded < 900) {
            long k = q.poll();
            expanded++;
            int cx = BlockPos.getX(k);
            int cz = BlockPos.getZ(k);
            if (cx == goalX && cz == goalZ) {
                foundKey = k;
                break;
            }
            for (int d = 0; d < 4; d++) {
                int nx = cx + dx4[d];
                int nz = cz + dz4[d];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                long nk = BlockPos.asLong(nx, floorY, nz);
                if (parent.containsKey(nk)) continue;
                if (!isTwoBlockAirPassable(mc, nx, floorY, nz)) continue;
                parent.put(nk, k);
                q.add(nk);
            }
        }
        if (foundKey != Long.MIN_VALUE) {
            List<BlockPos> path = new ArrayList<>();
            long trace = foundKey;
            while (trace != Long.MIN_VALUE) {
                path.add(BlockPos.of(trace));
                trace = parent.getOrDefault(trace, Long.MIN_VALUE);
            }
            Collections.reverse(path);
            if (path.size() > 1) path.remove(0);
            corridorWaypoints.addAll(path);
            corridorWpIdx = 0;
        }
    }

    private void driveAlongCorridorOrDirect(Minecraft mc, double destX, double floorY, double destZ, boolean allowSprint) {
        while (corridorWpIdx < corridorWaypoints.size()) {
            BlockPos wp = corridorWaypoints.get(corridorWpIdx);
            double wd = Math.hypot((wp.getX() + 0.5) - mc.player.getX(), (wp.getZ() + 0.5) - mc.player.getZ());
            if (wd <= 0.72) {
                corridorWpIdx++;
            } else {
                driveFastToward(mc, wp.getX() + 0.5, floorY, wp.getZ() + 0.5, allowSprint && corridorWpIdx + 2 < corridorWaypoints.size());
                return;
            }
        }
        driveFastToward(mc, destX, floorY, destZ, allowSprint);
    }

    private boolean isColumnVerticallyClear(Minecraft mc, int cx, int cz, int curY, int tgtY) {
        int yLo = Math.min(curY, tgtY);
        int yHi = Math.max(curY, tgtY) + 1;
        for (int y = yLo; y <= yHi; y++) {
            mutA.set(cx, y, cz);
            if (!mc.level.hasChunkAt(mutA)) return false;
            BlockState st = mc.level.getBlockState(mutA);
            if (blocksAccessOrClosedDoor(st)) return false;
        }
        return true;
    }

    private BlockPos findOpenSpotInFrontOfVillager(Minecraft mc, Villager v) {
        int vx = v.getBlockX();
        int vy = (int) Math.floor(v.getY());
        int vz = v.getBlockZ();
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                double hDist = Math.hypot(dx, dz);
                if (hDist < 1.0 || hDist > 3.2) continue;
                int sx = vx + dx;
                int sz = vz + dz;
                if (!isTwoBlockAirPassable(mc, sx, vy, sz)) continue;
                if (!isRayUnblockedForVillager(mc, sx + 0.5, vy + 1.45, sz + 0.5, v.getX(), v.getY() + 1.35, v.getZ(),
                        new BlockPos(vx, vy + 1, vz))) {
                    continue;
                }
                double dPlayer = Math.hypot(sx + 0.5 - mc.player.getX(), sz + 0.5 - mc.player.getZ());
                double sc = dPlayer + Math.abs(hDist - 2.0) * 0.8;
                if (sc < bestScore) {
                    bestScore = sc;
                    best = new BlockPos(sx, vy, sz);
                }
            }
        }
        return best;
    }

    // CHANGED (v2.3.6): Allows clicking villagers through trading-hall window trapdoors/slabs/stairs/carpets
    // while still blocking full solid walls (Stone Bricks / Glass / closed Doors)!
    private boolean hasClearLineOfSightToVillager(Minecraft mc, Villager v) {
        BlockPos vHeadPos = new BlockPos(v.getBlockX(), (int) Math.floor(v.getY() + 1.35), v.getBlockZ());
        return isRayUnblockedForVillager(
                mc,
                mc.player.getX(), mc.player.getEyeY(), mc.player.getZ(),
                v.getX(), v.getY() + 1.35, v.getZ(),
                vHeadPos
        ) || isRayUnblockedForVillager(
                mc,
                mc.player.getX(), mc.player.getEyeY(), mc.player.getZ(),
                v.getX(), v.getY() + 1.60, v.getZ(),
                vHeadPos
        );
    }

    private List<Villager> scanHallTargetVillagers(Minecraft mc, Set<String> targetProfs) {
        List<Villager> out = new ArrayList<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof Villager v) || !v.isAlive() || v.isRemoved() || v.isBaby()) continue;
            if (Math.abs(v.getY() - mc.player.getY()) > HALL_SCAN_Y) continue;
            double hDist = Math.hypot(v.getX() - mc.player.getX(), v.getZ() - mc.player.getZ());
            if (hDist > HALL_SCAN_XZ) continue;
            String prof = getVillagerProfession(v);
            if (!targetProfs.contains(prof)) continue;
            out.add(v);
        }
        return out;
    }

    private Villager pickBestReadyVillager(Minecraft mc, List<Villager> ready) {
        Villager best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (Villager v : ready) {
            double sc = AutoTradeLogic.scoreMultiFloorDistance(
                    mc.player.getX(), mc.player.getY(), mc.player.getZ(), v.getX(), v.getY(), v.getZ());
            if (sc < bestScore) {
                bestScore = sc;
                best = v;
            }
        }
        return best;
    }

    private ItemEntity findNearestHallFloatingLoot(
            Minecraft mc,
            AutoTradeLogic.TradingHallZone zone,
            Set<Item> wantItems,
            long now
    ) {
        ItemEntity best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof ItemEntity ie) || !ie.isAlive() || ie.isRemoved()) continue;
            Long skipUntil = skippedLootUntil.get(ie.getId());
            if (skipUntil != null && now < skipUntil) continue;
            ItemStack st = ie.getItem();
            if (st.isEmpty() || !wantItems.contains(st.getItem())) continue;
            if (!AutoTradeLogic.isWithinHallRadius(ie.getX(), ie.getY(), ie.getZ(), zone, AutoTradeLogic.DEFAULT_HALL_CONTAINER_RADIUS)) {
                continue;
            }
            double sc = AutoTradeLogic.scoreMultiFloorDistance(
                    mc.player.getX(), mc.player.getY(), mc.player.getZ(), ie.getX(), ie.getY(), ie.getZ());
            if (sc < bestScore) {
                bestScore = sc;
                best = ie;
            }
        }
        return best;
    }

    private BlockPos[] findBestAccessibleHallContainer(Minecraft mc, AutoTradeLogic.TradingHallZone zone) {
        int minX = (int) Math.floor(zone.minX() - AutoTradeLogic.DEFAULT_HALL_CONTAINER_RADIUS);
        int maxX = (int) Math.ceil(zone.maxX() + AutoTradeLogic.DEFAULT_HALL_CONTAINER_RADIUS);
        int minY = Math.max(-64, (int) Math.floor(zone.minY() - 2));
        int maxY = Math.min(319, (int) Math.ceil(zone.maxY() + 3));
        int minZ = (int) Math.floor(zone.minZ() - AutoTradeLogic.DEFAULT_HALL_CONTAINER_RADIUS);
        int maxZ = (int) Math.ceil(zone.maxZ() + AutoTradeLogic.DEFAULT_HALL_CONTAINER_RADIUS);

        BlockPos bestContainer = null;
        BlockPos bestStand = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                mutA.set(x, minY, z);
                if (!mc.level.hasChunkAt(mutA)) continue;
                for (int y = minY; y <= maxY; y++) {
                    if (!AutoTradeLogic.isWithinHallRadius(x + 0.5, y + 0.5, z + 0.5, zone, AutoTradeLogic.DEFAULT_HALL_CONTAINER_RADIUS)) {
                        continue;
                    }
                    long key = BlockPos.asLong(x, y, z);
                    if (exhaustedContainers.contains(key) || inaccessibleContainers.contains(key)) {
                        continue;
                    }
                    mutA.set(x, y, z);
                    BlockState st = mc.level.getBlockState(mutA);
                    if (!isStorageContainerBlock(st)) continue;

                    if (st.getBlock() instanceof ChestBlock) {
                        mutB.set(x, y + 1, z);
                        BlockState above = mc.level.getBlockState(mutB);
                        if (!above.isAir() && above.blocksMotion() && !(above.getBlock() instanceof ChestBlock)) {
                            inaccessibleContainers.add(key);
                            continue;
                        }
                    }

                    BlockPos stand = findAccessibleStandSpotForContainer(mc, mutA);
                    if (stand == null) {
                        inaccessibleContainers.add(key);
                        continue;
                    }

                    double sc = AutoTradeLogic.scoreMultiFloorDistance(
                            mc.player.getX(), mc.player.getY(), mc.player.getZ(), x + 0.5, y + 0.5, z + 0.5);
                    if (sc < bestScore) {
                        bestScore = sc;
                        bestContainer = mutA.immutable();
                        bestStand = stand;
                    }
                }
            }
        }
        return (bestContainer != null && bestStand != null) ? new BlockPos[]{bestContainer, bestStand} : null;
    }

    // CHANGED (v2.3.3): Restock containers exclude Lime Shulker Boxes (reserved exclusively for Emerald storage!)
    private boolean isStorageContainerBlock(BlockState st) {
        if (st == null || st.isAir() || st.is(Blocks.LIME_SHULKER_BOX)) return false;
        Block b = st.getBlock();
        return b instanceof ChestBlock || b instanceof BarrelBlock || b instanceof ShulkerBoxBlock;
    }

    // CHANGED (v2.3.3): Dynamically locates the nearest accessible, non-full Lime Shulker Box anywhere in/around the trading hall!
    private BlockPos[] findBestAccessibleLimeShulker(Minecraft mc, AutoTradeLogic.TradingHallZone zone) {
        double radius = AutoTradeLogic.LIME_SHULKER_SEARCH_RADIUS;
        int minX = (int) Math.floor(zone.minX() - radius);
        int maxX = (int) Math.ceil(zone.maxX() + radius);
        int minY = Math.max(-64, (int) Math.floor(zone.minY() - 2));
        int maxY = Math.min(319, (int) Math.ceil(zone.maxY() + 3));
        int minZ = (int) Math.floor(zone.minZ() - radius);
        int maxZ = (int) Math.ceil(zone.maxZ() + radius);

        BlockPos bestShulker = null;
        BlockPos bestStand = null;
        double bestScore = Double.POSITIVE_INFINITY;

        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                mutA.set(x, minY, z);
                if (!mc.level.hasChunkAt(mutA)) continue;
                for (int y = minY; y <= maxY; y++) {
                    if (!AutoTradeLogic.isWithinHallRadius(x + 0.5, y + 0.5, z + 0.5, zone, radius)) {
                        continue;
                    }
                    long key = BlockPos.asLong(x, y, z);
                    if (fullEmeraldShulkers.contains(key) || inaccessibleContainers.contains(key)) {
                        continue;
                    }
                    mutA.set(x, y, z);
                    if (!mc.level.getBlockState(mutA).is(Blocks.LIME_SHULKER_BOX)) continue;

                    BlockPos stand = findAccessibleStandSpotForContainer(mc, mutA);
                    if (stand == null) {
                        inaccessibleContainers.add(key);
                        continue;
                    }
                    double sc = AutoTradeLogic.scoreMultiFloorDistance(
                            mc.player.getX(), mc.player.getY(), mc.player.getZ(), x + 0.5, y + 0.5, z + 0.5);
                    if (sc < bestScore) {
                        bestScore = sc;
                        bestShulker = mutA.immutable();
                        bestStand = stand;
                    }
                }
            }
        }
        return (bestShulker != null && bestStand != null) ? new BlockPos[]{bestShulker, bestStand} : null;
    }

    // CHANGED (v2.3.2): Supports floor-sunken containers (dy = +1, e.g. chest flush with floor at Y=62, player on Y=63)
    // and checks unobstructed line-of-sight to EITHER center (0.5) OR exposed top face (0.94)!
    private BlockPos findAccessibleStandSpotForContainer(Minecraft mc, BlockPos containerPos) {
        int cx = containerPos.getX(), cy = containerPos.getY(), cz = containerPos.getZ();
        BlockPos best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = -1; dy <= 1; dy++) {
                    if (!AutoTradeLogic.isAllowedContainerStandOffset(dx, dy, dz)) continue;
                    int sx = cx + dx, sy = cy + dy, sz = cz + dz;
                    if (!isTwoBlockAirPassable(mc, sx, sy, sz)) continue;
                    // Require solid walkable support below standing spot (unless flying)
                    if (!mc.player.getAbilities().flying) {
                        mutB.set(sx, sy - 1, sz);
                        if (!mc.level.hasChunkAt(mutB)) continue;
                        BlockState below = mc.level.getBlockState(mutB);
                        if (below.isAir() || !below.blocksMotion()) continue;
                    }
                    if (!hasClearRayToContainerFrom(mc, sx + 0.5, sy + 1.4, sz + 0.5, containerPos)) {
                        continue;
                    }
                    double d = Math.hypot(sx + 0.5 - mc.player.getX(), sz + 0.5 - mc.player.getZ());
                    // Slight preference for standing beside a sunken chest rather than directly on top of it
                    double score = d + ((dx == 0 && dz == 0) ? 0.65 : 0.0);
                    if (score < bestScore) {
                        bestScore = score;
                        best = new BlockPos(sx, sy, sz);
                    }
                }
            }
        }
        return best;
    }

    private boolean isTwoBlockAirPassable(Minecraft mc, int x, int y, int z) {
        mutB.set(x, y, z);
        if (!mc.level.hasChunkAt(mutB)) return false;
        BlockState feet = mc.level.getBlockState(mutB);
        if (blocksAccessOrClosedDoor(feet)) return false;
        mutB.set(x, y + 1, z);
        BlockState head = mc.level.getBlockState(mutB);
        return !blocksAccessOrClosedDoor(head);
    }

    private boolean hasClearLineOfSightToBlock(Minecraft mc, BlockPos targetPos) {
        return hasClearRayToContainerFrom(mc, mc.player.getX(), mc.player.getEyeY(), mc.player.getZ(), targetPos);
    }

    private boolean hasClearRayToContainerFrom(Minecraft mc, double eyeX, double eyeY, double eyeZ, BlockPos targetPos) {
        double cx = targetPos.getX() + 0.5;
        double cz = targetPos.getZ() + 0.5;
        // 1. Check exposed top face first when eye is above the container (essential for sunken floor chests!)
        if (eyeY > targetPos.getY() + 0.95) {
            if (isRayUnblockedBetween(mc, eyeX, eyeY, eyeZ, cx, targetPos.getY() + 0.94, cz, targetPos)) {
                return true;
            }
        }
        // 2. Standard block-center check for wall/floor-standing containers
        return isRayUnblockedBetween(mc, eyeX, eyeY, eyeZ, cx, targetPos.getY() + 0.5, cz, targetPos);
    }

    private boolean isRayUnblockedBetween(
            Minecraft mc,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            BlockPos targetPos
    ) {
        double dist = Math.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
        int steps = Math.max(4, (int) Math.ceil(dist * 4.0));
        for (int i = 1; i < steps; i++) {
            double t = i / (double) steps;
            int bx = (int) Math.floor(x0 + (x1 - x0) * t);
            int by = (int) Math.floor(y0 + (y1 - y0) * t);
            int bz = (int) Math.floor(z0 + (z1 - z0) * t);
            if (bx == targetPos.getX() && by == targetPos.getY() && bz == targetPos.getZ()) {
                return true;
            }
            mutB.set(bx, by, bz);
            if (!mc.level.hasChunkAt(mutB)) return false;
            BlockState st = mc.level.getBlockState(mutB);
            if (blocksAccessOrClosedDoor(st)) {
                return false;
            }
        }
        return true;
    }

    private boolean isRayUnblockedForVillager(
            Minecraft mc,
            double x0, double y0, double z0,
            double x1, double y1, double z1,
            BlockPos targetPos
    ) {
        double dist = Math.sqrt((x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0));
        int steps = Math.max(4, (int) Math.ceil(dist * 4.0));
        for (int i = 1; i < steps; i++) {
            double t = i / (double) steps;
            int bx = (int) Math.floor(x0 + (x1 - x0) * t);
            int by = (int) Math.floor(y0 + (y1 - y0) * t);
            int bz = (int) Math.floor(z0 + (z1 - z0) * t);
            if (bx == targetPos.getX() && by == targetPos.getY() && bz == targetPos.getZ()) {
                return true;
            }
            mutB.set(bx, by, bz);
            if (!mc.level.hasChunkAt(mutB)) return false;
            BlockState st = mc.level.getBlockState(mutB);
            if (blocksVillagerClickRay(st)) {
                return false;
            }
        }
        return true;
    }

    private boolean blocksVillagerClickRay(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        boolean isDoor = b instanceof DoorBlock;
        boolean isGate = b instanceof FenceGateBlock;
        boolean isOpen = (isDoor && st.hasProperty(DoorBlock.OPEN) && st.getValue(DoorBlock.OPEN))
                || (isGate && st.hasProperty(FenceGateBlock.OPEN) && st.getValue(FenceGateBlock.OPEN));
        return AutoTradeLogic.blocksVillagerClickRay(
                false,
                b instanceof TrapDoorBlock,
                b instanceof SlabBlock,
                b instanceof StairBlock,
                b instanceof CarpetBlock,
                isDoor || isGate,
                isOpen,
                st.blocksMotion()
        );
    }

    // CHANGED (v2.3.1): Open doors & open fence gates are passable; ONLY closed doors/gates & solid walls block access!
    private boolean blocksAccessOrClosedDoor(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        if (b instanceof DoorBlock) {
            return !st.hasProperty(DoorBlock.OPEN) || !st.getValue(DoorBlock.OPEN);
        }
        if (b instanceof FenceGateBlock) {
            return !st.hasProperty(FenceGateBlock.OPEN) || !st.getValue(FenceGateBlock.OPEN);
        }
        return st.blocksMotion();
    }

    private Direction pickFacingTowardPlayer(Minecraft mc, BlockPos target) {
        double dx = mc.player.getX() - (target.getX() + 0.5);
        double dy = mc.player.getEyeY() - (target.getY() + 0.5);
        double dz = mc.player.getZ() - (target.getZ() + 0.5);
        double ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
        if (ay >= ax && ay >= az) return dy >= 0 ? Direction.UP : Direction.DOWN;
        if (ax >= az) return dx >= 0 ? Direction.EAST : Direction.WEST;
        return dz >= 0 ? Direction.SOUTH : Direction.NORTH;
    }

    private void driveFastToward(Minecraft mc, double tx, double ty, double tz, boolean sprint) {
        double dx = tx - mc.player.getX();
        double dz = tz - mc.player.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        mc.player.setYRot(yaw);
        mc.player.setXRot(12.0F);
        mc.options.keyUp.setDown(true);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(sprint);
        mc.player.setSprinting(sprint);
        if (mc.player.getAbilities().flying) {
            // CHANGED (v2.3.7): Tight 2-block-corridor altitude lock so player never scrapes floor ledge or upper ceiling!
            int vCtrl = AutoTradeLogic.computeFlightVerticalControl(mc.player.getY(), mc.player.getDeltaMovement().y, Math.floor(ty));
            mc.options.keyJump.setDown(vCtrl > 0);
            mc.options.keyShift.setDown(vCtrl < 0);
        } else {
            mc.options.keyJump.setDown(mc.player.horizontalCollision);
            mc.options.keyShift.setDown(false);
        }
        keysControlled = true;
    }

    private void aimAtPoint(Minecraft mc, double tx, double ty, double tz) {
        AutoGachaLogic.AimAngles ang = AutoGachaLogic.computeAimAngles(
                mc.player.getX(), mc.player.getEyeY(), mc.player.getZ(), tx, ty, tz);
        mc.player.setYRot(ang.yaw());
        mc.player.setXRot(ang.pitch());
    }

    private void releaseKeys(Minecraft mc, boolean force) {
        if (!force && !keysControlled) return;
        keysControlled = false;
        if (mc != null && mc.options != null) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
            mc.options.keySprint.setDown(false);
            if (mc.player != null) {
                mc.player.setSprinting(false);
            }
        }
    }

    private void transitionAuto(AutoState next, long now) {
        this.autoState = next;
        this.autoStateStartMs = now;
        this.autoActionCooldownMs = now;
    }

    private void resetProgress(long now) {
        this.lastProgressMs = now;
        this.bestProgressDist = Double.POSITIVE_INFINITY;
    }

    private void resetAutonomousState() {
        autoState = AutoState.IDLE;
        targetLootEntityId = -1;
        targetContainerPos = null;
        targetStandPos = null;
        targetVillagerId = -1;
        transitShaftPos = null;
        exhaustedContainers.clear();
        inaccessibleContainers.clear();
        fullEmeraldShulkers.clear();
        depositNoChangeTicks = 0;
        restockLockedVillagers.clear();
        tempSkippedVillagersUntil.clear();
        skippedLootUntil.clear();
        flyCmdAttempts = 0;
        lastFlyCmdMs = 0L;
        flyLiftoffTicks = 0;
        transitAlignedToShaft = false;
        corridorWaypoints.clear();
        corridorWpIdx = 0;
        needRestockBecauseInsufficient = false;
        inventoryTargetCountBeforeRestock = 0;
    }

    private List<VillagerTradeCatalog.TradeRule> collectAllConfiguredRules(ModConfig cfg) {
        List<VillagerTradeCatalog.TradeRule> result = new ArrayList<>();
        for (String ruleId : cfg.presetAutoTradeRules) {
            VillagerTradeCatalog.TradeRule rule = VillagerTradeCatalog.getRule(ruleId);
            if (rule == null) continue;
            if (!cfg.presetAutoTradeMultiProf && !rule.professionId().equals(cfg.presetAutoTradeSingleProf)) {
                continue;
            }
            result.add(rule);
        }
        return result;
    }

    private Set<String> collectTargetProfessions(ModConfig cfg, List<VillagerTradeCatalog.TradeRule> rules) {
        Set<String> out = new HashSet<>();
        if (!cfg.presetAutoTradeMultiProf) {
            out.add(AutoGachaLogic.normalizeProfessionId(cfg.presetAutoTradeSingleProf));
            return out;
        }
        for (VillagerTradeCatalog.TradeRule r : rules) {
            out.add(AutoGachaLogic.normalizeProfessionId(r.professionId()));
        }
        return out;
    }

    private Set<Item> collectTargetInputItems(List<VillagerTradeCatalog.TradeRule> rules) {
        Set<Item> out = new HashSet<>();
        for (VillagerTradeCatalog.TradeRule r : rules) {
            if (r.inputItem() != null) {
                out.add(r.inputItem());
            }
        }
        return out;
    }

    private Set<Item> collectTargetOutputItems(List<VillagerTradeCatalog.TradeRule> rules) {
        Set<Item> out = new HashSet<>();
        for (VillagerTradeCatalog.TradeRule r : rules) {
            if (r.outputItem() != null) {
                out.add(r.outputItem());
            }
        }
        return out;
    }

    private boolean hasAnySlotWithItems(Inventory inv, Set<Item> items) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && items.contains(st.getItem())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasEnoughInputForRules(Inventory inv, List<VillagerTradeCatalog.TradeRule> rules, Set<Item> wantItems) {
        boolean stickActive = wantItems.contains(Items.STICK);
        int sticks = stickActive ? countSpecificItem(inv, Items.STICK) : 0;
        int other = countTotalTargetItems(inv, wantItems) - sticks;
        return AutoTradeLogic.hasEnoughInputItemsToTrade(stickActive, sticks, other, false);
    }

    private int countEmptySlots(Inventory inv) {
        int emp = 0;
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).isEmpty()) emp++;
        }
        return emp;
    }

    private boolean hasPartialStackOf(Inventory inv, Item item) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item) && st.getCount() < st.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private boolean canAcceptRestockForItem(Inventory inv, Item item, boolean hasOutSlot, boolean hasTradableNow) {
        return AutoTradeLogic.shouldPullMoreRestockStacks(
                countEmptySlots(inv), hasPartialStackOf(inv, item), hasOutSlot, hasTradableNow);
    }

    private boolean canAcceptRestockForAny(Inventory inv, Set<Item> wantItems, boolean hasOutSlot, boolean hasTradableNow) {
        int emp = countEmptySlots(inv);
        for (Item it : wantItems) {
            if (AutoTradeLogic.shouldPullMoreRestockStacks(emp, hasPartialStackOf(inv, it), hasOutSlot, hasTradableNow)) {
                return true;
            }
        }
        return false;
    }

    private int countSpecificItem(Inventory inv, Item item) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(item)) {
                total += st.getCount();
            }
        }
        return total;
    }

    private int countTotalTargetItems(Inventory inv, Set<Item> wantItems) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && wantItems.contains(st.getItem())) {
                total += st.getCount();
            }
        }
        return total;
    }

    private boolean canAcceptAnyTargetItem(Inventory inv, Set<Item> wantItems) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) return true;
            if (wantItems.contains(st.getItem()) && st.getCount() < st.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private boolean canAcceptSpecificItem(Inventory inv, Item item) {
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty()) return true;
            if (st.is(item) && st.getCount() < st.getMaxStackSize()) {
                return true;
            }
        }
        return false;
    }

    private String getVillagerProfession(Villager v) {
        if (v == null) return "none";
        try {
            return AutoGachaLogic.normalizeProfessionId(v.getVillagerData().profession().getRegisteredName());
        } catch (Exception e) {
            return "none";
        }
    }

    private void recordUsesProgress(MerchantOffer offer) {
        if (offer == null) return;
        int currentUses = offer.getUses();
        if (lastObservedUses >= 0 && currentUses > lastObservedUses) {
            int diff = currentUses - lastObservedUses;
            totalTradesExecuted += diff;
            sessionTotalTrades += diff;
            lastObservedUses = currentUses;
            unchangedAttempts = 0;
            emptyResultRetries = 0;
        }
    }

    private void executeSingleStep(
            Minecraft mc,
            MerchantMenu menu,
            int offerIndex,
            MerchantOffer offer,
            ModConfig cfg,
            long now
    ) {
        ItemStack resultSlotItem = menu.getSlot(2).getItem();
        if (resultSlotItem.isEmpty()) {
            // CHANGED (v2.3.4): Fix infinite freeze when Slot 0 has leftover items (e.g. 2 Sticks) and player bag has 0 empty slots!
            // Vanilla MerchantMenu.tryMoveItems() fails because it cannot return Slot 0 to a full bag -> top up Slot 0/1 directly via PICKUP merge!
            emptyResultRetries++;
            if (emptyResultRetries == 1) {
                selectOfferInternal(mc, menu, offerIndex);
            } else if (emptyResultRetries <= 4) {
                if (!tryTopUpMerchantInputSlots(mc, menu, offer)) {
                    selectOfferInternal(mc, menu, offerIndex);
                }
            } else {
                // Hard safety exit so MerchantScreen can NEVER hang indefinitely!
                unchangedAttempts = 3;
                emptyResultRetries = 0;
                return;
            }
            nextActionMs = now + Math.max(45L, computeTradeDelay(cfg) / 2L);
            return;
        }
        emptyResultRetries = 0;

        int usesBefore = offer.getUses();
        if (lastObservedUses == usesBefore) {
            unchangedAttempts++;
        } else {
            lastObservedUses = usesBefore;
            unchangedAttempts = 0;
        }

        try {
            mc.gameMode.handleContainerInput(menu.containerId, 2, 0, ContainerInput.QUICK_MOVE, mc.player);
        } catch (Exception e) {
            blockedOffers.add(offerIndex);
            unchangedAttempts = 3;
            mc.player.sendOverlayMessage(Component.literal("§c[TinyMacGz] Gagal eksekusi trade: " + e.getClass().getSimpleName()));
        }

        nextActionMs = now + computeTradeDelay(cfg);
    }

    private String detectOpenedVillagerProfession(Minecraft mc, MerchantScreen screen) {
        if (mc.crosshairPickEntity instanceof Villager villager) {
            return getVillagerProfession(villager);
        }
        if (targetVillagerId >= 0 && mc.level != null) {
            Entity e = mc.level.getEntity(targetVillagerId);
            if (e instanceof Villager v) {
                return getVillagerProfession(v);
            }
        }
        if (screen != null && screen.getTitle() != null) {
            String titleLower = screen.getTitle().getString().toLowerCase(Locale.ROOT);
            for (VillagerTradeCatalog.ProfessionInfo info : VillagerTradeCatalog.getProfessions()) {
                if (titleLower.contains(info.id()) || titleLower.contains(info.displayName().toLowerCase(Locale.ROOT))) {
                    return info.id();
                }
            }
        }
        return null;
    }

    private List<VillagerTradeCatalog.TradeRule> collectActiveRules(ModConfig cfg, String profId) {
        if (!cfg.presetAutoTradeMultiProf
                && profId != null
                && !profId.equals(cfg.presetAutoTradeSingleProf)) {
            return List.of();
        }
        return collectAllConfiguredRules(cfg);
    }

    private int findNextMatchingOffer(Minecraft mc, MerchantMenu menu, MerchantOffers offers, List<VillagerTradeCatalog.TradeRule> rules) {
        for (VillagerTradeCatalog.TradeRule rule : rules) {
            for (int i = 0; i < offers.size(); i++) {
                if (blockedOffers.contains(i)) {
                    continue;
                }
                MerchantOffer offer = offers.get(i);
                if (matchesRule(offer, rule) && canExecuteOffer(mc, menu, offer)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private boolean matchesRule(MerchantOffer offer, VillagerTradeCatalog.TradeRule rule) {
        if (offer == null || rule == null) return false;

        ItemStack costA = offer.getCostA();
        ItemStack result = offer.getResult();

        if (!costA.is(rule.inputItem()) || !result.is(rule.outputItem())) {
            return false;
        }

        if (rule.isEnchantedBookRule()) {
            ItemEnchantments stored = result.get(DataComponents.STORED_ENCHANTMENTS);
            if (stored == null || stored.isEmpty()) {
                return false;
            }
            for (var entry : stored.entrySet()) {
                Holder<Enchantment> holder = entry.getKey();
                int level = entry.getIntValue();
                if (rule.enchantmentId().equals(holder.getRegisteredName()) && level == rule.enchantmentLevel()) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    private boolean canExecuteOffer(Minecraft mc, MerchantMenu menu, MerchantOffer offer) {
        if (offer == null || offer.isOutOfStock()) {
            return false;
        }
        ItemStack costA = offer.getCostA();
        ItemStack costB = offer.getCostB();
        if (!costA.isEmpty() && countAvailableItem(mc.player.getInventory(), menu, costA) < costA.getCount()) {
            return false;
        }
        if (!costB.isEmpty() && countAvailableItem(mc.player.getInventory(), menu, costB) < costB.getCount()) {
            return false;
        }
        return true;
    }

    private int countAvailableItem(Inventory inv, MerchantMenu menu, ItemStack required) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i);
            if (!s.isEmpty() && s.is(required.getItem())) {
                total += s.getCount();
            }
        }
        for (int slotIdx = 0; slotIdx <= 1; slotIdx++) {
            ItemStack s = menu.getSlot(slotIdx).getItem();
            if (!s.isEmpty() && s.is(required.getItem())) {
                total += s.getCount();
            }
        }
        return total;
    }

    /**
     * CHANGED (v2.3.4): Directly tops up Merchant input Slot 0 (and Slot 1 if needed) by PICKUP-merging a matching
     * stack from player inventory slots (3..38), then returning any cursor remainder to the vacated source slot.
     * Works seamlessly even when player inventory has 0 empty slots (36/36 full)!
     */
    private boolean tryTopUpMerchantInputSlots(Minecraft mc, MerchantMenu menu, MerchantOffer offer) {
        if (mc == null || mc.player == null || mc.gameMode == null || offer == null) {
            return false;
        }
        if (!menu.getCarried().isEmpty()) {
            return false;
        }
        boolean movedAny = false;
        ItemStack costA = offer.getCostA();
        if (!costA.isEmpty()) {
            movedAny |= topUpSingleMerchantSlot(mc, menu, 0, costA);
        }
        ItemStack costB = offer.getCostB();
        if (!costB.isEmpty()) {
            movedAny |= topUpSingleMerchantSlot(mc, menu, 1, costB);
        }
        return movedAny;
    }

    private boolean topUpSingleMerchantSlot(Minecraft mc, MerchantMenu menu, int merchantSlotIdx, ItemStack required) {
        ItemStack cur = menu.getSlot(merchantSlotIdx).getItem();
        if (!cur.isEmpty() && cur.is(required.getItem()) && cur.getCount() >= required.getCount()) {
            return false;
        }
        // If merchant slot contains a DIFFERENT item, only move it out if there's an empty player slot
        if (!cur.isEmpty() && !cur.is(required.getItem())) {
            int emp = findEmptySlotInMerchantMenu(menu);
            if (emp < 0) return false;
            try {
                mc.gameMode.handleContainerInput(menu.containerId, merchantSlotIdx, 0, ContainerInput.PICKUP, mc.player);
                if (!menu.getCarried().isEmpty()) {
                    mc.gameMode.handleContainerInput(menu.containerId, emp, 0, ContainerInput.PICKUP, mc.player);
                }
            } catch (Exception ignored) {
                return false;
            }
            cur = menu.getSlot(merchantSlotIdx).getItem();
        }

        // Find the largest matching stack in player slots (3..38) to merge directly into merchantSlotIdx
        int bestSrc = -1;
        int bestCount = 0;
        int totalSlots = menu.slots.size();
        for (int i = 3; i < totalSlots; i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (!st.isEmpty() && st.is(required.getItem()) && st.getCount() > bestCount) {
                bestCount = st.getCount();
                bestSrc = i;
            }
        }
        if (bestSrc < 0) {
            return false;
        }
        try {
            // 1. Pick up full stack from bestSrc (vacating bestSrc)
            mc.gameMode.handleContainerInput(menu.containerId, bestSrc, 0, ContainerInput.PICKUP, mc.player);
            // 2. Click merchantSlotIdx -> merges up to max stack (64) into merchantSlotIdx!
            mc.gameMode.handleContainerInput(menu.containerId, merchantSlotIdx, 0, ContainerInput.PICKUP, mc.player);
            // 3. Return any leftover (e.g. 2 Sticks) right back into the now-vacated bestSrc slot!
            if (!menu.getCarried().isEmpty()) {
                mc.gameMode.handleContainerInput(menu.containerId, bestSrc, 0, ContainerInput.PICKUP, mc.player);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private int findEmptySlotInMerchantMenu(MerchantMenu menu) {
        int total = menu.slots.size();
        for (int i = 3; i < total; i++) {
            if (menu.getSlot(i).getItem().isEmpty()) {
                return i;
            }
        }
        return -1;
    }

    private void selectOfferInternal(Minecraft mc, MerchantMenu menu, int offerIndex) {
        selectingInternally = true;
        try {
            menu.setSelectionHint(offerIndex);
            menu.tryMoveItems(offerIndex);
            if (mc.player != null && mc.player.connection != null) {
                mc.player.connection.send(new ServerboundSelectTradePacket(offerIndex));
            }
        } finally {
            selectingInternally = false;
        }
    }

    private long computeTradeDelay(ModConfig cfg) {
        long base = cfg.presetAutoTradeDelayMs;
        if (cfg.presetAutoTradeNaturalTiming && cfg.presetAutoTradeJitterMs > 0) {
            double gaussian = random.nextGaussian() * (cfg.presetAutoTradeJitterMs * 0.45);
            long jitter = Math.round(Math.max(-cfg.presetAutoTradeJitterMs, Math.min(cfg.presetAutoTradeJitterMs, gaussian)));
            base += jitter;
        }
        return Math.max(20L, base);
    }

    private void resetScreenState() {
        trackedScreen = null;
        openedVillagerProfessionId = null;
        activeOfferIndex = -1;
        manualClickedOfferIndex = -1;
        awaitingQuickMove = false;
        autoFinishedScreen = false;
        totalTradesExecuted = 0;
        lastObservedUses = -1;
        unchangedAttempts = 0;
        emptyResultRetries = 0;
        blockedOffers.clear();
        nextActionMs = 0L;
    }
}
