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
 * CHANGED: Scrollable trade item picker (v2.3.0) with unified green square indicators (replaces ✓/+ and Prev/Next).
 */
public class AddTradePickerScreen extends Screen {
    private static final int VISIBLE_ROWS = 7;

    private final Screen parent;
    private final String professionId;
    private int scrollOffset = 0;
    private int totalRules = 0;

    private final List<RowEntry> visibleRows = new ArrayList<>();

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;
    private int listTop;
    private int listBottom;

    private record RowEntry(VillagerTradeCatalog.TradeRule rule, Button button, boolean active) {
    }

    public AddTradePickerScreen(Screen parent, String professionId) {
        super(Component.literal("Pilih Item Trade"));
        this.parent = parent;
        this.professionId = professionId;
    }

    @Override
    protected void init() {
        visibleRows.clear();
        ModConfig cfg = ModConfig.get();
        List<VillagerTradeCatalog.TradeRule> allRules = VillagerTradeCatalog.getRulesForProfession(professionId);
        this.totalRules = allRules.size();

        this.panelWidth = Math.min(324, this.width - 20);
        this.panelHeight = Math.min(248, this.height - 14);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int maxScroll = Math.max(0, totalRules - VISIBLE_ROWS);
        this.scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset));

        int start = scrollOffset;
        int end = Math.min(totalRules, start + VISIBLE_ROWS);

        int x = panelLeft + 12;
        int w = panelWidth - 30;
        this.listTop = panelTop + 34;
        int y = this.listTop;

        for (int i = start; i < end; i++) {
            VillagerTradeCatalog.TradeRule rule = allRules.get(i);
            boolean alreadyAdded = cfg.presetAutoTradeRules.contains(rule.id());

            Button rowBtn = Button.builder(
                    Component.empty(),
                    b -> {
                        if (cfg.presetAutoTradeRules.contains(rule.id())) {
                            cfg.presetAutoTradeRules.remove(rule.id());
                        } else {
                            cfg.presetAutoTradeRules.add(rule.id());
                        }
                        ModConfig.save();
                        this.rebuildWidgets();
                    }
            ).bounds(x, y, w, 22).build();
            this.addRenderableWidget(rowBtn);
            visibleRows.add(new RowEntry(rule, rowBtn, alreadyAdded));
            y += 24;
        }
        this.listBottom = this.listTop + VISIBLE_ROWS * 24 - 2;

        int bottomY = panelTop + panelHeight - 26;
        int halfW = (panelWidth - 28) / 2;
        this.addRenderableWidget(Button.builder(
                Component.literal("Reset Profesi Ini"),
                b -> {
                    cfg.presetAutoTradeRules.removeIf(id -> {
                        VillagerTradeCatalog.TradeRule r = VillagerTradeCatalog.getRule(id);
                        return r != null && r.professionId().equals(professionId);
                    });
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(x, bottomY, halfW, 19).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Simpan & Selesai"),
                b -> this.onClose()
        ).bounds(x + halfW + 4, bottomY, panelWidth - 24 - halfW - 4, 19).build());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0.0) {
            return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
        }
        int delta = (scrollY > 0.0) ? -1 : 1;
        int maxS = Math.max(0, totalRules - VISIBLE_ROWS);
        int next = Math.max(0, Math.min(maxS, scrollOffset + delta));
        if (next != scrollOffset) {
            scrollOffset = next;
            this.rebuildWidgets();
        }
        return true;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, this.width, this.height, 0x88080A10);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xF0141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 26, 0xFF1E2436);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        VillagerTradeCatalog.ProfessionInfo prof = VillagerTradeCatalog.getProfession(professionId);
        GuiIconHelper.drawVillagerPortrait(graphics, prof, panelLeft + 10, panelTop + 3);
        graphics.text(this.font, Component.literal("Pilih Item — " + prof.displayName() + " (Scroll)"), panelLeft + 32, panelTop + 9, 0xFF66EEFF);

        for (RowEntry row : visibleRows) {
            int bx = row.button().getX();
            int by = row.button().getY();
            int bw = row.button().getWidth();

            if (row.active()) {
                graphics.fill(bx, by, bx + 2, by + 22, 0xFF44FF66);
            }
            graphics.item(row.rule().createInputIcon(), bx + 6, by + 3);
            graphics.text(this.font, Component.literal("→"), bx + 26, by + 7, 0xFF66EEFF);
            graphics.item(row.rule().createOutputIcon(), bx + 38, by + 3);

            int textColor = row.active() ? 0xFF55FF77 : 0xFFEEEEEE;
            graphics.text(this.font, Component.literal(row.rule().displayName()), bx + 60, by + 7, textColor);

            // Unified 6x6 green square indicator matching TinyMacGzScreen
            GuiIconHelper.drawStatusSquare(graphics, bx + bw - 11, by + 8, row.active());
        }

        GuiIconHelper.drawVerticalScrollbar(graphics, panelLeft + panelWidth - 13, listTop, listBottom - listTop,
                scrollOffset, VISIBLE_ROWS, totalRules);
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
