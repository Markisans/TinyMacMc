package com.tinymacgz.mixin;

import com.tinymacgz.TinyMacGzClient;
import com.tinymacgz.gui.AutoLoginScreen;
import com.tinymacgz.gui.ConfirmDeleteScreen;
import com.tinymacgz.gui.PresetMacroScreen;
import com.tinymacgz.gui.AfkGuardConfigScreen;
import com.tinymacgz.gui.AutoGachaConfigScreen;
import com.tinymacgz.gui.AutoTradeConfigScreen;
import com.tinymacgz.gui.AddTradePickerScreen;
import com.tinymacgz.gui.AutoFarmConfigScreen;
import com.tinymacgz.gui.BlackjackConfigScreen;
import com.tinymacgz.gui.TinyMacGzScreen;
import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.preset.PresetMacroManager;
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

        // Tangkap kombinasi tombol saat user sedang mengatur keybind di menu Preset Macro atau Auto Farm
        if (mc.screen instanceof PresetMacroScreen presetScreen && presetScreen.isListeningForKeybind()) {
            if (action == GLFW.GLFW_PRESS) {
                presetScreen.handleCapturedKey(keyEvent);
            }
            ci.cancel();
            return;
        }
        // CHANGED: Support keybind capture directly inside the standalone AutoFarmConfigScreen
        if (mc.screen instanceof AutoFarmConfigScreen farmScreen && farmScreen.isListeningForKeybind()) {
            if (action == GLFW.GLFW_PRESS) {
                farmScreen.handleCapturedKey(keyEvent);
            }
            ci.cancel();
            return;
        }

        boolean inOwnScreen = mc.screen instanceof TinyMacGzScreen
                || mc.screen instanceof AutoLoginScreen
                || mc.screen instanceof ConfirmDeleteScreen
                || mc.screen instanceof PresetMacroScreen
                || mc.screen instanceof AutoTradeConfigScreen
                || mc.screen instanceof AutoGachaConfigScreen
                || mc.screen instanceof AfkGuardConfigScreen
                || mc.screen instanceof AddTradePickerScreen
                || mc.screen instanceof AutoFarmConfigScreen
                || mc.screen instanceof BlackjackConfigScreen;

        if (!mgr.isReplayingInput() && mc.player != null && !inOwnScreen) {
            // Cek keybind kombinasi Preset Macro saat di dalam game (tanpa layar terbuka)
            if (mc.screen == null && action == GLFW.GLFW_PRESS) {
                if (PresetMacroManager.getInstance().handleKeybindPress(mc, keyEvent)) {
                    ci.cancel();
                    return;
                }
            }

            if (TinyMacGzClient.STOP_KEY != null && TinyMacGzClient.STOP_KEY.matches(keyEvent)) {
                boolean stoppedAny = false;
                if (action == GLFW.GLFW_PRESS && (mgr.isRecording() || mgr.isPlaying() || mgr.hasPendingAutoResume())) {
                    mgr.emergencyStop(true);
                    stoppedAny = true;
                }
                if (action == GLFW.GLFW_PRESS && BlackjackManager.getInstance().isWaitingGuiOpen()) {
                    BlackjackManager.getInstance().stopSession(mc, "✦ BJ Mode dibatalkan (F8).", 0xFFFFCC44);
                    stoppedAny = true;
                }
                if (stoppedAny) {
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

        mgr.onRecordKey(keyEvent.key(), keyEvent.scancode(), action, keyEvent.modifiers());
    }
}
