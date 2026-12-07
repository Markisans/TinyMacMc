package com.tinymacgz.mixin;

import com.tinymacgz.macro.MacroManager;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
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

    @Inject(method = "onButton", at = @At("HEAD"))
    private void tinymacgz$onButton(long window, MouseButtonInfo buttonInfo, int action, CallbackInfo ci) {
        MacroManager.getInstance().onRecordMouseButton(buttonInfo.button(), action, buttonInfo.modifiers());
    }

    @Inject(method = "onScroll", at = @At("HEAD"))
    private void tinymacgz$onScroll(long window, double xoffset, double yoffset, CallbackInfo ci) {
        MacroManager.getInstance().onRecordMouseScroll(xoffset, yoffset);
    }
}
