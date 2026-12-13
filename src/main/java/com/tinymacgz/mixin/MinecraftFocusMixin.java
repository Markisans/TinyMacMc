package com.tinymacgz.mixin;

import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.AutoGachaManager;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MinecraftFocusMixin {

    @Inject(method = "pauseGame", at = @At("HEAD"), cancellable = true)
    private void tinymacgz$preventAutoPauseWhenPlaying(boolean pauseOnly, CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        // Tahan auto-pause saat jendela tidak aktif/di-minimize ketika Macro Recorder ATAU Auto Farm sedang berjalan
        if (!mc.isWindowActive()
                && (MacroManager.getInstance().isPlaying() || AutoFarmManager.getInstance().isRunning() || AutoGachaManager.getInstance().isActive() || BlackjackManager.getInstance().isSessionActive())) {
            ci.cancel();
        }
    }
}
