package com.tinymacgz.mixin;

import com.mojang.blaze3d.platform.Window;
import com.tinymacgz.gui.BlackjackOverlay;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.AutoGachaManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public class MouseHandlerMixin {

    @Inject(method = "onMove", at = @At("HEAD"))
    private void tinymacgz$onMove(long window, double xpos, double ypos, CallbackInfo ci) {
        MacroManager.getInstance().onRecordMouseMove(xpos, ypos);
    }

    @Inject(method = "onButton", at = @At("HEAD"), cancellable = true)
    private void tinymacgz$onButton(long window, MouseButtonInfo buttonInfo, int action, CallbackInfo ci) {
        if (AutoFarmManager.getInstance().isInjectingClick() || AutoGachaManager.getInstance().isInjectingClick()) {
            return;
        }
        if (action == GLFW.GLFW_PRESS) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.screen != null && mc.getWindow() != null) {
                Window win = mc.getWindow();
                double guiX = mc.mouseHandler.xpos() * win.getGuiScaledWidth() / Math.max(1.0, win.getScreenWidth());
                double guiY = mc.mouseHandler.ypos() * win.getGuiScaledHeight() / Math.max(1.0, win.getScreenHeight());
                if (BlackjackOverlay.handleMouseClick(mc, guiX, guiY, buttonInfo.button())) {
                    ci.cancel();
                    return;
                }
            }
            if (AutoFarmManager.getInstance().handleGoldIngotSetupClick(window, buttonInfo.button(), buttonInfo.modifiers())) {
                ci.cancel();
                return;
            }
        }
        MacroManager.getInstance().onRecordMouseButton(buttonInfo.button(), action, buttonInfo.modifiers());
    }

    @Inject(method = "onScroll", at = @At("HEAD"))
    private void tinymacgz$onScroll(long window, double xoffset, double yoffset, CallbackInfo ci) {
        MacroManager.getInstance().onRecordMouseScroll(xoffset, yoffset);
    }
}
