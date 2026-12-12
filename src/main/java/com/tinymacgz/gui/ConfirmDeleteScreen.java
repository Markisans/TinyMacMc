package com.tinymacgz.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

public class ConfirmDeleteScreen extends Screen {
    private final Screen parent;
    private final String macroName;
    private final Runnable onConfirm;

    private int boxLeft;
    private int boxTop;
    private int boxWidth;
    private int boxHeight;

    public ConfirmDeleteScreen(Screen parent, String macroName, Runnable onConfirm) {
        super(Component.literal("Konfirmasi Hapus"));
        this.parent = parent;
        this.macroName = macroName;
        this.onConfirm = onConfirm;
    }

    @Override
    protected void init() {
        this.boxWidth = 250;
        this.boxHeight = 104;
        this.boxLeft = (this.width - this.boxWidth) / 2;
        this.boxTop = (this.height - this.boxHeight) / 2;

        int btnW = (boxWidth - 36) / 2;
        int btnY = boxTop + boxHeight - 30;

        this.addRenderableWidget(Button.builder(
                Component.literal("Ya, Hapus"),
                b -> {
                    onConfirm.run();
                    if (this.minecraft != null) {
                        this.minecraft.gui.setScreen(this.parent);
                    }
                }
        ).bounds(boxLeft + 14, btnY, btnW, 20).build());

        this.addRenderableWidget(Button.builder(
                Component.literal("Batal"),
                b -> this.onClose()
        ).bounds(boxLeft + 22 + btnW, btnY, btnW, 20).build());
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        // Latar gelap transparan
        graphics.fill(0, 0, this.width, this.height, 0x99080A10);

        // Panel konfirmasi
        graphics.fill(boxLeft, boxTop, boxLeft + boxWidth, boxTop + boxHeight, 0xF2141722);
        graphics.fill(boxLeft, boxTop, boxLeft + boxWidth, boxTop + 20, 0xFF2B1B22);
        graphics.fill(boxLeft, boxTop, boxLeft + boxWidth, boxTop + 1, 0xFFFF5555);
        graphics.fill(boxLeft, boxTop + boxHeight - 1, boxLeft + boxWidth, boxTop + boxHeight, 0x66FFFFFF);

        super.extractRenderState(graphics, mouseX, mouseY, delta);

        graphics.centeredText(this.font, this.title, this.width / 2, boxTop + 6, 0xFFFF6666);
        graphics.centeredText(this.font, Component.literal("Hapus makro '" + macroName + "'?"), this.width / 2, boxTop + 34, 0xFFFFFFFF);
        graphics.centeredText(this.font, Component.literal("File tidak dapat dikembalikan."), this.width / 2, boxTop + 48, 0xFFAAAAAA);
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
