package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class AutoTradeManager {
    private static final AutoTradeManager INSTANCE = new AutoTradeManager();
    private final Random random = new Random();

    private MerchantScreen trackedScreen = null;
    private boolean selectingInternally = false;
    private int activeOfferIndex = -1;
    private boolean awaitingQuickMove = false;
    private boolean autoHasMatchedOffer = false;
    private boolean autoFinishedScreen = false;
    private long nextActionMs = 0L;

    // Quick Mode state
    private int quickOfferIndex = -1;

    // Cached reflection untuk handleInventoryMouseClick (kompatibel lintas ClickType/ContainerInput)
    private Method cachedClickMethod = null;
    private Object cachedQuickMoveEnum = null;
    private boolean reflectionChecked = false;

    public static AutoTradeManager getInstance() {
        return INSTANCE;
    }

    public void onManualOfferSelected(int offerIndex) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoTradeEnabled || selectingInternally) {
            return;
        }
        if (!"QUICK".equals(cfg.presetAutoTradeMode) && !"BOTH".equals(cfg.presetAutoTradeMode)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.screen instanceof MerchantScreen)) {
            return;
        }
        this.quickOfferIndex = offerIndex;
        this.activeOfferIndex = offerIndex;
        this.awaitingQuickMove = true;
        this.autoFinishedScreen = false;
        this.nextActionMs = System.currentTimeMillis() + computeTradeDelay(cfg);
    }

    public void onDisconnected() {
        resetScreenState();
    }

    public void tick(Minecraft mc) {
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
            // Jeda awal singkat agar paket offers dari server sudah diterima penuh
            nextActionMs = now + Math.max(120L, computeTradeDelay(cfg));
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

        // 1. Jika Quick Mode aktif pada offer yang diklik manual oleh user
        if (quickOfferIndex >= 0 && ("QUICK".equals(cfg.presetAutoTradeMode) || "BOTH".equals(cfg.presetAutoTradeMode))) {
            if (quickOfferIndex < offers.size()) {
                MerchantOffer offer = offers.get(quickOfferIndex);
                if (canExecuteOffer(mc, menu, offer)) {
                    selectOfferInternal(mc, menu, quickOfferIndex);
                    invokeQuickMoveResult(mc, menu);
                    nextActionMs = now + computeTradeDelay(cfg);
                    return;
                }
            }
            // Selesai memborong offer manual
            quickOfferIndex = -1;
            activeOfferIndex = -1;
            awaitingQuickMove = false;
            if (cfg.presetAutoTradeAutoClose && "QUICK".equals(cfg.presetAutoTradeMode)) {
                mc.player.closeContainer();
                resetScreenState();
                return;
            }
        }

        // 2. Mode Otomatis (AUTO atau BOTH)
        if (!"AUTO".equals(cfg.presetAutoTradeMode) && !"BOTH".equals(cfg.presetAutoTradeMode)) {
            return;
        }

        if (autoFinishedScreen) {
            return;
        }

        List<VillagerTradeCatalog.TradeRule> activeRules = collectActiveRules(cfg);
        if (activeRules.isEmpty()) {
            return;
        }

        // Cek apakah masih sedang mengeksekusi offer yang sudah dipilih
        if (awaitingQuickMove && activeOfferIndex >= 0 && activeOfferIndex < offers.size()) {
            MerchantOffer cur = offers.get(activeOfferIndex);
            if (canExecuteOffer(mc, menu, cur)) {
                selectOfferInternal(mc, menu, activeOfferIndex);
                invokeQuickMoveResult(mc, menu);
                nextActionMs = now + computeTradeDelay(cfg);
                return;
            }
            awaitingQuickMove = false;
            activeOfferIndex = -1;
        }

        // Cari offer berikutnya yang cocok dengan daftar rule aktif
        int nextIdx = findNextMatchingOffer(mc, menu, offers, activeRules);
        if (nextIdx >= 0) {
            autoHasMatchedOffer = true;
            activeOfferIndex = nextIdx;
            awaitingQuickMove = true;
            selectOfferInternal(mc, menu, nextIdx);
            // Beri jeda singkat setelah memilih trade sebelum Shift-click result slot
            nextActionMs = now + Math.max(45L, computeTradeDelay(cfg) / 2L);
            return;
        }

        // Cek apakah villager ini memang punya trade yang cocok (meski sudah out of stock / bahan habis)
        boolean anyRulePresentOnVillager = autoHasMatchedOffer || hasAnyMatchingOffer(offers, activeRules);
        autoFinishedScreen = true;

        if (cfg.presetAutoTradeAutoClose && anyRulePresentOnVillager) {
            mc.player.closeContainer();
            resetScreenState();
        }
    }

    private List<VillagerTradeCatalog.TradeRule> collectActiveRules(ModConfig cfg) {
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

    private int findNextMatchingOffer(Minecraft mc, MerchantMenu menu, MerchantOffers offers, List<VillagerTradeCatalog.TradeRule> rules) {
        // Iterasi berdasarkan urutan rule user (misal Paper -> Emerald dulu, baru Emerald -> Mending!)
        for (VillagerTradeCatalog.TradeRule rule : rules) {
            for (int i = 0; i < offers.size(); i++) {
                MerchantOffer offer = offers.get(i);
                if (matchesRule(offer, rule) && canExecuteOffer(mc, menu, offer)) {
                    return i;
                }
            }
        }
        return -1;
    }

    private boolean hasAnyMatchingOffer(MerchantOffers offers, List<VillagerTradeCatalog.TradeRule> rules) {
        for (VillagerTradeCatalog.TradeRule rule : rules) {
            for (MerchantOffer offer : offers) {
                if (matchesRule(offer, rule)) {
                    return true;
                }
            }
        }
        return false;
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
        // Hitung juga item yang sudah berada di slot input trade 0 & 1
        for (int slotIdx = 0; slotIdx <= 1; slotIdx++) {
            ItemStack s = menu.getSlot(slotIdx).getItem();
            if (!s.isEmpty() && s.is(required.getItem())) {
                total += s.getCount();
            }
        }
        return total;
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

    private void invokeQuickMoveResult(Minecraft mc, MerchantMenu menu) {
        if (mc.gameMode == null || mc.player == null) return;
        ensureClickReflection(mc.gameMode.getClass());
        if (cachedClickMethod == null || cachedQuickMoveEnum == null) return;
        try {
            cachedClickMethod.invoke(mc.gameMode, menu.containerId, 2, 0, cachedQuickMoveEnum, mc.player);
        } catch (Exception ignored) {
        }
    }

    private void ensureClickReflection(Class<?> gameModeClass) {
        if (reflectionChecked) return;
        reflectionChecked = true;
        for (Method m : gameModeClass.getMethods()) {
            if (!m.getName().equals("handleInventoryMouseClick")) continue;
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 5
                    && params[0] == int.class
                    && params[1] == int.class
                    && params[2] == int.class
                    && params[3].isEnum()
                    && Player.class.isAssignableFrom(params[4])) {
                Object[] constants = params[3].getEnumConstants();
                if (constants != null && constants.length > 1) {
                    Object quickMove = constants[1];
                    for (Object c : constants) {
                        if ("QUICK_MOVE".equals(((Enum<?>) c).name())) {
                            quickMove = c;
                            break;
                        }
                    }
                    cachedClickMethod = m;
                    cachedQuickMoveEnum = quickMove;
                    return;
                }
            }
        }
    }

    private long computeTradeDelay(ModConfig cfg) {
        long base = cfg.presetAutoTradeDelayMs;
        if (cfg.presetAutoTradeNaturalTiming && cfg.presetAutoTradeJitterMs > 0) {
            double gaussian = random.nextGaussian() * (cfg.presetAutoTradeJitterMs * 0.45);
            long jitter = Math.round(Math.max(-cfg.presetAutoTradeJitterMs, Math.min(cfg.presetAutoTradeJitterMs, gaussian)));
            base += jitter;
        }
        return Math.max(25L, base);
    }

    private void resetScreenState() {
        trackedScreen = null;
        activeOfferIndex = -1;
        quickOfferIndex = -1;
        awaitingQuickMove = false;
        autoHasMatchedOffer = false;
        autoFinishedScreen = false;
        nextActionMs = 0L;
    }
}
