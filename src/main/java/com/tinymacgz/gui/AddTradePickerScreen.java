package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.VillagerTradeCatalog;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

public class AddTradePickerScreen extends Screen {
    private static final int PAGE_SIZE = 6;

    private final Screen parent;
    private final String professionId;
    private int currentPage = 0;

    private final List<RowEntry> visibleRows = new ArrayList<>();

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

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

        this.panelWidth = Math.min(310, this.width - 20);
        this.panelHeight = Math.min(226, this.height - 16);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int maxPages = Math.max(1, (int) Math.ceil(allRules.size() / (double) PAGE_SIZE));
        if (currentPage >= maxPages) currentPage = maxPages - 1;
        if (currentPage < 0) currentPage = 0;

        int start = currentPage * PAGE_SIZE;
        int end = Math.min(allRules.size(), start + PAGE_SIZE);

        int x = panelLeft + 12;
        int w = panelWidth - 24;
        int y = panelTop + 34;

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

        int bottomY = panelTop + panelHeight - 28;
        int navW = (w - 8) / 3;

        this.addRenderableWidget(Button.builder(
                Component.literal("< Prev"),
                b -> {
                    if (currentPage > 0) {
                        currentPage--;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(x, bottomY, navW, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Selesai"),
                b -> this.onClose()
        ).bounds(x + navW + 4, bottomY, navW, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Next >"),
                b -> {
                    if ((currentPage + 1) * PAGE_SIZE < allRules.size()) {
                        currentPage++;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(x + (navW + 4) * 2, bottomY, navW, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(0, 0, this.width, this.height, 0x88080A10);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xF0141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 26, 0xFF1E2436);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        VillagerTradeCatalog.ProfessionInfo prof = VillagerTradeCatalog.getProfession(professionId);
        GuiIconHelper.drawVillagerPortrait(graphics, prof, panelLeft + 10, panelTop + 3);
        graphics.text(this.font, Component.literal("Tambah Trade — " + prof.displayName()), panelLeft + 32, panelTop + 9, 0xFF66EEFF);

        // Render ikon [Input] -> [Output] + nama + tanda centang di atas setiap baris tombol
        for (RowEntry row : visibleRows) {
            int bx = row.button().getX();
            int by = row.button().getY();
            int bw = row.button().getWidth();

            graphics.item(row.rule().createInputIcon(), bx + 6, by + 3);
            graphics.text(this.font, Component.literal("→"), bx + 26, by + 7, 0xFF66EEFF);
            graphics.item(row.rule().createOutputIcon(), bx + 38, by + 3);

            int textColor = row.active() ? 0xFF55FF77 : 0xFFEEEEEE;
            graphics.text(this.font, Component.literal(row.rule().displayName()), bx + 60, by + 7, textColor);

            String mark = row.active() ? "✓" : "+";
            int markColor = row.active() ? 0xFF44FF66 : 0xFFAAAAAA;
            graphics.text(this.font, Component.literal(mark), bx + bw - 14, by + 7, markColor);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}
