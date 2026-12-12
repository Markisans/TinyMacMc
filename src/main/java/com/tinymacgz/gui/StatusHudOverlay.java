package com.tinymacgz.gui;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.macro.MacroData;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.PresetMacroManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;

public class StatusHudOverlay {

    public static void render(GuiGraphicsExtractor graphics) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.gui.hud.isHidden()) {
            return;
        }

        ModConfig cfg = ModConfig.get();
        MacroManager mgr = MacroManager.getInstance();
        PresetMacroManager presetMgr = PresetMacroManager.getInstance();
        AutoFarmManager farmMgr = AutoFarmManager.getInstance();

        boolean showMacroBar = cfg.showHud && (mgr.isRecording() || mgr.isPlaying() || mgr.hasPendingAutoResume());
        boolean showPresetBar = cfg.presetShowHud && presetMgr.hasActivePresets();
        String setupBanner = farmMgr.getSetupHudBanner();
        String farmToast = farmMgr.getActiveHudToast();

        boolean showSetupBanner = !setupBanner.isEmpty();
        boolean showFarmToast = !farmToast.isEmpty();

        if (!showMacroBar && !showPresetBar && !showSetupBanner && !showFarmToast) {
            return;
        }

        int padX = 6;
        int padY = 4;
        int x = 8;
        int y = 8;

        if (showMacroBar) {
            String text;
            int accentColor;

            if (mgr.isRecording()) {
                long sec = mgr.getRecordingElapsedMs() / 1000L;
                int count = mgr.getCurrentMacro().events.size();
                text = String.format("● REC  %d s | %d events", sec, count);
                accentColor = 0xFFFF4444;
            } else if (mgr.isPlaying()) {
                MacroData macro = mgr.getCurrentMacro();
                String maxLoop = cfg.infiniteLoop ? "∞" : String.valueOf(cfg.loopCount);
                int curLoop = mgr.getCompletedLoops() + 1;
                long remainingMs = mgr.getRemainingDelayMs();
                long remainingSec = (remainingMs <= 0L) ? 0L : ((remainingMs + 999L) / 1000L);
                text = String.format("▶ PLAY '%s'  Loop %d/%s | %d/%d | %d s",
                        macro.name, curLoop, maxLoop, mgr.getEventIndex(), macro.events.size(), remainingSec);
                accentColor = 0xFF44FF66;
            } else {
                long sec = (mgr.getAutoResumeCountdownMs() + 999L) / 1000L;
                text = String.format("⏳ AUTO-RESUME '%s'  %d s",
                        mgr.getCurrentMacro().name, sec);
                accentColor = 0xFFFFCC44;
            }

            drawHudPill(graphics, mc, x, y, padX, padY, text, accentColor, 0xFFFFFFFF);
            y += 22;
        }

        if (showPresetBar) {
            String presetText = "✦ PRESET: " + presetMgr.getActivePresetsSummary();
            drawHudPill(graphics, mc, x, y, padX, padY, presetText, 0xFF66EEFF, 0xFFE6FAFF);
            y += 22;
        }

        if (showSetupBanner) {
            drawHudPill(graphics, mc, x, y, padX, padY, setupBanner, 0xFFFFCC44, 0xFFFFF4CC);
            y += 22;
        }

        if (showFarmToast) {
            drawHudPill(graphics, mc, x, y, padX, padY, farmToast, farmMgr.getActiveHudToastAccent(), 0xFFFFFFFF);
        }
    }

    private static void drawHudPill(
            GuiGraphicsExtractor graphics,
            Minecraft mc,
            int x,
            int y,
            int padX,
            int padY,
            String text,
            int accentColor,
            int textColor
    ) {
        int textWidth = mc.font.width(text);
        graphics.fill(x, y, x + textWidth + padX * 2, y + 10 + padY * 2, 0xCC10131C);
        graphics.fill(x, y, x + 3, y + 10 + padY * 2, accentColor);
        graphics.text(mc.font, Component.literal(text), x + padX + 2, y + padY, textColor);
    }
}
