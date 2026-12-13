package com.tinymacgz.blackjack;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.tinymacgz.config.ModConfig;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Profil Self-Learning per-Server & per-Rentang Taruhan (TinyMacGz v1.8.1):
 * - Memisahkan memori AI otomatis berdasarkan (serverKey, betTier):
 *     * low  : $100 - $499
 *     * mid  : $500 - $4.999
 *     * high : $5.000+
 *   Disimpan terpisah di config/tinymacgz/bj_profiles/<server>__<tier>.json agar pola RNG antar-tier
 *   (maupun antar-server) tidak pernah saling bercampur.
 * - Belajar dari DUA sumber di latar belakang:
 *   1) Auto-impor ronde bersih yang sesuai (server + tier) dari blackjack.log saat profil dibuat.
 *   2) Setiap ronde live (Auto & Manual) langsung memperbarui profil tier taruhan aktif.
 * - Kalibrasi Anti-Overfit (K_GLOBAL_BUST=45, N0_UPCARD=120, N0_PLAYER_DRAW=250) agar fluktuasi kecil
 *   per kartu tidak memicu langkah aneh, namun tetap responsif terhadap bias nyata pada tier tersebut.
 */
public class BlackjackProfile {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final String TIER_LOW = "low";
    public static final String TIER_MID = "mid";
    public static final String TIER_HIGH = "high";

    private static final double K_GLOBAL_BUST = 45.0;
    private static final double N0_UPCARD = 120.0;
    private static final double N0_PLAYER_DRAW = 250.0;
    private static final double DECAY_TRIGGER_PLAYOUTS = 500.0;
    private static final double DECAY_FACTOR = 0.96;

    private static final Pattern LOG_RESULT_PATTERN = Pattern.compile(
            "R#(\\d+) RESULT=(\\w+) \\(([+-]\\$[0-9,]+)\\) \\| P=\\[([^\\]]+)\\]\\((\\d+)\\) D=\\[([^\\]]+)\\]\\((\\d+)\\) \\| Bet=\\$(\\d+)"
    );
    private static final Pattern LOG_MOVE_PATTERN = Pattern.compile("R#(\\d+) MOVE=(\\w+).*?\\| Bet=\\$(\\d+)");
    private static final Pattern LOG_SERVER_TAG_PATTERN = Pattern.compile("server=([a-zA-Z0-9._-]+)");

    public String serverKey = "default";
    public String betTier = TIER_LOW;
    public int totalRounds = 0;
    public int duplicateCardRounds = 0;
    public int soft17StandCount = 0;
    public int soft17HitCount = 0;
    public int dealerNoPeekCount = 0;
    public int dealerInstantBjCount = 0;
    public int dealerPlayoutCount = 0;
    public int importedLogRounds = 0;

    // dealerOutcomes[dealerUpIndex 1..10][bucket 0..6]: 0=17, 1=18, 2=19, 3=20, 4=21(non-BJ), 5=BJ, 6=BUST
    public double[][] dealerOutcomes = new double[11][7];
    // playerHitCounts[rankIndex 1..10]: jumlah kartu yang ditarik pemain (kartu ke-3 dst)
    public double[] playerHitCounts = new double[11];

    public BlackjackProfile() {
        ensureArrays();
    }

    public BlackjackProfile(String serverKey, String betTier) {
        this.serverKey = sanitizeServerKey(serverKey);
        this.betTier = normalizeBetTier(betTier);
        ensureArrays();
    }

    public void ensureArrays() {
        if (serverKey == null || serverKey.isBlank()) {
            serverKey = "default";
        }
        betTier = normalizeBetTier(betTier);
        if (dealerOutcomes == null || dealerOutcomes.length != 11) {
            dealerOutcomes = new double[11][7];
        } else {
            for (int i = 0; i < 11; i++) {
                if (dealerOutcomes[i] == null || dealerOutcomes[i].length != 7) {
                    dealerOutcomes[i] = new double[7];
                }
            }
        }
        if (playerHitCounts == null || playerHitCounts.length != 11) {
            playerHitCounts = new double[11];
        }
    }

    public static String resolveBetTier(long baseBet) {
        if (baseBet < 500L) {
            return TIER_LOW;
        }
        if (baseBet < 5_000L) {
            return TIER_MID;
        }
        return TIER_HIGH;
    }

    public static String normalizeBetTier(String tier) {
        if (TIER_MID.equalsIgnoreCase(tier)) {
            return TIER_MID;
        }
        if (TIER_HIGH.equalsIgnoreCase(tier)) {
            return TIER_HIGH;
        }
        return TIER_LOW;
    }

    public static String formatTierShort(String tier) {
        return switch (normalizeBetTier(tier)) {
            case TIER_MID -> "Mid";
            case TIER_HIGH -> "High";
            default -> "Low";
        };
    }

    public static String formatTierRange(String tier) {
        return switch (normalizeBetTier(tier)) {
            case TIER_MID -> "$500-$4.9k";
            case TIER_HIGH -> "$5k+";
            default -> "$100-$499";
        };
    }

    public String getCacheKey() {
        return serverKey + "__" + betTier;
    }

    public static String sanitizeServerKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return "singleplayer";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        if (lower.endsWith(":25565")) {
            lower = lower.substring(0, lower.length() - 6);
        }
        String clean = lower.replaceAll("[^a-z0-9._-]", "_");
        while (clean.contains("__")) {
            clean = clean.replace("__", "_");
        }
        if (clean.isEmpty()) {
            return "server";
        }
        return clean.length() > 48 ? clean.substring(0, 48) : clean;
    }

    public static Path getProfilesDir() {
        return ModConfig.getConfigDir().resolve("bj_profiles");
    }

    public static Path getProfileFile(String serverKey, String betTier) {
        return getProfilesDir().resolve(sanitizeServerKey(serverKey) + "__" + normalizeBetTier(betTier) + ".json");
    }

    public static BlackjackProfile loadOrCreate(String rawServerKey, String rawTier) {
        String key = sanitizeServerKey(rawServerKey);
        String tier = normalizeBetTier(rawTier);
        Path file = getProfileFile(key, tier);
        try {
            Files.createDirectories(getProfilesDir());
            if (Files.exists(file)) {
                String json = Files.readString(file);
                BlackjackProfile loaded = GSON.fromJson(json, BlackjackProfile.class);
                if (loaded != null) {
                    loaded.serverKey = key;
                    loaded.betTier = tier;
                    loaded.ensureArrays();
                    return loaded;
                }
            }
        } catch (Exception ignored) {
        }

        // Profil tier baru -> bangun & otomatis impor ronde bersih yang cocok (server + tier) dari blackjack.log
        BlackjackProfile fresh = new BlackjackProfile(key, tier);
        ModConfig cfg = ModConfig.get();
        boolean claimLegacy = (cfg.bjLegacyLogClaimedBy == null || cfg.bjLegacyLogClaimedBy.isBlank())
                || key.equals(cfg.bjLegacyLogClaimedBy);
        int imported = fresh.importFromLogFile(ModConfig.getConfigDir().resolve("blackjack.log"), claimLegacy);
        if (imported > 0 && (cfg.bjLegacyLogClaimedBy == null || cfg.bjLegacyLogClaimedBy.isBlank())) {
            cfg.bjLegacyLogClaimedBy = key;
            ModConfig.save();
        }
        fresh.save();
        return fresh;
    }

    public void save() {
        ensureArrays();
        try {
            Files.createDirectories(getProfilesDir());
            Files.writeString(getProfileFile(serverKey, betTier), GSON.toJson(this));
        } catch (Exception ignored) {
        }
    }

    public void resetAllData() {
        this.totalRounds = 0;
        this.duplicateCardRounds = 0;
        this.soft17StandCount = 0;
        this.soft17HitCount = 0;
        this.dealerNoPeekCount = 0;
        this.dealerInstantBjCount = 0;
        this.dealerPlayoutCount = 0;
        this.importedLogRounds = 0;
        this.dealerOutcomes = new double[11][7];
        this.playerHitCounts = new double[11];
        save();
    }

    /**
     * Mempelajari satu ronde selesai (dipanggil dari permainan live maupun impor blackjack.log).
     */
    public void recordRound(
            List<BlackjackStrategy.Card> playerCards,
            List<BlackjackStrategy.Card> dealerCards,
            boolean surrendered,
            boolean playerTookAction
    ) {
        ensureArrays();
        if (playerCards == null || dealerCards == null || playerCards.size() < 2 || dealerCards.size() < 2) {
            return;
        }

        totalRounds++;

        // 1. Deteksi kartu kembar identik (rank + suit persis sama) -> bukti ∞-Deck / Multi-Deck
        Set<String> seenKeys = new HashSet<>();
        boolean hasExactDuplicate = false;
        for (BlackjackStrategy.Card c : playerCards) {
            if (!c.suit().isEmpty() && !seenKeys.add(c.key())) {
                hasExactDuplicate = true;
            }
        }
        for (BlackjackStrategy.Card c : dealerCards) {
            if (!c.suit().isEmpty() && !seenKeys.add(c.key())) {
                hasExactDuplicate = true;
            }
        }
        if (hasExactDuplicate) {
            duplicateCardRounds++;
        }

        BlackjackStrategy.HandInfo pHand = BlackjackStrategy.evaluateHand(playerCards);
        BlackjackStrategy.HandInfo dHand = BlackjackStrategy.evaluateHand(dealerCards);

        // 2. Deteksi aturan Dealer Peek vs No-Peek
        if (dHand.naturalBlackjack()) {
            if (playerTookAction) {
                dealerNoPeekCount++;
            } else {
                dealerInstantBjCount++;
            }
        }

        // 3. Rekam kartu hit pemain (kartu ke-3 dst)
        for (int i = 2; i < playerCards.size(); i++) {
            int idx = playerCards.get(i).deckIndex();
            if (idx >= 1 && idx <= 10) {
                playerHitCounts[idx] += 1.0;
            }
        }

        // 4. Analisis giliran dealer (hanya saat dealer benar-benar menyelesaikan tarikan kartunya)
        if (!surrendered && !pHand.bust() && !pHand.naturalBlackjack() && !dHand.naturalBlackjack()) {
            List<BlackjackStrategy.Card> dFirstTwo = dealerCards.subList(0, 2);
            BlackjackStrategy.HandInfo d2 = BlackjackStrategy.evaluateHand(dFirstTwo);
            if (d2.soft() && d2.total() == 17) {
                if (dealerCards.size() >= 3) {
                    soft17HitCount++;
                } else {
                    soft17StandCount++;
                }
            }

            int du = dealerCards.get(0).deckIndex();
            if (du >= 1 && du <= 10) {
                int bucket = -1;
                if (dHand.bust()) {
                    bucket = 6;
                } else if (dHand.total() >= 17 && dHand.total() <= 21) {
                    bucket = dHand.total() - 17;
                }
                if (bucket >= 0) {
                    dealerOutcomes[du][bucket] += 1.0;
                    dealerPlayoutCount++;
                    applySlidingWindowDecayIfNeeded();
                }
            }
        }
    }

    /**
     * Mengimpor data historis bersih dari blackjack.log HANYA untuk ronde yang cocok dengan
     * (serverKey, betTier) ini. Menggunakan nominal baseBet dari baris MOVE (agar Double Down tidak
     * salah masuk ke tier lebih tinggi) dengan fallback ke Bet pada baris RESULT.
     */
    public int importFromLogFile(Path logFile, boolean includeUntaggedLegacy) {
        ensureArrays();
        if (logFile == null || !Files.exists(logFile)) {
            return 0;
        }
        int imported = 0;
        try {
            List<String> lines = Files.readAllLines(logFile);
            String currentSessionServer = null;
            Map<Integer, Long> moveBaseBetByRound = new HashMap<>();
            String prevSig = "";

            for (String rawLine : lines) {
                if (rawLine == null || rawLine.isBlank()) {
                    continue;
                }
                if (rawLine.contains("=== BJ SESSION START")) {
                    Matcher sm = LOG_SERVER_TAG_PATTERN.matcher(rawLine);
                    currentSessionServer = sm.find() ? sanitizeServerKey(sm.group(1)) : null;
                    moveBaseBetByRound.clear();
                    prevSig = "";
                    continue;
                }

                boolean sessionMatches = (currentSessionServer == null)
                        ? includeUntaggedLegacy
                        : currentSessionServer.equals(this.serverKey);
                if (!sessionMatches) {
                    continue;
                }

                if (rawLine.contains("MOVE=")) {
                    Matcher mm = LOG_MOVE_PATTERN.matcher(rawLine);
                    if (mm.find()) {
                        try {
                            int rno = Integer.parseInt(mm.group(1));
                            long mBet = Long.parseLong(mm.group(3));
                            moveBaseBetByRound.put(rno, mBet);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    continue;
                }

                if (rawLine.contains("RESULT=")) {
                    Matcher rm = LOG_RESULT_PATTERN.matcher(rawLine);
                    if (!rm.find()) {
                        continue;
                    }
                    int rno;
                    long resBet;
                    try {
                        rno = Integer.parseInt(rm.group(1));
                        resBet = Long.parseLong(rm.group(8));
                    } catch (NumberFormatException e) {
                        continue;
                    }
                    String outcomeStr = rm.group(2);
                    String pCardsStr = rm.group(4);
                    String dCardsStr = rm.group(6);

                    String sig = pCardsStr + "|" + dCardsStr + "|" + resBet;
                    if (sig.equals(prevSig)) {
                        continue; // Lewati duplikat pencatatan saat exit
                    }
                    prevSig = sig;

                    List<BlackjackStrategy.Card> pCards = parseCardsFromLog(pCardsStr);
                    List<BlackjackStrategy.Card> dCards = parseCardsFromLog(dCardsStr);
                    if (pCards.size() < 2 || dCards.size() < 2) {
                        continue; // Lewati baris transisi belum lengkap
                    }

                    boolean tookAction = moveBaseBetByRound.containsKey(rno);
                    long baseBet = tookAction ? moveBaseBetByRound.get(rno) : resBet;
                    if (!this.betTier.equals(resolveBetTier(baseBet))) {
                        continue; // Filter ketat per rentang taruhan!
                    }

                    boolean surrendered = "SURRENDER".equalsIgnoreCase(outcomeStr);
                    recordRound(pCards, dCards, surrendered, tookAction);
                    imported++;
                }
            }
            this.importedLogRounds += imported;
        } catch (Exception ignored) {
        }
        return imported;
    }

    private static List<BlackjackStrategy.Card> parseCardsFromLog(String csv) {
        List<BlackjackStrategy.Card> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) {
            return out;
        }
        String[] parts = csv.split(",");
        for (String raw : parts) {
            String token = raw.trim();
            if (token.isEmpty()) continue;
            String suit = "";
            String rank = token;
            char last = token.charAt(token.length() - 1);
            if (last == '♥' || last == '♦' || last == '♣' || last == '♠' || last == '?') {
                suit = (last == '?') ? "" : String.valueOf(last);
                rank = token.substring(0, token.length() - 1).trim();
            }
            int val = switch (rank.toUpperCase(Locale.ROOT)) {
                case "A" -> 11;
                case "K", "Q", "J", "10" -> 10;
                default -> {
                    try {
                        int n = Integer.parseInt(rank);
                        yield (n >= 2 && n <= 9) ? n : 0;
                    } catch (NumberFormatException e) {
                        yield 0;
                    }
                }
            };
            if (val > 0) {
                String cleanRank = rank.toUpperCase(Locale.ROOT);
                String key = cleanRank + (suit.isEmpty() ? "?" : suit);
                out.add(new BlackjackStrategy.Card(cleanRank, suit, val, key));
            }
        }
        return out;
    }

    private void applySlidingWindowDecayIfNeeded() {
        double effectivePlayouts = getEffectivePlayoutWeight();
        if (effectivePlayouts > DECAY_TRIGGER_PLAYOUTS) {
            for (int u = 1; u <= 10; u++) {
                for (int b = 0; b < 7; b++) {
                    dealerOutcomes[u][b] *= DECAY_FACTOR;
                }
            }
            for (int v = 1; v <= 10; v++) {
                playerHitCounts[v] *= DECAY_FACTOR;
            }
        }
    }

    public double getEffectivePlayoutWeight() {
        ensureArrays();
        double sum = 0.0;
        for (int u = 1; u <= 10; u++) {
            for (int b = 0; b < 7; b++) {
                sum += dealerOutcomes[u][b];
            }
        }
        return sum;
    }

    // ==================== AUTO-INFERRED SERVER RULES ====================
    public boolean inferredInfiniteDeck() {
        if (duplicateCardRounds > 0) {
            return true;
        }
        if (totalRounds >= 25) {
            return false;
        }
        return true;
    }

    public boolean inferredH17() {
        return soft17HitCount > 0;
    }

    public boolean inferredDealerPeeks() {
        if (dealerNoPeekCount > 0 && dealerInstantBjCount == 0) {
            return false;
        }
        return true;
    }

    public boolean hasEnoughDataForAdaptation() {
        return getEffectivePlayoutWeight() >= 15.0;
    }

    // ==================== ANTI-OVERFIT HIERARCHICAL EMPIRICAL BAYES ====================
    public double computeGlobalBustMultiplier(boolean isH17, boolean dealerPeeks) {
        ensureArrays();
        double obsTotalBust = 0.0;
        double fairExpBust = 0.0;

        for (int u = 1; u <= 10; u++) {
            double nu = sumRow(dealerOutcomes[u]);
            if (nu <= 0.0) {
                continue;
            }
            double[] fairU = BlackjackStrategy.computeInfiniteDealerProbs(u, isH17, dealerPeeks);
            obsTotalBust += dealerOutcomes[u][6];
            fairExpBust += nu * fairU[6];
        }

        if (fairExpBust <= 1e-6) {
            return 1.0;
        }
        double mult = (K_GLOBAL_BUST + obsTotalBust) / (K_GLOBAL_BUST + fairExpBust);
        return Math.max(0.60, Math.min(1.30, mult));
    }

    public double[] computeAdaptiveDealerProbs(int dealerUp, double[] fairProbs, boolean isH17, boolean dealerPeeks) {
        ensureArrays();
        if (fairProbs == null || fairProbs.length != 7 || dealerUp < 1 || dealerUp > 10) {
            return fairProbs;
        }

        double mBust = computeGlobalBustMultiplier(isH17, dealerPeeks);
        double[] shiftedPrior = new double[7];
        System.arraycopy(fairProbs, 0, shiftedPrior, 0, 7);

        double oldBust = shiftedPrior[6];
        double oldNonBust = 1.0 - oldBust;
        if (oldBust > 1e-6 && oldNonBust > 1e-6) {
            double newBust = Math.max(0.03, Math.min(0.70, oldBust * mBust));
            double scale = (1.0 - newBust) / oldNonBust;
            for (int i = 0; i < 6; i++) {
                shiftedPrior[i] *= scale;
            }
            shiftedPrior[6] = newBust;
        }

        double[] obsU = dealerOutcomes[dealerUp];
        double nu = sumRow(obsU);
        double denom = N0_UPCARD + nu;
        double[] blended = new double[7];
        double normSum = 0.0;
        for (int i = 0; i < 7; i++) {
            blended[i] = (N0_UPCARD * shiftedPrior[i] + obsU[i]) / denom;
            normSum += blended[i];
        }
        if (normSum > 1e-9) {
            for (int i = 0; i < 7; i++) {
                blended[i] /= normSum;
            }
        }
        return blended;
    }

    public double[] computeAdaptivePlayerDrawProbs() {
        ensureArrays();
        double nObs = 0.0;
        for (int v = 1; v <= 10; v++) {
            nObs += playerHitCounts[v];
        }
        double denom = N0_PLAYER_DRAW + nObs;
        double[] probs = new double[11];
        for (int v = 1; v <= 10; v++) {
            double fairP = (v == 10) ? (4.0 / 13.0) : (1.0 / 13.0);
            probs[v] = (N0_PLAYER_DRAW * fairP + playerHitCounts[v]) / denom;
        }
        return probs;
    }

    // ==================== DIAGNOSTICS FOR OVERLAY & CONFIG ====================
    public double getObservedBustDelta(boolean isH17, boolean dealerPeeks) {
        ensureArrays();
        double obsBust = 0.0;
        double fairBust = 0.0;
        double total = 0.0;
        for (int u = 1; u <= 10; u++) {
            double nu = sumRow(dealerOutcomes[u]);
            if (nu <= 0.0) continue;
            double[] fp = BlackjackStrategy.computeInfiniteDealerProbs(u, isH17, dealerPeeks);
            obsBust += dealerOutcomes[u][6];
            fairBust += nu * fp[6];
            total += nu;
        }
        if (total < 1.0) {
            return 0.0;
        }
        return (obsBust - fairBust) / total;
    }

    public String getStatusBadgeText(boolean adaptiveEnabled, boolean isH17, boolean dealerPeeks) {
        String tag = "[" + formatTierShort(betTier) + "]";
        if (!adaptiveEnabled) {
            return "AI" + tag + ": OFF (Teori)";
        }
        double playouts = getEffectivePlayoutWeight();
        if (playouts < 20.0) {
            return "AI" + tag + ": " + totalRounds + "R • Belajar";
        }
        double delta = getObservedBustDelta(isH17, dealerPeeks);
        if (delta <= -0.05) {
            return String.format(Locale.US, "AI%s: %dR • Bias %.0f%%", tag, totalRounds, delta * 100.0);
        }
        if (delta >= 0.05) {
            return String.format(Locale.US, "AI%s: %dR • Ramah %+.0f%%", tag, totalRounds, delta * 100.0);
        }
        return "AI" + tag + ": " + totalRounds + "R • Fair";
    }

    public int getStatusBadgeColor(boolean adaptiveEnabled, boolean isH17, boolean dealerPeeks) {
        if (!adaptiveEnabled) {
            return 0xFF99AABB;
        }
        double playouts = getEffectivePlayoutWeight();
        if (playouts < 20.0) {
            return 0xFF66DDFF;
        }
        double delta = getObservedBustDelta(isH17, dealerPeeks);
        if (delta <= -0.05) {
            return 0xFFFF9944;
        }
        if (delta >= 0.05) {
            return 0xFF55FF88;
        }
        return 0xFF88EEAA;
    }

    private static double sumRow(double[] row) {
        double s = 0.0;
        for (double v : row) {
            s += v;
        }
        return s;
    }
}
