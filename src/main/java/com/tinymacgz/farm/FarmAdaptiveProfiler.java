package com.tinymacgz.farm;

import com.tinymacgz.config.ModConfig;

/**
 * Layer 4 (Online Adaptive Profiler) — Continuously learns real server parameters
 * (Fortune yield/block, sell cooldown, braking ticks, sprint lead) via smooth EMA.
 */
public final class FarmAdaptiveProfiler {
    private double emaYieldPerBlock = 2.4;
    private boolean hasMeasuredYield = false;
    private long adaptiveSellCooldownMs = 1600L;
    private int consecutiveSellSuccesses = 0;

    public void resetSession(boolean enchantedTool) {
        this.emaYieldPerBlock = enchantedTool ? 2.4 : 1.35;
        this.hasMeasuredYield = false;
        this.adaptiveSellCooldownMs = 1600L;
        this.consecutiveSellSuccesses = 0;
    }

    public void recordHarvestSample(int blocksHarvested, int itemsCollected) {
        if (blocksHarvested < 10 || itemsCollected <= 0) {
            return;
        }
        double sample = Math.max(1.2, Math.min(25.0, itemsCollected / (double) blocksHarvested));
        if (!hasMeasuredYield) {
            emaYieldPerBlock = sample;
            hasMeasuredYield = true;
        } else {
            emaYieldPerBlock = emaYieldPerBlock * 0.72 + sample * 0.28;
        }
    }

    public double getConservativeYieldPerBlock(boolean enchantedTool) {
        if (!hasMeasuredYield) {
            return enchantedTool ? 2.2 : 1.35;
        }
        // Apply 20% safety discount so seed budgets never run dry
        return Math.max(1.25, Math.min(5.0, emaYieldPerBlock * 0.80));
    }

    public void recordSellSuccess() {
        consecutiveSellSuccesses++;
        if (consecutiveSellSuccesses >= 3 && adaptiveSellCooldownMs > 1500L) {
            adaptiveSellCooldownMs = Math.max(1500L, adaptiveSellCooldownMs - 250L);
            consecutiveSellSuccesses = 0;
        }
    }

    public void recordSellCooldownMiss() {
        consecutiveSellSuccesses = 0;
        adaptiveSellCooldownMs = Math.min(6000L, adaptiveSellCooldownMs + 900L);
    }

    public long getAdaptiveSellCooldownMs() {
        return adaptiveSellCooldownMs;
    }

    public double getBrakeTicks(ModConfig cfg, boolean isFlying) {
        if (isFlying) {
            double margin = cfg.presetAutoFarmMotionCalibrated ? cfg.presetAutoFarmFlyStopMargin : 0.85;
            double speed = Math.max(4.0, cfg.presetAutoFarmFlySpeed);
            return Math.max(2.2, Math.min(5.5, (margin / (speed / 20.0)) * 1.15));
        }
        if ("WALK".equals(cfg.presetAutoFarmMoveMode)) {
            return 1.3;
        }
        return 1.8;
    }

    public double getSprintLead(ModConfig cfg, boolean isFlying) {
        if (isFlying) {
            double margin = cfg.presetAutoFarmMotionCalibrated ? cfg.presetAutoFarmFlyStopMargin : 0.85;
            return Math.max(2.0, Math.min(6.5, margin * 3.1));
        }
        return 1.8;
    }

    public long getClickIntervalMs(ModConfig cfg, boolean isPlanting, boolean isFlying, int step) {
        double speed = isFlying
                ? Math.max(6.0, cfg.presetAutoFarmFlySpeed)
                : ("WALK".equals(cfg.presetAutoFarmMoveMode) ? cfg.presetAutoFarmWalkSpeed : cfg.presetAutoFarmSprintSpeed);
        if (isPlanting) {
            // Overlap 5x5 / 3x3 planter clicks cleanly at ~38% step spacing
            double stride = Math.max(1.0, step * 0.42);
            long ms = (long) Math.round((stride / speed) * 1000.0);
            return Math.max(70L, Math.min(260L, ms));
        }
        if (step <= 1) {
            return 0L;
        }
        double stride = Math.max(1.0, step * 0.45);
        long ms = (long) Math.round((stride / speed) * 1000.0);
        return Math.max(65L, Math.min(240L, ms));
    }
}
