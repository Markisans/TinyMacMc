package com.tinymacgz.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class ModConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static ModConfig INSTANCE = new ModConfig();

    public boolean infiniteLoop = false;
    public int loopCount = 1;
    public int loopDelayMs = 1000;
    public double playbackSpeed = 1.0;

    public boolean humanize = true;
    public int timingJitterMs = 25;
    public int pixelJitterPx = 2;

    public boolean recordMouseMove = true;
    public boolean recordKeyboard = true;
    public boolean showHud = true;

    public String lastMacroName = "macro_1";

    // Pengaturan Auto-Login Dialog Server
    public boolean autoLoginEnabled = false;
    public String autoLoginPassword = "";
    public int autoLoginDelayMs = 600;
    public String autoLoginButtonText = "Log In";

    public static ModConfig get() {
        return INSTANCE;
    }

    public static Path getConfigDir() {
        return FabricLoader.getInstance().getConfigDir().resolve("tinymacgz");
    }

    public static Path getMacrosDir() {
        return getConfigDir().resolve("macros");
    }

    private static Path getConfigFile() {
        return getConfigDir().resolve("settings.json");
    }

    public static void load() {
        try {
            Files.createDirectories(getMacrosDir());
            Path file = getConfigFile();
            if (Files.exists(file)) {
                String json = Files.readString(file);
                ModConfig loaded = GSON.fromJson(json, ModConfig.class);
                if (loaded != null) {
                    INSTANCE = loaded;
                    INSTANCE.sanitize();
                }
            } else {
                save();
            }
        } catch (IOException ignored) {
        }
    }

    public static void save() {
        try {
            INSTANCE.sanitize();
            Files.createDirectories(getMacrosDir());
            Files.writeString(getConfigFile(), GSON.toJson(INSTANCE));
        } catch (IOException ignored) {
        }
    }

    public void sanitize() {
        if (loopCount < 1) loopCount = 1;
        if (loopDelayMs < 0) loopDelayMs = 0;
        if (playbackSpeed < 0.1) playbackSpeed = 0.1;
        if (playbackSpeed > 5.0) playbackSpeed = 5.0;
        if (timingJitterMs < 0) timingJitterMs = 0;
        if (timingJitterMs > 500) timingJitterMs = 500;
        if (pixelJitterPx < 0) pixelJitterPx = 0;
        if (pixelJitterPx > 6) pixelJitterPx = 6;
        if (lastMacroName == null || lastMacroName.isBlank()) lastMacroName = "macro_1";
        if (autoLoginPassword == null) autoLoginPassword = "";
        if (autoLoginDelayMs < 100) autoLoginDelayMs = 100;
        if (autoLoginDelayMs > 10000) autoLoginDelayMs = 10000;
        if (autoLoginButtonText == null || autoLoginButtonText.isBlank()) autoLoginButtonText = "Log In";
    }
}
