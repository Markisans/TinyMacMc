package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.macro.MacroData;
import com.tinymacgz.macro.MacroManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

public class StatusHudOverlay {

    public static void render(GuiGraphicsExtractor graphics) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || !ModConfig.get().showHud) {
            return;
        }

        MacroManager mgr = MacroManager.getInstance();
        if (!mgr.isRecording() && !mgr.isPlaying() && !mgr.hasPendingAutoResume()) {
            return;
        }

        String text;
        int accentColor;

        if (mgr.isRecording()) {
            long sec = mgr.getRecordingElapsedMs() / 1000L;
            int count = mgr.getCurrentMacro().events.size();
            text = String.format("● REC  %d s | %d events", sec, count);
            accentColor = 0xFFFF4444;
        } else if (mgr.isPlaying()) {
            MacroData macro = mgr.getCurrentMacro();
            String maxLoop = ModConfig.get().infiniteLoop ? "∞" : String.valueOf(ModConfig.get().loopCount);
            int curLoop = mgr.getCompletedLoops() + 1;
            long remainingSec = (mgr.getRemainingDelayMs() + 999L) / 1000L;
            text = String.format("▶ PLAY '%s'  Loop %d/%s | %d/%d | %d s",
                    macro.name, curLoop, maxLoop, mgr.getEventIndex(), macro.events.size(), remainingSec);
            accentColor = 0xFF44FF66;
        } else {
            long sec = (mgr.getAutoResumeCountdownMs() + 999L) / 1000L;
            text = String.format("⏳ AUTO-RESUME '%s'  %d s",
                    mgr.getCurrentMacro().name, sec);
            accentColor = 0xFFFFCC44;
        }

        int padX = 6;
        int padY = 4;
        int textWidth = mc.font.width(text);
        int x = 8;
        int y = 8;

        graphics.fill(x, y, x + textWidth + padX * 2, y + 10 + padY * 2, 0xCC10131C);
        graphics.fill(x, y, x + 3, y + 10 + padY * 2, accentColor);
        graphics.text(mc.font, Component.literal(text), x + padX + 2, y + padY, 0xFFFFFFFF);
    }
}
