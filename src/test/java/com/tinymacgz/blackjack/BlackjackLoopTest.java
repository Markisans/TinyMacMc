package com.tinymacgz.blackjack;

/**
 * Pure Java unit test verifying Blackjack Auto-Loop win-target gating.
 */
public class BlackjackLoopTest {
    public static void main(String[] args) {
        assertTrue(BlackjackManager.isLoopableWinStop(true, "✦ BJ Mode selesai: Target Profit $5,000 tercapai!", 5200.0));
        assertTrue(BlackjackManager.isLoopableWinStop(true, "✦ BJ Mode selesai: Trailing Stop mengunci profit +$3,000!", 3000.0));
        assertFalse(BlackjackManager.isLoopableWinStop(false, "✦ BJ Mode selesai: Target Profit $5,000 tercapai!", 5200.0));
        assertFalse(BlackjackManager.isLoopableWinStop(true, "✦ BJ Mode berhenti: Batas Rugi -$5,000 tercapai!", -5000.0));
        assertFalse(BlackjackManager.isLoopableWinStop(true, "✦ BJ Mode berhenti: Saldo mendekati batas minimal $10,000!", 100.0));
        System.out.println("BlackjackLoopTest ALL PASSED");
    }

    private static void assertTrue(boolean c) {
        if (!c) throw new AssertionError();
    }

    private static void assertFalse(boolean c) {
        if (c) throw new AssertionError();
    }
}
