package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class AutoLoginScreen extends Screen {
    private final Screen parent;
    private EditBox passwordBox;
    private EditBox delayBox;
    private boolean showPassword = false;

    private int panelLeft;
    private int panelTop;
    private int panelWidth;
    private int panelHeight;

    private String feedback = "";

    public AutoLoginScreen(Screen parent) {
        super(Component.literal("TinyMacGz — Auto-Login Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        ModConfig cfg = ModConfig.get();

        this.panelWidth = Math.min(290, this.width - 20);
        this.panelHeight = 172;
        this.panelLeft = (this.width - this.panelWidth) / 2;
        this.panelTop = (this.height - this.panelHeight) / 2;

        int x = panelLeft + 14;
        int w = panelWidth - 28;
        int y = panelTop + 28;

        // Toggle Auto-Login ON/OFF
        this.addRenderableWidget(Button.builder(
                Component.literal("Auto-Login: " + (cfg.autoLoginEnabled ? "ON" : "OFF")),
                b -> {
                    saveFields();
                    cfg.autoLoginEnabled = !cfg.autoLoginEnabled;
                    ModConfig.save();
                    this.rebuildWidgets();
                }
        ).bounds(x, y, w, 20).build());

        y += 34;

        // Input Password + tombol Show/Hide
        int toggleW = 46;
        this.passwordBox = new EditBox(this.font, x, y, w - toggleW - 4, 18, Component.literal("Password"));
        this.passwordBox.setMaxLength(128);
        this.passwordBox.setValue(cfg.autoLoginPassword);
        this.addRenderableWidget(this.passwordBox);

        this.addRenderableWidget(Button.builder(
                Component.literal(showPassword ? "Hide" : "Show"),
                b -> {
                    saveFields();
                    showPassword = !showPassword;
                    this.rebuildWidgets();
                }
        ).bounds(x + w - toggleW, y - 1, toggleW, 20).build());

        y += 34;

        // Delay (ms)
        this.delayBox = new EditBox(this.font, x, y, w, 18, Component.literal("Delay ms"));
        this.delayBox.setMaxLength(5);
        this.delayBox.setValue(String.valueOf(cfg.autoLoginDelayMs));
        this.addRenderableWidget(this.delayBox);

        y += 30;

        // Tombol Save & Back
        int halfW = (w - 8) / 2;
        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedback = "Tersimpan!";
                }
        ).bounds(x, y, halfW, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Back"),
                b -> this.onClose()
        ).bounds(x + halfW + 8, y, halfW, 20).build());
    }

    private void saveFields() {
        ModConfig cfg = ModConfig.get();
        if (passwordBox != null) {
            cfg.autoLoginPassword = passwordBox.getValue();
        }
        if (delayBox != null) {
            try {
                cfg.autoLoginDelayMs = Integer.parseInt(delayBox.getValue().trim());
            } catch (Exception ignored) {
            }
        }
        ModConfig.save();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        // Masking password (••••••••) saat Show = OFF
        if (!showPassword && passwordBox != null) {
            int bx = passwordBox.getX();
            int by = passwordBox.getY();
            int bw = passwordBox.getWidth();
            int bh = passwordBox.getHeight();

            graphics.fill(bx + 1, by + 1, bx + bw - 1, by + bh - 1, 0xFF000000);

            String raw = passwordBox.getValue();
            int maxDots = Math.max(1, (bw - 12) / Math.max(1, this.font.width("•")));
            String dots = "•".repeat(Math.min(raw.length(), maxDots));
            boolean blink = passwordBox.isFocused() && ((System.currentTimeMillis() / 450L) % 2L == 0L);
            String display = blink ? (dots + "_") : dots;
            graphics.text(this.font, Component.literal(display), bx + 4, by + 5, 0xFFE0E0E0);
        }

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        int x = panelLeft + 14;
        graphics.text(this.font, Component.literal("Server Password:"), x, panelTop + 52, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Delay (ms):"), x, panelTop + 86, 0xFFDDDDDD);

        if (!feedback.isEmpty()) {
            graphics.centeredText(this.font, Component.literal(feedback), this.width / 2, panelTop + 152, 0xFF55FF77);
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
            this.minecraft.gui.setScreen(this.parent);
        }
    }
}
