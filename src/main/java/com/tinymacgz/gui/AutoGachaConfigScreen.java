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
 * CHANGED: Scrollable Auto Gacha Villager config screen (v2.3.0):
 * - Mouse-wheel scrollable Workstation/Profession list (left) & Target rules list (right) — NO Prev/Next buttons!
 * - Unified green square indicators (GuiIconHelper.drawStatusSquare) matching global TinyMacGz GUI.
 * - Selected Villager & Target summary + Reset Target & Simpan Target buttons.
 */
public class AutoGachaConfigScreen extends Screen {
    private static final int PROF_VISIBLE = 7;
    private static final int RULE_VISIBLE = 6;
    private static final int CAT_VANILLA = 0;
    private static final int CAT_AE_BOOK = 1;
    private static final int CAT_AE_SCROLL = 2;

    private final Screen parent;
    private int profScroll = 0;
    private int ruleScroll = 0;
    private int activeCategory = CAT_VANILLA;

    private EditBox maxEmeraldBox;
    private EditBox customTargetsBox;
    private final List<ProfRow> visibleProfRows = new ArrayList<>();
    private final List<RuleRow> visibleRuleRows = new ArrayList<>();

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private int leftX, leftW, rightX, rightW;
    private int profListTop, profListBottom;
    private int ruleListTop, ruleListBottom;
    private int totalProfCount = 0;
    private int totalRuleCount = 0;
    private String feedbackText = "";

    private record ProfRow(VillagerTradeCatalog.ProfessionInfo prof, Button button, boolean selected) {
    }

    private record RuleRow(VillagerTradeCatalog.GachaRule rule, Button button, boolean active, int level) {
    }

    public AutoGachaConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Auto Gacha Villager (Vanilla + AE)"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();
        visibleProfRows.clear();
        visibleRuleRows.clear();

        this.panelWidth = Math.min(470, this.width - 12);
        this.panelHeight = Math.min(290, this.height - 8);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        this.leftX = panelLeft + 10;
        this.leftW = 166;
        this.rightX = leftX + leftW + 14;
        this.rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 24;

        // ================= KOLOM KIRI: MODE TELEPATHY + SCROLLABLE WORKSTATION =================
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
        this.totalProfCount = profs.size();
        int maxProfScroll = Math.max(0, totalProfCount - PROF_VISIBLE);
        this.profScroll = Math.max(0, Math.min(maxProfScroll, profScroll));

        this.profListTop = panelTop + 56;
        int ly = this.profListTop;
        int btnProfW = leftW - 6;
        int pEnd = Math.min(totalProfCount, profScroll + PROF_VISIBLE);
        for (int i = profScroll; i < pEnd; i++) {
            VillagerTradeCatalog.ProfessionInfo prof = profs.get(i);
            boolean sel = prof.id().equals(cfg.presetAutoGachaProfession);
            String wsShort = VillagerTradeCatalog.getWorkstationDisplayName(prof.id());
            if (wsShort.length() > 13) wsShort = wsShort.substring(0, 11) + "..";
            Button btn = Button.builder(
                    Component.empty(),
                    b -> {
                        saveFields();
                        cfg.presetAutoGachaProfession = prof.id();
                        ModConfig.save();
                        ruleScroll = 0;
                        feedbackText = "Workstation: " + VillagerTradeCatalog.getWorkstationDisplayName(prof.id());
                        this.rebuildWidgets();
                    }
            ).bounds(leftX, ly, btnProfW, 22).build();
            this.addRenderableWidget(btn);
            visibleProfRows.add(new ProfRow(prof, btn, sel));
            ly += 24;
        }
        this.profListBottom = this.profListTop + PROF_VISIBLE * 24 - 2;

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 18).build());

        // ================= KOLOM KANAN: KATEGORI + SCROLLABLE TARGET LIST =================
        int catW = (rightW - 6) / 3;
        int catY = panelTop + 24;
        this.addRenderableWidget(Button.builder(
                Component.literal((activeCategory == CAT_VANILLA ? "» " : "") + "Vanilla"),
                b -> { saveFields(); activeCategory = CAT_VANILLA; ruleScroll = 0; this.rebuildWidgets(); }
        ).bounds(rightX, catY, catW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeCategory == CAT_AE_BOOK ? "» " : "") + "AE Buku"),
                b -> { saveFields(); activeCategory = CAT_AE_BOOK; ruleScroll = 0; this.rebuildWidgets(); }
        ).bounds(rightX + catW + 3, catY, catW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal((activeCategory == CAT_AE_SCROLL ? "» " : "") + "AE Scroll"),
                b -> { saveFields(); activeCategory = CAT_AE_SCROLL; ruleScroll = 0; this.rebuildWidgets(); }
        ).bounds(rightX + (catW + 3) * 2, catY, rightW - (catW + 3) * 2, 18).build());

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
        this.totalRuleCount = allRules.size();
        int maxRuleScroll = Math.max(0, totalRuleCount - RULE_VISIBLE);
        this.ruleScroll = Math.max(0, Math.min(maxRuleScroll, ruleScroll));

        this.ruleListTop = panelTop + 67;
        int listY = this.ruleListTop;
        int listAreaW = rightW - 6;
        int rEnd = Math.min(totalRuleCount, ruleScroll + RULE_VISIBLE);
        for (int i = ruleScroll; i < rEnd; i++) {
            VillagerTradeCatalog.GachaRule rule = allRules.get(i);
            String existingTok = findStoredToken(cfg, rule.id());
            boolean active = (existingTok != null);
            int curLvl = active
                    ? AutoGachaLogic.parseTargetToken(existingTok, rule.maxLevel()).level()
                    : rule.maxLevel();

            int mainW = rule.hasLevel() ? (listAreaW - 54) : listAreaW;
            Button rowBtn = Button.builder(
                    Component.empty(),
                    b -> {
                        saveFields();
                        toggleRuleInConfig(cfg, rule, curLvl);
                        ModConfig.save();
                        this.rebuildWidgets();
                    }
            ).bounds(rightX, listY, mainW, 18).build();
            this.addRenderableWidget(rowBtn);
            visibleRuleRows.add(new RuleRow(rule, rowBtn, active, curLvl));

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
                ).bounds(rightX + mainW + 3, listY, 51, 18).build());
            }
            listY += 20;
        }
        this.ruleListBottom = this.ruleListTop + RULE_VISIBLE * 20 - 2;

        // Custom text targets input
        int customY = panelTop + 192;
        this.customTargetsBox = new EditBox(this.font, rightX + 48, customY, rightW - 48, 17, Component.literal("Custom"));
        this.customTargetsBox.setMaxLength(180);
        this.customTargetsBox.setValue(cfg.presetAutoGachaCustomTargets);
        this.addRenderableWidget(this.customTargetsBox);

        // Reset Target + Simpan Target buttons
        int halfR = (rightW - 4) / 2;
        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Target"),
                b -> {
                    cfg.presetAutoGachaTargetRules.clear();
                    cfg.presetAutoGachaCustomTargets = "";
                    ModConfig.save();
                    feedbackText = "Semua target Auto Gacha direset.";
                    this.rebuildWidgets();
                }
        ).bounds(rightX, bottomY, halfR, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Simpan Target"),
                b -> {
                    saveFields();
                    feedbackText = "Target Auto Gacha tersimpan!";
                }
        ).bounds(rightX + halfR + 4, bottomY, rightW - halfR - 4, 18).build());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0.0) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int delta = (scrollY > 0.0) ? -1 : 1;
        if (mouseX >= leftX && mouseX <= leftX + leftW && mouseY >= profListTop - 8 && mouseY <= profListBottom + 12) {
            int maxS = Math.max(0, totalProfCount - PROF_VISIBLE);
            int next = Math.max(0, Math.min(maxS, profScroll + delta));
            if (next != profScroll) {
                saveFields();
                profScroll = next;
                this.rebuildWidgets();
            }
            return true;
        }
        if (mouseX >= rightX && mouseX <= rightX + rightW && mouseY >= ruleListTop - 8 && mouseY <= ruleListBottom + 12) {
            int maxS = Math.max(0, totalRuleCount - RULE_VISIBLE);
            int next = Math.max(0, Math.min(maxS, ruleScroll + delta));
            if (next != ruleScroll) {
                saveFields();
                ruleScroll = next;
                this.rebuildWidgets();
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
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
        int dividerX = leftX + leftW + 7;

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(dividerX, panelTop + 22, dividerX + 1, panelTop + panelHeight - 6, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);
        graphics.text(this.font, Component.literal("Workstation (Scroll):"), leftX, panelTop + 45, 0xFF99EEFF);

        // Left workstation rows with portrait + unified green square indicator
        for (ProfRow row : visibleProfRows) {
            Button btn = row.button();
            int bx = btn.getX(), by = btn.getY(), bw = btn.getWidth();
            if (row.selected()) {
                graphics.fill(bx, by, bx + 2, by + 22, 0xFF44FF66);
            }
            GuiIconHelper.drawVillagerPortrait(graphics, row.prof(), bx + 4, by + 1);
            String wsShort = VillagerTradeCatalog.getWorkstationDisplayName(row.prof().id());
            if (wsShort.length() > 15) wsShort = wsShort.substring(0, 13) + "..";
            graphics.text(this.font, Component.literal(wsShort), bx + 24, by + 7, row.selected() ? 0xFF55FF77 : 0xFFFFFFFF);
            GuiIconHelper.drawStatusSquare(graphics, bx + bw - 11, by + 8, row.selected());
        }
        GuiIconHelper.drawVerticalScrollbar(graphics, leftX + leftW - 3, profListTop, profListBottom - profListTop,
                profScroll, PROF_VISIBLE, totalProfCount);

        // Right target rule rows with unified green square indicator (replaces ✓)
        for (RuleRow row : visibleRuleRows) {
            Button btn = row.button();
            int bx = btn.getX(), by = btn.getY(), bw = btn.getWidth();
            if (row.active()) {
                graphics.fill(bx, by, bx + 2, by + 18, 0xFF44FF66);
            }
            String lbl = row.rule().baseName()
                    + (row.rule().hasLevel() ? (" " + VillagerTradeCatalog.toRoman(row.level())) : "");
            int maxTextW = bw - 22;
            while (lbl.length() > 4 && this.font.width(lbl) > maxTextW) {
                lbl = lbl.substring(0, lbl.length() - 2) + "..";
            }
            graphics.text(this.font, Component.literal(lbl), bx + 7, by + 5, row.active() ? 0xFF55FF77 : 0xFFEEEEEE);
            GuiIconHelper.drawStatusSquare(graphics, bx + bw - 11, by + 6, row.active());
        }
        GuiIconHelper.drawVerticalScrollbar(graphics, rightX + rightW - 3, ruleListTop, ruleListBottom - ruleListTop,
                ruleScroll, RULE_VISIBLE, totalRuleCount);

        graphics.text(this.font, Component.literal("MaxEm:"), rightX + rightW - 76, panelTop + 50, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Custom:"), rightX, panelTop + 196, 0xFFDDDDDD);

        // Selected summary line
        String profName = VillagerTradeCatalog.getProfession(cfg.presetAutoGachaProfession).displayName();
        String summary = "Villager: " + profName + " | Target aktif: " + cfg.presetAutoGachaTargetRules.size()
                + (cfg.presetAutoGachaCustomTargets.isBlank() ? "" : " + Custom");
        graphics.text(this.font, Component.literal(summary), rightX, panelTop + 214, 0xFF99EEFF);

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), rightX, panelTop + 228, 0xFF55FF77);
        } else {
            graphics.text(this.font, Component.literal("Scroll mouse untuk melihat semua daftar."), rightX, panelTop + 228, 0xFF8899AA);
        }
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
