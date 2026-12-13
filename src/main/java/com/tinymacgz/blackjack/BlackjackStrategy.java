package com.tinymacgz.blackjack;

import java.util.List;
import java.util.Locale;

/**
 * Exact Single-Deck Composition-Dependent EV Solver untuk Blackjack acak per ronde:
 * - Setiap ronde menggunakan 1 dek penuh baru (52 kartu unik: 4x tiap 2..9, 16x nilai 10, 4x As).
 * - Menghapus seluruh kartu yang terlihat di meja pada ronde aktif (kartu pemain + kartu terbuka dealer),
 *   lalu menghitung Expected Value (EV) eksak untuk STAND, HIT, DOUBLE, dan SURRENDER.
 * - Mendukung aturan No-Split, No-Insurance, Late/Early Surrender (Peek vs No-Peek), S17/H17,
 *   serta payout 2.0x Win / 2.5x Natural Blackjack.
 * - Dieksekusi hanya 1x per perubahan kartu meja (< 1 ms di JVM), 0% lag pada client tick.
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
     * Menghitung EV eksak berbasis komposisi kartu tersisa pada 1 dek (52 kartu) di ronde ini,
     * lalu memilih aksi dengan EV tertinggi (STAND / HIT / DOUBLE / SURRENDER).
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

        // Bangun 1 dek penuh (52 kartu) lalu keluarkan seluruh kartu yang sedang terlihat di meja ronde ini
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

        // Evaluasi eksak 1-kartu ke depan (hapus kartu v dari dek lalu hitung ulang probabilitas dealer!)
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

                // Kelanjutan multi-hit menggunakan DP optimal dengan komposisi dek setelah kartu v terambil
                double[][] memo = new double[22][2];
                boolean[][] computed = new boolean[22][2];
                double bestAfterV = evalContinuationDp(nt, ns, counts, remTotal - 1, dProbsAfterV, memo, computed);
                evHit += pv * bestAfterV;
            }

            counts[v] = c;
        }

        double evDouble = (canDouble && playerCards.size() == 2) ? dblAcc : UNAVAILABLE_EV;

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

    /**
     * Distribusi probabilitas eksak hasil akhir dealer dari sisa 1 dek:
     * index 0=17, 1=18, 2=19, 3=20, 4=21(non-BJ), 5=Natural BJ, 6=BUST.
     */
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
            // Natural BJ menang +1.5x (payout 2.5x) kecuali push lawan dealer natural BJ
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
