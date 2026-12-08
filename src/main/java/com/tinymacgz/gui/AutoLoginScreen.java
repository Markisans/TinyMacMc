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
    private EditBox buttonTextBox;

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

        this.panelWidth = Math.min(300, this.width - 20);
        this.panelHeight = 205;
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

        // Input Password
        this.passwordBox = new EditBox(this.font, x, y, w, 18, Component.literal("Password"));
        this.passwordBox.setMaxLength(128);
        this.passwordBox.setValue(cfg.autoLoginPassword);
        this.addRenderableWidget(this.passwordBox);

        y += 34;

        // Delay (ms) & Button Label
        int halfW = (w - 8) / 2;
        this.delayBox = new EditBox(this.font, x, y, halfW, 18, Component.literal("Delay ms"));
        this.delayBox.setMaxLength(5);
        this.delayBox.setValue(String.valueOf(cfg.autoLoginDelayMs));
        this.addRenderableWidget(this.delayBox);

        this.buttonTextBox = new EditBox(this.font, x + halfW + 8, y, halfW, 18, Component.literal("Button Text"));
        this.buttonTextBox.setMaxLength(32);
        this.buttonTextBox.setValue(cfg.autoLoginButtonText);
        this.addRenderableWidget(this.buttonTextBox);

        y += 34;

        // Tombol Save & Back
        this.addRenderableWidget(Button.builder(
                Component.literal("Save"),
                b -> {
                    saveFields();
                    feedback = "Tersimpan! Akan otomatis login saat layar Password muncul.";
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
        if (buttonTextBox != null && !buttonTextBox.getValue().isBlank()) {
            cfg.autoLoginButtonText = buttonTextBox.getValue().trim();
        }
        ModConfig.save();
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xE6141722);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 20, 0xFF1E2436);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, panelTop + 6, 0xFF66EEFF);

        int x = panelLeft + 14;
        int w = panelWidth - 28;
        int halfW = (w - 8) / 2;

        graphics.text(this.font, Component.literal("Server Password:"), x, panelTop + 52, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Delay (ms):"), x, panelTop + 86, 0xFFDDDDDD);
        graphics.text(this.font, Component.literal("Nama Tombol:"), x + halfW + 8, panelTop + 86, 0xFFDDDDDD);

        if (!feedback.isEmpty()) {
            graphics.text(this.font, Component.literal(feedback), x, panelTop + 158, 0xFF55FF77);
        } else {
            graphics.text(this.font, Component.literal("Mendukung layar dialog 'Enter your Password'"), x, panelTop + 158, 0xFF99AABB);
        }
        graphics.text(this.font, Component.literal("Simpan lokal di: config/tinymacgz/settings.json"), x, panelTop + 172, 0xFF778899);
        graphics.text(this.font, Component.literal("(Jangan bagikan file settings.json ke orang lain)"), x, panelTop + 184, 0xFFFFAA66);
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
