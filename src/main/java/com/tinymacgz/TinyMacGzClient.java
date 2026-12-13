package com.tinymacgz;

import com.mojang.blaze3d.platform.InputConstants;
import com.tinymacgz.auth.AutoLoginManager;
import com.tinymacgz.guard.AfkGuardManager;
import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.config.ModConfig;
import com.tinymacgz.gui.StatusHudOverlay;
import com.tinymacgz.gui.TinyMacGzScreen;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.PresetMacroManager;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;

public class TinyMacGzClient implements ClientModInitializer {
    public static final String MOD_ID = "tinymacgz";

    public static final KeyMapping.Category KEY_CATEGORY = KeyMapping.Category.register(
            Identifier.fromNamespaceAndPath(MOD_ID, "main")
    );

    public static KeyMapping OPEN_GUI_KEY;
    public static KeyMapping RECORD_KEY;
    public static KeyMapping PLAY_KEY;
    public static KeyMapping STOP_KEY;

    @Override
    public void onInitializeClient() {
        ModConfig.load();
        MacroManager.getInstance().init();

        OPEN_GUI_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.tinymacgz.open_gui",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_G,
                KEY_CATEGORY
        ));

        RECORD_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.tinymacgz.record",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_F6,
                KEY_CATEGORY
        ));

        PLAY_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.tinymacgz.play",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_F7,
                KEY_CATEGORY
        ));

        STOP_KEY = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.tinymacgz.stop",
                InputConstants.Type.KEYSYM,
                InputConstants.KEY_F8,
                KEY_CATEGORY
        ));

        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath(MOD_ID, "status_hud"),
                (graphics, deltaTracker) -> {
                    MacroManager.getInstance().updatePlayback();
                    StatusHudOverlay.render(graphics);
                }
        );

        // Dengarkan pesan chat & actionbar server untuk radar ClearLag otomatis (mode Full Money)
        // CHANGED: Forward overlay flag so chat shop earnings never double-count with actionbar/title banners
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            AutoFarmManager.getInstance().onServerGameMessage(message, overlay);
            AfkGuardManager.getInstance().onServerGameMessage(net.minecraft.client.Minecraft.getInstance(), message, overlay);
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            // Auto-Login tetap berjalan meskipun client.player == null (Configuration Phase / Dialog Login)
            AutoLoginManager.getInstance().tick(client);

            if (client.player == null || client.level == null) {
                MacroManager.getInstance().onClientDisconnected();
                PresetMacroManager.getInstance().onDisconnected(client);
                AfkGuardManager.getInstance().onDisconnected(client);
                BlackjackManager.getInstance().onDisconnected();
                return;
            }

            // Cek apakah ada makro tertunda yang perlu dilanjutkan otomatis setelah masuk world
            MacroManager.getInstance().tickAutoResume(client);

            // CHANGED: Run Multiplayer AFK Guard sentinel before automations
            AfkGuardManager.getInstance().tick(client);

            // Jalankan semua Preset Macro & BJ Mode yang aktif
            PresetMacroManager.getInstance().tick(client);
            BlackjackManager.getInstance().tick(client);

            while (OPEN_GUI_KEY.consumeClick()) {
                if (client.screen == null) {
                    client.setScreen(new TinyMacGzScreen(null));
                }
            }

            // Tetap update playback per-tick (penting saat layar di-minimize atau F1)
            MacroManager.getInstance().updatePlayback();
        });
    }
}
