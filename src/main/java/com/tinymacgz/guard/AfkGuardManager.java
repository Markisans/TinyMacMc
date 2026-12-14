package com.tinymacgz.guard;

import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.blackjack.BlackjackStatsLogic;
import com.tinymacgz.config.ModConfig;
import com.tinymacgz.gui.AddTradePickerScreen;
import com.tinymacgz.gui.AfkGuardConfigScreen;
import com.tinymacgz.gui.AutoFarmConfigScreen;
import com.tinymacgz.gui.AutoGachaConfigScreen;
import com.tinymacgz.gui.AutoLoginScreen;
import com.tinymacgz.gui.AutoTradeConfigScreen;
import com.tinymacgz.gui.BlackjackConfigScreen;
import com.tinymacgz.gui.ConfirmDeleteScreen;
import com.tinymacgz.gui.PresetMacroScreen;
import com.tinymacgz.gui.TinyMacGzScreen;
import com.tinymacgz.macro.MacroData;
import com.tinymacgz.macro.MacroManager;
import com.tinymacgz.macro.MacroStorage;
import com.tinymacgz.preset.AutoFarmManager;
import com.tinymacgz.preset.AutoGachaManager;
import com.tinymacgz.preset.AutoTradeManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.scores.PlayerTeam;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Set;

/**
 * Multiplayer AFK Guard (Global Background Sentinel — TinyMacGz v1.13.0):
 * Monitors up to 4 user-selectable triggers (Player <= 3 chunks, Staff <= 3 chunks,
 * Admin crop/teleport anomalies, and suspicious chat/GUI checks) with configurable
 * ignored player whitelist (e.g. "cingkuuuu") and executes 1 user-selected safety action:
 * CLEAN_AND_SECURE, SAFE_AFK_SPOT (+ Macro), HOVER_IDLE, or DISCONNECT.
 */
public class AfkGuardManager {
    private static final AfkGuardManager INSTANCE = new AfkGuardManager();
    private static final double DETECT_RADIUS_SQ = 48.0 * 48.0; // 3 chunks = 48 blocks
    private static final DateTimeFormatter LOG_TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");

    private enum GuardState {
        OFF,
        MONITORING,
        CLEAN_AND_SECURE,
        EVACUATE_HOME_WAIT,
        EVACUATE_MOVE_TO_SPOT,
        EVACUATE_AIM_AND_MACRO,
        HOLDING_IDLE,
        // CHANGED: Explicit /back return state before re-enabling Auto Farm
        RESUMING_BACK_WAIT
    }

    private GuardState state = GuardState.OFF;
    private String lastTriggerReason = "";
    private boolean lastTriggerWasCritical = false;
    private long triggeredAtMs = 0L;
    private long areaClearSinceMs = 0L;
    private boolean autoFarmWasRunningOnTrigger = false;
    // CHANGED: Remember whether Blackjack Auto-Loop was paused by a non-critical AFK Guard alert
    private boolean blackjackLoopPausedOnTrigger = false;

    // Periodic check throttles (zero heavy scans per tick)
    private long lastEntityScanMs = 0L;
    private long lastCropAnomalyScanMs = 0L;
    private int prevSampleFarm = -1;
    private int prevSampleMature = 0;
    private int prevSampleEmpty = 0;
    private int prevSampleClicks = 0;

    // Forced teleport / camera snap detection
    private double lastTrackX = Double.NaN;
    private double lastTrackY = Double.NaN;
    private double lastTrackZ = Double.NaN;
    private String lastTrackDim = "";

    // Evacuation & /back resume state fields
    private long evacStartMs = 0L;
    private boolean evacHomeSent = false;
    private boolean keysControlled = false;
    // CHANGED: Origin farm position saved on alert so auto-resume sends /back cleanly
    private double originFarmX = Double.NaN;
    private double originFarmY = Double.NaN;
    private double originFarmZ = Double.NaN;
    private String originFarmDim = "";
    private boolean evacuatedViaHome = false;
    private long resumeBackSentMs = 0L;
    private int resumeBackAttempts = 0;
    // CHANGED: Grace window after /back resume so AFK Guard never false-triggers forced-teleport on its own /back!
    private long resumeGraceUntilMs = 0L;

    public static AfkGuardManager getInstance() {
        return INSTANCE;
    }

    public boolean isAlertActive() {
        return state != GuardState.OFF && state != GuardState.MONITORING;
    }

    public String getHudBanner() {
        ModConfig cfg = ModConfig.get();
        if (!cfg.afkGuardEnabled && !isAlertActive()) {
            return "";
        }
        return switch (state) {
            case CLEAN_AND_SECURE -> "⚠ AFK GUARD: Bereskan & Jual (" + shortReason() + ")";
            case EVACUATE_HOME_WAIT, EVACUATE_MOVE_TO_SPOT, EVACUATE_AIM_AND_MACRO ->
                    "⚠ AFK GUARD: Menuju Titik Aman (" + shortReason() + ")";
            case HOLDING_IDLE -> (lastTriggerWasCritical && cfg.afkGuardAutoResumeSec > 0)
                    ? "⚠ AFK GUARD: Staff/Admin — Resume Manual (" + shortReason() + ")"
                    : "⚠ AFK GUARD: Jeda Aman (" + shortReason() + ")";
            case RESUMING_BACK_WAIT -> "✦ AFK GUARD: Kembali ke Farm (/back)...";
            default -> "";
        };
    }

    public String getLastTriggerReason() {
        return lastTriggerReason;
    }

    public void clearAlert(Minecraft mc) {
        clearAlertInternal(mc, true);
    }

    // CHANGED: cancelPausedBlackjack=true on manual clear/disable (prevents stuck BJ paused HUD banner);
    //          cancelPausedBlackjack=false right before auto-resume so resumeFromAfkGuard() preserves loop progress!
    private void clearAlertInternal(Minecraft mc, boolean cancelPausedBlackjack) {
        releaseKeys(mc, true);
        this.lastTriggerReason = "";
        this.lastTriggerWasCritical = false;
        this.areaClearSinceMs = 0L;
        this.autoFarmWasRunningOnTrigger = false;
        this.blackjackLoopPausedOnTrigger = false;
        this.evacuatedViaHome = false;
        this.resumeBackSentMs = 0L;
        this.resumeBackAttempts = 0;
        // CHANGED: Reset position baseline so returning from /home via /back NEVER trips forced-teleport check!
        this.lastTrackX = Double.NaN;
        this.lastTrackY = Double.NaN;
        this.lastTrackZ = Double.NaN;
        this.lastTrackDim = "";
        this.prevSampleFarm = -1;
        this.state = ModConfig.get().afkGuardEnabled ? GuardState.MONITORING : GuardState.OFF;
        if (cancelPausedBlackjack) {
            BlackjackManager.getInstance().clearAfkGuardPause();
        }
    }

    // CHANGED: Clears stale HOLDING_IDLE banner when player manually restarts Auto Farm
    public void clearHoldingIdleOnManualStart(Minecraft mc) {
        if (this.state == GuardState.HOLDING_IDLE) {
            clearAlert(mc);
            this.resumeGraceUntilMs = System.currentTimeMillis() + 3000L;
        }
    }

    public void grantResumeGrace(long durationMs) {
        this.resumeGraceUntilMs = Math.max(this.resumeGraceUntilMs, System.currentTimeMillis() + durationMs);
        this.lastTrackX = Double.NaN;
    }

    public boolean isCriticalAlertActive() {
        return isAlertActive() && lastTriggerWasCritical;
    }

    public boolean hasNearbyStaff(Minecraft mc, ModConfig cfg) {
        if (mc == null || mc.level == null || mc.player == null) return false;
        String threat = scanNearbyPlayersAndStaff(mc, cfg);
        return threat != null && threat.startsWith("STAFF:");
    }

    public void onDisconnected(Minecraft mc) {
        releaseKeys(mc, true);
        this.lastTriggerReason = "";
        this.lastTriggerWasCritical = false;
        this.areaClearSinceMs = 0L;
        this.autoFarmWasRunningOnTrigger = false;
        this.blackjackLoopPausedOnTrigger = false;
        this.evacuatedViaHome = false;
        this.resumeBackSentMs = 0L;
        this.resumeBackAttempts = 0;
        this.lastTrackX = Double.NaN;
        this.lastTrackY = Double.NaN;
        this.lastTrackZ = Double.NaN;
        this.lastTrackDim = "";
        this.prevSampleFarm = -1;
        this.evacHomeSent = false;
        this.state = ModConfig.get().afkGuardEnabled ? GuardState.MONITORING : GuardState.OFF;
    }

    public void saveSafeSpotAtPlayer(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) {
            return;
        }
        ModConfig cfg = ModConfig.get();
        cfg.afkGuardSafeHasPos = true;
        cfg.afkGuardSafeX = mc.player.getX();
        cfg.afkGuardSafeY = mc.player.getY();
        cfg.afkGuardSafeZ = mc.player.getZ();
        cfg.afkGuardSafeYaw = mc.player.getYRot();
        cfg.afkGuardSafePitch = mc.player.getXRot();
        try {
            cfg.afkGuardSafeDim = mc.level.dimension().toString();
        } catch (Exception e) {
            cfg.afkGuardSafeDim = "";
        }
        ModConfig.save();
    }

    public void onServerGameMessage(Minecraft mc, Component message, boolean overlay) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.afkGuardEnabled || !cfg.afkGuardTriggerSuspiciousOther || message == null || mc == null || mc.player == null) {
            return;
        }
        if (state != GuardState.MONITORING || !isAnyAutomationActive(cfg)) {
            return;
        }
        // CHANGED: Ignore TinyMacGz's own overlay toasts so mod notifications never self-trigger AFK Guard!
        String rawMsg = message.getString();
        String plainMsg = rawMsg.replaceAll("§[0-9a-fk-orxA-FK-ORX]", "");
        if (overlay && com.tinymacgz.preset.AutoFarmLogic.isInternalModNotification(plainMsg)) {
            return;
        }
        String ownName = mc.player.getName().getString();
        if (AfkGuardLogic.isSuspiciousChat(rawMsg, ownName)) {
            triggerAlert(mc, cfg, "Chat/Captcha mencurigakan", true, System.currentTimeMillis());
        }
    }

    public void tick(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) {
            onDisconnected(mc);
            return;
        }
        ModConfig cfg = ModConfig.get();
        if (!cfg.afkGuardEnabled) {
            if (state != GuardState.OFF) {
                clearAlert(mc);
                state = GuardState.OFF;
            }
            return;
        }
        if (state == GuardState.OFF) {
            state = GuardState.MONITORING;
            lastTrackX = mc.player.getX();
            lastTrackY = mc.player.getY();
            lastTrackZ = mc.player.getZ();
            lastTrackDim = getDimKey(mc);
            prevSampleFarm = -1;
        }

        long now = System.currentTimeMillis();
        switch (state) {
            case MONITORING -> tickMonitoring(mc, cfg, now);
            case CLEAN_AND_SECURE -> tickCleanAndSecure(mc, cfg, now);
            case EVACUATE_HOME_WAIT -> tickEvacuateHomeWait(mc, cfg, now);
            case EVACUATE_MOVE_TO_SPOT -> tickEvacuateMoveToSpot(mc, cfg, now);
            case EVACUATE_AIM_AND_MACRO -> tickEvacuateAimAndMacro(mc, cfg, now);
            case HOLDING_IDLE -> tickHoldingIdle(mc, cfg, now);
            // CHANGED: Execute /back before resuming Auto Farm (which then enforces FLY/SPRINT/WALK)
            case RESUMING_BACK_WAIT -> tickResumingBackWait(mc, cfg, now);
            default -> {
            }
        }
    }

    private void tickMonitoring(Minecraft mc, ModConfig cfg, long now) {
        boolean anyAuto = isAnyAutomationActive(cfg);
        String curDim = getDimKey(mc);

        if (!anyAuto) {
            // Keep position/dimension baseline fresh while player plays manually
            lastTrackX = mc.player.getX();
            lastTrackY = mc.player.getY();
            lastTrackZ = mc.player.getZ();
            lastTrackDim = curDim;
            prevSampleFarm = -1;
            return;
        }

        // 1. Trigger 3 (Instant): Contextual teleport check — if Staff or Captcha present -> lock critical alert;
        //    if non-staff/non-captcha teleport during Auto Farm (e.g. server event) -> hand off to Watchdog /back recovery!
        if (cfg.afkGuardTriggerAdminAnomaly && now >= resumeGraceUntilMs && !Double.isNaN(lastTrackX)) {
            double jumpSq = !curDim.equals(lastTrackDim)
                    ? 9999.0
                    : (Math.pow(mc.player.getX() - lastTrackX, 2)
                    + Math.pow(mc.player.getY() - lastTrackY, 2)
                    + Math.pow(mc.player.getZ() - lastTrackZ, 2));
            if (jumpSq > 100.0) {
                boolean staffNear = hasNearbyStaff(mc, cfg);
                boolean foreignGui = (mc.screen != null && !isAllowedScreen(mc.screen));
                if (!staffNear && !foreignGui && AutoFarmManager.getInstance().isRunning()) {
                    lastTrackX = mc.player.getX();
                    lastTrackY = mc.player.getY();
                    lastTrackZ = mc.player.getZ();
                    lastTrackDim = curDim;
                    AutoFarmManager.getInstance().onContextualTeleportDetected(mc, now);
                    return;
                }
                triggerAlert(mc, cfg, "Teleport paksa terdeteksi", true, now);
                return;
            }
        }
        lastTrackX = mc.player.getX();
        lastTrackY = mc.player.getY();
        lastTrackZ = mc.player.getZ();
        lastTrackDim = curDim;

        // 2. Trigger 4 (Instant): Unexpected foreign GUI opened while automating (e.g. Admin Captcha/Freeze GUI)
        if (cfg.afkGuardTriggerSuspiciousOther && mc.screen != null && !isAllowedScreen(mc.screen)) {
            triggerAlert(mc, cfg, "GUI asing terbuka (" + mc.screen.getClass().getSimpleName() + ")", true, now);
            return;
        }

        // 3. Trigger 1 & 2 (Throttled 400ms): Player / Staff within 3 chunks (48 blocks)
        //    CHANGED: When Blackjack is the ONLY active automation (and Auto Farm is NOT running), ignore normal non-staff
        //    passersby in public casino/spawn hubs so AFK Blackjack isn't constantly interrupted by regular players,
        //    while STILL immediately triggering on Staff, Admin Teleports, or Captcha GUIs!
        if ((cfg.afkGuardTriggerPlayer || cfg.afkGuardTriggerStaff) && (now - lastEntityScanMs) >= 400L) {
            lastEntityScanMs = now;
            String threat = scanNearbyPlayersAndStaff(mc, cfg);
            if (threat != null) {
                boolean isStaff = threat.startsWith("STAFF:");
                boolean blackjackOnly = BlackjackManager.getInstance().isSessionActive()
                        && !AutoFarmManager.getInstance().isRunning()
                        && !AutoGachaManager.getInstance().isActive()
                        && !MacroManager.getInstance().isPlaying();
                if (!isStaff && blackjackOnly) {
                    return;
                }
                triggerAlert(mc, cfg, threat, isStaff, now);
                return;
            }
        }

        // 4. Trigger 3 (Throttled 1000ms): Sudden mass crop wipe or instant mass growth during Auto Farm
        AutoFarmManager farm = AutoFarmManager.getInstance();
        if (cfg.afkGuardTriggerAdminAnomaly && now >= resumeGraceUntilMs && farm.isRunning() && !farm.isCalibrating()
                && (now - lastCropAnomalyScanMs) >= 1000L) {
            lastCropAnomalyScanMs = now;
            int[] sample = farm.sampleCurrentFloorForGuard(mc);
            int curClicks = farm.getTotalStripClicksCounter();
            if (sample != null && sample[0] >= 16) {
                if (prevSampleFarm >= 16) {
                    int clickDelta = Math.max(0, curClicks - prevSampleClicks);
                    String anomaly = AfkGuardLogic.detectAdminCropAnomaly(
                            prevSampleFarm, prevSampleMature, prevSampleEmpty,
                            sample[0], sample[1], sample[2], clickDelta);
                    if (anomaly != null) {
                        triggerAlert(mc, cfg, anomaly, true, now);
                        return;
                    }
                }
                prevSampleFarm = sample[0];
                prevSampleMature = sample[1];
                prevSampleEmpty = sample[2];
                prevSampleClicks = curClicks;
            }
        }
    }

    // CHANGED: Scan ALL nearby players so a normal player earlier in entity iteration NEVER masks a Staff member!
    private String scanNearbyPlayersAndStaff(Minecraft mc, ModConfig cfg) {
        Set<String> ignored = AfkGuardLogic.parseCsvLowerSet(cfg.afkGuardIgnoredPlayers);
        Set<String> extraStaff = AfkGuardLogic.parseCsvLowerSet(cfg.afkGuardExtraStaffNames);
        String bestThreat = null;

        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof Player other) || other == mc.player || other.isRemoved() || !other.isAlive()) {
                continue;
            }
            if (other.distanceToSqr(mc.player) > DETECT_RADIUS_SQ) {
                continue;
            }
            String name = other.getName().getString();
            if (AfkGuardLogic.isPlayerIgnored(name, cfg.afkGuardIgnoreWhitelistEnabled, ignored)) {
                continue;
            }

            String disp = other.getDisplayName() != null ? other.getDisplayName().getString() : name;
            PlayerTeam team = mc.level.getScoreboard().getPlayersTeam(name);
            String teamName = (team != null) ? team.getName() : "";
            String teamPrefix = (team != null) ? team.getPlayerPrefix().getString() : "";
            String teamSuffix = (team != null) ? team.getPlayerSuffix().getString() : "";

            boolean isStaff = AfkGuardLogic.isStaffPlayer(name, disp, teamName, teamPrefix, teamSuffix, extraStaff);
            if (isStaff && cfg.afkGuardTriggerStaff) {
                return "STAFF: " + name;
            }
            if (cfg.afkGuardTriggerPlayer) {
                bestThreat = AfkGuardLogic.selectHigherPriorityThreat(bestThreat, "Player: " + name);
            }
        }
        return bestThreat;
    }

    private void triggerAlert(Minecraft mc, ModConfig cfg, String reason, boolean critical, long now) {
        this.lastTriggerReason = reason;
        this.lastTriggerWasCritical = critical;
        this.triggeredAtMs = now;
        this.areaClearSinceMs = 0L;
        this.autoFarmWasRunningOnTrigger = AutoFarmManager.getInstance().isRunning() || cfg.presetAutoFarmEnabled;
        // CHANGED: Snapshot player's farm location before evacuating so /back resume can verify arrival
        if (mc.player != null) {
            this.originFarmX = mc.player.getX();
            this.originFarmY = mc.player.getY();
            this.originFarmZ = mc.player.getZ();
            this.originFarmDim = getDimKey(mc);
        }
        this.evacuatedViaHome = false;

        debugLog(cfg, "TRIGGERED [" + reason + "] action=" + cfg.afkGuardAction + " critical=" + critical);
        if (mc.player != null) {
            mc.player.sendOverlayMessage(Component.literal("§c⚠ AFK GUARD: " + reason + " -> " + formatActionName(cfg.afkGuardAction)));
        }
        if (mc.getSoundManager() != null) {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.BELL_BLOCK, 1.35F, 2.0F));
        }

        // Stop/pause non-farm automations immediately
        MacroManager.getInstance().emergencyStop(false);
        AutoGachaManager.getInstance().stop(mc, "", false);
        AutoTradeManager.getInstance().stopAutonomous(mc, "", false);
        BlackjackManager bjMgr = BlackjackManager.getInstance();
        if (bjMgr.isSessionActive() && BlackjackStatsLogic.shouldPauseBlackjackForAfkGuard(cfg.bjAutoLoop, critical, cfg.afkGuardAction)) {
            this.blackjackLoopPausedOnTrigger = true;
            bjMgr.pauseForAfkGuard(mc);
        } else {
            this.blackjackLoopPausedOnTrigger = false;
            bjMgr.stopSession(mc, "", 0xFFFF5555);
        }

        switch (cfg.afkGuardAction) {
            case "CLEAN_AND_SECURE" -> {
                if (AutoFarmManager.getInstance().isRunning() && AutoFarmManager.getInstance().enterAfkGuardCleanAndSecure(mc, now)) {
                    this.state = GuardState.CLEAN_AND_SECURE;
                } else {
                    AutoFarmManager.getInstance().pauseForAfkGuard(mc);
                    this.state = GuardState.HOLDING_IDLE;
                }
            }
            case "SAFE_AFK_SPOT" -> {
                AutoFarmManager.getInstance().pauseForAfkGuard(mc);
                this.evacStartMs = now;
                this.evacHomeSent = false;
                if (cfg.afkGuardSafeHome != null && !cfg.afkGuardSafeHome.isBlank()) {
                    this.state = GuardState.EVACUATE_HOME_WAIT;
                } else if (cfg.afkGuardSafeHasPos) {
                    this.state = GuardState.EVACUATE_MOVE_TO_SPOT;
                } else {
                    this.state = GuardState.EVACUATE_AIM_AND_MACRO;
                }
            }
            case "DISCONNECT" -> {
                AutoFarmManager.getInstance().pauseForAfkGuard(mc);
                this.state = GuardState.HOLDING_IDLE;
                try {
                    if (mc.player != null && mc.player.connection != null && mc.player.connection.getConnection() != null) {
                        mc.player.connection.getConnection().disconnect(
                                Component.literal("TinyMacGz AFK Guard: " + reason));
                    }
                } catch (Exception e) {
                    debugLog(cfg, "Disconnect fallback error: " + e.getMessage());
                }
            }
            default -> {
                // HOVER_IDLE
                AutoFarmManager.getInstance().pauseForAfkGuard(mc);
                this.state = GuardState.HOLDING_IDLE;
            }
        }
    }

    private void tickCleanAndSecure(Minecraft mc, ModConfig cfg, long now) {
        if (!AutoFarmManager.getInstance().isInAfkGuardCleanState()) {
            this.state = GuardState.HOLDING_IDLE;
            this.areaClearSinceMs = 0L;
        }
    }

    private void tickEvacuateHomeWait(Minecraft mc, ModConfig cfg, long now) {
        if (!evacHomeSent) {
            String raw = cfg.afkGuardSafeHome.trim();
            if (raw.startsWith("/")) {
                raw = raw.substring(1).trim();
            }
            if (!raw.contains(" ")) {
                raw = "home " + raw;
            }
            if (mc.player.connection != null) {
                mc.player.connection.sendCommand(raw);
            }
            evacHomeSent = true;
            evacuatedViaHome = true;
            evacStartMs = now;
            debugLog(cfg, "Sent safe evacuation command: /" + raw);
            return;
        }
        // Wait 2.5s for /home teleport to complete, then align camera & launch macro
        if ((now - evacStartMs) >= 2500L) {
            if (cfg.afkGuardSafeHasPos && sameDimOrEmpty(cfg.afkGuardSafeDim, getDimKey(mc))) {
                double d = Math.hypot(cfg.afkGuardSafeX - mc.player.getX(), cfg.afkGuardSafeZ - mc.player.getZ());
                if (d > 1.2 && d <= 48.0) {
                    evacStartMs = now;
                    this.state = GuardState.EVACUATE_MOVE_TO_SPOT;
                    return;
                }
            }
            this.state = GuardState.EVACUATE_AIM_AND_MACRO;
        }
    }

    private void tickEvacuateMoveToSpot(Minecraft mc, ModConfig cfg, long now) {
        if (!cfg.afkGuardSafeHasPos || !sameDimOrEmpty(cfg.afkGuardSafeDim, getDimKey(mc))) {
            releaseKeys(mc, true);
            this.state = GuardState.EVACUATE_AIM_AND_MACRO;
            return;
        }

        double dx = cfg.afkGuardSafeX - mc.player.getX();
        double dy = cfg.afkGuardSafeY - mc.player.getY();
        double dz = cfg.afkGuardSafeZ - mc.player.getZ();
        double hDist = Math.hypot(dx, dz);

        if ((hDist <= 0.65 && Math.abs(dy) <= 0.8) || (now - evacStartMs) > 15_000L) {
            releaseKeys(mc, true);
            this.state = GuardState.EVACUATE_AIM_AND_MACRO;
            return;
        }

        float desiredYaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        mc.player.setYRot(desiredYaw);
        mc.player.setXRot(0.0F);
        mc.options.keyUp.setDown(hDist > 0.45);
        mc.options.keySprint.setDown(hDist > 2.5);
        mc.player.setSprinting(hDist > 2.5);
        if (mc.player.getAbilities().flying) {
            mc.options.keyJump.setDown(dy > 0.25);
            mc.options.keyShift.setDown(dy < -0.25);
        }
        keysControlled = true;
    }

    private void tickEvacuateAimAndMacro(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, true);
        if (cfg.afkGuardSafeHasPos) {
            mc.player.setYRot(cfg.afkGuardSafeYaw);
            mc.player.setXRot(cfg.afkGuardSafePitch);
        }
        if (cfg.afkGuardSafeMacroName != null && !cfg.afkGuardSafeMacroName.isBlank()) {
            MacroData macro = MacroStorage.loadMacro(cfg.afkGuardSafeMacroName);
            if (macro != null && !macro.events.isEmpty()) {
                MacroManager mgr = MacroManager.getInstance();
                mgr.setCurrentMacro(macro);
                mgr.startPlayback();
                debugLog(cfg, "Started safe AFK macro: " + macro.name);
            }
        }
        this.state = GuardState.HOLDING_IDLE;
    }

    private void tickHoldingIdle(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, false);

        // CHANGED: Optional safe Auto-Resume for non-critical triggers when either Auto Farm OR Blackjack Auto-Loop was paused
        if (!lastTriggerWasCritical && cfg.afkGuardAutoResumeSec > 0 && (autoFarmWasRunningOnTrigger || blackjackLoopPausedOnTrigger)) {
            if ((now - lastEntityScanMs) >= 1000L) {
                lastEntityScanMs = now;
                String threat = scanNearbyPlayersAndStaff(mc, cfg);
                if (threat != null) {
                    areaClearSinceMs = 0L;
                } else {
                    if (areaClearSinceMs == 0L) {
                        areaClearSinceMs = now;
                    } else if ((now - areaClearSinceMs) >= cfg.afkGuardAutoResumeSec * 1000L) {
                        // CHANGED: Stop safe AFK macro and send /back if player evacuated to /home before resuming Auto Farm!
                        MacroManager.getInstance().emergencyStop(false);
                        boolean needBack = evacuatedViaHome
                                || (!Double.isNaN(originFarmX) && (!sameDimOrEmpty(originFarmDim, getDimKey(mc))
                                || Math.hypot(mc.player.getX() - originFarmX, mc.player.getZ() - originFarmZ) > 12.0));
                        if (needBack) {
                            this.resumeBackSentMs = 0L;
                            this.resumeBackAttempts = 0;
                            this.state = GuardState.RESUMING_BACK_WAIT;
                            debugLog(cfg, "Area clear -> sending /back to return to farm before resuming!");
                            if (mc.player != null) {
                                mc.player.sendOverlayMessage(Component.literal("§b✦ AFK Guard: Kembali ke ladang via /back..."));
                            }
                            return;
                        }
                        boolean resumeFarm = this.autoFarmWasRunningOnTrigger;
                        boolean resumeBj = this.blackjackLoopPausedOnTrigger;
                        this.blackjackLoopPausedOnTrigger = false;
                        debugLog(cfg, "Area clear for " + cfg.afkGuardAutoResumeSec + "s -> auto-resuming (farm=" + resumeFarm + ", bj=" + resumeBj + ")!");
                        clearAlertInternal(mc, false);
                        if (resumeFarm) {
                            cfg.presetAutoFarmEnabled = true;
                            ModConfig.save();
                        }
                        if (resumeBj) {
                            BlackjackManager.getInstance().resumeFromAfkGuard(mc);
                        }
                        if (mc.player != null) {
                            String msg = resumeBj && !resumeFarm
                                    ? "§a✦ AFK Guard: Area aman — melanjutkan Blackjack Auto-Loop!"
                                    : "§a✦ AFK Guard: Area aman — melanjutkan otomasi!";
                            mc.player.sendOverlayMessage(Component.literal(msg));
                        }
                    }
                }
            }
        }
    }

    // CHANGED: Sends /back to return from /home xp_spawner, waits for teleport back to farm, then hands off to Auto Farm (which enforces FLY/SPRINT/WALK!)
    private void tickResumingBackWait(Minecraft mc, ModConfig cfg, long now) {
        releaseKeys(mc, false);
        if (mc.player == null || mc.player.connection == null) {
            return;
        }
        if (resumeBackAttempts == 0) {
            mc.player.connection.sendCommand("back");
            resumeBackSentMs = now;
            resumeBackAttempts = 1;
            debugLog(cfg, "Sent /back (attempt #1)");
            return;
        }

        boolean backNearFarm = !Double.isNaN(originFarmX)
                && sameDimOrEmpty(originFarmDim, getDimKey(mc))
                && Math.hypot(mc.player.getX() - originFarmX, mc.player.getZ() - originFarmZ) <= 22.0;

        long elapsed = now - resumeBackSentMs;
        if ((backNearFarm && elapsed >= 700L) || elapsed >= 3800L) {
            boolean resumeFarm = this.autoFarmWasRunningOnTrigger;
            boolean resumeBj = this.blackjackLoopPausedOnTrigger;
            this.blackjackLoopPausedOnTrigger = false;
            debugLog(cfg, "Returned via /back (nearFarm=" + backNearFarm + ") -> resuming (farm=" + resumeFarm + ", bj=" + resumeBj + ")!");
            clearAlertInternal(mc, false);
            this.resumeGraceUntilMs = now + 4500L;
            if (resumeFarm) {
                cfg.presetAutoFarmEnabled = true;
                ModConfig.save();
            }
            if (resumeBj) {
                BlackjackManager.getInstance().resumeFromAfkGuard(mc);
            }
            mc.player.sendOverlayMessage(Component.literal("§a✦ AFK Guard: Kembali via /back — melanjutkan otomasi!"));
            return;
        }

        // Retry /back once at 1.9s if still far from farm
        if (!backNearFarm && resumeBackAttempts == 1 && elapsed >= 1900L) {
            mc.player.connection.sendCommand("back");
            resumeBackSentMs = now;
            resumeBackAttempts = 2;
            debugLog(cfg, "Retrying /back (attempt #2)");
        }
    }

    private void releaseKeys(Minecraft mc, boolean force) {
        if (!force && !keysControlled) return;
        keysControlled = false;
        if (mc != null && mc.options != null) {
            mc.options.keyUp.setDown(false);
            mc.options.keyDown.setDown(false);
            mc.options.keyLeft.setDown(false);
            mc.options.keyRight.setDown(false);
            mc.options.keyJump.setDown(false);
            mc.options.keyShift.setDown(false);
            mc.options.keySprint.setDown(false);
            if (mc.player != null) {
                mc.player.setSprinting(false);
            }
        }
    }

    private boolean isAnyAutomationActive(ModConfig cfg) {
        return AutoFarmManager.getInstance().isRunning()
                || AutoGachaManager.getInstance().isActive()
                || AutoTradeManager.getInstance().isAutonomousActive()
                || MacroManager.getInstance().isPlaying()
                || BlackjackManager.getInstance().isSessionActive();
    }

    private boolean isAllowedScreen(Screen s) {
        return s instanceof TinyMacGzScreen
                || s instanceof AutoLoginScreen
                || s instanceof ConfirmDeleteScreen
                || s instanceof PresetMacroScreen
                || s instanceof AutoTradeConfigScreen
                || s instanceof AddTradePickerScreen
                || s instanceof AutoGachaConfigScreen
                || s instanceof AutoFarmConfigScreen
                || s instanceof BlackjackConfigScreen
                || s instanceof AfkGuardConfigScreen
                || s instanceof MerchantScreen
                || (s instanceof AbstractContainerScreen<?> && AutoTradeManager.getInstance().isExpectingContainerScreen())
                || BlackjackManager.getInstance().isBlackjackOrChipScreen(s);
    }

    private String getDimKey(Minecraft mc) {
        try {
            return mc.level.dimension().toString();
        } catch (Exception e) {
            return "";
        }
    }

    private boolean sameDimOrEmpty(String savedDim, String curDim) {
        return savedDim == null || savedDim.isEmpty() || curDim == null || curDim.isEmpty() || savedDim.equals(curDim);
    }

    private String shortReason() {
        if (lastTriggerReason == null) return "";
        return lastTriggerReason.length() > 26 ? lastTriggerReason.substring(0, 24) + ".." : lastTriggerReason;
    }

    public static String formatActionName(String action) {
        if (action == null) return "Bereskan & Jual";
        return switch (action) {
            case "SAFE_AFK_SPOT" -> "Titik Aman + Macro";
            case "HOVER_IDLE" -> "Melayang Diam AFK";
            case "DISCONNECT" -> "Auto Disconnect";
            default -> "Bereskan & Jual";
        };
    }

    private void debugLog(ModConfig cfg, String msg) {
        if (cfg == null || !cfg.afkGuardDebugLog) return;
        String line = "[" + LocalTime.now().format(LOG_TIME_FMT) + "] " + msg;
        try {
            Path logFile = ModConfig.getConfigDir().resolve("afkguard.log");
            Files.createDirectories(logFile.getParent());
            Files.writeString(logFile, line + System.lineSeparator(),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Exception ignored) {
        }
    }
}
