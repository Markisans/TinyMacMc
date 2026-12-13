package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.AutoGachaLogic;
import com.tinymacgz.preset.VillagerTradeCatalog;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * CHANGED: Upgraded Auto Gacha Villager screen v2:
 * - Workstation / Profession picker (left) + Telepathy mode toggle (With / Without Telepathy)
 * - 3 target categories on right: Vanilla, AE Buku (AdvancedEnchantments), AE Scroll/Item
 * - Per-enchant level selector strictly clamped to [1..maxLevel] of each vanilla/AE enchant
 * - Optional custom target text box (comma-separated) + Max Emerald price cap + Auto Kunci Trade
 */
public class AutoGachaConfigScreen extends Screen {
    private static final int PROF_PAGE_SIZE = 6;
    private static final int RULE_PAGE_SIZE = 5;
    private static final int CAT_VANILLA = 0;
    private static final int CAT_AE_BOOK = 1;
    private static final int CAT_AE_SCROLL = 2;

    private final Screen parent;
    private int profPage = 0;
    private int rulePage = 0;
    private int activeCategory = CAT_VANILLA;

    private EditBox maxEmeraldBox;
    private EditBox customTargetsBox;
    private final List<ProfRow> visibleProfRows = new ArrayList<>();

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

    private record ProfRow(VillagerTradeCatalog.ProfessionInfo prof, Button button) {
    }

    public AutoGachaConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Auto Gacha Villager (Vanilla + AE)"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        visibleProfRows.clear();

        this.panelWidth = Math.min(464, this.width - 12);
        this.panelHeight = Math.min(282, this.height - 10);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int leftX = panelLeft + 10;
        int leftW = 162;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 24;

        // ================= KOLOM KIRI: MODE TELEPATHY + PILIH WORKSTATION =================
        boolean withTelep = "WITH_TELEPATHY".equals(cfg.presetAutoGachaTelepathyMode);
        this.addRenderableWidget(Button.builder(
                Component.literal("Mode: " + (withTelep ? "With Telepathy" : "No Telepathy")),
                b -> {
                    saveFields();
                    cfg.presetAutoGachaTelepathyMode = withTelep ? "WITHOUT_TELEPATHY" : "WITH_TELEPATHY";
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(leftX, panelTop + 24, leftW, 18).build());

        List<VillagerTradeCatalog.ProfessionInfo> profs = VillagerTradeCatalog.getProfessions();
        int maxProfPages = Math.max(1, (int) Math.ceil(profs.size() / (double) PROF_PAGE_SIZE));
        if (profPage >= maxProfPages) profPage = maxProfPages - 1;
        if (profPage < 0) profPage = 0;

        int pStart = profPage * PROF_PAGE_SIZE;
        int pEnd = Math.min(profs.size(), pStart + PROF_PAGE_SIZE);
        int ly = panelTop + 56;

        for (int i = pStart; i < pEnd; i++) {
            VillagerTradeCatalog.ProfessionInfo prof = profs.get(i);
            boolean sel = prof.id().equals(cfg.presetAutoGachaProfession);
            String wsShort = VillagerTradeCatalog.getWorkstationDisplayName(prof.id());
            if (wsShort.length() > 13) wsShort = wsShort.substring(0, 11) + "..";
            String label = (sel ? "      » " : "        ") + wsShort;
            Button btn = Button.builder(
                    Component.literal(label),
                    b -> {
                        saveFields();
                        cfg.presetAutoGachaProfession = prof.id();
                        ModConfig.save();
                        rulePage = 0;
                        this.rebuildWidgets();
                    }
            ).bounds(leftX, ly, leftW, 22).build();
            this.addRenderableWidget(btn);
            visibleProfRows.add(new ProfRow(prof, btn));
            ly += 24;
        }

        int navY = panelTop + panelHeight - 48;
        int halfL = (leftW - 4) / 2;
        Button prevP = Button.builder(Component.literal("« Prev"), b -> {
            saveFields();
            if (profPage > 0) { profPage--; this.rebuildWidgets(); }
        }).bounds(leftX, navY, halfL, 18).build();
        prevP.active = profPage > 0;
        this.addRenderableWidget(prevP);

        Button nextP = Button.builder(Component.literal("Next »"), b -> {
            saveFields();
            if (profPage + 1 < maxProfPages) { profPage++; this.rebuildWidgets(); }
        }).bounds(leftX + halfL + 4, navY, leftW - halfL - 4, 18).build();
        nextP.active = profPage + 1 < maxProfPages;
        this.addRenderableWidget(nextP);

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 18).build());

        // ================= KOLOM KANAN: KATEGORI (VANILLA / AE BUKU / AE SCROLL) + LEVEL PICKER =================
        int catW = (rightW - 6) / 3;
        int catY = panelTop + 24;
        this.addRenderableWidget(Button.builder(
                Component.literal((activeCategory == CAT_VANILLA ? "» " : "") + "Vanilla"),
                b -> { saveFields(); activeCategory = CAT_VANILLA; rulePage = 0; this.rebuildWidgets(); }
        ).bounds(rightX, catY, catW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeCategory == CAT_AE_BOOK ? "» " : "") + "AE Buku"),
                b -> { saveFields(); activeCategory = CAT_AE_BOOK; rulePage = 0; this.rebuildWidgets(); }
        ).bounds(rightX + catW + 3, catY, catW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeCategory == CAT_AE_SCROLL ? "» " : "") + "AE Scroll"),
                b -> { saveFields(); activeCategory = CAT_AE_SCROLL; rulePage = 0; this.rebuildWidgets(); }
        ).bounds(rightX + (catW + 3) * 2, catY, rightW - (catW + 3) * 2, 18).build());

        // Auto Kunci + MaxEm
        int ry = panelTop + 46;
        this.addRenderableWidget(Button.builder(
                Component.literal("Auto Kunci: " + (cfg.presetAutoGachaAutoLock ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.presetAutoGachaAutoLock = !cfg.presetAutoGachaAutoLock;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, rightW - 88, 17).build());

        this.maxEmeraldBox = new EditBox(this.font, rightX + rightW - 34, ry, 34, 17, Component.literal("MaxEm"));
        this.maxEmeraldBox.setMaxLength(2);
        this.maxEmeraldBox.setValue(String.valueOf(cfg.presetAutoGachaMaxEmerald));
        this.addRenderableWidget(this.maxEmeraldBox);

        List<VillagerTradeCatalog.GachaRule> allRules = switch (activeCategory) {
            case CAT_AE_BOOK -> VillagerTradeCatalog.getAeBookRules();
            case CAT_AE_SCROLL -> VillagerTradeCatalog.getAeScrollRules();
            default -> VillagerTradeCatalog.getVanillaGachaRulesForProfession(cfg.presetAutoGachaProfession);
        };
        int maxRulePages = Math.max(1, (int) Math.ceil(allRules.size() / (double) RULE_PAGE_SIZE));
        if (rulePage >= maxRulePages) rulePage = maxRulePages - 1;
        if (rulePage < 0) rulePage = 0;

        int rStart = rulePage * RULE_PAGE_SIZE;
        int rEnd = Math.min(allRules.size(), rStart + RULE_PAGE_SIZE);
        int listY = panelTop + 68;

        for (int i = rStart; i < rEnd; i++) {
            VillagerTradeCatalog.GachaRule rule = allRules.get(i);
            String existingTok = findStoredToken(cfg, rule.id());
            boolean active = (existingTok != null);
            int curLvl = active
                    ? AutoGachaLogic.parseTargetToken(existingTok, rule.maxLevel()).level()
                    : rule.maxLevel();

            int mainW = rule.hasLevel() ? (rightW - 56) : rightW;
            String lbl = (active ? "✓ " : "  ") + rule.baseName()
                    + (rule.hasLevel() ? (" " + VillagerTradeCatalog.toRoman(curLvl)) : "");

            this.addRenderableWidget(Button.builder(
                    Component.literal(lbl),
                    b -> {
                        saveFields();
                        toggleRuleInConfig(cfg, rule, curLvl);
                        ModConfig.save();
                        this.rebuildWidgets();
                    }
            ).bounds(rightX, listY, mainW, 18).build());

            if (rule.hasLevel()) {
                this.addRenderableWidget(Button.builder(
                        Component.literal("Lv " + curLvl + "/" + rule.maxLevel()),
                        b -> {
                            saveFields();
                            int nextLvl = (curLvl >= rule.maxLevel()) ? 1 : (curLvl + 1);
                            setRuleLevelInConfig(cfg, rule, nextLvl);
                            ModConfig.save();
                            this.rebuildWidgets();
                        }
                ).bounds(rightX + mainW + 4, listY, 52, 18).build());
            }
            listY += 20;
        }

        // Custom text targets input (for any extra server-specific AE book/scroll name)
        this.customTargetsBox = new EditBox(this.font, rightX + 54, panelTop + 174, rightW - 54, 17, Component.literal("Custom"));
        this.customTargetsBox.setMaxLength(180);
        this.customTargetsBox.setValue(cfg.presetAutoGachaCustomTargets);
        this.addRenderableWidget(this.customTargetsBox);

        int halfR = (rightW - 4) / 2;
        Button prevR = Button.builder(Component.literal("« Hal Prev"), b -> {
            saveFields();
            if (rulePage > 0) { rulePage--; this.rebuildWidgets(); }
        }).bounds(rightX, navY, halfR, 18).build();
        prevR.active = rulePage > 0;
        this.addRenderableWidget(prevR);

        Button nextR = Button.builder(Component.literal("Hal Next »"), b -> {
            saveFields();
            if (rulePage + 1 < maxRulePages) { rulePage++; this.rebuildWidgets(); }
        }).bounds(rightX + halfR + 4, navY, rightW - halfR - 4, 18).build();
        nextR.active = rulePage + 1 < maxRulePages;
        this.addRenderableWidget(nextR);

        this.addRenderableWidget(Button.builder(
                Component.literal("Save & Selesai"),
                b -> this.onClose()
        ).bounds(rightX, bottomY, rightW, 18).build());
    }

    private String findStoredToken(ModConfig cfg, String baseId) {
        for (String tok : cfg.presetAutoGachaTargetRules) {
            if (tok == null) continue;
            if (tok.equals(baseId) || tok.startsWith(baseId + "@")) {
                return tok;
            }
        }
        return null;
    }

    private void toggleRuleInConfig(ModConfig cfg, VillagerTradeCatalog.GachaRule rule, int curLvl) {
        String existing = findStoredToken(cfg, rule.id());
        if (existing != null) {
            cfg.presetAutoGachaTargetRules.removeIf(t -> t != null && (t.equals(rule.id()) || t.startsWith(rule.id() + "@")));
        } else {
            cfg.presetAutoGachaTargetRules.add(AutoGachaLogic.encodeTargetToken(rule.id(), curLvl, rule.maxLevel()));
        }
    }

    private void setRuleLevelInConfig(ModConfig cfg, VillagerTradeCatalog.GachaRule rule, int nextLvl) {
        cfg.presetAutoGachaTargetRules.removeIf(t -> t != null && (t.equals(rule.id()) || t.startsWith(rule.id() + "@")));
        cfg.presetAutoGachaTargetRules.add(AutoGachaLogic.encodeTargetToken(rule.id(), nextLvl, rule.maxLevel()));
    }

    private void saveFields() {
        ModConfig cfg = ModConfig.get();
        if (maxEmeraldBox != null) {
            String digits = maxEmeraldBox.getValue().replaceAll("[^0-9]", "");
            if (digits.isEmpty()) cfg.presetAutoGachaMaxEmerald = 0;
            else {
                try { cfg.presetAutoGachaMaxEmerald = Integer.parseInt(digits); } catch (Exception ignored) {}
            }
        }
        if (customTargetsBox != null) {
            cfg.presetAutoGachaCustomTargets = customTargetsBox.getValue().trim();
        }
        ModConfig.save();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        ModConfig cfg = ModConfig.get();
        int leftX = panelLeft + 10;
        int leftW = 162;
        int dividerX = leftX + leftW + 7;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(dividerX, panelTop + 22, dividerX + 1, panelTop + panelHeight - 6, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);
        graphics.text(this.font, Component.literal("Workstation:"), leftX, panelTop + 45, 0xFF99EEFF);

        for (ProfRow row : visibleProfRows) {
            Button btn = row.button();
            GuiIconHelper.drawVillagerPortrait(graphics, row.prof(), btn.getX() + 4, btn.getY() + 1);
        }

        graphics.text(this.font, Component.literal("MaxEm:"), rightX + rightW - 76, panelTop + 50, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Custom:"), rightX, panelTop + 178, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Total target aktif: " + cfg.presetAutoGachaTargetRules.size()
                + " (klik Lv utk ubah level max)."), rightX, panelTop + 196, 0xFF88AABB);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        saveFields();
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
