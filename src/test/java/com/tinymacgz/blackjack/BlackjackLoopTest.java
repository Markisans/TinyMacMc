package com.tinymacgz.blackjack;

import com.tinymacgz.guard.AfkGuardLogic;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * JUnit 5 pure Java unit tests verifying Blackjack Auto-Loop, multi-tick disconnect auto-resume,
 * AFK Guard pause/stop policy, and Staff-over-Player threat prioritization.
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

    @Test
    void testReconnectAutoResumeGating() {
        assertFalse(BlackjackStatsLogic.shouldResumeLoopAfterDisconnect(true, true, 1500L));
        assertTrue(BlackjackStatsLogic.shouldResumeLoopAfterDisconnect(true, true, 3500L));
        assertFalse(BlackjackStatsLogic.shouldResumeLoopAfterDisconnect(false, true, 5000L));
        assertFalse(BlackjackStatsLogic.shouldResumeLoopAfterDisconnect(true, false, 5000L));
    }

    @Test
    void testDisconnectMultiTickPreservesSession1Resume() {
        // Tick 1 of disconnect during Session #1 (auto active, 0 wins so far) -> arms pendingReconnectLoopResume
        boolean tick1 = BlackjackStatsLogic.shouldKeepReconnectLoopArmed(true, false, true, false, false, 0, 1);
        assertTrue(tick1);
        // Tick 2..N while still disconnected (state is now IDLE, sessionOpen=false, alreadyPendingReconnect=true) -> MUST stay armed!
        boolean tick2 = BlackjackStatsLogic.shouldKeepReconnectLoopArmed(true, false, false, false, tick1, 0, 1);
        assertTrue(tick2);
        // Manual play disconnect -> MUST NOT arm auto-resume!
        boolean manualTick1 = BlackjackStatsLogic.shouldKeepReconnectLoopArmed(true, true, true, false, false, 0, 1);
        assertFalse(manualTick1);
        // Stopped/idle disconnect -> MUST NOT arm auto-resume!
        boolean idleTick = BlackjackStatsLogic.shouldKeepReconnectLoopArmed(true, false, false, false, false, 0, 1);
        assertFalse(idleTick);
    }

    @Test
    void testAfkGuardBlackjackPausePolicy() {
        assertTrue(BlackjackStatsLogic.shouldPauseBlackjackForAfkGuard(true, false, "HOVER_IDLE"));
        assertTrue(BlackjackStatsLogic.shouldPauseBlackjackForAfkGuard(true, false, "SAFE_AFK_SPOT"));
        assertFalse(BlackjackStatsLogic.shouldPauseBlackjackForAfkGuard(true, true, "HOVER_IDLE"));
        assertFalse(BlackjackStatsLogic.shouldPauseBlackjackForAfkGuard(true, false, "DISCONNECT"));
        assertFalse(BlackjackStatsLogic.shouldPauseBlackjackForAfkGuard(false, false, "HOVER_IDLE"));
    }

    @Test
    void testAfkGuardStaffAlwaysOverridesNormalPlayer() {
        String t = null;
        t = AfkGuardLogic.selectHigherPriorityThreat(t, "Player: RandomGuy");
        assertEquals("Player: RandomGuy", t);
        t = AfkGuardLogic.selectHigherPriorityThreat(t, "STAFF: AdminBro");
        assertEquals("STAFF: AdminBro", t);
        // Another normal player later in iteration must NOT overwrite STAFF
        t = AfkGuardLogic.selectHigherPriorityThreat(t, "Player: AnotherGuy");
        assertEquals("STAFF: AdminBro", t);
    }
}
