package com.tinymacgz.blackjack;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 pure Java unit test verifying Blackjack Auto-Loop win-target gating without Minecraft/FabricLoader.
 */
public class BlackjackLoopTest {

    @Test
    void testLoopableWinStopGating() {
        assertTrue(BlackjackStatsLogic.isLoopableWinStop(true, "✦ BJ Mode selesai: Target Profit $5,000 tercapai!", 5200.0));
        assertTrue(BlackjackStatsLogic.isLoopableWinStop(true, "✦ BJ Mode selesai: Trailing Stop mengunci profit +$3,000!", 3000.0));
        assertFalse(BlackjackStatsLogic.isLoopableWinStop(false, "✦ BJ Mode selesai: Target Profit $5,000 tercapai!", 5200.0));
        assertFalse(BlackjackStatsLogic.isLoopableWinStop(true, "✦ BJ Mode berhenti: Batas Rugi -$5,000 tercapai!", -5000.0));
        assertFalse(BlackjackStatsLogic.isLoopableWinStop(true, "✦ BJ Mode berhenti: Saldo mendekati batas minimal $10,000!", 100.0));
    }
}
