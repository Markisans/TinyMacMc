package com.tinymacgz.preset;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.tinymacgz.config.ModConfig;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Persistent lifetime & live session statistics for Auto Farm (saved to config/tinymacgz/autofarm_stats.json).
 * Zero disk writes inside tick loops; persisted only on sell completion, floor completion, reset, or session stop.
 */
public class AutoFarmStats {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path STATS_FILE = ModConfig.getConfigDir().resolve("autofarm_stats.json");

    public long lifetimeHarvestedBlocks = 0L;
    public long lifetimePlantedBlocks = 0L;
    public double lifetimeEarnings = 0.0;
    public long lifetimeItemsSold = 0L;
    public int lifetimeSellCount = 0;
    public long lifetimeVacuumedItems = 0L;
    public int lifetimeClearLagSaves = 0;
    public int lifetimeFloorsCompleted = 0;
    public long lifetimeElapsedMs = 0L;

    public transient long sessionHarvestedBlocks = 0L;
    public transient long sessionPlantedBlocks = 0L;
    public transient double sessionEarnings = 0.0;
    public transient long sessionItemsSold = 0L;
    public transient int sessionSellCount = 0;
    public transient long sessionVacuumedItems = 0L;
    public transient int sessionClearLagSaves = 0;
    public transient int sessionFloorsCompleted = 0;
    public transient long sessionElapsedMs = 0L;

    public static AutoFarmStats load() {
        try {
            if (Files.exists(STATS_FILE)) {
                String json = Files.readString(STATS_FILE);
                AutoFarmStats loaded = GSON.fromJson(json, AutoFarmStats.class);
                if (loaded != null) {
                    loaded.sanitize();
                    return loaded;
                }
            }
        } catch (Exception ignored) {
        }
        return new AutoFarmStats();
    }

    public void save() {
        sanitize();
        try {
            Files.createDirectories(STATS_FILE.getParent());
            Files.writeString(STATS_FILE, GSON.toJson(this));
        } catch (Exception ignored) {
        }
    }

    private void sanitize() {
        if (lifetimeHarvestedBlocks < 0L) lifetimeHarvestedBlocks = 0L;
        if (lifetimePlantedBlocks < 0L) lifetimePlantedBlocks = 0L;
        if (lifetimeEarnings < 0.0 || Double.isNaN(lifetimeEarnings)) lifetimeEarnings = 0.0;
        if (lifetimeItemsSold < 0L) lifetimeItemsSold = 0L;
        if (lifetimeSellCount < 0) lifetimeSellCount = 0;
        if (lifetimeVacuumedItems < 0L) lifetimeVacuumedItems = 0L;
        if (lifetimeClearLagSaves < 0) lifetimeClearLagSaves = 0;
        if (lifetimeFloorsCompleted < 0) lifetimeFloorsCompleted = 0;
        if (lifetimeElapsedMs < 0L) lifetimeElapsedMs = 0L;
    }

    public void resetSession() {
        sessionHarvestedBlocks = 0L;
        sessionPlantedBlocks = 0L;
        sessionEarnings = 0.0;
        sessionItemsSold = 0L;
        sessionSellCount = 0;
        sessionVacuumedItems = 0L;
        sessionClearLagSaves = 0;
        sessionFloorsCompleted = 0;
        sessionElapsedMs = 0L;
    }

    public void resetLifetime() {
        lifetimeHarvestedBlocks = 0L;
        lifetimePlantedBlocks = 0L;
        lifetimeEarnings = 0.0;
        lifetimeItemsSold = 0L;
        lifetimeSellCount = 0;
        lifetimeVacuumedItems = 0L;
        lifetimeClearLagSaves = 0;
        lifetimeFloorsCompleted = 0;
        lifetimeElapsedMs = 0L;
        save();
    }

    public void addHarvestedBlocks(long blocks) {
        if (blocks <= 0L) return;
        sessionHarvestedBlocks += blocks;
        lifetimeHarvestedBlocks += blocks;
    }

    public void addPlantedBlocks(long blocks) {
        if (blocks <= 0L) return;
        sessionPlantedBlocks += blocks;
        lifetimePlantedBlocks += blocks;
    }

    public void addSale(double money, long items) {
        if (money > 0.0) {
            sessionEarnings += money;
            lifetimeEarnings += money;
        }
        if (items > 0L) {
            sessionItemsSold += items;
            lifetimeItemsSold += items;
        }
        if (money > 0.0 || items > 0L) {
            sessionSellCount++;
            lifetimeSellCount++;
        }
    }

    public void addVacuumedItems(long items) {
        if (items <= 0L) return;
        sessionVacuumedItems += items;
        lifetimeVacuumedItems += items;
    }

    public void incrementClearLagSave() {
        sessionClearLagSaves++;
        lifetimeClearLagSaves++;
    }

    public void incrementFloorCompleted() {
        sessionFloorsCompleted++;
        lifetimeFloorsCompleted++;
    }

    public void addActiveElapsedMs(long deltaMs) {
        if (deltaMs <= 0L || deltaMs > 5000L) return;
        sessionElapsedMs += deltaMs;
        lifetimeElapsedMs += deltaMs;
    }
}
