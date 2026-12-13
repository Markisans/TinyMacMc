package com.tinymacgz.mixin;

import com.mojang.blaze3d.platform.Window;
import com.tinymacgz.auth.AutoLoginManager;
import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.AutoGachaManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Window.class)
public class WindowMixin {

    @Unique
    private int tinymacgz$lastScreenW = 854;
    @Unique
    private int tinymacgz$lastScreenH = 480;
    @Unique
    private int tinymacgz$lastGuiW = 427;
    @Unique
    private int tinymacgz$lastGuiH = 240;

    @Unique
    private boolean tinymacgz$shouldPreserveSize() {
        MacroManager mgr = MacroManager.getInstance();
        return mgr.isPlaying()
                || mgr.isReplayingInput()
                || AutoLoginManager.getInstance().isInjectingInput()
                || AutoFarmManager.getInstance().isRunning()
                || AutoGachaManager.getInstance().isActive()
                || BlackjackManager.getInstance().isSessionActive();
    }

    @Inject(method = "getScreenWidth", at = @At("RETURN"), cancellable = true)
    private void tinymacgz$getScreenWidth(CallbackInfoReturnable<Integer> cir) {
        int val = cir.getReturnValue();
        if (val > 0) {
            tinymacgz$lastScreenW = val;
        } else if (tinymacgz$shouldPreserveSize()) {
            cir.setReturnValue(tinymacgz$lastScreenW);
        }
    }

    @Inject(method = "getScreenHeight", at = @At("RETURN"), cancellable = true)
    private void tinymacgz$getScreenHeight(CallbackInfoReturnable<Integer> cir) {
        int val = cir.getReturnValue();
        if (val > 0) {
            tinymacgz$lastScreenH = val;
        } else if (tinymacgz$shouldPreserveSize()) {
            cir.setReturnValue(tinymacgz$lastScreenH);
        }
    }

    @Inject(method = "getGuiScaledWidth", at = @At("RETURN"), cancellable = true)
    private void tinymacgz$getGuiScaledWidth(CallbackInfoReturnable<Integer> cir) {
        int val = cir.getReturnValue();
        if (val > 0) {
            tinymacgz$lastGuiW = val;
        } else if (tinymacgz$shouldPreserveSize()) {
            cir.setReturnValue(tinymacgz$lastGuiW);
        }
    }

    @Inject(method = "getGuiScaledHeight", at = @At("RETURN"), cancellable = true)
    private void tinymacgz$getGuiScaledHeight(CallbackInfoReturnable<Integer> cir) {
        int val = cir.getReturnValue();
        if (val > 0) {
            tinymacgz$lastGuiH = val;
        } else if (tinymacgz$shouldPreserveSize()) {
            cir.setReturnValue(tinymacgz$lastGuiH);
        }
    }
}
