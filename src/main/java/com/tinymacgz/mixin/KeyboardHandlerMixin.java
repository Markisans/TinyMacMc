package com.tinymacgz.mixin;

import com.tinymacgz.TinyMacGzClient;
import com.tinymacgz.gui.AutoLoginScreen;
import com.tinymacgz.gui.TinyMacGzScreen;
import com.tinymacgz.macro.MacroManager;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(KeyboardHandler.class)
public class KeyboardHandlerMixin {

    @Inject(method = "keyPress", at = @At("HEAD"), cancellable = true)
    private void tinymacgz$onKeyPress(long window, int action, KeyEvent keyEvent, CallbackInfo ci) {
        MacroManager mgr = MacroManager.getInstance();
        Minecraft mc = Minecraft.getInstance();

        boolean inOwnScreen = mc.screen instanceof TinyMacGzScreen || mc.screen instanceof AutoLoginScreen;

        // Tangkap hotkey F6/F7/F8 bahkan saat berada di dalam Chest / Spawner GUI
        if (!mgr.isReplayingInput() && mc.player != null && !inOwnScreen) {
            if (TinyMacGzClient.STOP_KEY != null && TinyMacGzClient.STOP_KEY.matches(keyEvent)) {
                if (action == GLFW.GLFW_PRESS && (mgr.isRecording() || mgr.isPlaying() || mgr.hasPendingAutoResume())) {
                    mgr.emergencyStop(true);
                    ci.cancel();
                }
                return;
            }
            if (TinyMacGzClient.RECORD_KEY != null && TinyMacGzClient.RECORD_KEY.matches(keyEvent)) {
                if (action == GLFW.GLFW_PRESS) {
                    mgr.toggleRecording();
                }
                ci.cancel();
                return;
            }
            if (TinyMacGzClient.PLAY_KEY != null && TinyMacGzClient.PLAY_KEY.matches(keyEvent)) {
                if (action == GLFW.GLFW_PRESS) {
                    mgr.togglePlayback();
                }
                ci.cancel();
                return;
            }
        }

        // Rekam semua input keyboard lainnya
        mgr.onRecordKey(keyEvent.key(), keyEvent.scancode(), action, keyEvent.modifiers());
    }
}
