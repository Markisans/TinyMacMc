package com.tinymacgz.blackjack;

import java.util.List;
import java.util.Locale;

/**
 * Exact Blackjack EV Solver (Infinite-Deck & Single-Deck):
 * - Mode ∞-Deck (Default, sesuai server yang mengacak kartu independen dengan kemungkinan duplikat rank+suit):
 *   Menghitung Expected Value (EV) eksak via Dynamic Programming tanpa bias card-removal palsu.
 * - Mode 1-Deck (Opsional untuk server dek 52 kartu murni tanpa duplikat):
 *   Menghitung EV komposisi kartu tersisa di ronde berjalan.
 * - Mendukung No-Split, No-Insurance, Late/Early Surrender (Peek / No-Peek), S17 / H17,
 *   serta payout 2.0x Win / 2.5x Natural Blackjack.
 */
public final class BlackjackStrategy {

    public enum Action {
        HIT("HIT", 0xFF44FF66),
        STAND("STAND", 0xFFFF5555),
        DOUBLE("DOUBLE", 0xFFFFCC33),
        SURRENDER("SURRENDER", 0xFFFF8833);

        public final String label;
        public final int color;

        Action(String label, int color) {
            this.label = label;
            this.color = color;
        }
    }

    public record Card(String rank, String suit, int value, String key) {
        public int deckIndex() {
            if (value == 11) {
                return 1;
            }
            return Math.max(1, Math.min(10, value));
        }

        public String shortLabel() {
            return rank + suit;
        }
    }

    public record HandInfo(int total, boolean soft, int cardCount, boolean naturalBlackjack, boolean bust) {
        public String describe() {
            if (naturalBlackjack) {
                return "BJ 21";
            }
            if (bust) {
                return "BUST " + total;
            }
            return (soft ? "Soft " : "Hard ") + total;
        }
    }

    public record Decision(
            Action action,
            String reason,
            double evStand,
            double evHit,
            double evDouble,
            double evSurrender,
            double bestEv
    ) {
    }

    private static final double UNAVAILABLE_EV = -999.0;
    private static final double[] INF_DRAW_PROB = {
            0.0,
            1.0 / 13.0, 1.0 / 13.0, 1.0 / 13.0, 1.0 / 13.0, 1.0 / 13.0,
            1.0 / 13.0, 1.0 / 13.0, 1.0 / 13.0, 1.0 / 13.0, 4.0 / 13.0
    };

    private BlackjackStrategy() {
    }

    public static HandInfo evaluateHand(List<Card> cards) {
        int total = 0;
        int aces = 0;
        for (Card c : cards) {
            total += c.value();
            if (c.value() == 11) {
                aces++;
            }
        }
        while (total > 21 && aces > 0) {
            total -= 10;
            aces--;
        }
        boolean soft = aces > 0;
        boolean naturalBj = (cards.size() == 2 && total == 21);
        boolean bust = (total > 21);
        return new HandInfo(total, soft, cards.size(), naturalBj, bust);
    }

    /**
     * Entry point utama: pilih solver eksak ∞-Deck atau 1-Deck sesuai model dek server.
     */
    public static Decision solve(
            List<Card> playerCards,
            int dealerUpValue,
            boolean canDouble,
            boolean canSurrender,
            boolean isH17,
            boolean dealerPeeks,
            boolean infiniteDeck
    ) {
        return solveAdaptive(playerCards, dealerUpValue, canDouble, canSurrender, isH17, dealerPeeks, infiniteDeck, null, false);
    }

    /**
     * Entry point utama v1.8.0: memadukan teori EV eksak (∞-Deck / 1-Deck) dengan profil belajar Bayesian per-server.
     */
    public static Decision solveAdaptive(
            List<Card> playerCards,
            int dealerUpValue,
            boolean canDouble,
            boolean canSurrender,
            boolean isH17,
            boolean dealerPeeks,
            boolean infiniteDeck,
            BlackjackProfile profile,
            boolean adaptiveEnabled
    ) {
        boolean useAdaptive = adaptiveEnabled && profile != null && profile.hasEnoughDataForAdaptation();
        if (infiniteDeck) {
            if (useAdaptive) {
                return solveAdaptiveInfiniteDeck(playerCards, dealerUpValue, canDouble, canSurrender, isH17, dealerPeeks, profile);
            }
            return solveExactInfiniteDeck(playerCards, dealerUpValue, canDouble, canSurrender, isH17, dealerPeeks);
        }
        if (useAdaptive) {
            return solveAdaptiveSingleDeck(playerCards, dealerUpValue, canDouble, canSurrender, isH17, dealerPeeks, profile);
        }
        return solveExactSingleDeck(playerCards, dealerUpValue, canDouble, canSurrender, isH17, dealerPeeks);
    }

    /**
     * Adaptive Infinite-Deck EV Solver: menggunakan distribusi hasil dealer (Hierarchical Empirical Bayes)
     * & distribusi kartu hit pemain yang dipelajari dari riwayat log + permainan live di server aktif.
     */
    public static Decision solveAdaptiveInfiniteDeck(
            List<Card> playerCards,
            int dealerUpValue,
            boolean canDouble,
            boolean canSurrender,
            boolean isH17,
            boolean dealerPeeks,
            BlackjackProfile profile
    ) {
        HandInfo hand = evaluateHand(playerCards);
        int pt = hand.total();
        boolean ps = hand.soft();
        int du = (dealerUpValue == 11) ? 1 : Math.max(1, Math.min(10, dealerUpValue));

        double[] fairProbs = computeInfiniteDealerProbs(du, isH17, dealerPeeks);
        double[] dProbs = profile.computeAdaptiveDealerProbs(du, fairProbs, isH17, dealerPeeks);
        double[] drawProbs = profile.computeAdaptivePlayerDrawProbs();

        double evStand = computeStandEv(pt, hand.naturalBlackjack(), dProbs);
        if (pt >= 21) {
            return new Decision(
                    Action.STAND,
                    hand.describe() + " (EV " + formatEvPct(evStand) + ")",
                    evStand, UNAVAILABLE_EV, UNAVAILABLE_EV, UNAVAILABLE_EV, evStand
            );
        }
        // Guardrail anti-overfit: jangan pernah HIT atau DOUBLE pada Hard 17+
        if (!ps && pt >= 17) {
            double evSurr17 = (canSurrender && playerCards.size() == 2 && pt == 17 && evStand < -0.52)
                    ? -0.50 : UNAVAILABLE_EV;
            return buildBestDecision(hand, dealerUpValue, evStand, UNAVAILABLE_EV, UNAVAILABLE_EV, evSurr17);
        }

        double[][] memo = new double[22][2];
        boolean[][] computed = new boolean[22][2];

        double evHit = 0.0;
        double dblAcc = 0.0;
        for (int v = 1; v <= 10; v++) {
            double pv = drawProbs[v];
            int nt;
            boolean ns;
            if (v == 1) {
                if (pt + 11 <= 21) {
                    nt = pt + 11;
                    ns = true;
                } else {
                    nt = pt + 1;
                    ns = ps;
                }
            } else {
                nt = pt + v;
                ns = ps;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }

            if (nt > 21) {
                evHit += pv * (-1.0);
                dblAcc += pv * (-2.0);
            } else {
                double stAfterV = computeStandEv(nt, false, dProbs);
                dblAcc += pv * (2.0 * stAfterV);
                evHit += pv * evalWeightedDp(nt, ns, dProbs, drawProbs, memo, computed);
            }
        }

        // Guardrail anti-overfit: jangan pernah DOUBLE pada Hard <= 8
        boolean allowDouble = canDouble && playerCards.size() == 2 && (ps || pt >= 9);
        double evDouble = allowDouble ? dblAcc : UNAVAILABLE_EV;
        double evSurrender = (canSurrender && playerCards.size() == 2) ? -0.50 : UNAVAILABLE_EV;
        return buildBestDecision(hand, dealerUpValue, evStand, evHit, evDouble, evSurrender);
    }

    /**
     * Adaptive Single-Deck EV Solver: menjaga efek card-removal 1 dek + koreksi Bayesian terhadap bias dealer.
     */
    public static Decision solveAdaptiveSingleDeck(
            List<Card> playerCards,
            int dealerUpValue,
            boolean canDouble,
            boolean canSurrender,
            boolean isH17,
            boolean dealerPeeks,
            BlackjackProfile profile
    ) {
        HandInfo hand = evaluateHand(playerCards);
        int pt = hand.total();
        boolean ps = hand.soft();

        int[] counts = new int[11];
        for (int v = 1; v <= 9; v++) {
            counts[v] = 4;
        }
        counts[10] = 16;

        for (Card c : playerCards) {
            int idx = c.deckIndex();
            if (counts[idx] > 0) {
                counts[idx]--;
            }
        }
        int du = (dealerUpValue == 11) ? 1 : Math.max(1, Math.min(10, dealerUpValue));
        if (counts[du] > 0) {
            counts[du]--;
        }

        int remTotal = 0;
        for (int v = 1; v <= 10; v++) {
            remTotal += counts[v];
        }

        double[] baseFairProbs = computeDealerProbs(du, counts, remTotal, isH17, dealerPeeks);
        double[] baseAdaptiveProbs = profile.computeAdaptiveDealerProbs(du, baseFairProbs, isH17, dealerPeeks);
        double evStand = computeStandEv(pt, hand.naturalBlackjack(), baseAdaptiveProbs);

        if (pt >= 21) {
            return new Decision(
                    Action.STAND,
                    hand.describe() + " (EV " + formatEvPct(evStand) + ")",
                    evStand, UNAVAILABLE_EV, UNAVAILABLE_EV, UNAVAILABLE_EV, evStand
            );
        }
        if (!ps && pt >= 17) {
            double evSurr17 = (canSurrender && playerCards.size() == 2 && pt == 17 && evStand < -0.52)
                    ? -0.50 : UNAVAILABLE_EV;
            return buildBestDecision(hand, dealerUpValue, evStand, UNAVAILABLE_EV, UNAVAILABLE_EV, evSurr17);
        }

        double evSurrender = (canSurrender && playerCards.size() == 2) ? -0.50 : UNAVAILABLE_EV;
        double evHit = 0.0;
        double dblAcc = 0.0;
        double invRem = 1.0 / Math.max(1, remTotal);

        for (int v = 1; v <= 10; v++) {
            int c = counts[v];
            if (c <= 0) {
                continue;
            }
            double pv = c * invRem;
            counts[v] = c - 1;

            int nt;
            boolean ns;
            if (v == 1) {
                if (pt + 11 <= 21) {
                    nt = pt + 11;
                    ns = true;
                } else {
                    nt = pt + 1;
                    ns = ps;
                }
            } else {
                nt = pt + v;
                ns = ps;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }

            if (nt > 21) {
                evHit += pv * (-1.0);
                dblAcc += pv * (-2.0);
            } else {
                double[] fairAfterV = computeDealerProbs(du, counts, remTotal - 1, isH17, dealerPeeks);
                double[] adaptAfterV = profile.computeAdaptiveDealerProbs(du, fairAfterV, isH17, dealerPeeks);
                double stAfterV = computeStandEv(nt, false, adaptAfterV);
                dblAcc += pv * (2.0 * stAfterV);

                double[][] memo = new double[22][2];
                boolean[][] computed = new boolean[22][2];
                double bestAfterV = evalContinuationDp(nt, ns, counts, remTotal - 1, adaptAfterV, memo, computed);
                evHit += pv * bestAfterV;
            }
            counts[v] = c;
        }

        boolean allowDouble = canDouble && playerCards.size() == 2 && (ps || pt >= 9);
        double evDouble = allowDouble ? dblAcc : UNAVAILABLE_EV;
        return buildBestDecision(hand, dealerUpValue, evStand, evHit, evDouble, evSurrender);
    }

    private static double evalWeightedDp(
            int total,
            boolean soft,
            double[] dProbs,
            double[] drawProbs,
            double[][] memo,
            boolean[][] computed
    ) {
        if (total > 21) {
            return -1.0;
        }
        int sIdx = soft ? 1 : 0;
        if (computed[total][sIdx]) {
            return memo[total][sIdx];
        }

        double st = computeStandEv(total, false, dProbs);
        if (total == 21 || (!soft && total >= 17)) {
            computed[total][sIdx] = true;
            memo[total][sIdx] = st;
            return st;
        }

        double ht = 0.0;
        for (int v = 1; v <= 10; v++) {
            double pv = drawProbs[v];
            if (pv <= 0.0) {
                continue;
            }
            int nt;
            boolean ns;
            if (v == 1) {
                if (total + 11 <= 21) {
                    nt = total + 11;
                    ns = true;
                } else {
                    nt = total + 1;
                    ns = soft;
                }
            } else {
                nt = total + v;
                ns = soft;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }
            ht += pv * evalWeightedDp(nt, ns, dProbs, drawProbs, memo, computed);
        }

        double best = Math.max(st, ht);
        computed[total][sIdx] = true;
        memo[total][sIdx] = best;
        return best;
    }

    /**
     * Exact Infinite-Deck DP EV Solver (optimal untuk server dengan penarikan kartu acak independen / multi-deck).
     * Kompleksitas konstan (< 0.1 ms di JVM).
     */
    public static Decision solveExactInfiniteDeck(
            List<Card> playerCards,
            int dealerUpValue,
            boolean canDouble,
            boolean canSurrender,
            boolean isH17,
            boolean dealerPeeks
    ) {
        HandInfo hand = evaluateHand(playerCards);
        int pt = hand.total();
        boolean ps = hand.soft();
        int du = (dealerUpValue == 11) ? 1 : Math.max(1, Math.min(10, dealerUpValue));

        double[] dProbs = computeInfiniteDealerProbs(du, isH17, dealerPeeks);
        double evStand = computeStandEv(pt, hand.naturalBlackjack(), dProbs);

        if (pt >= 21) {
            return new Decision(
                    Action.STAND,
                    hand.describe() + " (EV " + formatEvPct(evStand) + ")",
                    evStand, UNAVAILABLE_EV, UNAVAILABLE_EV, UNAVAILABLE_EV, evStand
            );
        }

        double[][] memo = new double[22][2];
        boolean[][] computed = new boolean[22][2];

        double evHit = 0.0;
        double dblAcc = 0.0;
        for (int v = 1; v <= 10; v++) {
            double pv = INF_DRAW_PROB[v];
            int nt;
            boolean ns;
            if (v == 1) {
                if (pt + 11 <= 21) {
                    nt = pt + 11;
                    ns = true;
                } else {
                    nt = pt + 1;
                    ns = ps;
                }
            } else {
                nt = pt + v;
                ns = ps;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }

            if (nt > 21) {
                evHit += pv * (-1.0);
                dblAcc += pv * (-2.0);
            } else {
                double stAfterV = computeStandEv(nt, false, dProbs);
                dblAcc += pv * (2.0 * stAfterV);
                evHit += pv * evalInfiniteDp(nt, ns, dProbs, memo, computed);
            }
        }

        double evDouble = (canDouble && playerCards.size() == 2) ? dblAcc : UNAVAILABLE_EV;
        double evSurrender = (canSurrender && playerCards.size() == 2) ? -0.50 : UNAVAILABLE_EV;

        return buildBestDecision(hand, dealerUpValue, evStand, evHit, evDouble, evSurrender);
    }

    public static double[] computeInfiniteDealerProbs(int dealerUp, boolean isH17, boolean dealerPeeks) {
        double[][][][] memo = new double[22][2][2][];
        boolean[][][] done = new boolean[22][2][2];
        int initTotal = (dealerUp == 1) ? 11 : dealerUp;
        boolean initSoft = (dealerUp == 1);
        return infDealerRec(dealerUp, initTotal, initSoft, true, isH17, dealerPeeks, memo, done);
    }

    private static double[] infDealerRec(
            int dealerUp,
            int total,
            boolean soft,
            boolean isFirstDraw,
            boolean isH17,
            boolean dealerPeeks,
            double[][][][] memo,
            boolean[][][] done
    ) {
        if (total > 21) {
            double[] bust = new double[7];
            bust[6] = 1.0;
            return bust;
        }
        if (total >= 17 && !(isH17 && soft && total == 17)) {
            double[] stand = new double[7];
            stand[total - 17] = 1.0;
            return stand;
        }

        int sIdx = soft ? 1 : 0;
        int fIdx = isFirstDraw ? 1 : 0;
        if (done[total][sIdx][fIdx]) {
            return memo[total][sIdx][fIdx];
        }

        int forbidden = -1;
        double norm = 1.0;
        if (isFirstDraw && dealerPeeks) {
            if (dealerUp == 1) {
                forbidden = 10;
            } else if (dealerUp == 10) {
                forbidden = 1;
            }
            if (forbidden > 0) {
                norm = 1.0 - INF_DRAW_PROB[forbidden];
            }
        }

        double[] out = new double[7];
        for (int v = 1; v <= 10; v++) {
            if (v == forbidden) {
                continue;
            }
            double p = INF_DRAW_PROB[v] / norm;
            int nt;
            boolean ns;
            if (v == 1) {
                if (total + 11 <= 21) {
                    nt = total + 11;
                    ns = true;
                } else {
                    nt = total + 1;
                    ns = soft;
                }
            } else {
                nt = total + v;
                ns = soft;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }

            if (isFirstDraw && nt == 21) {
                // Natural BJ (hanya mungkin jika dealer tidak peek)
                out[5] += p;
            } else {
                double[] sub = infDealerRec(dealerUp, nt, ns, false, isH17, dealerPeeks, memo, done);
                for (int i = 0; i < 7; i++) {
                    out[i] += p * sub[i];
                }
            }
        }

        done[total][sIdx][fIdx] = true;
        memo[total][sIdx][fIdx] = out;
        return out;
    }

    private static double evalInfiniteDp(
            int total,
            boolean soft,
            double[] dProbs,
            double[][] memo,
            boolean[][] computed
    ) {
        if (total > 21) {
            return -1.0;
        }
        int sIdx = soft ? 1 : 0;
        if (computed[total][sIdx]) {
            return memo[total][sIdx];
        }

        double st = computeStandEv(total, false, dProbs);
        if (total == 21) {
            computed[total][sIdx] = true;
            memo[total][sIdx] = st;
            return st;
        }

        double ht = 0.0;
        for (int v = 1; v <= 10; v++) {
            double pv = INF_DRAW_PROB[v];
            int nt;
            boolean ns;
            if (v == 1) {
                if (total + 11 <= 21) {
                    nt = total + 11;
                    ns = true;
                } else {
                    nt = total + 1;
                    ns = soft;
                }
            } else {
                nt = total + v;
                ns = soft;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }
            ht += pv * evalInfiniteDp(nt, ns, dProbs, memo, computed);
        }

        double best = Math.max(st, ht);
        computed[total][sIdx] = true;
        memo[total][sIdx] = best;
        return best;
    }

    /**
     * Exact Single-Deck Composition-Dependent EV Solver (opsional jika server memakai 1 dek 52 kartu murni).
     */
    public static Decision solveExactSingleDeck(
            List<Card> playerCards,
            int dealerUpValue,
            boolean canDouble,
            boolean canSurrender,
            boolean isH17,
            boolean dealerPeeks
    ) {
        HandInfo hand = evaluateHand(playerCards);
        int pt = hand.total();
        boolean ps = hand.soft();

        int[] counts = new int[11];
        for (int v = 1; v <= 9; v++) {
            counts[v] = 4;
        }
        counts[10] = 16;

        for (Card c : playerCards) {
            int idx = c.deckIndex();
            if (counts[idx] > 0) {
                counts[idx]--;
            }
        }
        int du = (dealerUpValue == 11) ? 1 : Math.max(1, Math.min(10, dealerUpValue));
        if (counts[du] > 0) {
            counts[du]--;
        }

        int remTotal = 0;
        for (int v = 1; v <= 10; v++) {
            remTotal += counts[v];
        }

        double[] baseDealerProbs = computeDealerProbs(du, counts, remTotal, isH17, dealerPeeks);
        double evStand = computeStandEv(pt, hand.naturalBlackjack(), baseDealerProbs);

        if (pt >= 21) {
            return new Decision(
                    Action.STAND,
                    hand.describe() + " (EV " + formatEvPct(evStand) + ")",
                    evStand, UNAVAILABLE_EV, UNAVAILABLE_EV, UNAVAILABLE_EV, evStand
            );
        }

        double evSurrender = (canSurrender && playerCards.size() == 2) ? -0.50 : UNAVAILABLE_EV;
        double evHit = 0.0;
        double dblAcc = 0.0;
        double invRem = 1.0 / Math.max(1, remTotal);

        for (int v = 1; v <= 10; v++) {
            int c = counts[v];
            if (c <= 0) {
                continue;
            }
            double pv = c * invRem;
            counts[v] = c - 1;

            int nt;
            boolean ns;
            if (v == 1) {
                if (pt + 11 <= 21) {
                    nt = pt + 11;
                    ns = true;
                } else {
                    nt = pt + 1;
                    ns = ps;
                }
            } else {
                nt = pt + v;
                ns = ps;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }

            if (nt > 21) {
                evHit += pv * (-1.0);
                dblAcc += pv * (-2.0);
            } else {
                double[] dProbsAfterV = computeDealerProbs(du, counts, remTotal - 1, isH17, dealerPeeks);
                double stAfterV = computeStandEv(nt, false, dProbsAfterV);
                dblAcc += pv * (2.0 * stAfterV);

                double[][] memo = new double[22][2];
                boolean[][] computed = new boolean[22][2];
                double bestAfterV = evalContinuationDp(nt, ns, counts, remTotal - 1, dProbsAfterV, memo, computed);
                evHit += pv * bestAfterV;
            }

            counts[v] = c;
        }

        double evDouble = (canDouble && playerCards.size() == 2) ? dblAcc : UNAVAILABLE_EV;
        return buildBestDecision(hand, dealerUpValue, evStand, evHit, evDouble, evSurrender);
    }

    private static Decision buildBestDecision(
            HandInfo hand,
            int dealerUpValue,
            double evStand,
            double evHit,
            double evDouble,
            double evSurrender
    ) {
        Action bestAction = Action.STAND;
        double bestEv = evStand;

        if (evHit > bestEv) {
            bestEv = evHit;
            bestAction = Action.HIT;
        }
        if (evDouble > bestEv) {
            bestEv = evDouble;
            bestAction = Action.DOUBLE;
        }
        if (evSurrender > bestEv) {
            bestEv = evSurrender;
            bestAction = Action.SURRENDER;
        }

        String dStr = (dealerUpValue == 11) ? "A" : String.valueOf(dealerUpValue);
        String reason = hand.describe() + "v" + dStr + " (" + formatEvPct(bestEv) + ")";
        return new Decision(bestAction, reason, evStand, evHit, evDouble, evSurrender, bestEv);
    }

    private static double[] computeDealerProbs(int dealerUp, int[] counts, int remTotal, boolean isH17, boolean dealerPeeks) {
        double[] probs = new double[7];
        int initTotal = (dealerUp == 1) ? 11 : dealerUp;
        boolean initSoft = (dealerUp == 1);
        dealerRec(dealerUp, initTotal, initSoft, 1, 1.0, counts, remTotal, isH17, dealerPeeks, probs);
        return probs;
    }

    private static void dealerRec(
            int dealerUp,
            int total,
            boolean soft,
            int numCards,
            double prob,
            int[] counts,
            int rem,
            boolean isH17,
            boolean dealerPeeks,
            double[] probs
    ) {
        if (total > 21) {
            probs[6] += prob;
            return;
        }
        if (total >= 17 && !(isH17 && soft && total == 17)) {
            if (numCards == 2 && total == 21) {
                probs[5] += prob;
            } else {
                probs[total - 17] += prob;
            }
            return;
        }
        if (rem <= 0) {
            probs[6] += prob;
            return;
        }

        int forbidden = -1;
        double invRem;
        if (numCards == 1 && dealerPeeks) {
            if (dealerUp == 1) {
                forbidden = 10;
            } else if (dealerUp == 10) {
                forbidden = 1;
            }
            int validRem = rem - ((forbidden > 0) ? counts[forbidden] : 0);
            if (validRem <= 0) {
                return;
            }
            invRem = 1.0 / validRem;
        } else {
            invRem = 1.0 / rem;
        }

        for (int v = 1; v <= 10; v++) {
            if (v == forbidden) {
                continue;
            }
            int c = counts[v];
            if (c <= 0) {
                continue;
            }
            counts[v] = c - 1;
            int nt;
            boolean ns;
            if (v == 1) {
                if (total + 11 <= 21) {
                    nt = total + 11;
                    ns = true;
                } else {
                    nt = total + 1;
                    ns = soft;
                }
            } else {
                nt = total + v;
                ns = soft;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }
            dealerRec(dealerUp, nt, ns, numCards + 1, prob * (c * invRem), counts, rem - 1, isH17, dealerPeeks, probs);
            counts[v] = c;
        }
    }

    private static double computeStandEv(int playerTotal, boolean playerNaturalBj, double[] dProbs) {
        if (playerTotal > 21) {
            return -1.0;
        }
        if (playerNaturalBj) {
            return (1.0 - dProbs[5]) * 1.5;
        }
        double ev = dProbs[6] - dProbs[5];
        for (int dt = 17; dt <= 21; dt++) {
            double p = dProbs[dt - 17];
            if (playerTotal > dt) {
                ev += p;
            } else if (playerTotal < dt) {
                ev -= p;
            }
        }
        return ev;
    }

    private static double evalContinuationDp(
            int total,
            boolean soft,
            int[] counts,
            int rem,
            double[] dProbs,
            double[][] memo,
            boolean[][] computed
    ) {
        if (total > 21) {
            return -1.0;
        }
        int sIdx = soft ? 1 : 0;
        if (computed[total][sIdx]) {
            return memo[total][sIdx];
        }

        double st = computeStandEv(total, false, dProbs);
        if (total == 21 || rem <= 0) {
            computed[total][sIdx] = true;
            memo[total][sIdx] = st;
            return st;
        }

        double ht = 0.0;
        double invRem = 1.0 / rem;
        for (int v = 1; v <= 10; v++) {
            int c = counts[v];
            if (c <= 0) {
                continue;
            }
            int nt;
            boolean ns;
            if (v == 1) {
                if (total + 11 <= 21) {
                    nt = total + 11;
                    ns = true;
                } else {
                    nt = total + 1;
                    ns = soft;
                }
            } else {
                nt = total + v;
                ns = soft;
                if (nt > 21 && ns) {
                    nt -= 10;
                    ns = false;
                }
            }
            ht += (c * invRem) * evalContinuationDp(nt, ns, counts, rem, dProbs, memo, computed);
        }

        double best = Math.max(st, ht);
        computed[total][sIdx] = true;
        memo[total][sIdx] = best;
        return best;
    }

    public static String formatEvPct(double ev) {
        if (ev <= -900.0) {
            return "-";
        }
        return String.format(Locale.US, "%+.1f%%", ev * 100.0);
    }
}
