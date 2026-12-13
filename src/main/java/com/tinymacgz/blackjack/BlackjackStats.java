package com.tinymacgz.blackjack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.tinymacgz.config.ModConfig;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Persistent lifetime, per-tier (Low / Mid / High), and live session statistics for BJ Mode.
 * Stored in config/tinymacgz/blackjack_stats.json; saved only on completed rounds or explicit resets.
 */
public class BlackjackStats {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path STATS_FILE = ModConfig.getConfigDir().resolve("blackjack_stats.json");

    public static class TierBucket {
        public int rounds = 0;
        public int wins = 0;
        public int losses = 0;
        public int pushes = 0;
        public int blackjacks = 0;
        public int surrenders = 0;
        public int doubleDowns = 0;
        public double totalProfit = 0.0;
        public double totalWagered = 0.0;
        public double peakProfit = 0.0;
        public int currentWinStreak = 0;
        public int currentLossStreak = 0;
        public int bestWinStreak = 0;
        public int worstLossStreak = 0;

        public void record(
                boolean won,
                boolean lost,
                boolean push,
                boolean blackjack,
                boolean surrender,
                boolean doubled,
                long effectiveBet,
                double deltaProfit
        ) {
            rounds++;
            if (won) {
                wins++;
                currentWinStreak++;
                currentLossStreak = 0;
                if (currentWinStreak > bestWinStreak) {
                    bestWinStreak = currentWinStreak;
                }
            } else if (lost) {
                losses++;
                currentLossStreak++;
                currentWinStreak = 0;
                if (currentLossStreak > worstLossStreak) {
                    worstLossStreak = currentLossStreak;
                }
            } else if (surrender) {
                surrenders++;
                currentLossStreak++;
                currentWinStreak = 0;
                if (currentLossStreak > worstLossStreak) {
                    worstLossStreak = currentLossStreak;
                }
            } else if (push) {
                pushes++;
            }
            if (blackjack) {
                blackjacks++;
            }
            if (doubled) {
                doubleDowns++;
            }
            if (effectiveBet > 0L) {
                totalWagered += effectiveBet;
            }
            if (!Double.isNaN(deltaProfit) && !Double.isInfinite(deltaProfit)) {
                totalProfit += deltaProfit;
                if (totalProfit > peakProfit) {
                    peakProfit = totalProfit;
                }
            }
        }

        public void reset() {
            rounds = 0;
            wins = 0;
            losses = 0;
            pushes = 0;
            blackjacks = 0;
            surrenders = 0;
            doubleDowns = 0;
            totalProfit = 0.0;
            totalWagered = 0.0;
            peakProfit = 0.0;
            currentWinStreak = 0;
            currentLossStreak = 0;
            bestWinStreak = 0;
            worstLossStreak = 0;
        }

        public void sanitizeBucket() {
            if (rounds < 0) rounds = 0;
            if (wins < 0) wins = 0;
            if (losses < 0) losses = 0;
            if (pushes < 0) pushes = 0;
            if (blackjacks < 0) blackjacks = 0;
            if (surrenders < 0) surrenders = 0;
            if (doubleDowns < 0) doubleDowns = 0;
            if (Double.isNaN(totalProfit) || Double.isInfinite(totalProfit)) totalProfit = 0.0;
            if (totalWagered < 0.0 || Double.isNaN(totalWagered) || Double.isInfinite(totalWagered)) totalWagered = 0.0;
            if (Double.isNaN(peakProfit) || Double.isInfinite(peakProfit)) peakProfit = 0.0;
            if (currentWinStreak < 0) currentWinStreak = 0;
            if (currentLossStreak < 0) currentLossStreak = 0;
            if (bestWinStreak < 0) bestWinStreak = 0;
            if (worstLossStreak < 0) worstLossStreak = 0;
        }
    }

    public TierBucket lifetimeAll = new TierBucket();
    public TierBucket lifetimeLow = new TierBucket();
    public TierBucket lifetimeMid = new TierBucket();
    public TierBucket lifetimeHigh = new TierBucket();

    public transient TierBucket session = new TierBucket();

    public static BlackjackStats load() {
        try {
            if (Files.exists(STATS_FILE)) {
                String json = Files.readString(STATS_FILE);
                BlackjackStats loaded = GSON.fromJson(json, BlackjackStats.class);
                if (loaded != null) {
                    loaded.sanitizeAll();
                    return loaded;
                }
            }
        } catch (Exception ignored) {
        }
        return new BlackjackStats();
    }

    public void save() {
        sanitizeAll();
        try {
            Files.createDirectories(STATS_FILE.getParent());
            Files.writeString(STATS_FILE, GSON.toJson(this));
        } catch (Exception ignored) {
        }
    }

    private void sanitizeAll() {
        if (lifetimeAll == null) lifetimeAll = new TierBucket();
        if (lifetimeLow == null) lifetimeLow = new TierBucket();
        if (lifetimeMid == null) lifetimeMid = new TierBucket();
        if (lifetimeHigh == null) lifetimeHigh = new TierBucket();
        if (session == null) session = new TierBucket();
        lifetimeAll.sanitizeBucket();
        lifetimeLow.sanitizeBucket();
        lifetimeMid.sanitizeBucket();
        lifetimeHigh.sanitizeBucket();
        session.sanitizeBucket();
    }

    public TierBucket getTierBucket(String rawTier) {
        String tier = BlackjackProfile.normalizeBetTier(rawTier);
        return switch (tier) {
            case BlackjackProfile.TIER_HIGH -> lifetimeHigh;
            case BlackjackProfile.TIER_MID -> lifetimeMid;
            default -> lifetimeLow;
        };
    }

    public void recordRound(
            String tier,
            boolean won,
            boolean lost,
            boolean push,
            boolean blackjack,
            boolean surrender,
            boolean doubled,
            long effectiveBet,
            double deltaProfit
    ) {
        sanitizeAll();
        session.record(won, lost, push, blackjack, surrender, doubled, effectiveBet, deltaProfit);
        lifetimeAll.record(won, lost, push, blackjack, surrender, doubled, effectiveBet, deltaProfit);
        getTierBucket(tier).record(won, lost, push, blackjack, surrender, doubled, effectiveBet, deltaProfit);
    }

    public void resetSession() {
        if (session == null) {
            session = new TierBucket();
        } else {
            session.reset();
        }
    }

    public void resetLifetime() {
        sanitizeAll();
        lifetimeAll.reset();
        lifetimeLow.reset();
        lifetimeMid.reset();
        lifetimeHigh.reset();
        save();
    }
}
