package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.preset.VillagerTradeCatalog;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

public class AutoTradeConfigScreen extends Screen {
    private static final int PROF_PAGE_SIZE = 6;
    private static final int RULE_PAGE_SIZE = 5;

    private final Screen parent;
    private String selectedProfId = "fletcher";
    private int profPage = 0;
    private int rulePage = 0;

    private final List<ProfRow> visibleProfRows = new ArrayList<>();
    private final List<ActiveRuleRow> visibleRuleRows = new ArrayList<>();

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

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

        this.panelWidth = Math.min(448, this.width - 16);
        this.panelHeight = Math.min(256, this.height - 14);
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int leftX = panelLeft + 10;
        int leftW = 152;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        // ================= KOLOM KIRI: PILIH PROFESI VILLAGER =================
        List<VillagerTradeCatalog.ProfessionInfo> profs = VillagerTradeCatalog.getProfessions();
        int maxProfPages = Math.max(1, (int) Math.ceil(profs.size() / (double) PROF_PAGE_SIZE));
        if (profPage >= maxProfPages) profPage = maxProfPages - 1;
        if (profPage < 0) profPage = 0;

        int pStart = profPage * PROF_PAGE_SIZE;
        int pEnd = Math.min(profs.size(), pStart + PROF_PAGE_SIZE);
        int ly = panelTop + 28;

        for (int i = pStart; i < pEnd; i++) {
            VillagerTradeCatalog.ProfessionInfo prof = profs.get(i);
            Button btn = Button.builder(
                    Component.empty(),
                    b -> {
                        selectedProfId = prof.id();
                        if (!cfg.presetAutoTradeMultiProf) {
                            cfg.presetAutoTradeSingleProf = prof.id();
                            ModConfig.save();
                        }
                        rulePage = 0;
                        this.rebuildWidgets();
                    }
            ).bounds(leftX, ly, leftW, 22).build();
            this.addRenderableWidget(btn);
            visibleProfRows.add(new ProfRow(prof, btn));
            ly += 24;
        }

        // Navigasi halaman profesi & tombol Back di kiri bawah
        int navY = panelTop + panelHeight - 52;
        int halfLeftW = (leftW - 4) / 2;
        this.addRenderableWidget(Button.builder(
                Component.literal("< Prev"),
                b -> {
                    if (profPage > 0) {
                        profPage--;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(leftX, navY, halfLeftW, 18).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Next >"),
                b -> {
                    if ((profPage + 1) * PROF_PAGE_SIZE < profs.size()) {
                        profPage++;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(leftX + halfLeftW + 4, navY, halfLeftW, 18).build());

        int bottomY = panelTop + panelHeight - 28;
        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(leftX, bottomY, leftW, 20).build());

        // ================= KOLOM KANAN: MODE PROFESI & DAFTAR TRADE AKTIF =================
        int ry = panelTop + 28;

        // Toggle Single Profesi vs Multi Profesi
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
        ).bounds(rightX, ry, rightW - 26, 20).build());

        // Tombol "+" untuk menambah item trade pada villager terpilih
        this.addRenderableWidget(Button.builder(
                Component.literal("+"),
                b -> {
                    if (this.minecraft != null) {
                        this.minecraft.gui.setScreen(new AddTradePickerScreen(this, selectedProfId));
                    }
                }
        ).bounds(rightX + rightW - 22, ry, 22, 20).build());

        ry += 28;

        // Ambil daftar rule aktif untuk profesi yang sedang dipilih
        List<VillagerTradeCatalog.TradeRule> profRules = new ArrayList<>();
        for (String ruleId : cfg.presetAutoTradeRules) {
            VillagerTradeCatalog.TradeRule r = VillagerTradeCatalog.getRule(ruleId);
            if (r != null && r.professionId().equals(selectedProfId)) {
                profRules.add(r);
            }
        }

        int maxRulePages = Math.max(1, (int) Math.ceil(profRules.size() / (double) RULE_PAGE_SIZE));
        if (rulePage >= maxRulePages) rulePage = maxRulePages - 1;
        if (rulePage < 0) rulePage = 0;

        int rStart = rulePage * RULE_PAGE_SIZE;
        int rEnd = Math.min(profRules.size(), rStart + RULE_PAGE_SIZE);

        for (int i = rStart; i < rEnd; i++) {
            VillagerTradeCatalog.TradeRule rule = profRules.get(i);
            visibleRuleRows.add(new ActiveRuleRow(rule, rightX, ry, rightW - 24));

            this.addRenderableWidget(Button.builder(
                    Component.literal("X"),
                    b -> {
                        cfg.presetAutoTradeRules.remove(rule.id());
                        ModConfig.save();
                        this.rebuildWidgets();
                    }
            ).bounds(rightX + rightW - 20, ry + 1, 20, 20).build());

            ry += 24;
        }

        // Navigasi daftar rule & tombol + Tambah Trade di kanan bawah
        int rNavW = (rightW - 8) / 3;
        this.addRenderableWidget(Button.builder(
                Component.literal("<"),
                b -> {
                    if (rulePage > 0) {
                        rulePage--;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(rightX, bottomY, 26, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("+ Tambah Trade"),
                b -> {
                    if (this.minecraft != null) {
                        this.minecraft.gui.setScreen(new AddTradePickerScreen(this, selectedProfId));
                    }
                }
        ).bounds(rightX + 30, bottomY, rightW - 60, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal(">"),
                b -> {
                    if ((rulePage + 1) * RULE_PAGE_SIZE < profRules.size()) {
                        rulePage++;
                        this.rebuildWidgets();
                    }
                }
        ).bounds(rightX + rightW - 26, bottomY, 26, 20).build());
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

        int leftX = panelLeft + 10;
        int leftW = 152;
        int dividerX = leftX + leftW + 7;
        int rightX = leftX + leftW + 14;
        int rightW = panelLeft + panelWidth - rightX - 10;

        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);
        graphics.fill(dividerX, panelTop + 22, dividerX + 1, panelTop + panelHeight - 6, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        // Gambar potret skin Villager + nama profesi + jumlah trade aktif di kolom kiri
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
            int dotColor = profActive ? 0xFF44FF66 : 0xFF666E80;
            int dotX = bx + bw - 12;
            int dotY = by + 8;
            graphics.fill(dotX, dotY, dotX + 6, dotY + 6, dotColor);

            if (count > 0) {
                String cStr = String.valueOf(count);
                graphics.text(this.font, Component.literal(cStr), dotX - this.font.width(cStr) - 3, by + 7, 0xFF99EEFF);
            }
        }

        // Daftar item trade aktif di kolom kanan ([Input Icon] -> [Output Icon] Nama)
        if (visibleRuleRows.isEmpty()) {
            VillagerTradeCatalog.ProfessionInfo prof = VillagerTradeCatalog.getProfession(selectedProfId);
            graphics.text(this.font, Component.literal("Belum ada trade untuk " + prof.displayName() + "."), rightX, panelTop + 74, 0xFF8899AA);
            graphics.text(this.font, Component.literal("Klik tombol '+' untuk menambah item."), rightX, panelTop + 88, 0xFF8899AA);
        } else {
            for (ActiveRuleRow row : visibleRuleRows) {
                graphics.fill(row.x(), row.y(), row.x() + row.width(), row.y() + 22, 0xAA1C2233);
                graphics.fill(row.x(), row.y(), row.x() + 2, row.y() + 22, 0xFF44FF66);

                graphics.item(row.rule().createInputIcon(), row.x() + 6, row.y() + 3);
                graphics.text(this.font, Component.literal("→"), row.x() + 25, row.y() + 7, 0xFF66EEFF);
                graphics.item(row.rule().createOutputIcon(), row.x() + 36, row.y() + 3);
                graphics.text(this.font, Component.literal(row.rule().displayName()), row.x() + 56, row.y() + 7, 0xFFFFFFFF);
            }
        }

        // Ringkasan total trade aktif
        String modeNote = cfg.presetAutoTradeMultiProf
                ? "Total trade aktif (semua profesi): " + cfg.presetAutoTradeRules.size()
                : "Profesi aktif: " + VillagerTradeCatalog.getProfession(cfg.presetAutoTradeSingleProf).displayName();
        graphics.text(this.font, Component.literal(modeNote), rightX, panelTop + panelHeight - 42, 0xFF99AABB);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        ModConfig.save();
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}
