package com.tinymacgz.blackjack;

import java.util.Locale;

/**
 * Pure statistical math and formatting helpers for Blackjack statistics (no Minecraft dependencies).
 * Designed to be unit-tested standalone without launching the game.
 */
public final class BlackjackStatsLogic {
    private BlackjackStatsLogic() {
    }

    /**
     * Computes win rate percentage excluding pushes (decided rounds = wins + losses + surrenders).
     */
    public static double computeWinRatePct(int wins, int losses, int surrenders) {
        int decided = Math.max(0, wins) + Math.max(0, losses) + Math.max(0, surrenders);
        if (decided <= 0) {
            return 0.0;
        }
        return (Math.max(0, wins) * 100.0) / decided;
    }

    public static String formatWinRate(int wins, int losses, int surrenders) {
        int decided = Math.max(0, wins) + Math.max(0, losses) + Math.max(0, surrenders);
        if (decided <= 0) {
            return "-";
        }
        return String.format(Locale.US, "%.1f%%", computeWinRatePct(wins, losses, surrenders));
    }

    public static double computeProfitPerRound(double totalProfit, int totalRounds) {
        if (totalRounds <= 0 || Double.isNaN(totalProfit)) {
            return 0.0;
        }
        return totalProfit / totalRounds;
    }

    public static double computeRoiPct(double totalProfit, double totalWagered) {
        if (totalWagered <= 0.0 || Double.isNaN(totalProfit) || Double.isNaN(totalWagered)) {
            return 0.0;
        }
        return (totalProfit * 100.0) / totalWagered;
    }

    public static String formatRoi(double totalProfit, double totalWagered) {
        if (totalWagered <= 0.0) {
            return "-";
        }
        return String.format(Locale.US, "%+.2f%%", computeRoiPct(totalProfit, totalWagered));
    }

    public static String formatCompactMoney(double amount) {
        if (Double.isNaN(amount) || Double.isInfinite(amount)) {
            return "$0";
        }
        double abs = Math.abs(amount);
        String sign = amount < 0.0 ? "-" : "";
        if (abs >= 1_000_000_000.0) {
            return String.format(Locale.US, "%s$%.2fB", sign, abs / 1_000_000_000.0);
        }
        if (abs >= 1_000_000.0) {
            return String.format(Locale.US, "%s$%.2fM", sign, abs / 1_000_000.0);
        }
        if (abs >= 10_000.0) {
            return String.format(Locale.US, "%s$%.1fk", sign, abs / 1_000.0);
        }
        return String.format(Locale.US, "%s$%,.0f", sign, abs);
    }

    public static String formatSignedCompactMoney(double amount) {
        if (Double.isNaN(amount) || Double.isInfinite(amount) || Math.abs(amount) < 0.5) {
            return "$0";
        }
        String prefix = amount > 0.0 ? "+" : "-";
        return prefix + formatCompactMoney(Math.abs(amount));
    }

    /**
     * CHANGED: Pure check deciding whether a Blackjack session stop reason qualifies for Auto-Looping.
     * ONLY positive win targets (Stop Win or profitable Trailing Stop) may loop — NEVER Stop Loss, Min Balance, or Errors!
     */
    public static boolean isLoopableWinStop(boolean autoLoopEnabled, String stopReason, double sessionProfit) {
        if (!autoLoopEnabled || stopReason == null || sessionProfit <= 0.0) {
            return false;
        }
        return stopReason.contains("Target Profit") || stopReason.contains("Trailing Stop");
    }
}
