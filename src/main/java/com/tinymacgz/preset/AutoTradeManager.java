package com.tinymacgz.preset;

import com.tinymacgz.config.ModConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

public class AutoTradeManager {
    private static final AutoTradeManager INSTANCE = new AutoTradeManager();
    private final Random random = new Random();

    private MerchantScreen trackedScreen = null;
    private String openedVillagerProfessionId = null;
    private boolean selectingInternally = false;
    private int activeOfferIndex = -1;
    private boolean awaitingQuickMove = false;
    private boolean autoFinishedScreen = false;
    private long nextActionMs = 0L;

    // Penghitung transaksi yang benar-benar berhasil & pelacak offer macet (misal inventory penuh)
    private int totalTradesExecuted = 0;
    private int lastObservedUses = -1;
    private int unchangedAttempts = 0;
    private final Set<Integer> blockedOffers = new HashSet<>();

    // Mode Semi-Otomatis
    private int semiOfferIndex = -1;

    public static AutoTradeManager getInstance() {
        return INSTANCE;
    }

    public void onManualOfferSelected(int offerIndex) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoTradeEnabled || selectingInternally) {
            return;
        }
        if (!"SEMI".equals(cfg.presetAutoTradeMode)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!(mc.gui.screen() instanceof MerchantScreen)) {
            return;
        }
        this.semiOfferIndex = offerIndex;
        this.activeOfferIndex = offerIndex;
        this.awaitingQuickMove = true;
        this.autoFinishedScreen = false;
        this.totalTradesExecuted = 0;
        this.lastObservedUses = -1;
        this.unchangedAttempts = 0;
        this.nextActionMs = System.currentTimeMillis() + Math.max(25L, computeTradeDelay(cfg));
    }

    public void onDisconnected() {
        resetScreenState();
    }

    public void tick(Minecraft mc) {
        update(mc);
    }

    /**
     * Dipanggil di setiap frame render (ScreenOverlayMixin) dan client tick
     * agar delay di bawah 50 ms (misal 20-45 ms) benar-benar responsif.
     */
    public void update(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.presetAutoTradeEnabled || mc == null || mc.player == null || mc.gameMode == null) {
            resetScreenState();
            return;
        }

        if (!(mc.gui.screen() instanceof MerchantScreen merchantScreen)) {
            resetScreenState();
            return;
        }

        long now = System.currentTimeMillis();
        if (trackedScreen != merchantScreen) {
            resetScreenState();
            trackedScreen = merchantScreen;
            openedVillagerProfessionId = detectOpenedVillagerProfession(mc, merchantScreen);
            // Jeda awal singkat agar daftar offer dari server sudah sinkron
            nextActionMs = now + Math.max(90L, computeTradeDelay(cfg));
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

        // 1. Mode Semi-Otomatis (memborong offer yang baru diklik manual oleh pemain)
        if ("SEMI".equals(cfg.presetAutoTradeMode)) {
            if (semiOfferIndex >= 0 && semiOfferIndex < offers.size()) {
                MerchantOffer offer = offers.get(semiOfferIndex);
                recordUsesProgress(offer);

                if (canExecuteOffer(mc, menu, offer) && unchangedAttempts < 3) {
                    executeSingleStep(mc, menu, semiOfferIndex, offer, cfg, now);
                    return;
                }

                boolean tradedSomething = totalTradesExecuted > 0;
                semiOfferIndex = -1;
                activeOfferIndex = -1;
                awaitingQuickMove = false;
                unchangedAttempts = 0;
                lastObservedUses = -1;
                totalTradesExecuted = 0;

                if (cfg.presetAutoTradeAutoClose && tradedSomething) {
                    mc.player.closeContainer();
                    resetScreenState();
                }
            }
            return;
        }

        // 2. Mode Otomatis (berdasarkan daftar profesi & item pilihan pemain)
        if (autoFinishedScreen) {
            return;
        }

        List<VillagerTradeCatalog.TradeRule> activeRules = collectActiveRules(cfg);
        if (activeRules.isEmpty()) {
            autoFinishedScreen = true;
            return;
        }

        // Lanjutkan eksekusi offer yang sedang aktif
        if (awaitingQuickMove && activeOfferIndex >= 0 && activeOfferIndex < offers.size()) {
            MerchantOffer cur = offers.get(activeOfferIndex);
            recordUsesProgress(cur);

            if (canExecuteOffer(mc, menu, cur) && unchangedAttempts < 3) {
                executeSingleStep(mc, menu, activeOfferIndex, cur, cfg, now);
                return;
            }

            // Tandai offer sebagai blocked jika gagal 3x berturut-turut (misal inventory penuh)
            if (unchangedAttempts >= 3) {
                blockedOffers.add(activeOfferIndex);
            }
            awaitingQuickMove = false;
            activeOfferIndex = -1;
            unchangedAttempts = 0;
            lastObservedUses = -1;
        }

        // Cari offer berikutnya yang cocok dan belum diblokir
        int nextIdx = findNextMatchingOffer(mc, menu, offers, activeRules);
        if (nextIdx >= 0) {
            activeOfferIndex = nextIdx;
            awaitingQuickMove = true;
            lastObservedUses = offers.get(nextIdx).getUses();
            unchangedAttempts = 0;
            selectOfferInternal(mc, menu, nextIdx);
            nextActionMs = now + Math.max(30L, computeTradeDelay(cfg) / 2L);
            return;
        }

        // Semua offer yang bisa ditransaksikan telah selesai
        autoFinishedScreen = true;

        // AutoClose HANYA menutup layar jika minimal 1 transaksi benar-benar berhasil dilakukan
        // (jadi jika bahan kurang / stok kosong / cuma mau lihat villager, layar tetap terbuka)
        if (cfg.presetAutoTradeAutoClose && totalTradesExecuted > 0) {
            mc.player.closeContainer();
            resetScreenState();
        }
    }

    private void recordUsesProgress(MerchantOffer offer) {
        if (offer == null) return;
        int currentUses = offer.getUses();
        if (lastObservedUses >= 0 && currentUses > lastObservedUses) {
            totalTradesExecuted += (currentUses - lastObservedUses);
            lastObservedUses = currentUses;
            unchangedAttempts = 0;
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
            // Isi ulang slot input (0 & 1) dari inventory pemain
            selectOfferInternal(mc, menu, offerIndex);
            nextActionMs = now + Math.max(30L, computeTradeDelay(cfg) / 2L);
            return;
        }

        int usesBefore = offer.getUses();
        if (lastObservedUses == usesBefore) {
            unchangedAttempts++;
        } else {
            lastObservedUses = usesBefore;
            unchangedAttempts = 0;
        }

        // Ambil hasil trade langsung di slot 2 dengan API native MC 26.2 (ContainerInput.QUICK_MOVE)
        try {
            mc.gameMode.handleContainerInput(menu.containerId, 2, 0, ContainerInput.QUICK_MOVE, mc.player);
        } catch (Exception e) {
            blockedOffers.add(offerIndex);
            unchangedAttempts = 3;
            mc.player.sendOverlayMessage(Component.literal("§c[TinyMacGz] Gagal eksekusi trade: " + e.getClass().getSimpleName()));
        }

        nextActionMs = now + computeTradeDelay(cfg);
    }

    /**
     * Deteksi profesi Villager sebenarnya yang sedang dibuka pemain:
     * 1. Cek entity Villager yang sedang dibidik (VillagerData.profession()), akurat di semua bahasa & villager yang di-rename.
     * 2. Fallback dari judul MerchantScreen (misal "Fletcher - Master").
     */
    private String detectOpenedVillagerProfession(Minecraft mc, MerchantScreen screen) {
        if (mc.crosshairPickEntity instanceof Villager villager) {
            String rawId = villager.getVillagerData().profession().getRegisteredName();
            if (rawId != null && !rawId.isBlank()) {
                int colon = rawId.indexOf(':');
                String clean = (colon >= 0) ? rawId.substring(colon + 1) : rawId;
                return clean.toLowerCase(Locale.ROOT);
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

    private List<VillagerTradeCatalog.TradeRule> collectActiveRules(ModConfig cfg) {
        // Di mode Single Profesi, pastikan profesi Villager sebenarnya cocok dengan profesi yang dipilih!
        if (!cfg.presetAutoTradeMultiProf
                && openedVillagerProfessionId != null
                && !openedVillagerProfessionId.equals(cfg.presetAutoTradeSingleProf)) {
            return List.of();
        }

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
        semiOfferIndex = -1;
        awaitingQuickMove = false;
        autoFinishedScreen = false;
        totalTradesExecuted = 0;
        lastObservedUses = -1;
        unchangedAttempts = 0;
        blockedOffers.clear();
        nextActionMs = 0L;
    }
}
