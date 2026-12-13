package com.tinymacgz.mixin;

import com.tinymacgz.gui.BlackjackOverlay;
import com.tinymacgz.gui.StatusHudOverlay;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.preset.AutoTradeManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Screen.class)
public class ScreenOverlayMixin {

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void tinymacgz$onScreenExtract(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        MacroManager.getInstance().updatePlayback();
        AutoTradeManager.getInstance().update(Minecraft.getInstance());
        StatusHudOverlay.render(graphics);
        BlackjackOverlay.render(graphics, mouseX, mouseY);
    }
}
