package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.VillagerTradeCatalog;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * CHANGED: Scrollable Auto Trade Villager & Target config screen (v2.3.0):
 * - Mouse-wheel scrollable Profession list (left) & Active Trade Rules list (right) — NO Prev/Next buttons!
 * - Unified green square indicators matching global TinyMacGz GUI.
 * - Reset Target & Simpan Target buttons.
 */
public class AutoTradeConfigScreen extends Screen {
    private static final int PROF_VISIBLE = 7;
    private static final int RULE_VISIBLE = 6;

    private final Screen parent;
    private String selectedProfId = "fletcher";
    private int profScroll = 0;
    private int ruleScroll = 0;

    private final List<ProfRow> visibleProfRows = new ArrayList<>();
    private final List<ActiveRuleRow> visibleRuleRows = new ArrayList<>();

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

    private record ProfRow(VillagerTradeCatalog.ProfessionInfo prof, Button button) {
    }

    private record ActiveRuleRow(VillagerTradeCatalog.TradeRule rule, int x, int y, int width) {
    }

    public AutoTradeConfigScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Auto Trade Config"));
        this.parent = parent;
        this.selectedProfId = ModConfig.get().presetAutoTradeSingleProf;
    }

    @Override
    protected void init() {
        visibleProfRows.clear();
        visibleRuleRows.clear();
        ModConfig cfg = ModConfig.get();

        this.panelWidth = Math.min(460, this.width - 14);
        this.panelHeight = Math.min(276, this.height - 10);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        this.leftX = panelLeft + 10;
        this.leftW = 156;
        this.rightX = leftX + leftW + 14;
        this.rightW = panelLeft + panelWidth - rightX - 10;
        int bottomY = panelTop + panelHeight - 26;

        // ================= KOLOM KIRI: SCROLLABLE PROFESI VILLAGER =================
        List<VillagerTradeCatalog.ProfessionInfo> profs = VillagerTradeCatalog.getProfessions();
        this.totalProfCount = profs.size();
        int maxProfScroll = Math.max(0, totalProfCount - PROF_VISIBLE);
        this.profScroll = Math.max(0, Math.min(maxProfScroll, profScroll));

        this.profListTop = panelTop + 36;
        int ly = this.profListTop;
        int btnProfW = leftW - 6;
        int pEnd = Math.min(totalProfCount, profScroll + PROF_VISIBLE);
        for (int i = profScroll; i < pEnd; i++) {
            VillagerTradeCatalog.ProfessionInfo prof = profs.get(i);
            Button btn = Button.builder(
                    Component.empty(),
                    b -> {
                        selectedProfId = prof.id();
                        if (!cfg.presetAutoTradeMultiProf) {
                            cfg.presetAutoTradeSingleProf = prof.id();
                            ModConfig.save();
                        }
                        ruleScroll = 0;
                        this.rebuildWidgets();
                    }
            ).bounds(leftX, ly, btnProfW, 22).build();
            this.addRenderableWidget(btn);
            visibleProfRows.add(new ProfRow(prof, btn));
            ly += 24;
        }
        this.profListBottom = this.profListTop + PROF_VISIBLE * 24 - 2;

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 19).build());

        // ================= KOLOM KANAN: MODE PROFESI + SCROLLABLE DAFTAR TRADE AKTIF =================
        int ry = panelTop + 26;

        this.addRenderableWidget(Button.builder(
                Component.literal("Profesi: " + (cfg.presetAutoTradeMultiProf ? "Multi Profesi" : "Single Profesi")),
                b -> {
                    cfg.presetAutoTradeMultiProf = !cfg.presetAutoTradeMultiProf;
                    if (!cfg.presetAutoTradeMultiProf) {
                        cfg.presetAutoTradeSingleProf = selectedProfId;
                    }
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(rightX, ry, rightW - 76, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("+ Pilih Item"),
                b -> {
                    if (this.minecraft != null) {
                        this.minecraft.setScreen(new AddTradePickerScreen(this, selectedProfId));
                    }
                }
        ).bounds(rightX + rightW - 72, ry, 72, 19).build());

        this.ruleListTop = panelTop + 52;
        List<VillagerTradeCatalog.TradeRule> profRules = new ArrayList<>();
        for (String ruleId : cfg.presetAutoTradeRules) {
            VillagerTradeCatalog.TradeRule r = VillagerTradeCatalog.getRule(ruleId);
            if (r != null && r.professionId().equals(selectedProfId)) {
                profRules.add(r);
            }
        }
        this.totalRuleCount = profRules.size();
        int maxRuleScroll = Math.max(0, totalRuleCount - RULE_VISIBLE);
        this.ruleScroll = Math.max(0, Math.min(maxRuleScroll, ruleScroll));

        int rEnd = Math.min(totalRuleCount, ruleScroll + RULE_VISIBLE);
        int rowY = this.ruleListTop;
        int rowAreaW = rightW - 6;
        for (int i = ruleScroll; i < rEnd; i++) {
            VillagerTradeCatalog.TradeRule rule = profRules.get(i);
            visibleRuleRows.add(new ActiveRuleRow(rule, rightX, rowY, rowAreaW - 22));

            this.addRenderableWidget(Button.builder(
                    Component.literal("X"),
                    b -> {
                        cfg.presetAutoTradeRules.remove(rule.id());
                        ModConfig.save();
                        feedbackText = "Target dihapus.";
                        this.rebuildWidgets();
                    }
            ).bounds(rightX + rowAreaW - 20, rowY + 1, 20, 20).build());
            rowY += 24;
        }
        this.ruleListBottom = this.ruleListTop + RULE_VISIBLE * 24 - 2;

        // Reset Target + Simpan Target at bottom right
        int halfR = (rightW - 4) / 2;
        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Target"),
                b -> {
                    cfg.presetAutoTradeRules.clear();
                    ModConfig.save();
                    ruleScroll = 0;
                    feedbackText = "Semua target Auto Trade direset.";
                    this.rebuildWidgets();
                }
        ).bounds(rightX, bottomY, halfR, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Simpan Target"),
                b -> {
                    ModConfig.save();
                    feedbackText = "Target Auto Trade tersimpan!";
                }
        ).bounds(rightX + halfR + 4, bottomY, rightW - halfR - 4, 19).build());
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
                profScroll = next;
                this.rebuildWidgets();
            }
            return true;
        }
        if (mouseX >= rightX && mouseX <= rightX + rightW && mouseY >= ruleListTop - 8 && mouseY <= ruleListBottom + 12) {
            int maxS = Math.max(0, totalRuleCount - RULE_VISIBLE);
            int next = Math.max(0, Math.min(maxS, ruleScroll + delta));
            if (next != ruleScroll) {
                ruleScroll = next;
                this.rebuildWidgets();
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    private int countRulesForProf(ModConfig cfg, String profId) {
        int count = 0;
        for (String id : cfg.presetAutoTradeRules) {
            VillagerTradeCatalog.TradeRule r = VillagerTradeCatalog.getRule(id);
            if (r != null && r.professionId().equals(profId)) {
                count++;
            }
        }
        return count;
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
        graphics.text(this.font, Component.literal("Villager (Scroll):"), leftX, panelTop + 25, 0xFF99EEFF);

        for (ProfRow row : visibleProfRows) {
            int bx = row.button().getX();
            int by = row.button().getY();
            int bw = row.button().getWidth();
            boolean isSelected = row.prof().id().equals(selectedProfId);
            int count = countRulesForProf(cfg, row.prof().id());

            if (isSelected) {
                graphics.fill(bx, by, bx + 2, by + 22, 0xFF66EEFF);
            }

            GuiIconHelper.drawVillagerPortrait(graphics, row.prof(), bx + 4, by + 1);
            int nameColor = isSelected ? 0xFF66EEFF : 0xFFFFFFFF;
            graphics.text(this.font, Component.literal(row.prof().displayName()), bx + 24, by + 7, nameColor);

            boolean profActive = cfg.presetAutoTradeMultiProf
                    ? (count > 0)
                    : (row.prof().id().equals(cfg.presetAutoTradeSingleProf) && count > 0);
            int dotX = bx + bw - 11;
            int dotY = by + 8;
            GuiIconHelper.drawStatusSquare(graphics, dotX, dotY, profActive);

            if (count > 0) {
                String cStr = String.valueOf(count);
                graphics.text(this.font, Component.literal(cStr), dotX - this.font.width(cStr) - 4, by + 7, 0xFF99EEFF);
            }
        }
        GuiIconHelper.drawVerticalScrollbar(graphics, leftX + leftW - 3, profListTop, profListBottom - profListTop,
                profScroll, PROF_VISIBLE, totalProfCount);

        if (visibleRuleRows.isEmpty()) {
            VillagerTradeCatalog.ProfessionInfo prof = VillagerTradeCatalog.getProfession(selectedProfId);
            graphics.text(this.font, Component.literal("Belum ada trade untuk " + prof.displayName() + "."), rightX, panelTop + 74, 0xFF8899AA);
            graphics.text(this.font, Component.literal("Klik '+ Pilih Item' di kanan atas."), rightX, panelTop + 88, 0xFF8899AA);
        } else {
            for (ActiveRuleRow row : visibleRuleRows) {
                graphics.fill(row.x(), row.y(), row.x() + row.width(), row.y() + 22, 0xAA1C2233);
                graphics.fill(row.x(), row.y(), row.x() + 2, row.y() + 22, 0xFF44FF66);

                graphics.item(row.rule().createInputIcon(), row.x() + 6, row.y() + 3);
                graphics.text(this.font, Component.literal("→"), row.x() + 25, row.y() + 7, 0xFF66EEFF);
                graphics.item(row.rule().createOutputIcon(), row.x() + 36, row.y() + 3);
                graphics.text(this.font, Component.literal(row.rule().displayName()), row.x() + 56, row.y() + 7, 0xFFFFFFFF);
                GuiIconHelper.drawStatusSquare(graphics, row.x() + row.width() - 10, row.y() + 8, true);
            }
        }
        GuiIconHelper.drawVerticalScrollbar(graphics, rightX + rightW - 3, ruleListTop, ruleListBottom - ruleListTop,
                ruleScroll, RULE_VISIBLE, totalRuleCount);

        String modeNote = cfg.presetAutoTradeMultiProf
                ? "Total trade aktif (Multi): " + cfg.presetAutoTradeRules.size() + " | Scroll daftar"
                : "Profesi aktif: " + VillagerTradeCatalog.getProfession(cfg.presetAutoTradeSingleProf).displayName()
                        + " (" + countRulesForProf(cfg, cfg.presetAutoTradeSingleProf) + " item)";
        graphics.text(this.font, Component.literal(modeNote), rightX, panelTop + panelHeight - 48, 0xFF99AABB);

        if (!feedbackText.isEmpty()) {
            graphics.text(this.font, Component.literal(feedbackText), rightX, panelTop + panelHeight - 37, 0xFF55FF77);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        ModConfig.save();
        if (this.minecraft != null) {
            this.minecraft.setScreen(this.parent);
        }
    }
}
