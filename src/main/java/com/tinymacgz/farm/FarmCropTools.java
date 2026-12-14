package com.tinymacgz.farm;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.AutoFarmManager.CropKind;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CarpetBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Multi-crop block/item identification and automatic dual-tool management (Pickaxe Fortune VII+ & Hoe Planter).
 * Automatically supports mixed-crop towers by detecting each floor's crop and pulling the matching Hoe from upper
 * inventory slots (9..35) to hotbar when needed — zero user input required.
 */
public final class FarmCropTools {
    public static final int FULL_MONEY_MIN_FORTUNE = 7;

    private static final Pattern STRIP_COLOR = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");
    private static final Pattern FORTUNE_LORE = Pattern.compile("(?i)fortune\\s+([ivxlcdm]+|\\d+)\\b");
    private static final Pattern PLANTER_WORD = Pattern.compile("(?i)(?<![a-z])planter\\b");
    private static final Pattern PLANTER_LEVEL = Pattern.compile("(?i)(?<![a-z])planter\\s+([ivxlcdm]+|\\d+)\\b");

    private FarmCropTools() {
    }

    public static String stripColors(String s) {
        if (s == null || s.isEmpty()) return "";
        return STRIP_COLOR.matcher(s).replaceAll("").trim();
    }

    public static boolean isFarmlandBase(BlockState st) {
        return st != null && (st.is(Blocks.FARMLAND) || st.is(Blocks.SOUL_SAND));
    }

    public static boolean isCropState(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        return b instanceof CropBlock || b instanceof NetherWartBlock;
    }

    public static boolean isMatureCropState(BlockState st) {
        if (st == null || st.isAir()) return false;
        Block b = st.getBlock();
        if (b instanceof CropBlock crop) {
            return crop.isMaxAge(st);
        }
        if (b instanceof NetherWartBlock) {
            return st.getValue(NetherWartBlock.AGE) >= 3;
        }
        return false;
    }

    public static boolean isWaterCoverState(BlockState st) {
        if (st == null) return false;
        Block b = st.getBlock();
        return b instanceof TrapDoorBlock
                || b instanceof SlabBlock
                || b instanceof StairBlock
                || b instanceof CarpetBlock
                || st.is(Blocks.LILY_PAD)
                || !st.getFluidState().isEmpty()
                || st.is(Blocks.WATER);
    }

    public static CropKind cropFromBlockState(BlockState st) {
        if (st == null || st.isAir()) return null;
        if (st.is(Blocks.CARROTS)) return CropKind.CARROT;
        if (st.is(Blocks.POTATOES)) return CropKind.POTATO;
        if (st.is(Blocks.WHEAT)) return CropKind.WHEAT;
        if (st.is(Blocks.BEETROOTS)) return CropKind.BEETROOT;
        if (st.is(Blocks.NETHER_WART)) return CropKind.NETHER_WART;
        return null;
    }

    public static boolean isFarmLootItem(Item it) {
        return it == Items.CARROT || it == Items.POTATO || it == Items.POISONOUS_POTATO
                || it == Items.WHEAT || it == Items.WHEAT_SEEDS
                || it == Items.BEETROOT || it == Items.BEETROOT_SEEDS
                || it == Items.NETHER_WART;
    }

    public static int countEmptySlots(Inventory inv) {
        int empty = 0;
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).isEmpty()) empty++;
        }
        return empty;
    }

    public static int countItemInventoryAndHotbar(Inventory inv, Item target) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && st.is(target)) total += st.getCount();
        }
        return total;
    }

    public static int countItemAllSlots(Minecraft mc, Item target) {
        if (mc == null || mc.player == null) return 0;
        int total = countItemInventoryAndHotbar(mc.player.getInventory(), target);
        ItemStack off = mc.player.getOffhandItem();
        if (!off.isEmpty() && off.is(target)) total += off.getCount();
        return total;
    }

    public static int countAllFarmItemsInventory(Inventory inv) {
        int total = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && isFarmLootItem(st.getItem())) total += st.getCount();
        }
        return total;
    }

    public static int countUsableCropSlots(Inventory inv, CropKind crop) {
        int usable = 0;
        for (int i = 0; i < 36; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || isFarmLootItem(st.getItem())
                    || (crop != null && (st.is(crop.cropItem) || st.is(crop.seedItem)))) {
                usable++;
            }
        }
        return Math.max(6, usable);
    }

    public static boolean hasAnyFarmSeed(Minecraft mc) {
        if (mc == null || mc.player == null) return false;
        for (CropKind k : CropKind.values()) {
            if (countItemAllSlots(mc, k.seedItem) > 0) return true;
        }
        return false;
    }

    public static String pickOtherNonSeedSellCommand(Inventory inv, ModConfig cfg, Item protectedSeed, boolean itemSafe) {
        if (!itemSafe) return null;
        Item[] items = {
                Items.POISONOUS_POTATO, Items.WHEAT, Items.BEETROOT,
                Items.CARROT, Items.POTATO, Items.NETHER_WART,
                Items.WHEAT_SEEDS, Items.BEETROOT_SEEDS
        };
        String[] tokens = {
                "poisonous_potato", "wheat", "beetroot",
                "carrot", "potato", "nether_wart",
                "wheat_seeds", "beetroot_seeds"
        };
        for (int i = 0; i < items.length; i++) {
            if (items[i] == protectedSeed) continue;
            if (countItemInventoryAndHotbar(inv, items[i]) > 0) {
                return FarmGoalPlanner.formatSellCommand(cfg.presetAutoFarmSellCommand, tokens[i]);
            }
        }
        return null;
    }

    // ==================== TOOL DETECTION + AUTO-PULL FROM UPPER INVENTORY ====================

    public static boolean isPickaxe(ItemStack st) {
        if (st == null || st.isEmpty()) return false;
        Item it = st.getItem();
        if (it == Items.NETHERITE_PICKAXE || it == Items.DIAMOND_PICKAXE || it == Items.IRON_PICKAXE
                || it == Items.GOLDEN_PICKAXE || it == Items.STONE_PICKAXE || it == Items.WOODEN_PICKAXE) {
            return true;
        }
        return it.toString().toLowerCase(Locale.ROOT).contains("pickaxe");
    }

    public static boolean isHoe(ItemStack st) {
        if (st == null || st.isEmpty()) return false;
        Item it = st.getItem();
        if (it == Items.NETHERITE_HOE || it == Items.DIAMOND_HOE || it == Items.IRON_HOE
                || it == Items.GOLDEN_HOE || it == Items.STONE_HOE || it == Items.WOODEN_HOE) {
            return true;
        }
        String id = it.toString().toLowerCase(Locale.ROOT);
        return id.contains("_hoe") || id.endsWith(":hoe");
    }

    public static int findFullMoneyPickaxeHotbarSlot(Inventory inv) {
        int best = -1;
        int bestScore = -1;
        for (int s = 0; s < 9; s++) {
            int sc = scoreFullMoneyPickaxe(inv.getItem(s));
            if (sc > bestScore) {
                bestScore = sc;
                best = s;
            }
        }
        return bestScore > 0 ? best : -1;
    }

    public static int scoreFullMoneyPickaxe(ItemStack st) {
        if (!isPickaxe(st) || hasTelepathyEnchant(st)) return 0;
        int fort = getFortuneLevel(st);
        if (fort < FULL_MONEY_MIN_FORTUNE) return 0;
        int score = fort * 100;
        String nameLow = stripColors(st.getHoverName().getString()).toLowerCase(Locale.ROOT);
        if (nameLow.contains("monsoon")) score += 50;
        if (!st.isDamageableItem() || st.has(DataComponents.UNBREAKABLE)) score += 20;
        return score;
    }

    public static int findHoePlanterHotbarSlot(Inventory inv, CropKind crop) {
        int best = -1;
        int bestScore = 0;
        for (int s = 0; s < 9; s++) {
            int sc = scoreHoePlanterForCrop(inv.getItem(s), crop);
            if (sc > bestScore) {
                bestScore = sc;
                best = s;
            }
        }
        return best;
    }

    /**
     * Searches upper inventory (slots 9..35) for a matching Hoe Planter for the current floor's crop
     * and swaps it into hotbar slot 8 (or an empty non-pickaxe hotbar slot) automatically!
     */
    public static int ensureHoePlanterInHotbar(Minecraft mc, CropKind crop, int protectedPickaxeSlot) {
        if (mc == null || mc.player == null) return -1;
        Inventory inv = mc.player.getInventory();
        int existing = findHoePlanterHotbarSlot(inv, crop);
        if (existing >= 0) return existing;

        // Search upper inventory 9..35 for a matching Hoe Planter (mixed-crop tower support!)
        int bestInvSlot = -1;
        int bestScore = 0;
        for (int s = 9; s < 36; s++) {
            int sc = scoreHoePlanterForCrop(inv.getItem(s), crop);
            if (sc > bestScore) {
                bestScore = sc;
                bestInvSlot = s;
            }
        }
        if (bestInvSlot < 0 || mc.gameMode == null || mc.player.inventoryMenu == null) {
            return -1;
        }
        int targetHotbar = -1;
        for (int h = 8; h >= 0; h--) {
            if (h == protectedPickaxeSlot) continue;
            if (inv.getItem(h).isEmpty() || isHoe(inv.getItem(h))) {
                targetHotbar = h;
                break;
            }
        }
        if (targetHotbar < 0) {
            targetHotbar = (protectedPickaxeSlot == 8) ? 7 : 8;
        }
        try {
            int cid = mc.player.inventoryMenu.containerId;
            int hotbarMenuSlot = 36 + targetHotbar;
            mc.gameMode.handleContainerInput(cid, bestInvSlot, 0, ContainerInput.PICKUP, mc.player);
            mc.gameMode.handleContainerInput(cid, hotbarMenuSlot, 0, ContainerInput.PICKUP, mc.player);
            if (!mc.player.inventoryMenu.getCarried().isEmpty()) {
                mc.gameMode.handleContainerInput(cid, bestInvSlot, 0, ContainerInput.PICKUP, mc.player);
            }
            return targetHotbar;
        } catch (Exception ignored) {
            return -1;
        }
    }

    public static int scoreHoePlanterForCrop(ItemStack st, CropKind crop) {
        if (!isHoe(st) || crop == null) return 0;
        List<String> lines = extractTooltipLinesLower(st);
        boolean matchedExact = false;
        boolean matchedUniversal = false;
        int planterLvl = 1;
        for (String line : lines) {
            if (!PLANTER_WORD.matcher(line).find()) continue;
            Matcher lm = PLANTER_LEVEL.matcher(line);
            if (lm.find()) {
                planterLvl = Math.max(planterLvl, parseRomanOrInt(lm.group(1)));
            }
            boolean mentionsTarget = lineMatchesCropKeyword(line, crop);
            boolean mentionsOther = false;
            for (CropKind other : CropKind.values()) {
                if (other != crop && lineMatchesCropKeyword(line, other)) {
                    mentionsOther = true;
                    break;
                }
            }
            if (mentionsTarget) matchedExact = true;
            else if (!mentionsOther) matchedUniversal = true;
        }
        if (matchedExact) return 200 + planterLvl * 10;
        if (matchedUniversal) return 100 + planterLvl * 10;
        return 0;
    }

    private static boolean lineMatchesCropKeyword(String lowLine, CropKind crop) {
        return switch (crop) {
            case CARROT -> lowLine.contains("carrot") || lowLine.contains("wortel");
            case POTATO -> lowLine.contains("potato") || lowLine.contains("kentang");
            case WHEAT -> lowLine.contains("wheat") || lowLine.contains("gandum")
                    || (lowLine.contains("seed") && !lowLine.contains("beet"));
            case BEETROOT -> lowLine.contains("beetroot") || lowLine.contains("beet");
            case NETHER_WART -> lowLine.contains("nether wart") || lowLine.contains("nether_wart")
                    || lowLine.contains("netherwart") || lowLine.contains("wart");
        };
    }

    public static int getFortuneLevel(ItemStack st) {
        int maxLvl = 0;
        ItemEnchantments ench = st.get(DataComponents.ENCHANTMENTS);
        if (ench != null && !ench.isEmpty()) {
            for (var entry : ench.entrySet()) {
                Holder<Enchantment> holder = entry.getKey();
                int lvl = entry.getIntValue();
                String reg = holder.getRegisteredName().toLowerCase(Locale.ROOT);
                String desc = stripColors(holder.value().description().getString()).toLowerCase(Locale.ROOT);
                if (reg.endsWith(":fortune") || reg.equals("fortune") || desc.contains("fortune")) {
                    maxLvl = Math.max(maxLvl, lvl);
                }
            }
        }
        for (String line : extractTooltipLinesLower(st)) {
            Matcher m = FORTUNE_LORE.matcher(line);
            if (m.find()) {
                maxLvl = Math.max(maxLvl, parseRomanOrInt(m.group(1)));
            }
        }
        return maxLvl;
    }

    public static boolean hasTelepathyEnchant(ItemStack st) {
        for (String line : extractTooltipLinesLower(st)) {
            if (line.contains("telepathy") || line.contains("telekinesis") || line.contains("magnet")) {
                return true;
            }
        }
        return false;
    }

    public static List<String> extractTooltipLinesLower(ItemStack st) {
        List<String> out = new ArrayList<>();
        if (st == null || st.isEmpty()) return out;
        out.add(stripColors(st.getHoverName().getString()).toLowerCase(Locale.ROOT));
        ItemEnchantments ench = st.get(DataComponents.ENCHANTMENTS);
        if (ench != null && !ench.isEmpty()) {
            for (var entry : ench.entrySet()) {
                Holder<Enchantment> holder = entry.getKey();
                int lvl = entry.getIntValue();
                String reg = holder.getRegisteredName().toLowerCase(Locale.ROOT).replace('_', ' ');
                String desc = stripColors(holder.value().description().getString()).toLowerCase(Locale.ROOT);
                out.add(reg + " " + lvl);
                out.add(desc + " " + lvl);
            }
        }
        ItemLore lore = st.get(DataComponents.LORE);
        if (lore != null && !lore.lines().isEmpty()) {
            for (Component c : lore.lines()) {
                if (c != null) out.add(stripColors(c.getString()).toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    public static int parseRomanOrInt(String raw) {
        if (raw == null || raw.isBlank()) return 0;
        String t = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException ignored) {
        }
        int total = 0;
        int prev = 0;
        for (int i = t.length() - 1; i >= 0; i--) {
            int val = switch (t.charAt(i)) {
                case 'I' -> 1;
                case 'V' -> 5;
                case 'X' -> 10;
                case 'L' -> 50;
                case 'C' -> 100;
                default -> 0;
            };
            if (val == 0) return 0;
            total += (val < prev) ? -val : val;
            prev = val;
        }
        return total;
    }

    public static String getFullMoneyToolPreview(Minecraft mc, CropKind fallbackCrop) {
        if (mc == null || mc.player == null) {
            return "Full Money: Masuk world utk deteksi Pickaxe & Hoe.";
        }
        Inventory inv = mc.player.getInventory();
        ModConfig cfg = ModConfig.get();
        CropKind previewCrop = fallbackCrop != null ? fallbackCrop : CropKind.CARROT;
        if (cfg.presetAutoFarmCropOverride != null && !"AUTO".equals(cfg.presetAutoFarmCropOverride)) {
            for (CropKind k : CropKind.values()) {
                if (k.name().equals(cfg.presetAutoFarmCropOverride)) {
                    previewCrop = k;
                    break;
                }
            }
        }
        int pSlot = findFullMoneyPickaxeHotbarSlot(inv);
        int hSlot = findHoePlanterHotbarSlot(inv, previewCrop);
        if (pSlot >= 0 && hSlot >= 0) {
            return "Tools ✓: Pick[#" + (pSlot + 1) + "] + Hoe " + previewCrop.displayName + "[#" + (hSlot + 1) + "]";
        }
        if (pSlot < 0 && hSlot < 0) return "⚠ Butuh Pick Fort VII+ & Hoe Planter!";
        if (pSlot < 0) return "⚠ Pick Fort VII+ (non-Telep) tak ada!";
        return "⚠ Hoe " + previewCrop.displayName + " Planter tak ada!";
    }
}
