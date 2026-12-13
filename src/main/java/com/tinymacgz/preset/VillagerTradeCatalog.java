package com.tinymacgz.preset;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class VillagerTradeCatalog {

    public record ProfessionInfo(String id, String displayName, int hatColor, int accentColor, int robeColor) {
    }

    public record TradeRule(
            String id,
            String professionId,
            String displayName,
            Item inputItem,
            Item outputItem,
            String enchantmentId,
            int enchantmentLevel
    ) {
        public ItemStack createInputIcon() {
            return new ItemStack(inputItem);
        }

        public ItemStack createOutputIcon() {
            return new ItemStack(outputItem);
        }

        public boolean isEnchantedBookRule() {
            return enchantmentId != null && !enchantmentId.isEmpty();
        }
    }

    private static final List<ProfessionInfo> PROFESSIONS = new ArrayList<>();
    private static final Map<String, ProfessionInfo> PROFESSION_MAP = new LinkedHashMap<>();
    private static final Map<String, List<TradeRule>> RULES_BY_PROF = new LinkedHashMap<>();
    private static final Map<String, TradeRule> RULE_MAP = new LinkedHashMap<>();

    static {
        // Daftar 13 Profesi Villager Vanilla dengan warna khas kulit/topi
        addProf("fletcher", "Fletcher", 0xFF8C6239, 0xFFE8E8E8, 0xFF7B5B3A);
        addProf("farmer", "Farmer", 0xFFD9B54A, 0xFF8C3B2B, 0xFF6B4C35);
        addProf("librarian", "Librarian", 0xFFB83227, 0xFFEBD79E, 0xFF7C3E2A);
        addProf("cleric", "Cleric", 0xFF6E2C91, 0xFFD9A326, 0xFF5A227A);
        addProf("armorer", "Armorer", 0xFF4A4E54, 0xFF9EA6B0, 0xFF3E3B39);
        addProf("toolsmith", "Toolsmith", 0xFF3A3A3A, 0xFF8D99AE, 0xFF4B4237);
        addProf("weaponsmith", "Weaponsmith", 0xFF2B2B2B, 0xFFCC4444, 0xFF3C3530);
        addProf("cartographer", "Cartographer", 0xFF3A5A78, 0xFFE6C229, 0xFF4B6B8A);
        addProf("butcher", "Butcher", 0xFFC0392B, 0xFFF2F2F2, 0xFF7D5A44);
        addProf("fisherman", "Fisherman", 0xFF5D7A8C, 0xFF77B6C7, 0xFF4A6373);
        addProf("shepherd", "Shepherd", 0xFF7A5638, 0xFFECECEC, 0xFF6A482F);
        addProf("mason", "Mason", 0xFF383838, 0xFFB8B8B8, 0xFF59493E);
        addProf("leatherworker", "Leatherworker", 0xFF6E4326, 0xFFA66B3F, 0xFF5B361D);

        // 1. FLETCHER
        addRule("fletcher:stick", "fletcher", "Stick -> Emerald", Items.STICK, Items.EMERALD);
        addRule("fletcher:flint", "fletcher", "Flint -> Emerald", Items.FLINT, Items.EMERALD);
        addRule("fletcher:string", "fletcher", "String -> Emerald", Items.STRING, Items.EMERALD);
        addRule("fletcher:feather", "fletcher", "Feather -> Emerald", Items.FEATHER, Items.EMERALD);
        addRule("fletcher:tripwire", "fletcher", "Tripwire -> Emerald", Items.TRIPWIRE_HOOK, Items.EMERALD);
        addRule("fletcher:buy_arrow", "fletcher", "Emerald -> Arrow", Items.EMERALD, Items.ARROW);
        addRule("fletcher:buy_bow", "fletcher", "Emerald -> Bow", Items.EMERALD, Items.BOW);

        // 2. FARMER
        addRule("farmer:wheat", "farmer", "Wheat -> Emerald", Items.WHEAT, Items.EMERALD);
        addRule("farmer:potato", "farmer", "Potato -> Emerald", Items.POTATO, Items.EMERALD);
        addRule("farmer:carrot", "farmer", "Carrot -> Emerald", Items.CARROT, Items.EMERALD);
        addRule("farmer:beetroot", "farmer", "Beetroot -> Emerald", Items.BEETROOT, Items.EMERALD);
        addRule("farmer:pumpkin", "farmer", "Pumpkin -> Emerald", Items.PUMPKIN, Items.EMERALD);
        addRule("farmer:melon", "farmer", "Melon -> Emerald", Items.MELON, Items.EMERALD);
        addRule("farmer:buy_bread", "farmer", "Emerald -> Bread", Items.EMERALD, Items.BREAD);
        addRule("farmer:buy_gcarrot", "farmer", "Emerald -> Gold Carrot", Items.EMERALD, Items.GOLDEN_CARROT);
        addRule("farmer:buy_gmelon", "farmer", "Emerald -> Glist. Melon", Items.EMERALD, Items.GLISTERING_MELON_SLICE);

        // 3. LIBRARIAN
        addRule("librarian:paper", "librarian", "Paper -> Emerald", Items.PAPER, Items.EMERALD);
        addRule("librarian:book", "librarian", "Book -> Emerald", Items.BOOK, Items.EMERALD);
        addRule("librarian:ink_sac", "librarian", "Ink Sac -> Emerald", Items.INK_SAC, Items.EMERALD);
        addRule("librarian:writable_book", "librarian", "Book&Quill -> Emerald", Items.WRITABLE_BOOK, Items.EMERALD);
        addRule("librarian:buy_bookshelf", "librarian", "Emerald -> Bookshelf", Items.EMERALD, Items.BOOKSHELF);
        addRule("librarian:buy_lantern", "librarian", "Emerald -> Lantern", Items.EMERALD, Items.LANTERN);
        addRule("librarian:buy_glass", "librarian", "Emerald -> Glass", Items.EMERALD, Items.GLASS);
        addRule("librarian:buy_nametag", "librarian", "Emerald -> Name Tag", Items.EMERALD, Items.NAME_TAG);
        addBookRule("librarian:mending", "Mending", "minecraft:mending", 1);
        addBookRule("librarian:unbreaking_3", "Unbreaking III", "minecraft:unbreaking", 3);
        addBookRule("librarian:efficiency_5", "Efficiency V", "minecraft:efficiency", 5);
        addBookRule("librarian:fortune_3", "Fortune III", "minecraft:fortune", 3);
        addBookRule("librarian:silk_touch", "Silk Touch", "minecraft:silk_touch", 1);
        addBookRule("librarian:protection_4", "Protection IV", "minecraft:protection", 4);
        addBookRule("librarian:sharpness_5", "Sharpness V", "minecraft:sharpness", 5);
        addBookRule("librarian:looting_3", "Looting III", "minecraft:looting", 3);
        addBookRule("librarian:feather_falling_4", "Feather Falling IV", "minecraft:feather_falling", 4);
        addBookRule("librarian:infinity", "Infinity", "minecraft:infinity", 1);
        addBookRule("librarian:power_5", "Power V", "minecraft:power", 5);
        addBookRule("librarian:flame", "Flame", "minecraft:flame", 1);
        addBookRule("librarian:fire_aspect_2", "Fire Aspect II", "minecraft:fire_aspect", 2);
        addBookRule("librarian:sweeping_edge_3", "Sweeping Edge III", "minecraft:sweeping_edge", 3);
        addBookRule("librarian:thorns_3", "Thorns III", "minecraft:thorns", 3);
        addBookRule("librarian:respiration_3", "Respiration III", "minecraft:respiration", 3);
        addBookRule("librarian:aqua_affinity", "Aqua Affinity", "minecraft:aqua_affinity", 1);
        addBookRule("librarian:depth_strider_3", "Depth Strider III", "minecraft:depth_strider", 3);
        addBookRule("librarian:frost_walker_2", "Frost Walker II", "minecraft:frost_walker", 2);
        addBookRule("librarian:smite_5", "Smite V", "minecraft:smite", 5);
        addBookRule("librarian:loyalty_3", "Loyalty III", "minecraft:loyalty", 3);
        addBookRule("librarian:riptide_3", "Riptide III", "minecraft:riptide", 3);
        addBookRule("librarian:channeling", "Channeling", "minecraft:channeling", 1);

        // 4. CLERIC
        addRule("cleric:rotten_flesh", "cleric", "Rotten Flesh -> Emerald", Items.ROTTEN_FLESH, Items.EMERALD);
        addRule("cleric:gold_ingot", "cleric", "Gold Ingot -> Emerald", Items.GOLD_INGOT, Items.EMERALD);
        addRule("cleric:rabbit_foot", "cleric", "Rabbit Foot -> Emerald", Items.RABBIT_FOOT, Items.EMERALD);
        addRule("cleric:glass_bottle", "cleric", "Glass Bottle -> Emerald", Items.GLASS_BOTTLE, Items.EMERALD);
        addRule("cleric:nether_wart", "cleric", "Nether Wart -> Emerald", Items.NETHER_WART, Items.EMERALD);
        addRule("cleric:buy_redstone", "cleric", "Emerald -> Redstone", Items.EMERALD, Items.REDSTONE);
        addRule("cleric:buy_lapis", "cleric", "Emerald -> Lapis Lazuli", Items.EMERALD, Items.LAPIS_LAZULI);
        addRule("cleric:buy_glowstone", "cleric", "Emerald -> Glowstone", Items.EMERALD, Items.GLOWSTONE);
        addRule("cleric:buy_pearl", "cleric", "Emerald -> Ender Pearl", Items.EMERALD, Items.ENDER_PEARL);
        addRule("cleric:buy_xp", "cleric", "Emerald -> Bottle XP", Items.EMERALD, Items.EXPERIENCE_BOTTLE);

        // 5. ARMORER
        addRule("armorer:coal", "armorer", "Coal -> Emerald", Items.COAL, Items.EMERALD);
        addRule("armorer:iron", "armorer", "Iron Ingot -> Emerald", Items.IRON_INGOT, Items.EMERALD);
        addRule("armorer:lava", "armorer", "Lava Bucket -> Emerald", Items.LAVA_BUCKET, Items.EMERALD);
        addRule("armorer:diamond", "armorer", "Diamond -> Emerald", Items.DIAMOND, Items.EMERALD);
        addRule("armorer:buy_helmet", "armorer", "Emerald -> Dia Helmet", Items.EMERALD, Items.DIAMOND_HELMET);
        addRule("armorer:buy_chest", "armorer", "Emerald -> Dia Chest", Items.EMERALD, Items.DIAMOND_CHESTPLATE);
        addRule("armorer:buy_legs", "armorer", "Emerald -> Dia Legs", Items.EMERALD, Items.DIAMOND_LEGGINGS);
        addRule("armorer:buy_boots", "armorer", "Emerald -> Dia Boots", Items.EMERALD, Items.DIAMOND_BOOTS);

        // 6. TOOLSMITH
        addRule("toolsmith:coal", "toolsmith", "Coal -> Emerald", Items.COAL, Items.EMERALD);
        addRule("toolsmith:iron", "toolsmith", "Iron Ingot -> Emerald", Items.IRON_INGOT, Items.EMERALD);
        addRule("toolsmith:flint", "toolsmith", "Flint -> Emerald", Items.FLINT, Items.EMERALD);
        addRule("toolsmith:diamond", "toolsmith", "Diamond -> Emerald", Items.DIAMOND, Items.EMERALD);
        addRule("toolsmith:buy_pick", "toolsmith", "Emerald -> Dia Pickaxe", Items.EMERALD, Items.DIAMOND_PICKAXE);
        addRule("toolsmith:buy_axe", "toolsmith", "Emerald -> Dia Axe", Items.EMERALD, Items.DIAMOND_AXE);
        addRule("toolsmith:buy_shovel", "toolsmith", "Emerald -> Dia Shovel", Items.EMERALD, Items.DIAMOND_SHOVEL);

        // 7. WEAPONSMITH
        addRule("weaponsmith:coal", "weaponsmith", "Coal -> Emerald", Items.COAL, Items.EMERALD);
        addRule("weaponsmith:iron", "weaponsmith", "Iron Ingot -> Emerald", Items.IRON_INGOT, Items.EMERALD);
        addRule("weaponsmith:flint", "weaponsmith", "Flint -> Emerald", Items.FLINT, Items.EMERALD);
        addRule("weaponsmith:diamond", "weaponsmith", "Diamond -> Emerald", Items.DIAMOND, Items.EMERALD);
        addRule("weaponsmith:buy_sword", "weaponsmith", "Emerald -> Dia Sword", Items.EMERALD, Items.DIAMOND_SWORD);
        addRule("weaponsmith:buy_axe", "weaponsmith", "Emerald -> Dia Axe", Items.EMERALD, Items.DIAMOND_AXE);

        // 8. CARTOGRAPHER
        addRule("cartographer:paper", "cartographer", "Paper -> Emerald", Items.PAPER, Items.EMERALD);
        addRule("cartographer:glass_pane", "cartographer", "Glass Pane -> Emerald", Items.GLASS_PANE, Items.EMERALD);
        addRule("cartographer:compass", "cartographer", "Compass -> Emerald", Items.COMPASS, Items.EMERALD);
        addRule("cartographer:buy_frame", "cartographer", "Emerald -> Item Frame", Items.EMERALD, Items.ITEM_FRAME);

        // 9. BUTCHER
        addRule("butcher:chicken", "butcher", "Chicken -> Emerald", Items.CHICKEN, Items.EMERALD);
        addRule("butcher:porkchop", "butcher", "Porkchop -> Emerald", Items.PORKCHOP, Items.EMERALD);
        addRule("butcher:rabbit", "butcher", "Rabbit -> Emerald", Items.RABBIT, Items.EMERALD);
        addRule("butcher:coal", "butcher", "Coal -> Emerald", Items.COAL, Items.EMERALD);
        addRule("butcher:beef", "butcher", "Beef -> Emerald", Items.BEEF, Items.EMERALD);
        addRule("butcher:mutton", "butcher", "Mutton -> Emerald", Items.MUTTON, Items.EMERALD);
        addRule("butcher:berries", "butcher", "Sweet Berries -> Emerald", Items.SWEET_BERRIES, Items.EMERALD);
        addRule("butcher:kelp", "butcher", "Kelp Block -> Emerald", Items.DRIED_KELP_BLOCK, Items.EMERALD);

        // 10. FISHERMAN
        addRule("fisherman:string", "fisherman", "String -> Emerald", Items.STRING, Items.EMERALD);
        addRule("fisherman:coal", "fisherman", "Coal -> Emerald", Items.COAL, Items.EMERALD);
        addRule("fisherman:cod", "fisherman", "Raw Cod -> Emerald", Items.COD, Items.EMERALD);
        addRule("fisherman:salmon", "fisherman", "Raw Salmon -> Emerald", Items.SALMON, Items.EMERALD);
        addRule("fisherman:tropical", "fisherman", "Tropical Fish -> Emerald", Items.TROPICAL_FISH, Items.EMERALD);
        addRule("fisherman:pufferfish", "fisherman", "Pufferfish -> Emerald", Items.PUFFERFISH, Items.EMERALD);

        // 11. SHEPHERD
        addRule("shepherd:white_wool", "shepherd", "White Wool -> Emerald", Items.WHITE_WOOL, Items.EMERALD);
        addRule("shepherd:black_wool", "shepherd", "Black Wool -> Emerald", Items.BLACK_WOOL, Items.EMERALD);
        addRule("shepherd:gray_wool", "shepherd", "Gray Wool -> Emerald", Items.GRAY_WOOL, Items.EMERALD);
        addRule("shepherd:brown_wool", "shepherd", "Brown Wool -> Emerald", Items.BROWN_WOOL, Items.EMERALD);

        // 12. MASON
        addRule("mason:clay", "mason", "Clay Ball -> Emerald", Items.CLAY_BALL, Items.EMERALD);
        addRule("mason:stone", "mason", "Stone -> Emerald", Items.STONE, Items.EMERALD);
        addRule("mason:granite", "mason", "Granite -> Emerald", Items.GRANITE, Items.EMERALD);
        addRule("mason:andesite", "mason", "Andesite -> Emerald", Items.ANDESITE, Items.EMERALD);
        addRule("mason:diorite", "mason", "Diorite -> Emerald", Items.DIORITE, Items.EMERALD);
        addRule("mason:quartz", "mason", "Quartz -> Emerald", Items.QUARTZ, Items.EMERALD);
        addRule("mason:buy_quartz_blk", "mason", "Emerald -> Quartz Block", Items.EMERALD, Items.QUARTZ_BLOCK);

        // 13. LEATHERWORKER
        addRule("leatherworker:leather", "leatherworker", "Leather -> Emerald", Items.LEATHER, Items.EMERALD);
        addRule("leatherworker:flint", "leatherworker", "Flint -> Emerald", Items.FLINT, Items.EMERALD);
        addRule("leatherworker:rabbit_hide", "leatherworker", "Rabbit Hide -> Emerald", Items.RABBIT_HIDE, Items.EMERALD);
        addRule("leatherworker:scute", "leatherworker", "Turtle Scute -> Emerald", Items.TURTLE_SCUTE, Items.EMERALD);
        addRule("leatherworker:buy_saddle", "leatherworker", "Emerald -> Saddle", Items.EMERALD, Items.SADDLE);
    }

    private static void addProf(String id, String name, int hatColor, int accentColor, int robeColor) {
        ProfessionInfo info = new ProfessionInfo(id, name, hatColor, accentColor, robeColor);
        PROFESSIONS.add(info);
        PROFESSION_MAP.put(id, info);
        RULES_BY_PROF.put(id, new ArrayList<>());
    }

    private static void addRule(String id, String profId, String name, Item in, Item out) {
        TradeRule rule = new TradeRule(id, profId, name, in, out, null, 0);
        RULES_BY_PROF.computeIfAbsent(profId, k -> new ArrayList<>()).add(rule);
        RULE_MAP.put(id, rule);
    }

    private static void addBookRule(String id, String enchName, String enchId, int level) {
        TradeRule rule = new TradeRule(id, "librarian", enchName, Items.EMERALD, Items.ENCHANTED_BOOK, enchId, level);
        RULES_BY_PROF.computeIfAbsent("librarian", k -> new ArrayList<>()).add(rule);
        RULE_MAP.put(id, rule);
    }

    public static List<ProfessionInfo> getProfessions() {
        return PROFESSIONS;
    }

    public static ProfessionInfo getProfession(String id) {
        return PROFESSION_MAP.getOrDefault(id, PROFESSIONS.get(0));
    }

    public static List<TradeRule> getRulesForProfession(String profId) {
        return RULES_BY_PROF.getOrDefault(profId, List.of());
    }

    public static TradeRule getRule(String ruleId) {
        return RULE_MAP.get(ruleId);
    }

    // ==================== CHANGED: WORKSTATION CATALOG FOR AUTO GACHA VILLAGER ====================

    public static Item getWorkstationItem(String profId) {
        if (profId == null) return Items.LECTERN;
        return switch (profId) {
            case "fletcher" -> Items.FLETCHING_TABLE;
            case "farmer" -> Items.COMPOSTER;
            case "librarian" -> Items.LECTERN;
            case "cleric" -> Items.BREWING_STAND;
            case "armorer" -> Items.BLAST_FURNACE;
            case "toolsmith" -> Items.SMITHING_TABLE;
            case "weaponsmith" -> Items.GRINDSTONE;
            case "cartographer" -> Items.CARTOGRAPHY_TABLE;
            case "butcher" -> Items.SMOKER;
            case "fisherman" -> Items.BARREL;
            case "shepherd" -> Items.LOOM;
            case "mason" -> Items.STONECUTTER;
            case "leatherworker" -> Items.CAULDRON;
            default -> Items.LECTERN;
        };
    }

    public static Block getWorkstationBlock(String profId) {
        if (profId == null) return Blocks.LECTERN;
        return switch (profId) {
            case "fletcher" -> Blocks.FLETCHING_TABLE;
            case "farmer" -> Blocks.COMPOSTER;
            case "librarian" -> Blocks.LECTERN;
            case "cleric" -> Blocks.BREWING_STAND;
            case "armorer" -> Blocks.BLAST_FURNACE;
            case "toolsmith" -> Blocks.SMITHING_TABLE;
            case "weaponsmith" -> Blocks.GRINDSTONE;
            case "cartographer" -> Blocks.CARTOGRAPHY_TABLE;
            case "butcher" -> Blocks.SMOKER;
            case "fisherman" -> Blocks.BARREL;
            case "shepherd" -> Blocks.LOOM;
            case "mason" -> Blocks.STONECUTTER;
            case "leatherworker" -> Blocks.CAULDRON;
            default -> Blocks.LECTERN;
        };
    }

    public static String getWorkstationDisplayName(String profId) {
        if (profId == null) return "Lectern";
        return switch (profId) {
            case "fletcher" -> "Fletching Table";
            case "farmer" -> "Composter";
            case "librarian" -> "Lectern";
            case "cleric" -> "Brewing Stand";
            case "armorer" -> "Blast Furnace";
            case "toolsmith" -> "Smithing Table";
            case "weaponsmith" -> "Grindstone";
            case "cartographer" -> "Cartography Table";
            case "butcher" -> "Smoker";
            case "fisherman" -> "Barrel";
            case "shepherd" -> "Loom";
            case "mason" -> "Stonecutter";
            case "leatherworker" -> "Cauldron";
            default -> "Lectern";
        };
    }


    // ==================== CHANGED: GACHA LEVEL-AWARE & ADVANCEDENCHANTMENTS (AE) CATALOG ====================

    public enum GachaCategory {
        VANILLA,
        AE_BOOK,
        AE_SCROLL
    }

    /**
     * Unified Gacha target rule supporting:
     * - Vanilla villager trades & enchanted books (clamped to exact vanilla max level)
     * - AdvancedEnchantments (AE) custom enchant books (clamped to exact AE max level, matched via HoverName + Lore)
     * - AdvancedEnchantments (AE) scrolls & utility items (Ultimate/Elite/Black/White Scroll, BlockTrak, etc.)
     */
    public record GachaRule(
            String id,
            GachaCategory category,
            String professionId,
            String baseName,
            int maxLevel,
            String matchKeyword,
            String tradeRuleId
    ) {
        public boolean hasLevel() {
            return maxLevel > 1;
        }
    }

    private static final List<GachaRule> AE_BOOK_RULES = new ArrayList<>();
    private static final List<GachaRule> AE_SCROLL_RULES = new ArrayList<>();
    private static final Map<String, GachaRule> GACHA_RULE_MAP = new LinkedHashMap<>();

    static {
        // 1. Register all existing vanilla rules into GACHA_RULE_MAP with exact vanilla max levels
        for (TradeRule tr : RULE_MAP.values()) {
            int maxLvl = resolveVanillaMaxLevel(tr);
            GachaRule gr = new GachaRule(
                    tr.id(),
                    GachaCategory.VANILLA,
                    tr.professionId(),
                    stripTrailingRoman(tr.displayName()),
                    maxLvl,
                    tr.isEnchantedBookRule() ? stripTrailingRoman(tr.displayName()).toLowerCase() : tr.displayName().toLowerCase(),
                    tr.id()
            );
            GACHA_RULE_MAP.put(gr.id(), gr);
        }

        // 2. AdvancedEnchantments (AE) Custom Enchant Books (exact AE max levels!)
        // Farming / Tools / Utility
        addAeBook("ae:carrot_planter", "Carrot Planter", 3);
        addAeBook("ae:potato_planter", "Potato Planter", 3);
        addAeBook("ae:wheat_planter", "Wheat Planter", 3);
        addAeBook("ae:seed_planter", "Seed Planter", 3);
        addAeBook("ae:beetroot_planter", "Beetroot Planter", 3);
        addAeBook("ae:nether_wart_planter", "Nether Wart Planter", 3);
        addAeBook("ae:planter", "Planter", 3);
        addAeBook("ae:replanter", "Replanter", 3);
        addAeBook("ae:harvest", "Harvest", 9);
        addAeBook("ae:telepathy", "Telepathy", 4);
        addAeBook("ae:auto_smelt", "Auto Smelt", 3);
        addAeBook("ae:smelting", "Smelting", 3);
        addAeBook("ae:trench", "Trench", 9);
        addAeBook("ae:tunnel", "Tunnel", 9);
        addAeBook("ae:vein_miner", "Vein Miner", 3);
        addAeBook("ae:timber", "Timber", 3);
        addAeBook("ae:haste", "Haste", 3);
        addAeBook("ae:experience", "Experience", 5);
        addAeBook("ae:oxygenate", "Oxygenate", 1);
        addAeBook("ae:magnet", "Magnet", 3);
        addAeBook("ae:replenish", "Replenish", 3);
        addAeBook("ae:auto_sell", "Auto Sell", 3);
        // Armor & Combat AE Books
        addAeBook("ae:overload", "Overload", 3);
        addAeBook("ae:enlighted", "Enlighted", 3);
        addAeBook("ae:gears", "Gears", 3);
        addAeBook("ae:springs", "Springs", 3);
        addAeBook("ae:armored", "Armored", 4);
        addAeBook("ae:tank", "Tank", 4);
        addAeBook("ae:implants", "Implants", 3);
        addAeBook("ae:valor", "Valor", 5);
        addAeBook("ae:drunk", "Drunk", 4);
        addAeBook("ae:rage", "Rage", 6);
        addAeBook("ae:lifesteal", "Lifesteal", 5);
        addAeBook("ae:double_strike", "Double Strike", 3);
        addAeBook("ae:execute", "Execute", 5);
        addAeBook("ae:inquisitive", "Inquisitive", 4);
        addAeBook("ae:decapitation", "Decapitation", 3);
        addAeBook("ae:vampire", "Vampire", 3);
        addAeBook("ae:wither", "Wither", 5);
        addAeBook("ae:poison", "Poison", 3);
        addAeBook("ae:snipe", "Snipe", 4);

        // 3. AdvancedEnchantments (AE) Scrolls, Trackers & Special Items
        addAeScroll("ae_item:simple_scroll", "Simple Scroll", "simple");
        addAeScroll("ae_item:unique_scroll", "Unique Scroll", "unique");
        addAeScroll("ae_item:elite_scroll", "Elite Scroll", "elite");
        addAeScroll("ae_item:ultimate_scroll", "Ultimate Scroll", "ultimate");
        addAeScroll("ae_item:legendary_scroll", "Legendary Scroll", "legendary");
        addAeScroll("ae_item:fabled_scroll", "Fabled Scroll", "fabled");
        addAeScroll("ae_item:mythic_scroll", "Mythic Scroll", "mythic");
        addAeScroll("ae_item:black_scroll", "Black Scroll", "black scroll");
        addAeScroll("ae_item:white_scroll", "White Scroll", "white scroll");
        addAeScroll("ae_item:holy_white_scroll", "Holy White Scroll", "holy white scroll");
        addAeScroll("ae_item:transmog_scroll", "Transmog Scroll", "transmog");
        addAeScroll("ae_item:randomization_scroll", "Randomization Scroll", "randomization");
        addAeScroll("ae_item:blocktrak", "BlockTrak", "blocktrak");
        addAeScroll("ae_item:stattrak", "StatTrak", "stattrak");
        addAeScroll("ae_item:soul_tracker", "Soul Tracker", "soul tracker");
        addAeScroll("ae_item:item_nametag", "Item Nametag", "item nametag");
        addAeScroll("ae_item:mystery_dust", "Mystery Dust", "mystery dust");
        addAeScroll("ae_item:magic_dust", "Magic Dust", "magic dust");
        addAeScroll("ae_item:slot_increaser", "Slot Increaser", "slot increaser");
    }

    private static void addAeBook(String id, String name, int maxLevel) {
        GachaRule gr = new GachaRule(id, GachaCategory.AE_BOOK, "any", name, maxLevel, name.toLowerCase(), null);
        AE_BOOK_RULES.add(gr);
        GACHA_RULE_MAP.put(id, gr);
    }

    private static void addAeScroll(String id, String name, String keyword) {
        GachaRule gr = new GachaRule(id, GachaCategory.AE_SCROLL, "any", name, 1, keyword, null);
        AE_SCROLL_RULES.add(gr);
        GACHA_RULE_MAP.put(id, gr);
    }

    private static int resolveVanillaMaxLevel(TradeRule tr) {
        if (tr == null || !tr.isEnchantedBookRule()) {
            return 1;
        }
        return Math.max(1, tr.enchantmentLevel());
    }

    private static String stripTrailingRoman(String name) {
        if (name == null) return "";
        return name.replaceAll("\\s+(?:IX|IV|V?I{1,3}|X)$", "").trim();
    }

    public static List<GachaRule> getVanillaGachaRulesForProfession(String profId) {
        List<GachaRule> out = new ArrayList<>();
        for (TradeRule tr : getRulesForProfession(profId)) {
            GachaRule gr = GACHA_RULE_MAP.get(tr.id());
            if (gr != null) out.add(gr);
        }
        return out;
    }

    public static List<GachaRule> getAeBookRules() {
        return AE_BOOK_RULES;
    }

    public static List<GachaRule> getAeScrollRules() {
        return AE_SCROLL_RULES;
    }

    public static GachaRule getGachaRule(String baseId) {
        if (baseId == null) return null;
        return GACHA_RULE_MAP.get(baseId);
    }

    public static String toRoman(int level) {
        return switch (level) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            case 6 -> "VI";
            case 7 -> "VII";
            case 8 -> "VIII";
            case 9 -> "IX";
            case 10 -> "X";
            default -> String.valueOf(level);
        };
    }

}
