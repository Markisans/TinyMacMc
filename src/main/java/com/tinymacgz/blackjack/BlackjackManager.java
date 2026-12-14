package com.tinymacgz.blackjack;

import com.tinymacgz.auth.AutoLoginManager;
import com.tinymacgz.config.ModConfig;
import com.tinymacgz.guard.AfkGuardManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pengelola penuh BJ Mode v1.7.1:
 * - Exact Single-Deck Composition-Dependent EV Solver (optimal utk dek diacak ulang tiap ronde).
 * - Auto-detect GUI "MEJA BLACKJACK" (54 slot) & "Pilih Taruhan" (27 slot) tanpa timer animasi kaku.
 * - Ganti/reset taruhan langsung di dalam GUI lewat tombol "MAIN LAGI", "2x TARUHAN", atau "GANTI TARUHAN"
 *   (Chip $100 / $500 / $1.000 / $5.000 / $25.000 / $100.000) tanpa pernah kirim ulang /blackjack!
 * - Hanya kirim /blackjack <bet> ulang jika nominal kustom di luar 6 preset chip GUI.
 * - Auto-deteksi aturan Dealer (S17/H17 & Peek/No-Peek) + Manajemen Risiko penuh.
 */
public class BlackjackManager {
    private static final BlackjackManager INSTANCE = new BlackjackManager();
    private static final long MIN_SERVER_BET = 100L;
    private static final long MAX_SERVER_BET = 1_000_000L;
    public static final long[] GUI_CHIP_PRESETS = {100L, 500L, 1_000L, 5_000L, 25_000L, 100_000L};

    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Pattern FORMATTING_PATTERN = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("([0-9][0-9,.]*)");
    private static final Pattern RANK_PATTERN = Pattern.compile("(?<![A-Z0-9])(10|[2-9]|[AJQK])(?![A-Z0-9])");
    private static final Pattern HIT_WORD_PATTERN = Pattern.compile("(?<![A-Z])HIT(?![A-Z])");

    public enum BotState {
        IDLE,
        WAITING_GUI_OPEN,
        IN_TABLE,
        IN_CHIP_MENU,
        WAITING_RELAUNCH,
        // CHANGED: Auto-Loop cooldown between completed Stop-Win sessions
        WAITING_LOOP_NEXT_SESSION
    }

    public enum RoundOutcome {
        NONE, WIN, LOSS, PUSH, BLACKJACK, SURRENDER
    }

    public record TableSnapshot(
            List<BlackjackStrategy.Card> dealerCards,
            List<BlackjackStrategy.Card> playerCards,
            boolean dealerHasHoleCard,
            int dealerScoreFallback,
            int playerScoreFallback,
            long activeBet,
            double vaultBalance,
            int slotHit,
            int slotStand,
            int slotDouble,
            int slotSurrender,
            int slotPlayAgain,
            int slotDoubleBet,
            int slotChangeBet,
            int slotExitTable,
            long playAgainBet,
            long doubleBetAmount,
            String resultBannerText,
            String cardsSignature,
            String fingerprint
    ) {
        public boolean isPlayerTurn() {
            return slotHit >= 0 || slotStand >= 0;
        }

        public boolean isRoundFinished() {
            if (isPlayerTurn()) {
                return false;
            }
            if (!(slotPlayAgain >= 0 || slotExitTable >= 0 || slotDoubleBet >= 0)) {
                return false;
            }
            // Jangan pernah rekam ronde selesai saat kartu tertutup dealer (BOOK) masih ada / kartu dealer < 2
            if (dealerHasHoleCard || dealerCards.size() < 2) {
                return false;
            }
            return true;
        }

        public boolean canSafeExit() {
            return slotSurrender >= 0 || slotExitTable >= 0;
        }
    }

    private final Random random = new Random();

    // State utama
    private BotState state = BotState.IDLE;
    private boolean manualOverride = false;
    private boolean exitNextRound = false;
    private boolean pendingExitAfterSurrender = false;
    private boolean sessionOpen = false;
    private boolean switchingBetInGui = false;
    private boolean chipClickedAwaitingTable = false;
    private long fingerprintStableSinceMs = 0L;

    // Relaunch / fallback command hanya jika nominal kustom tidak ada di chip GUI
    private boolean relaunchPending = false;
    private long pendingBetToSend = 100L;
    private long relaunchWaitUntilMs = 0L;
    private long guiWaitStartMs = 0L;

    // Kontrol klik manusiawi, anti-flicker, anti-double-record saat exit, & cache EV
    private Screen ignoredClosingScreen = null;
    private String lastObservedFingerprint = "";
    private String lastSolvedFingerprint = "";
    private String lastClickedFingerprint = "";
    private String lastClickedPlayCardsSig = "";
    private long lastPlayClickMs = 0L;
    private long scheduledActionMs = 0L;
    private long clickRetryAfterMs = 0L;

    // Pelacakan ronde saat ini (termasuk deteksi Natural BJ instan & aksi manual)
    private boolean roundInProgress = false;
    private boolean roundRecorded = false;
    private boolean awaitingNewRound = false;
    private String lastFinishedCardsSig = "";
    private long expectedNextRoundBet = 100L;
    private boolean playerTookActionThisRound = false;
    private boolean doubledThisRound = false;
    private boolean surrenderedThisRound = false;
    private long currentRoundBaseBet = 100L;
    private double balanceBeforeRound = -1.0;

    // Auto-deteksi aturan meja server & Profil Self-Learning persisten per-server
    private boolean autoDetectedH17 = false;
    private boolean autoDetectedNoPeek = false;
    private BlackjackProfile activeProfile = null;
    private final Map<String, BlackjackProfile> profileCache = new HashMap<>();

    // Taruhan & streak
    private long nextPlannedBet = 100L;
    private int paroliStreak = 0;

    // CHANGED: Persistent lifetime + per-tier + live session Blackjack statistics
    private final BlackjackStats bjStats = BlackjackStats.load();

    // Statistik sesi (otomatis reset ke 0 setiap sesi Blackjack baru dibuka!)
    private int roundsPlayed = 0;
    private int wins = 0;
    private int losses = 0;
    private int pushes = 0;
    private int blackjacks = 0;
    private int surrenders = 0;
    private double sessionProfit = 0.0;
    private double peakSessionProfit = 0.0;
    private double lastKnownBalance = -1.0;
    // CHANGED: Blackjack Auto-Loop session tracking
    private int loopSessionNumber = 1;
    private int loopCompletedWins = 0;
    private double loopCumulativeProfit = 0.0;
    private long loopNextSessionStartMs = 0L;
    private String lastLoopSummary = "";
    // CHANGED: Auto-resume state across disconnect / server restart while bjAutoLoop is enabled
    private boolean pendingReconnectLoopResume = false;
    private long reconnectWorldReadyMs = 0L;
    // CHANGED: Safe pause state when AFK Guard triggers a non-critical alert during Blackjack Auto-Loop
    private boolean pausedByAfkGuard = false;
    private RoundOutcome lastOutcome = RoundOutcome.NONE;
    private String statusText = "Siap";

    // Snapshot & rekomendasi EV terbaru untuk panel overlay
    private TableSnapshot latestSnapshot = null;
    private BlackjackStrategy.Decision latestDecision = null;

    // Toast HUD sementara
    private String hudToastText = "";
    private int hudToastAccent = 0xFF44FF66;
    private long hudToastUntilMs = 0L;

    public static BlackjackManager getInstance() {
        return INSTANCE;
    }

    /**
     * CHANGED: Pure check deciding whether a Blackjack session stop reason qualifies for Auto-Looping.
     * ONLY positive win targets (Stop Win or profitable Trailing Stop) may loop — NEVER Stop Loss, Min Balance, or Errors!
     */
    public static boolean isLoopableWinStop(boolean autoLoopEnabled, String stopReason, double sessionProfit) {
        return BlackjackStatsLogic.isLoopableWinStop(autoLoopEnabled, stopReason, sessionProfit);
    }

    public int getLoopSessionNumber() {
        return loopSessionNumber;
    }

    public int getLoopCompletedWins() {
        return loopCompletedWins;
    }

    public double getLoopCumulativeProfit() {
        return loopCumulativeProfit;
    }

    public static boolean isGuiChipPreset(long amount) {
        for (long chip : GUI_CHIP_PRESETS) {
            if (chip == amount) {
                return true;
            }
        }
        return false;
    }

    public static String resolveCurrentServerKey(Minecraft mc) {
        if (mc != null) {
            ServerData sd = mc.getCurrentServer();
            if (sd != null && sd.ip != null && !sd.ip.isBlank()) {
                return BlackjackProfile.sanitizeServerKey(sd.ip);
            }
        }
        return "singleplayer";
    }

    public BlackjackProfile ensureProfileLoaded(Minecraft mc) {
        long refBet = (currentRoundBaseBet >= MIN_SERVER_BET && sessionOpen)
                ? currentRoundBaseBet
                : ModConfig.get().bjBaseBet;
        return ensureProfileLoaded(mc, refBet);
    }

    public BlackjackProfile ensureProfileLoaded(Minecraft mc, long baseBet) {
        String key = resolveCurrentServerKey(mc);
        String tier = BlackjackProfile.resolveBetTier(Math.max(MIN_SERVER_BET, baseBet));
        String cacheKey = key + "__" + tier;
        BlackjackProfile prof = profileCache.get(cacheKey);
        if (prof == null) {
            prof = BlackjackProfile.loadOrCreate(key, tier);
            profileCache.put(cacheKey, prof);
        }
        if (activeProfile != prof) {
            activeProfile = prof;
            this.lastSolvedFingerprint = "";
        }
        return prof;
    }

    public BlackjackProfile getActiveProfile() {
        return activeProfile;
    }

    // CHANGED: Cached per-tier profile lookup for Statistik tab (called only in init(), never in render loop)
    public BlackjackProfile getTierProfileCached(Minecraft mc, String rawTier) {
        String key = resolveCurrentServerKey(mc);
        String tier = BlackjackProfile.normalizeBetTier(rawTier);
        String cacheKey = key + "__" + tier;
        BlackjackProfile prof = profileCache.get(cacheKey);
        if (prof == null) {
            prof = BlackjackProfile.loadOrCreate(key, tier);
            profileCache.put(cacheKey, prof);
        }
        return prof;
    }

    // CHANGED: Expose persistent + live session BJ statistics for BlackjackConfigScreen Statistik tab
    public BlackjackStats getStats() {
        return bjStats;
    }

    public void resetSessionStatsFromGui() {
        resetSessionStatistics(ModConfig.get().bjBaseBet);
    }

    public void resetLifetimeStatsFromGui() {
        bjStats.resetLifetime();
    }

    public int reimportLogIntoActiveProfile(Minecraft mc) {
        BlackjackProfile prof = ensureProfileLoaded(mc, ModConfig.get().bjBaseBet);
        prof.resetAllData();
        ModConfig cfg = ModConfig.get();
        boolean includeLegacy = (cfg.bjLegacyLogClaimedBy == null || cfg.bjLegacyLogClaimedBy.isBlank())
                || prof.serverKey.equals(cfg.bjLegacyLogClaimedBy);
        int count = prof.importFromLogFile(ModConfig.getConfigDir().resolve("blackjack.log"), includeLegacy);
        if (count > 0 && (cfg.bjLegacyLogClaimedBy == null || cfg.bjLegacyLogClaimedBy.isBlank())) {
            cfg.bjLegacyLogClaimedBy = prof.serverKey;
            ModConfig.save();
        }
        prof.save();
        this.lastSolvedFingerprint = "";
        return count;
    }

    public void resetActiveServerProfile(Minecraft mc) {
        BlackjackProfile prof = ensureProfileLoaded(mc, ModConfig.get().bjBaseBet);
        prof.resetAllData();
        this.autoDetectedH17 = false;
        this.autoDetectedNoPeek = false;
        this.lastSolvedFingerprint = "";
    }

    // ==================== PUBLIC CONTROLS ====================
    public void startAutoSession(Minecraft mc) {
        // CHANGED: Clear any stale AFK Guard HOLDING_IDLE banner when user manually starts BJ Mode
        AfkGuardManager.getInstance().clearHoldingIdleOnManualStart(mc);
        startAutoSessionInternal(mc, false);
    }

    private void startAutoSessionInternal(Minecraft mc, boolean isLoopContinuation) {
        if (mc == null || mc.player == null || mc.player.connection == null) {
            return;
        }
        ModConfig cfg = ModConfig.get();
        cfg.sanitize();

        this.pendingReconnectLoopResume = false;
        this.reconnectWorldReadyMs = 0L;
        this.pausedByAfkGuard = false;
        if (!isLoopContinuation) {
            this.loopSessionNumber = 1;
            this.loopCompletedWins = 0;
            this.loopCumulativeProfit = 0.0;
            this.lastLoopSummary = "";
        }
        resetSessionStatistics(cfg.bjBaseBet);
        this.manualOverride = false;
        this.exitNextRound = false;
        this.pendingExitAfterSurrender = false;
        this.relaunchPending = false;
        this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
        this.sessionOpen = false;
        this.activeProfile = null;
        this.ignoredClosingScreen = null;
        this.lastClickedPlayCardsSig = "";
        this.lastPlayClickMs = 0L;
        this.pendingBetToSend = clampBet(cfg.bjBaseBet, cfg.bjMaxBet);
        this.nextPlannedBet = this.pendingBetToSend;
        this.expectedNextRoundBet = this.pendingBetToSend;
        this.awaitingNewRound = false;
        this.lastFinishedCardsSig = "";

        BlackjackProfile prof = ensureProfileLoaded(mc, this.pendingBetToSend);
        sendBlackjackCommand(mc, this.pendingBetToSend);
        this.state = BotState.WAITING_GUI_OPEN;
        this.guiWaitStartMs = System.currentTimeMillis();
        this.statusText = "Menunggu meja ($" + formatMoney(this.pendingBetToSend) + ")...";
        String loopTag = cfg.bjAutoLoop ? (" loop=#" + loopSessionNumber) : "";
        appendLog("=== BJ SESSION START" + loopTag + " [" + cfg.bjDeckModel + "-EV] | server=" + prof.serverKey
                + " tier=" + prof.betTier
                + " ai=" + (cfg.bjAdaptiveLearning ? "ON(" + prof.totalRounds + "R)" : "OFF")
                + " mode=" + cfg.bjBetMode + " base=$" + cfg.bjBaseBet + " max=$" + cfg.bjMaxBet
                + " dealer=" + cfg.bjDealerRule + " peek=" + cfg.bjDealerPeekRule + " ===", true);
        String startBanner = cfg.bjAutoLoop
                ? ("✦ BJ Loop #" + loopSessionNumber + " dimulai (/blackjack " + this.pendingBetToSend + ")...")
                : ("✦ BJ Mode dimulai (/blackjack " + this.pendingBetToSend + ") — menunggu GUI...");
        showToast(startBanner, 0xFF55FF88, 5000L);
    }

    public void stopSession(Minecraft mc, String reason, int accentColor) {
        if (mc != null && isBlackjackOrChipScreen(mc.screen)) {
            this.ignoredClosingScreen = mc.screen;
        }
        this.state = BotState.IDLE;
        this.sessionOpen = false;
        this.pendingReconnectLoopResume = false;
        this.reconnectWorldReadyMs = 0L;
        this.pausedByAfkGuard = false;
        this.loopSessionNumber = 1;
        this.loopCompletedWins = 0;
        this.loopCumulativeProfit = 0.0;
        this.manualOverride = false;
        this.exitNextRound = false;
        this.pendingExitAfterSurrender = false;
        this.relaunchPending = false;
        this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
        this.scheduledActionMs = 0L;
        this.lastClickedFingerprint = "";
        this.lastClickedPlayCardsSig = "";
        this.lastPlayClickMs = 0L;
        this.lastSolvedFingerprint = "";
        this.awaitingNewRound = false;
        this.statusText = (reason != null && !reason.isEmpty()) ? reason : "Dihentikan";
        if (reason != null && !reason.isEmpty()) {
            appendLog("=== BJ SESSION STOP: " + stripFormatting(reason)
                    + " | R=" + roundsPlayed + " W=" + wins + " L=" + losses
                    + " P=" + pushes + " BJ=" + blackjacks + " SR=" + surrenders
                    + " Profit=" + formatSignedMoney(sessionProfit) + " ===", false);
            showToast(reason, accentColor, 5000L);
        }
    }

    /**
     * CHANGED: Safely pauses Blackjack Auto-Loop when AFK Guard detects a non-critical threat (e.g. nearby player),
     * exiting the Blackjack GUI cleanly while preserving loopSessionNumber, loopCompletedWins, and loopCumulativeProfit
     * so AfkGuardManager can resume the loop automatically once the area is clear!
     */
    public void pauseForAfkGuard(Minecraft mc) {
        // CHANGED: Close BOTH the 54-slot Blackjack table AND 27-slot Chip Picker screen cleanly when paused
        if (mc != null && isBlackjackOrChipScreen(mc.screen)) {
            this.ignoredClosingScreen = mc.screen;
            if (mc.player != null) {
                mc.player.closeContainer();
            }
        }
        this.state = BotState.IDLE;
        this.sessionOpen = false;
        this.manualOverride = false;
        this.exitNextRound = false;
        this.pendingExitAfterSurrender = false;
        this.relaunchPending = false;
        this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
        this.scheduledActionMs = 0L;
        this.lastClickedFingerprint = "";
        this.lastClickedPlayCardsSig = "";
        this.lastPlayClickMs = 0L;
        this.lastSolvedFingerprint = "";
        this.awaitingNewRound = false;
        this.pendingReconnectLoopResume = false;
        this.reconnectWorldReadyMs = 0L;
        this.pausedByAfkGuard = true;
        this.statusText = "Dijeda AFK Guard (Loop #" + loopSessionNumber + ")";
        appendLog("=== BJ LOOP PAUSED BY AFK GUARD (Sesi #" + loopSessionNumber
                + " | Total Loop=" + formatSignedMoney(loopCumulativeProfit) + ") ===", false);
    }

    public boolean isPausedByAfkGuard() {
        return pausedByAfkGuard;
    }

    /**
     * CHANGED: Clears pausedByAfkGuard and resets loop counters when user manually clears or disables AFK Guard,
     * preventing stale HUD banners and stuck isSessionActive() state.
     */
    public void clearAfkGuardPause() {
        if (!pausedByAfkGuard) {
            return;
        }
        this.pausedByAfkGuard = false;
        this.pendingReconnectLoopResume = false;
        this.reconnectWorldReadyMs = 0L;
        this.loopSessionNumber = 1;
        this.loopCompletedWins = 0;
        this.loopCumulativeProfit = 0.0;
        this.statusText = "Siap";
    }

    public void resumeFromAfkGuard(Minecraft mc) {
        if (!pausedByAfkGuard) {
            return;
        }
        this.pausedByAfkGuard = false;
        if (!ModConfig.get().bjAutoLoop) {
            this.loopSessionNumber = 1;
            this.loopCompletedWins = 0;
            this.loopCumulativeProfit = 0.0;
            return;
        }
        startAutoSessionInternal(mc, true);
    }

    public void onDisconnected() {
        // CHANGED: Idempotent multi-tick reconnect-resume check (preserves Session #1 across 20Hz disconnect ticks; ignores manual play!)
        boolean wasActiveOrLooping = BlackjackStatsLogic.shouldKeepReconnectLoopArmed(
                ModConfig.get().bjAutoLoop,
                this.manualOverride,
                this.state != BotState.IDLE || this.sessionOpen,
                this.pausedByAfkGuard,
                this.pendingReconnectLoopResume,
                this.loopCompletedWins,
                this.loopSessionNumber
        );
        this.pausedByAfkGuard = false;
        this.state = BotState.IDLE;
        this.sessionOpen = false;
        this.manualOverride = false;
        this.exitNextRound = false;
        this.pendingExitAfterSurrender = false;
        this.relaunchPending = false;
        this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
        this.latestSnapshot = null;
        this.latestDecision = null;
        this.roundInProgress = false;
        this.roundRecorded = false;
        this.awaitingNewRound = false;
        this.lastFinishedCardsSig = "";
        this.ignoredClosingScreen = null;
        this.activeProfile = null;
        this.profileCache.clear();
        this.peakSessionProfit = 0.0;
        this.lastClickedPlayCardsSig = "";
        this.lastPlayClickMs = 0L;
        this.lastSolvedFingerprint = "";
        if (wasActiveOrLooping) {
            this.pendingReconnectLoopResume = true;
            this.reconnectWorldReadyMs = 0L;
        } else {
            this.pendingReconnectLoopResume = false;
            this.reconnectWorldReadyMs = 0L;
            this.loopSessionNumber = 1;
            this.loopCompletedWins = 0;
            this.loopCumulativeProfit = 0.0;
        }
    }

    public void toggleManualOverride() {
        if (!sessionOpen) {
            return;
        }
        this.manualOverride = !this.manualOverride;
        this.scheduledActionMs = 0L;
        this.lastClickedFingerprint = "";
        if (this.manualOverride) {
            this.pendingExitAfterSurrender = false;
            this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
            this.statusText = "Mode Manual (Ambil Alih)";
            showToast("✦ BJ Mode: Diambil alih secara manual.", 0xFFFFCC44, 3000L);
        } else {
            this.state = BotState.IN_TABLE;
            this.statusText = "Mode Otomatis Aktif";
            showToast("✦ BJ Mode: Melanjutkan mode otomatis.", 0xFF55FF88, 3000L);
        }
    }

    public void toggleExitNextRound() {
        this.exitNextRound = !this.exitNextRound;
        if (this.exitNextRound) {
            showToast("✦ BJ Mode: Akan keluar setelah ronde ini selesai.", 0xFFFFAA44, 3000L);
        } else {
            showToast("✦ BJ Mode: Exit ronde berikutnya dibatalkan.", 0xFF99EEFF, 2500L);
        }
    }

    public boolean canSafeExitNow() {
        return latestSnapshot != null && latestSnapshot.canSafeExit();
    }

    /**
     * Tombol Exit dengan auto-detect: hanya aktif & bekerja jika SURRENDER atau KELUAR MEJA ada di GUI!
     */
    public boolean requestSafeExit(Minecraft mc) {
        if (mc == null || mc.player == null || !(mc.screen instanceof AbstractContainerScreen<?> cs)) {
            return false;
        }
        if (latestSnapshot == null || !latestSnapshot.canSafeExit()) {
            return false;
        }
        this.relaunchPending = false;
        this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
        this.exitNextRound = false;
        AbstractContainerMenu menu = cs.getMenu();

        if (latestSnapshot.slotExitTable() >= 0) {
            this.pendingExitAfterSurrender = false;
            clickSlot(mc, menu, latestSnapshot.slotExitTable());
            stopSession(mc, "✦ BJ Mode: Keluar meja dengan aman.", 0xFF99EEFF);
            return true;
        }

        if (latestSnapshot.slotSurrender() >= 0) {
            this.pendingExitAfterSurrender = true;
            this.surrenderedThisRound = true;
            this.manualOverride = false;
            this.state = BotState.IN_TABLE;
            this.statusText = "Surrender -> Keluar...";
            clickSlot(mc, menu, latestSnapshot.slotSurrender());
            this.lastClickedFingerprint = latestSnapshot.fingerprint();
            this.clickRetryAfterMs = System.currentTimeMillis() + 2000L;
            showToast("✦ BJ Mode: Surrender lalu keluar meja...", 0xFFFFAA44, 3500L);
            return true;
        }
        return false;
    }

    // ==================== MAIN CLIENT TICK ====================
    public void tick(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) {
            onDisconnected();
            return;
        }

        long now = System.currentTimeMillis();
        ModConfig cfg = ModConfig.get();

        // CHANGED: Auto-resume Blackjack Auto-Loop 3.5s after world is ready & no login/config/foreign screen is open
        if (pendingReconnectLoopResume) {
            if (!cfg.bjAutoLoop) {
                pendingReconnectLoopResume = false;
                reconnectWorldReadyMs = 0L;
                loopSessionNumber = 1;
                loopCompletedWins = 0;
                loopCumulativeProfit = 0.0;
            } else {
                if (mc.screen != null || AutoLoginManager.getInstance().isInjectingInput()) {
                    reconnectWorldReadyMs = 0L;
                    return;
                }
                if (reconnectWorldReadyMs == 0L) {
                    reconnectWorldReadyMs = now;
                }
                if (BlackjackStatsLogic.shouldResumeLoopAfterDisconnect(true, true, now - reconnectWorldReadyMs)) {
                    pendingReconnectLoopResume = false;
                    reconnectWorldReadyMs = 0L;
                    startAutoSessionInternal(mc, true);
                    return;
                }
                return;
            }
        }

        // Abaikan layar meja yang baru saja diminta keluar agar ronde terakhir tidak pernah tercatat ganda
        if (ignoredClosingScreen != null) {
            if (mc.screen == ignoredClosingScreen) {
                return;
            }
            ignoredClosingScreen = null;
        }

        // CHANGED: Handle Auto-Loop between completed Stop-Win sessions
        if (state == BotState.WAITING_LOOP_NEXT_SESSION) {
            if (now >= loopNextSessionStartMs) {
                long nextBase = clampBet(cfg.bjBaseBet, cfg.bjMaxBet);
                if (lastKnownBalance >= 0.0 && nextBase > lastKnownBalance) {
                    stopSession(mc, "✦ BJ Loop berhenti: Saldo tidak cukup untuk sesi berikutnya!", 0xFFFF6666);
                    return;
                }
                if (cfg.bjMinBalance > 0 && lastKnownBalance >= 0.0 && (lastKnownBalance - nextBase) < cfg.bjMinBalance) {
                    stopSession(mc, "✦ BJ Loop berhenti: Saldo mendekati batas minimal $" + formatMoney(cfg.bjMinBalance) + "!", 0xFFFF6666);
                    return;
                }
                startAutoSessionInternal(mc, true);
            }
            return;
        }

        // 1. Cek apakah layar MEJA BLACKJACK (54 slot) sedang terbuka
        AbstractContainerScreen<?> bjScreen = getActiveBlackjackScreen(mc.screen);
        if (bjScreen != null) {
            ensureProfileLoaded(mc);
            if (!sessionOpen) {
                onBlackjackTableOpened(cfg);
            } else if (state == BotState.IN_CHIP_MENU) {
                // Baru pindah dari Pilih Taruhan -> kembali ke meja!
                this.state = BotState.IN_TABLE;
                this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
                this.lastObservedFingerprint = "";
                this.lastSolvedFingerprint = "";
                this.lastClickedFingerprint = "";
                this.scheduledActionMs = 0L;
                this.roundInProgress = false;
                this.roundRecorded = false;
                this.awaitingNewRound = false;
                this.lastFinishedCardsSig = "";
                this.currentRoundBaseBet = (expectedNextRoundBet >= MIN_SERVER_BET) ? expectedNextRoundBet : nextPlannedBet;
                this.balanceBeforeRound = -1.0;
            }
            handleOpenBlackjackScreen(mc, cfg, bjScreen, now);
            return;
        }

        // 2. Cek apakah layar PILIH TARUHAN (27 slot) sedang terbuka
        AbstractContainerScreen<?> chipScreen = getActiveChipPickerScreen(mc.screen);
        if (chipScreen != null) {
            handleChipPickerScreen(mc, cfg, chipScreen, now);
            return;
        }

        // 3. Tidak ada layar Blackjack yang terbuka
        if (sessionOpen) {
            onBlackjackTableClosed(mc, now);
        } else if (state == BotState.IN_CHIP_MENU) {
            if (switchingBetInGui && chipClickedAwaitingTable) {
                this.state = BotState.WAITING_GUI_OPEN;
                this.guiWaitStartMs = now;
                this.statusText = "Membuka meja ($" + formatMoney(nextPlannedBet) + ")...";
            } else if (relaunchPending) {
                this.state = BotState.WAITING_RELAUNCH;
                this.relaunchWaitUntilMs = now + 1800L;
            } else {
                this.switchingBetInGui = false;
                this.chipClickedAwaitingTable = false;
                this.state = BotState.IDLE;
                this.manualOverride = false;
                this.statusText = "Siap";
            }
        }

        if (state == BotState.WAITING_RELAUNCH) {
            if (now >= relaunchWaitUntilMs) {
                sendBlackjackCommand(mc, this.pendingBetToSend);
                this.state = BotState.WAITING_GUI_OPEN;
                this.guiWaitStartMs = now;
                this.statusText = "Menunggu meja ($" + formatMoney(this.pendingBetToSend) + ")...";
            }
            return;
        }

        if (state == BotState.WAITING_GUI_OPEN) {
            long waitedMs = now - guiWaitStartMs;
            if (waitedMs > 30_000L) {
                stopSession(mc, "✦ BJ Mode berhenti: GUI Meja Blackjack tidak muncul (>30 dtk).", 0xFFFF5555);
            }
        }
    }

    private void onBlackjackTableOpened(ModConfig cfg) {
        this.sessionOpen = true;
        this.latestSnapshot = null;
        this.latestDecision = null;
        this.lastObservedFingerprint = "";
        this.lastSolvedFingerprint = "";
        this.lastClickedFingerprint = "";
        this.lastClickedPlayCardsSig = "";
        this.lastPlayClickMs = 0L;
        this.scheduledActionMs = 0L;
        this.roundInProgress = false;
        this.roundRecorded = false;
        this.awaitingNewRound = false;
        this.lastFinishedCardsSig = "";
        this.playerTookActionThisRound = false;
        this.doubledThisRound = false;
        this.surrenderedThisRound = false;
        this.balanceBeforeRound = -1.0;

        if (relaunchPending || switchingBetInGui) {
            // Lanjutan sesi yang sama setelah ganti bet (baik lewat chip GUI maupun fallback command) -> PERTAHANKAN statistik!
            this.relaunchPending = false;
            this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
            this.state = BotState.IN_TABLE;
            this.currentRoundBaseBet = (expectedNextRoundBet >= MIN_SERVER_BET) ? expectedNextRoundBet : nextPlannedBet;
            this.statusText = manualOverride ? "Mode Manual" : "Bermain Otomatis";
        } else if (state == BotState.WAITING_GUI_OPEN) {
            this.state = BotState.IN_TABLE;
            this.currentRoundBaseBet = (expectedNextRoundBet >= MIN_SERVER_BET) ? expectedNextRoundBet : nextPlannedBet;
            this.statusText = "Bermain Otomatis";
        } else {
            // User membuka /blackjack sendiri secara manual -> reset statistik sesi ke 0 & masuk mode manual!
            resetSessionStatistics(cfg.bjBaseBet);
            this.pausedByAfkGuard = false;
            this.manualOverride = true;
            this.exitNextRound = false;
            this.pendingExitAfterSurrender = false;
            this.state = BotState.IN_TABLE;
            this.statusText = "Mode Manual (Pantau)";
        }
    }

    private void onBlackjackTableClosed(Minecraft mc, long now) {
        this.sessionOpen = false;
        this.latestSnapshot = null;
        this.latestDecision = null;
        this.lastSolvedFingerprint = "";
        this.roundInProgress = false;
        this.roundRecorded = false;

        boolean allowChipTransitionWait = switchingBetInGui
                && (state != BotState.IN_CHIP_MENU || chipClickedAwaitingTable);
        if (allowChipTransitionWait) {
            // Server menutup singkat GUI saat transisi Ganti Taruhan / Pilih Chip -> Meja Blackjack (pertahankan statistik!)
            this.state = BotState.WAITING_GUI_OPEN;
            this.guiWaitStartMs = now;
            this.statusText = "Membuka meja ($" + formatMoney(nextPlannedBet) + ")...";
        } else if (relaunchPending) {
            this.state = BotState.WAITING_RELAUNCH;
            this.relaunchWaitUntilMs = now + 1800L;
            this.statusText = "Ganti bet -> $" + formatMoney(pendingBetToSend) + "...";
        } else if (state == BotState.IN_TABLE || state == BotState.IN_CHIP_MENU) {
            if (pendingExitAfterSurrender) {
                stopSession(mc, "✦ BJ Mode: Berhasil keluar meja.", 0xFF99EEFF);
            } else {
                this.switchingBetInGui = false;
                this.chipClickedAwaitingTable = false;
                this.state = BotState.IDLE;
                this.manualOverride = false;
                this.exitNextRound = false;
                this.statusText = "Sesi selesai";
            }
        }
    }

    /**
     * Menangani layar "YASAKA BLACKJACK | Pilih Taruhan" (27 slot) secara otomatis saat ganti/reset bet!
     * Memilih langsung chip yang cocok ($100, $500, $1k, $5k, $25k, $100k) tanpa kirim command /blackjack ulang.
     */
    private void handleChipPickerScreen(Minecraft mc, ModConfig cfg, AbstractContainerScreen<?> cs, long now) {
        if (this.state == BotState.WAITING_GUI_OPEN && !manualOverride) {
            this.switchingBetInGui = true;
        }
        this.state = BotState.IN_CHIP_MENU;
        AbstractContainerMenu menu = cs.getMenu();
        Map<Long, Integer> chipSlots = parseChipPickerSlots(menu);

        // Baca saldo terbaru dari lore chip bila tersedia
        boolean updatedBal = false;
        for (int slotIdx : chipSlots.values()) {
            ItemStack st = menu.getSlot(slotIdx).getItem();
            for (String line : getCleanLoreLines(st)) {
                if (line.toLowerCase(Locale.ROOT).contains("saldo")) {
                    double bal = parseDoubleMoney(line);
                    if (bal >= 0.0) {
                        this.lastKnownBalance = bal;
                        updatedBal = true;
                        break;
                    }
                }
            }
            if (updatedBal) break;
        }

        if (manualOverride || !switchingBetInGui) {
            return;
        }
        // Tunggu sampai paket isi slot chip dari server benar-benar masuk (mencegah salah fallback saat ping tinggi!)
        if (chipSlots.isEmpty()) {
            return;
        }

        String fp = "CHIP_MENU:" + chipSlots.size() + ":" + nextPlannedBet;
        if (!fp.equals(lastObservedFingerprint)) {
            lastObservedFingerprint = fp;
            scheduledActionMs = 0L;
        }
        if (fp.equals(lastClickedFingerprint) && now < clickRetryAfterMs) {
            return;
        }
        if (!waitHumanDelay(now, Math.min(280, cfg.bjClickDelayMinMs), Math.min(620, cfg.bjClickDelayMaxMs))) {
            return;
        }

        long desired = clampBet(nextPlannedBet, cfg.bjMaxBet);
        Integer targetSlot = chipSlots.get(desired);
        if (targetSlot != null && targetSlot >= 0) {
            this.chipClickedAwaitingTable = true;
            clickSlot(mc, menu, targetSlot);
            lastClickedFingerprint = fp;
            clickRetryAfterMs = now + 2400L;
            scheduledActionMs = 0L;
            statusText = "Pilih Chip $" + formatMoney(desired);
            appendLog("[GUI_CHIP] Pilih Chip $" + desired + " (slot " + targetSlot + ") langsung di GUI", false);
        } else {
            // Nominal target tidak ada di daftar chip GUI -> fallback keluar lalu kirim /blackjack <desired>
            this.switchingBetInGui = false;
        this.chipClickedAwaitingTable = false;
            this.relaunchPending = true;
            this.pendingBetToSend = desired;
            mc.player.closeContainer();
        }
    }

    private void handleOpenBlackjackScreen(Minecraft mc, ModConfig cfg, AbstractContainerScreen<?> cs, long now) {
        AbstractContainerMenu menu = cs.getMenu();
        TableSnapshot snap = parseTableSnapshot(menu);
        this.latestSnapshot = snap;

        if (snap.vaultBalance() >= 0.0) {
            this.lastKnownBalance = snap.vaultBalance();
        }

        // Catat kapan terakhir kali state/fingerprint GUI berubah (untuk delay manusiawi & kestabilan frame akhir)
        if (!snap.fingerprint().equals(lastObservedFingerprint)) {
            lastObservedFingerprint = snap.fingerprint();
            fingerprintStableSinceMs = now;
            scheduledActionMs = 0L;
        }

        // Deteksi pergerakan state meja (ronde baru, aksi manual, & Natural BJ instan)
        if (snap.isPlayerTurn()) {
            if (!roundInProgress) {
                roundInProgress = true;
                roundRecorded = false;
                awaitingNewRound = false;
                playerTookActionThisRound = false;
                doubledThisRound = false;
                surrenderedThisRound = false;
                long fallbackBet = (expectedNextRoundBet >= MIN_SERVER_BET) ? expectedNextRoundBet : nextPlannedBet;
                currentRoundBaseBet = snap.activeBet() >= MIN_SERVER_BET ? snap.activeBet() : fallbackBet;
                balanceBeforeRound = snap.vaultBalance();
            } else if (snap.activeBet() >= MIN_SERVER_BET) {
                // Deteksi bila player melakukan Double Down secara manual (Taruhan Aktif naik jadi 2x!)
                if (!doubledThisRound && currentRoundBaseBet >= MIN_SERVER_BET && snap.activeBet() == currentRoundBaseBet * 2L) {
                    doubledThisRound = true;
                } else if (!doubledThisRound) {
                    currentRoundBaseBet = snap.activeBet();
                }
            }

            // Pastikan profil AI selalu cocok dengan rentang taruhan ronde yang sedang berjalan
            long activeTierBet = (currentRoundBaseBet >= MIN_SERVER_BET) ? currentRoundBaseBet : cfg.bjBaseBet;
            ensureProfileLoaded(mc, activeTierBet);

            // Hitung EV adaptif HANYA 1x tiap kali fingerprint meja berubah (sangat ringan, 0 lag!)
            if (!snap.fingerprint().equals(lastSolvedFingerprint)) {
                lastSolvedFingerprint = snap.fingerprint();
                if (snap.playerCards().size() >= 2 && !snap.dealerCards().isEmpty()) {
                    int dealerUp = snap.dealerCards().get(0).value();
                    boolean canDouble = snap.slotDouble() >= 0
                            && snap.playerCards().size() == 2
                            && (snap.vaultBalance() < 0.0 || snap.vaultBalance() >= currentRoundBaseBet);
                    boolean canSurrender = snap.slotSurrender() >= 0 && snap.playerCards().size() == 2;
                    boolean isH17 = resolveEffectiveH17(cfg);
                    boolean dealerPeeks = resolveEffectiveDealerPeeks(cfg);
                    boolean infDeck = resolveEffectiveInfiniteDeck(cfg);
                    this.latestDecision = BlackjackStrategy.solveAdaptive(
                            snap.playerCards(), dealerUp, canDouble, canSurrender,
                            isH17, dealerPeeks, infDeck, activeProfile, cfg.bjAdaptiveLearning
                    );
                } else {
                    this.latestDecision = null;
                }
            }
        } else if (snap.isRoundFinished()) {
            this.latestDecision = null;
            this.lastSolvedFingerprint = "";
            // Deteksi ronde baru yang langsung selesai tanpa giliran pemain (misal Natural Blackjack / Dealer BJ)
            if (roundRecorded && !snap.cardsSignature().isEmpty()
                    && !snap.cardsSignature().equals(lastFinishedCardsSig)) {
                roundRecorded = false;
                awaitingNewRound = false;
                roundInProgress = false;
                playerTookActionThisRound = false;
                doubledThisRound = false;
                surrenderedThisRound = false;
                if (snap.activeBet() >= MIN_SERVER_BET) {
                    currentRoundBaseBet = snap.activeBet();
                } else if (expectedNextRoundBet >= MIN_SERVER_BET) {
                    currentRoundBaseBet = expectedNextRoundBet;
                }
                balanceBeforeRound = -1.0;
            }
            if (!roundRecorded && (now - fingerprintStableSinceMs) >= 150L && (roundInProgress || snap.playerCards().size() >= 2)) {
                if (!roundInProgress) {
                    if (snap.playAgainBet() >= MIN_SERVER_BET) {
                        currentRoundBaseBet = snap.playAgainBet();
                    } else if (snap.activeBet() >= MIN_SERVER_BET) {
                        currentRoundBaseBet = snap.activeBet();
                    } else if (expectedNextRoundBet >= MIN_SERVER_BET) {
                        currentRoundBaseBet = expectedNextRoundBet;
                    }
                    balanceBeforeRound = -1.0;
                }
                recordCompletedRound(mc, cfg, snap);
                roundRecorded = true;
                roundInProgress = false;
                awaitingNewRound = false;
                lastFinishedCardsSig = snap.cardsSignature();
                lastClickedPlayCardsSig = "";
                lastPlayClickMs = 0L;
            }
        }

        // Jika dalam mode Manual (kecuali sedang menuntaskan pendingExitAfterSurrender), jangan klik otomatis
        if (manualOverride && !pendingExitAfterSurrender) {
            return;
        }

        // Cegah klik ganda pada state meja yang sama sebelum server merespons
        if (snap.fingerprint().equals(lastClickedFingerprint) && now < clickRetryAfterMs) {
            return;
        }

        // Prioritas 1: Pending Exit setelah klik Surrender
        if (pendingExitAfterSurrender) {
            if (snap.slotExitTable() >= 0) {
                if (waitHumanDelay(now, 250, 480)) {
                    clickSlot(mc, menu, snap.slotExitTable());
                    lastClickedFingerprint = snap.fingerprint();
                    clickRetryAfterMs = now + 2000L;
                    stopSession(mc, "✦ BJ Mode: Surrender selesai & keluar meja.", 0xFF99EEFF);
                }
            }
            return;
        }

        // Prioritas 2: Giliran Pemain (eksekusi keputusan Exact EV Solver)
        if (snap.isPlayerTurn()) {
            if (latestDecision == null) {
                return;
            }
            // Anti-flicker: cegah klik ganda (misal SURRENDER -> HIT) saat tombol berkedip selama server memproses klik
            if (snap.cardsSignature().equals(lastClickedPlayCardsSig) && (now - lastPlayClickMs) < 2200L) {
                return;
            }
            if (!waitHumanDelay(now, cfg.bjClickDelayMinMs, cfg.bjClickDelayMaxMs)) {
                return;
            }

            int targetSlot = resolveSlotForAction(latestDecision.action(), snap);
            if (targetSlot < 0) {
                return;
            }

            playerTookActionThisRound = true;
            if (targetSlot == snap.slotDouble()) {
                doubledThisRound = true;
            } else if (targetSlot == snap.slotSurrender()) {
                surrenderedThisRound = true;
            }

            clickSlot(mc, menu, targetSlot);
            lastClickedFingerprint = snap.fingerprint();
            lastClickedPlayCardsSig = snap.cardsSignature();
            lastPlayClickMs = now;
            clickRetryAfterMs = now + 2200L;
            scheduledActionMs = 0L;
            statusText = "Aksi: " + latestDecision.action().label;
            appendLog(String.format(
                    "R#%d MOVE=%s (%s) | P=%s D=%s | EV[ST=%s HT=%s DB=%s SR=%s] | Bet=$%d",
                    roundsPlayed + 1, latestDecision.action().label, latestDecision.reason(),
                    formatCards(snap.playerCards()), formatCards(snap.dealerCards()),
                    BlackjackStrategy.formatEvPct(latestDecision.evStand()),
                    BlackjackStrategy.formatEvPct(latestDecision.evHit()),
                    BlackjackStrategy.formatEvPct(latestDecision.evDouble()),
                    BlackjackStrategy.formatEvPct(latestDecision.evSurrender()),
                    currentRoundBaseBet
            ), false);
            return;
        }

        // Prioritas 3: Ronde Selesai -> cek Exit Next Round, Risk Guard, atau lanjut via tombol GUI!
        if (snap.isRoundFinished()) {
            // Pastikan hasil & profit ronde sudah tercatat (melewati jendela stabilitas 150ms) sebelum ambil keputusan lanjut!
            if (!roundRecorded) {
                return;
            }
            if (!waitHumanDelay(now, cfg.bjRoundDelayMinMs, cfg.bjRoundDelayMaxMs)) {
                return;
            }

            // A. Exit di permainan selanjutnya
            if (exitNextRound) {
                if (snap.slotExitTable() >= 0) {
                    clickSlot(mc, menu, snap.slotExitTable());
                    lastClickedFingerprint = snap.fingerprint();
                    clickRetryAfterMs = now + 2000L;
                    stopSession(mc, "✦ BJ Mode: Selesai & keluar meja sesuai permintaan.", 0xFF99EEFF);
                }
                return;
            }

            // B. Risk Management Guard (Target Profit / Stop Loss / Saldo Minimal / Max Ronde)
            String stopReason = evaluateRiskGuards(cfg);
            if (stopReason != null) {
                if (snap.slotExitTable() >= 0) {
                    clickSlot(mc, menu, snap.slotExitTable());
                    lastClickedFingerprint = snap.fingerprint();
                    clickRetryAfterMs = now + 2000L;
                }
                // CHANGED: If Auto-Loop is ON and stop was triggered by a win target -> schedule next session automatically!
                if (isLoopableWinStop(cfg.bjAutoLoop, stopReason, sessionProfit)) {
                    int finishedNum = this.loopSessionNumber;
                    this.loopCompletedWins++;
                    this.loopCumulativeProfit += this.sessionProfit;
                    this.loopSessionNumber = finishedNum + 1;
                    int delaySec = Math.max(2, cfg.bjLoopDelaySec);
                    this.loopNextSessionStartMs = now + delaySec * 1000L;
                    if (mc.screen != null) {
                        this.ignoredClosingScreen = mc.screen;
                    }
                    this.sessionOpen = false;
                    this.manualOverride = false;
                    this.exitNextRound = false;
                    this.pendingExitAfterSurrender = false;
                    this.relaunchPending = false;
                    this.switchingBetInGui = false;
                    this.chipClickedAwaitingTable = false;
                    this.awaitingNewRound = false;
                    this.lastSolvedFingerprint = "";
                    this.state = BotState.WAITING_LOOP_NEXT_SESSION;
                    this.lastLoopSummary = "Sesi #" + finishedNum + " (" + formatSignedMoney(sessionProfit) + ")";
                    this.statusText = "Loop #" + loopSessionNumber + " dalam " + delaySec + "s";
                    appendLog("=== BJ LOOP SESI #" + finishedNum + " WIN (" + formatSignedMoney(sessionProfit)
                            + ") | Total Loop=" + formatSignedMoney(loopCumulativeProfit)
                            + " -> Sesi #" + loopSessionNumber + " dalam " + delaySec + "s ===", false);
                    showToast("✦ BJ Loop: Sesi #" + finishedNum + " target tercapai (" + formatSignedMoney(sessionProfit)
                            + ")! Mulai Sesi #" + loopSessionNumber + " dalam " + delaySec + "s...", 0xFF55FF88, 5000L);
                    return;
                }
                int color = (stopReason.contains("Target Profit")
                        || (stopReason.contains("Trailing Stop") && sessionProfit >= 0.0))
                        ? 0xFF55FF88 : 0xFFFF6666;
                stopSession(mc, stopReason, color);
                return;
            }

            // C. Transisi Ronde Cepat 100% di dalam GUI (MAIN LAGI / 2x TARUHAN / GANTI TARUHAN)
            long fallbackTableBet = (currentRoundBaseBet >= MIN_SERVER_BET) ? currentRoundBaseBet : cfg.bjBaseBet;
            long effectivePlayAgainBet = (snap.playAgainBet() >= MIN_SERVER_BET) ? snap.playAgainBet() : fallbackTableBet;
            long effectiveDoubleBet = (snap.doubleBetAmount() >= MIN_SERVER_BET) ? snap.doubleBetAmount() : (effectivePlayAgainBet * 2L);
            long desiredBet = clampBet(nextPlannedBet, cfg.bjMaxBet);
            if (lastKnownBalance >= 0.0 && desiredBet > lastKnownBalance) {
                desiredBet = clampBet(cfg.bjBaseBet, cfg.bjMaxBet);
                this.nextPlannedBet = desiredBet;
                if (desiredBet > lastKnownBalance) {
                    if (snap.slotExitTable() >= 0) {
                        clickSlot(mc, menu, snap.slotExitTable());
                    }
                    stopSession(mc, "✦ BJ Mode berhenti: Saldo tidak cukup untuk bet $" + formatMoney(desiredBet) + "!", 0xFFFF6666);
                    return;
                }
            }

            if (desiredBet == effectivePlayAgainBet && snap.slotPlayAgain() >= 0) {
                // 1. Bet cocok persis dengan lore tombol MAIN LAGI -> langsung klik!
                this.awaitingNewRound = true;
                this.expectedNextRoundBet = desiredBet;
                clickSlot(mc, menu, snap.slotPlayAgain());
                lastClickedFingerprint = snap.fingerprint();
                clickRetryAfterMs = now + 2400L;
                scheduledActionMs = 0L;
                statusText = "Main lagi ($" + formatMoney(desiredBet) + ")";
            } else if (desiredBet == effectiveDoubleBet && snap.slotDoubleBet() >= 0) {
                // 2. Bet naik 2x -> langsung klik 2x TARUHAN!
                this.awaitingNewRound = true;
                this.expectedNextRoundBet = desiredBet;
                clickSlot(mc, menu, snap.slotDoubleBet());
                lastClickedFingerprint = snap.fingerprint();
                clickRetryAfterMs = now + 2400L;
                scheduledActionMs = 0L;
                statusText = "2x Taruhan ($" + formatMoney(desiredBet) + ")";
            } else if (isGuiChipPreset(desiredBet) && snap.slotChangeBet() >= 0) {
                // 3. Bet turun/reset ke salah satu chip GUI ($100/$500/$1k/$5k/$25k/$100k) -> GANTI TARUHAN di GUI!
                this.switchingBetInGui = true;
                this.awaitingNewRound = true;
                this.expectedNextRoundBet = desiredBet;
                this.nextPlannedBet = desiredBet;
                clickSlot(mc, menu, snap.slotChangeBet());
                lastClickedFingerprint = snap.fingerprint();
                clickRetryAfterMs = now + 2400L;
                scheduledActionMs = 0L;
                statusText = "Ganti chip -> $" + formatMoney(desiredBet);
            } else if (snap.slotExitTable() >= 0) {
                // 4. Fallback HANYA untuk nominal kustom non-chip (misal $300 / $15.000) yang harus di-reset
                this.relaunchPending = true;
                this.pendingBetToSend = desiredBet;
                clickSlot(mc, menu, snap.slotExitTable());
                lastClickedFingerprint = snap.fingerprint();
                clickRetryAfterMs = now + 2400L;
                scheduledActionMs = 0L;
                statusText = "Reset bet kustom -> $" + formatMoney(desiredBet);
            } else if (snap.slotPlayAgain() >= 0) {
                clickSlot(mc, menu, snap.slotPlayAgain());
                lastClickedFingerprint = snap.fingerprint();
                clickRetryAfterMs = now + 2400L;
                scheduledActionMs = 0L;
            }
        }
    }

    // ==================== ROUND RESULT & BET PROGRESSION ====================
    private void recordCompletedRound(Minecraft mc, ModConfig cfg, TableSnapshot snap) {
        // Auto-deteksi dealer H17: bila dealer punya >= 3 kartu dan 2 kartu pertamanya Soft 17 (A + 6)
        if ("AUTO".equals(cfg.bjDealerRule) && snap.dealerCards().size() >= 3) {
            List<BlackjackStrategy.Card> firstTwo = snap.dealerCards().subList(0, 2);
            BlackjackStrategy.HandInfo d2 = BlackjackStrategy.evaluateHand(firstTwo);
            if (d2.soft() && d2.total() == 17 && !autoDetectedH17) {
                this.autoDetectedH17 = true;
                appendLog("[RULE_DETECT] Dealer menarik kartu di Soft 17 -> otomatis pindah ke H17!", false);
            }
        }

        BlackjackStrategy.HandInfo pHand = !snap.playerCards().isEmpty()
                ? BlackjackStrategy.evaluateHand(snap.playerCards())
                : new BlackjackStrategy.HandInfo(snap.playerScoreFallback(), false, 2, false, snap.playerScoreFallback() > 21);
        BlackjackStrategy.HandInfo dHand = !snap.dealerCards().isEmpty()
                ? BlackjackStrategy.evaluateHand(snap.dealerCards())
                : new BlackjackStrategy.HandInfo(snap.dealerScoreFallback(), false, 2, false, snap.dealerScoreFallback() > 21);

        // Auto-deteksi No-Peek (Early Surrender): jika pemain sempat mengambil aksi lalu dealer baru membuka Natural BJ!
        if ("AUTO".equals(cfg.bjDealerPeekRule) && playerTookActionThisRound && dHand.naturalBlackjack() && !autoDetectedNoPeek) {
            this.autoDetectedNoPeek = true;
            appendLog("[RULE_DETECT] Dealer membuka Natural BJ setelah giliran pemain -> otomatis pindah ke No-Peek!", false);
        }

        // Deteksi fallback jika user klik Surrender / Double secara manual lewat teks banner hasil di slot 22
        String resLower = snap.resultBannerText().toLowerCase(Locale.ROOT);
        if (!surrenderedThisRound && (resLower.contains("surrender") || resLower.contains("menyerah"))) {
            surrenderedThisRound = true;
        }
        if (!doubledThisRound && (resLower.contains("double") || resLower.contains("gandakan"))) {
            doubledThisRound = true;
        }

        long baseBet = (currentRoundBaseBet >= MIN_SERVER_BET)
                ? currentRoundBaseBet
                : (snap.activeBet() >= MIN_SERVER_BET ? snap.activeBet() : cfg.bjBaseBet);
        long effectiveBet = doubledThisRound ? (baseBet * 2L) : baseBet;

        RoundOutcome outcome;
        double deltaProfit;

        if (surrenderedThisRound) {
            outcome = RoundOutcome.SURRENDER;
            deltaProfit = -(baseBet * 0.5);
            surrenders++;
        } else if (pHand.bust()) {
            outcome = RoundOutcome.LOSS;
            deltaProfit = -effectiveBet;
            losses++;
        } else if (pHand.naturalBlackjack() && !dHand.naturalBlackjack()) {
            outcome = RoundOutcome.BLACKJACK;
            deltaProfit = baseBet * 1.5;
            blackjacks++;
            wins++;
        } else if (dHand.naturalBlackjack() && !pHand.naturalBlackjack()) {
            outcome = RoundOutcome.LOSS;
            deltaProfit = -effectiveBet;
            losses++;
        } else if (dHand.bust() || pHand.total() > dHand.total()) {
            outcome = RoundOutcome.WIN;
            deltaProfit = effectiveBet;
            wins++;
        } else if (pHand.total() < dHand.total()) {
            outcome = RoundOutcome.LOSS;
            deltaProfit = -effectiveBet;
            losses++;
        } else {
            outcome = RoundOutcome.PUSH;
            deltaProfit = 0.0;
            pushes++;
        }

        // balanceBeforeRound dibaca setelah baseBet dipotong di awal ronde -> saldo sebelum taruhan = balanceBeforeRound + baseBet
        if (balanceBeforeRound >= 0.0 && snap.vaultBalance() >= 0.0) {
            double observedNetProfit = snap.vaultBalance() - (balanceBeforeRound + baseBet);
            if (Math.abs(observedNetProfit - deltaProfit) <= Math.max(2.0, effectiveBet * 0.15)
                    && Math.abs(observedNetProfit - deltaProfit) > 0.5) {
                deltaProfit = observedNetProfit;
            }
        }

        roundsPlayed++;
        sessionProfit += deltaProfit;
        if (sessionProfit > peakSessionProfit) {
            peakSessionProfit = sessionProfit;
        }
        lastOutcome = outcome;

        // Perbarui estimasi saldo secara langsung setelah ronde selesai (re-sync otomatis dari Vault pada ronde berikutnya)
        if (snap.vaultBalance() >= 0.0) {
            this.lastKnownBalance = snap.vaultBalance();
        } else if (balanceBeforeRound >= 0.0) {
            this.lastKnownBalance = Math.max(0.0, balanceBeforeRound + baseBet + deltaProfit);
        } else if (lastKnownBalance >= 0.0) {
            this.lastKnownBalance = Math.max(0.0, lastKnownBalance + deltaProfit);
        }

        // Perbarui profil belajar per-server + per-tier secara real-time (Auto & Manual)
        BlackjackProfile targetProf = ensureProfileLoaded(mc, baseBet);
        if (targetProf != null && snap.playerCards().size() >= 2 && snap.dealerCards().size() >= 2) {
            targetProf.recordRound(snap.playerCards(), snap.dealerCards(), surrenderedThisRound, playerTookActionThisRound);
            targetProf.save();
        }

        // CHANGED: Record round outcome into persistent lifetime + per-tier + session BlackjackStats
        String roundTier = BlackjackProfile.resolveBetTier(baseBet);
        bjStats.recordRound(
                roundTier,
                outcome == RoundOutcome.WIN || outcome == RoundOutcome.BLACKJACK,
                outcome == RoundOutcome.LOSS,
                outcome == RoundOutcome.PUSH,
                outcome == RoundOutcome.BLACKJACK,
                outcome == RoundOutcome.SURRENDER,
                doubledThisRound,
                effectiveBet,
                deltaProfit
        );
        bjStats.save();

        this.nextPlannedBet = computeNextBet(cfg, baseBet, outcome);

        appendLog(String.format(
                "R#%d RESULT=%s (%s) | P=%s(%d) D=%s(%d) | Bet=$%d -> Next=$%d | Profit=%s",
                roundsPlayed, outcome.name(), formatSignedMoney(deltaProfit),
                formatCards(snap.playerCards()), pHand.total(),
                formatCards(snap.dealerCards()), dHand.total(),
                effectiveBet, nextPlannedBet, formatSignedMoney(sessionProfit)
        ), false);
    }

    private long computeNextBet(ModConfig cfg, long lastBaseBet, RoundOutcome outcome) {
        long base = clampBet(cfg.bjBaseBet, cfg.bjMaxBet);
        long maxB = clampBet(cfg.bjMaxBet, MAX_SERVER_BET);
        if (maxB < base) maxB = base;

        return switch (cfg.bjBetMode) {
            case "MARTINGALE" -> {
                if (outcome == RoundOutcome.LOSS || outcome == RoundOutcome.SURRENDER) {
                    yield clampBet(lastBaseBet * 2L, maxB);
                } else if (outcome == RoundOutcome.PUSH) {
                    yield clampBet(lastBaseBet, maxB);
                } else {
                    yield base;
                }
            }
            case "PAROLI" -> {
                if (outcome == RoundOutcome.WIN || outcome == RoundOutcome.BLACKJACK) {
                    paroliStreak++;
                    if (paroliStreak >= 3) {
                        paroliStreak = 0;
                        yield base;
                    }
                    yield clampBet(lastBaseBet * 2L, maxB);
                } else if (outcome == RoundOutcome.PUSH) {
                    yield clampBet(lastBaseBet, maxB);
                } else {
                    paroliStreak = 0;
                    yield base;
                }
            }
            default -> base; // FLAT
        };
    }

    private String evaluateRiskGuards(ModConfig cfg) {
        if (cfg.bjStopWin > 0 && sessionProfit >= cfg.bjStopWin) {
            return "✦ BJ Mode selesai: Target Profit $" + formatMoney(cfg.bjStopWin) + " tercapai!";
        }
        if (cfg.bjTrailingStart > 0 && cfg.bjTrailingDrop > 0 && peakSessionProfit >= cfg.bjTrailingStart) {
            double dropFromPeak = peakSessionProfit - sessionProfit;
            if (dropFromPeak >= cfg.bjTrailingDrop) {
                return "✦ BJ Mode selesai: Trailing Stop mengunci profit "
                        + formatSignedMoney(sessionProfit)
                        + " (Peak +$" + formatMoney(Math.round(peakSessionProfit)) + ")!";
            }
        }
        if (cfg.bjStopLoss > 0 && sessionProfit <= -cfg.bjStopLoss) {
            return "✦ BJ Mode berhenti: Batas Rugi -$" + formatMoney(cfg.bjStopLoss) + " tercapai!";
        }
        if (cfg.bjMaxRounds > 0 && roundsPlayed >= cfg.bjMaxRounds) {
            return "✦ BJ Mode selesai: Batas " + cfg.bjMaxRounds + " ronde tercapai.";
        }
        if (cfg.bjMinBalance > 0 && lastKnownBalance >= 0.0 && (lastKnownBalance - nextPlannedBet) < cfg.bjMinBalance) {
            return "✦ BJ Mode berhenti: Saldo mendekati batas minimal $" + formatMoney(cfg.bjMinBalance) + "!";
        }
        return null;
    }

    // ==================== PARSERS (MEJA BLACKJACK & PILIH TARUHAN) ====================
    private Map<Long, Integer> parseChipPickerSlots(AbstractContainerMenu menu) {
        Map<Long, Integer> chips = new LinkedHashMap<>();
        int limit = Math.min(27, menu.slots.size());
        for (int i = 0; i < limit; i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (st.isEmpty()) continue;
            String name = stripFormatting(st.getHoverName().getString()).trim();
            long chipAmount = 0L;
            if (name.toLowerCase(Locale.ROOT).contains("chip")) {
                chipAmount = parseLongMoney(name);
            }
            if (chipAmount < MIN_SERVER_BET) {
                // Fallback berdasarkan item chip resmi server
                if (st.is(Items.GOLD_NUGGET)) chipAmount = 100L;
                else if (st.is(Items.GOLD_INGOT)) chipAmount = 500L;
                else if (st.is(Items.GOLD_BLOCK)) chipAmount = 1_000L;
                else if (st.is(Items.EMERALD)) chipAmount = 5_000L;
                else if (st.is(Items.DIAMOND)) chipAmount = 25_000L;
                else if (st.is(Items.NETHER_STAR)) chipAmount = 100_000L;
            }
            if (chipAmount >= MIN_SERVER_BET) {
                chips.put(chipAmount, i);
            }
        }
        return chips;
    }

    private TableSnapshot parseTableSnapshot(AbstractContainerMenu menu) {
        int containerSlots = Math.min(54, menu.slots.size());
        List<BlackjackStrategy.Card> dealerCards = new ArrayList<>();
        List<BlackjackStrategy.Card> playerCards = new ArrayList<>();
        boolean dealerHasHoleCard = false;

        // Baris Dealer: slot 9..17
        for (int i = 9; i <= 17 && i < containerSlots; i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (st.isEmpty()) continue;
            if (st.is(Items.BOOK)) {
                dealerHasHoleCard = true;
            } else if (st.is(Items.PAPER)) {
                BlackjackStrategy.Card c = parseCardStack(st);
                if (c != null) {
                    dealerCards.add(c);
                }
            }
        }

        // Baris Pemain: slot 27..35
        for (int i = 27; i <= 35 && i < containerSlots; i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (st.isEmpty()) continue;
            if (st.is(Items.PAPER)) {
                BlackjackStrategy.Card c = parseCardStack(st);
                if (c != null) {
                    playerCards.add(c);
                }
            }
        }

        int dealerScoreFallback = (4 < containerSlots) ? parseScoreFromItem(menu.getSlot(4).getItem()) : 0;
        int playerScoreFallback = (40 < containerSlots) ? parseScoreFromItem(menu.getSlot(40).getItem()) : 0;
        long activeBet = 0L;
        double vaultBalance = -1.0;

        StringBuilder bannerBuf = new StringBuilder();
        if (22 < containerSlots) {
            ItemStack infoSt = menu.getSlot(22).getItem();
            if (!infoSt.isEmpty()) {
                bannerBuf.append(stripFormatting(infoSt.getHoverName().getString()).trim());
                for (String line : getCleanLoreLines(infoSt)) {
                    bannerBuf.append(' ').append(line);
                    String lower = line.toLowerCase(Locale.ROOT);
                    if (lower.contains("taruhan aktif") || lower.contains("taruhan:")) {
                        long v = parseLongMoney(line);
                        if (v >= MIN_SERVER_BET) activeBet = v;
                    } else if (lower.contains("saldo")) {
                        double bal = parseDoubleMoney(line);
                        if (bal >= 0.0) vaultBalance = bal;
                    }
                }
            }
        }
        String resultBannerText = bannerBuf.toString();

        int slotHit = -1;
        int slotStand = -1;
        int slotDouble = -1;
        int slotSurrender = -1;
        int slotPlayAgain = -1;
        int slotDoubleBet = -1;
        int slotChangeBet = -1;
        int slotExitTable = -1;
        long playAgainBet = 0L;
        long doubleBetAmount = 0L;

        for (int i = 45; i < containerSlots; i++) {
            ItemStack st = menu.getSlot(i).getItem();
            if (st.isEmpty()) continue;
            // Lewati kaca dekorasi border agar nama seperti "White Stained Glass Pane" tidak pernah salah cocok dengan "HIT"!
            if (st.is(Items.LIME_STAINED_GLASS_PANE) || st.is(Items.GRAY_STAINED_GLASS_PANE)
                    || st.is(Items.ORANGE_STAINED_GLASS_PANE) || st.is(Items.WHITE_STAINED_GLASS_PANE)
                    || st.is(Items.BLACK_STAINED_GLASS_PANE) || st.is(Items.RED_STAINED_GLASS_PANE)
                    || st.is(Items.GREEN_STAINED_GLASS_PANE)) {
                continue;
            }
            String name = stripFormatting(st.getHoverName().getString()).toUpperCase(Locale.ROOT).trim();

            if (st.is(Items.LIME_CONCRETE) || HIT_WORD_PATTERN.matcher(name).find()) {
                slotHit = i;
            } else if (st.is(Items.RED_CONCRETE) || name.contains("STAND")) {
                slotStand = i;
            } else if (st.is(Items.GOLD_BLOCK) || name.contains("DOUBLE DOWN")) {
                slotDouble = i;
            } else if (st.is(Items.ORANGE_CONCRETE) || name.contains("SURRENDER")) {
                slotSurrender = i;
            } else if (st.is(Items.EMERALD_BLOCK) || name.contains("MAIN LAGI")) {
                slotPlayAgain = i;
                for (String line : getCleanLoreLines(st)) {
                    long v = parseLongMoney(line);
                    if (v >= MIN_SERVER_BET) {
                        playAgainBet = v;
                        if (activeBet <= 0L) activeBet = v;
                        break;
                    }
                }
            } else if (st.is(Items.DIAMOND_BLOCK) || name.contains("2X TARUHAN")) {
                slotDoubleBet = i;
                for (String line : getCleanLoreLines(st)) {
                    long v = parseLongMoney(line);
                    if (v >= MIN_SERVER_BET) {
                        doubleBetAmount = v;
                        break;
                    }
                }
            } else if (st.is(Items.GOLD_INGOT) || name.contains("GANTI TARUHAN")) {
                slotChangeBet = i;
            } else if (st.is(Items.BARRIER) || name.contains("KELUAR MEJA")) {
                slotExitTable = i;
            }
        }

        StringBuilder cardsSig = new StringBuilder();
        cardsSig.append("D:");
        for (BlackjackStrategy.Card c : dealerCards) cardsSig.append(c.key()).append(',');
        cardsSig.append(dealerHasHoleCard ? "?" : "").append("|P:");
        for (BlackjackStrategy.Card c : playerCards) cardsSig.append(c.key()).append(',');
        String cardsSignature = cardsSig.toString();

        StringBuilder fp = new StringBuilder(cardsSignature);
        fp.append("|B:").append(slotHit).append(',').append(slotStand).append(',')
                .append(slotDouble).append(',').append(slotSurrender).append(',')
                .append(slotPlayAgain).append(',').append(slotDoubleBet).append(',')
                .append(slotChangeBet).append(',').append(slotExitTable);

        return new TableSnapshot(
                dealerCards, playerCards, dealerHasHoleCard,
                dealerScoreFallback, playerScoreFallback,
                activeBet, vaultBalance,
                slotHit, slotStand, slotDouble, slotSurrender,
                slotPlayAgain, slotDoubleBet, slotChangeBet, slotExitTable,
                playAgainBet, doubleBetAmount,
                resultBannerText, cardsSignature, fp.toString()
        );
    }

    private BlackjackStrategy.Card parseCardStack(ItemStack stack) {
        String name = stripFormatting(stack.getHoverName().getString()).trim();
        List<String> lore = getCleanLoreLines(stack);

        String suit = detectSuit(name);
        if (suit.isEmpty()) {
            for (String line : lore) {
                suit = detectSuit(line);
                if (!suit.isEmpty()) break;
            }
        }

        String rank = "";
        Matcher rm = RANK_PATTERN.matcher(name.toUpperCase(Locale.ROOT));
        if (rm.find()) {
            rank = rm.group(1);
        }

        int value = rankToValue(rank);
        if (value <= 0) {
            for (String line : lore) {
                String lower = line.toLowerCase(Locale.ROOT);
                if (lower.contains("nilai")) {
                    if (lower.contains("11")) {
                        value = 11;
                        rank = "A";
                    } else {
                        int parsed = (int) parseLongMoney(line);
                        if (parsed >= 2 && parsed <= 10) {
                            value = parsed;
                            rank = String.valueOf(parsed);
                        }
                    }
                    break;
                }
            }
        }

        if (value <= 0) {
            return null;
        }
        if (rank.isEmpty()) {
            rank = (value == 11) ? "A" : String.valueOf(value);
        }
        String key = rank + (suit.isEmpty() ? "?" : suit);
        return new BlackjackStrategy.Card(rank, suit, value, key);
    }

    private int resolveSlotForAction(BlackjackStrategy.Action action, TableSnapshot snap) {
        return switch (action) {
            case HIT -> snap.slotHit();
            case STAND -> snap.slotStand();
            case DOUBLE -> (snap.slotDouble() >= 0) ? snap.slotDouble() : snap.slotHit();
            case SURRENDER -> (snap.slotSurrender() >= 0) ? snap.slotSurrender() : snap.slotHit();
        };
    }

    private boolean waitHumanDelay(long now, int minMs, int maxMs) {
        int lo = Math.max(80, Math.min(minMs, maxMs));
        int hi = Math.max(lo, Math.max(minMs, maxMs));
        if (scheduledActionMs == 0L) {
            long wait = lo + (hi > lo ? random.nextInt(hi - lo + 1) : 0);
            scheduledActionMs = now + wait;
            return false;
        }
        return now >= scheduledActionMs;
    }

    private void clickSlot(Minecraft mc, AbstractContainerMenu menu, int slotIndex) {
        if (mc.gameMode == null || mc.player == null || slotIndex < 0 || slotIndex >= menu.slots.size()) {
            return;
        }
        mc.gameMode.handleContainerInput(menu.containerId, slotIndex, 0, ContainerInput.PICKUP, mc.player);
    }

    private void sendBlackjackCommand(Minecraft mc, long bet) {
        if (mc.player == null || mc.player.connection == null) {
            return;
        }
        long safeBet = Math.max(MIN_SERVER_BET, Math.min(MAX_SERVER_BET, bet));
        mc.player.connection.sendCommand("blackjack " + safeBet);
    }

    private void resetSessionStatistics(long baseBet) {
        // CHANGED: Reset transient session bucket in BlackjackStats alongside session counters
        this.bjStats.resetSession();
        this.roundsPlayed = 0;
        this.wins = 0;
        this.losses = 0;
        this.pushes = 0;
        this.blackjacks = 0;
        this.surrenders = 0;
        this.sessionProfit = 0.0;
        this.peakSessionProfit = 0.0;
        this.lastKnownBalance = -1.0;
        this.balanceBeforeRound = -1.0;
        this.lastOutcome = RoundOutcome.NONE;
        this.paroliStreak = 0;
        this.autoDetectedH17 = false;
        this.autoDetectedNoPeek = false;
        long safeInit = Math.max(MIN_SERVER_BET, Math.min(MAX_SERVER_BET, baseBet));
        this.nextPlannedBet = safeInit;
        this.expectedNextRoundBet = safeInit;
        this.currentRoundBaseBet = safeInit;
    }

    // ==================== GETTERS FOR OVERLAY & HUD ====================
    public boolean isBlackjackScreen(Screen screen) {
        if (screen != null && screen == ignoredClosingScreen) {
            return false;
        }
        return getActiveBlackjackScreen(screen) != null;
    }

    // CHANGED: Allows AfkGuardManager to recognize both Blackjack table and Chip Picker screens as legitimate
    public boolean isBlackjackOrChipScreen(Screen screen) {
        return getActiveBlackjackScreen(screen) != null || getActiveChipPickerScreen(screen) != null;
    }

    private AbstractContainerScreen<?> getActiveBlackjackScreen(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> cs)) {
            return null;
        }
        if (cs.getMenu() == null) {
            return null;
        }
        // Container 6 baris (54 slot meja + 36 slot inventory player = 90 slot total)
        int sz = cs.getMenu().slots.size();
        if (sz < 90) {
            return null;
        }
        String title = stripFormatting(cs.getTitle().getString()).toUpperCase(Locale.ROOT);
        if (title.contains("BLACKJACK") && !title.contains("PILIH TARUHAN")) {
            return cs;
        }
        return null;
    }

    private AbstractContainerScreen<?> getActiveChipPickerScreen(Screen screen) {
        if (!(screen instanceof AbstractContainerScreen<?> cs)) {
            return null;
        }
        if (cs.getMenu() == null) {
            return null;
        }
        // Container 3 baris (27 slot chip + 36 slot inventory player = 63 slot total)
        int sz = cs.getMenu().slots.size();
        String title = stripFormatting(cs.getTitle().getString()).toUpperCase(Locale.ROOT);
        if (title.contains("BLACKJACK") && (title.contains("PILIH TARUHAN") || (sz >= 63 && sz < 90))) {
            return cs;
        }
        return null;
    }

    public boolean isSessionActive() {
        return state != BotState.IDLE || pendingReconnectLoopResume || pausedByAfkGuard;
    }

    public boolean isWaitingGuiOpen() {
        return state == BotState.WAITING_GUI_OPEN || state == BotState.WAITING_RELAUNCH || state == BotState.WAITING_LOOP_NEXT_SESSION;
    }

    public boolean isManualOverride() {
        return manualOverride;
    }

    public boolean isExitNextRound() {
        return exitNextRound;
    }

    public boolean isPendingExitAfterSurrender() {
        return pendingExitAfterSurrender;
    }

    public BotState getState() {
        return state;
    }

    public TableSnapshot getLatestSnapshot() {
        return latestSnapshot;
    }

    public BlackjackStrategy.Decision getLatestDecision() {
        return latestDecision;
    }

    public boolean resolveEffectiveInfiniteDeck(ModConfig cfg) {
        if ("SINGLE".equals(cfg.bjDeckModel)) return false;
        if ("INFINITE".equals(cfg.bjDeckModel)) return true;
        return activeProfile == null || activeProfile.inferredInfiniteDeck();
    }

    public boolean resolveEffectiveH17(ModConfig cfg) {
        if ("H17".equals(cfg.bjDealerRule)) return true;
        if ("S17".equals(cfg.bjDealerRule)) return false;
        if (autoDetectedH17) return true;
        return activeProfile != null && activeProfile.inferredH17();
    }

    public boolean resolveEffectiveDealerPeeks(ModConfig cfg) {
        if ("PEEK".equals(cfg.bjDealerPeekRule)) return true;
        if ("NO_PEEK".equals(cfg.bjDealerPeekRule)) return false;
        if (autoDetectedNoPeek) return false;
        return activeProfile == null || activeProfile.inferredDealerPeeks();
    }

    public int getRoundsPlayed() {
        return roundsPlayed;
    }

    public int getWins() {
        return wins;
    }

    public int getLosses() {
        return losses;
    }

    public int getPushes() {
        return pushes;
    }

    public int getBlackjacks() {
        return blackjacks;
    }

    public int getSurrenders() {
        return surrenders;
    }

    public double getSessionProfit() {
        return sessionProfit;
    }

    public double getPeakSessionProfit() {
        return peakSessionProfit;
    }

    public boolean isTrailingStopArmed(ModConfig cfg) {
        return cfg.bjTrailingStart > 0 && cfg.bjTrailingDrop > 0 && peakSessionProfit >= cfg.bjTrailingStart;
    }

    public double getTrailingStopFloor(ModConfig cfg) {
        return peakSessionProfit - cfg.bjTrailingDrop;
    }

    public double getLastKnownBalance() {
        return lastKnownBalance;
    }

    public long getNextPlannedBet() {
        return nextPlannedBet;
    }

    public long getCurrentTableBet() {
        if (latestSnapshot != null && latestSnapshot.activeBet() >= MIN_SERVER_BET) {
            return latestSnapshot.activeBet();
        }
        return currentRoundBaseBet;
    }

    public RoundOutcome getLastOutcome() {
        return lastOutcome;
    }

    public String getStatusText() {
        return statusText;
    }

    public String getHudBanner() {
        if (pausedByAfkGuard && ModConfig.get().bjAutoLoop) {
            return "⏸ BJ LOOP: Dijeda AFK Guard (Sesi #" + loopSessionNumber + " menunggu area aman)...";
        }
        if (pendingReconnectLoopResume && ModConfig.get().bjAutoLoop) {
            long rem = (reconnectWorldReadyMs == 0L) ? 4L
                    : Math.max(0L, (3500L - (System.currentTimeMillis() - reconnectWorldReadyMs) + 999L) / 1000L);
            return "🔄 BJ LOOP: Auto-resume sesi #" + loopSessionNumber + " dalam " + rem + "s...";
        }
        if (state == BotState.WAITING_LOOP_NEXT_SESSION) {
            long remSec = Math.max(0L, (loopNextSessionStartMs - System.currentTimeMillis() + 999L) / 1000L);
            return "🔄 BJ LOOP: " + lastLoopSummary + " -> Sesi #" + loopSessionNumber
                    + " dalam " + remSec + "s (Total: " + formatSignedMoney(loopCumulativeProfit) + ")";
        }
        if (state == BotState.WAITING_GUI_OPEN) {
            long sec = Math.max(0L, (System.currentTimeMillis() - guiWaitStartMs) / 1000L);
            String loopTag = ModConfig.get().bjAutoLoop ? (" [Loop #" + loopSessionNumber + "]") : "";
            return "⏳ BJ MODE" + loopTag + ": Menunggu Meja Blackjack (" + sec + "s)...";
        }
        if (state == BotState.WAITING_RELAUNCH) {
            return "⏳ BJ MODE: Ganti bet ke $" + formatMoney(pendingBetToSend) + "...";
        }
        return "";
    }

    public String getActiveHudToast() {
        if (hudToastText.isEmpty() || System.currentTimeMillis() > hudToastUntilMs) {
            return "";
        }
        return hudToastText;
    }

    public int getActiveHudToastAccent() {
        return hudToastAccent;
    }

    private void showToast(String text, int accent, long durationMs) {
        this.hudToastText = text;
        this.hudToastAccent = accent;
        this.hudToastUntilMs = System.currentTimeMillis() + durationMs;
    }

    // ==================== PARSING & FORMATTING HELPERS ====================
    private static List<String> getCleanLoreLines(ItemStack stack) {
        List<String> result = new ArrayList<>();
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            for (Component c : lore.lines()) {
                result.add(stripFormatting(c.getString()).trim());
            }
        }
        return result;
    }

    private static String stripFormatting(String s) {
        if (s == null) return "";
        return FORMATTING_PATTERN.matcher(s).replaceAll("");
    }

    private static String detectSuit(String text) {
        if (text == null) return "";
        String lower = text.toLowerCase(Locale.ROOT);
        if (text.contains("♥") || text.contains("❤") || lower.contains("heart")) return "♥";
        if (text.contains("♦") || lower.contains("diamond")) return "♦";
        if (text.contains("♣") || lower.contains("club")) return "♣";
        if (text.contains("♠") || lower.contains("spade")) return "♠";
        return "";
    }

    private static int rankToValue(String rank) {
        if (rank == null || rank.isEmpty()) return 0;
        return switch (rank) {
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
    }

    private static int parseScoreFromItem(ItemStack stack) {
        if (stack.isEmpty()) return 0;
        for (String line : getCleanLoreLines(stack)) {
            if (line.toLowerCase(Locale.ROOT).contains("skor")) {
                return (int) parseLongMoney(line);
            }
        }
        return 0;
    }

    private static double parseDoubleMoney(String line) {
        Matcher m = NUMBER_PATTERN.matcher(line);
        if (!m.find()) return -1.0;
        String raw = m.group(1);
        if (raw.contains(",") && raw.contains(".")) {
            raw = raw.replace(",", "");
        } else if (raw.contains(",")) {
            int lastComma = raw.lastIndexOf(',');
            if (raw.length() - lastComma - 1 == 2) {
                raw = raw.replace(",", ".");
            } else {
                raw = raw.replace(",", "");
            }
        }
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return -1.0;
        }
    }

    private static long parseLongMoney(String line) {
        double v = parseDoubleMoney(line);
        return (v < 0.0) ? 0L : Math.round(v);
    }

    private static long clampBet(long bet, long maxCap) {
        long cap = Math.max(MIN_SERVER_BET, Math.min(MAX_SERVER_BET, maxCap));
        return Math.max(MIN_SERVER_BET, Math.min(cap, bet));
    }

    public static String formatMoney(long amount) {
        return String.format(Locale.US, "%,d", amount);
    }

    public static String formatSignedMoney(double amount) {
        long rounded = Math.round(amount);
        if (rounded >= 0) {
            return "+$" + formatMoney(rounded);
        }
        return "-$" + formatMoney(Math.abs(rounded));
    }

    private static String formatCards(List<BlackjackStrategy.Card> cards) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < cards.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(cards.get(i).shortLabel());
        }
        sb.append(']');
        return sb.toString();
    }

    private void appendLog(String message, boolean isStart) {
        String ts = LocalTime.now().format(LOG_TIME_FMT);
        String formatted = "[" + ts + "] " + message;
        try {
            Path logFile = ModConfig.getConfigDir().resolve("blackjack.log");
            Files.createDirectories(logFile.getParent());
            if (isStart && Files.exists(logFile) && Files.size(logFile) > 262144L) {
                Files.writeString(logFile, formatted + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            } else {
                Files.writeString(logFile, formatted + System.lineSeparator(),
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            }
        } catch (Exception ignored) {
        }
    }
}
