package com.tinymacgz.farm;

import com.tinymacgz.config.ModConfig;
import com.tinymacgz.guard.AfkGuardManager;
import net.minecraft.client.Minecraft;

/**
 * Layer 5 (24/7 Self-Healing Autonomous Supervisor — Contextual Mode)
 */
public final class AutoFarmWatchdog {

    public enum WatchdogState {
        INACTIVE,
        WAIT_TELEPORT_SETTLE,
        SENDING_BACK,
        SENDING_BACKUP_HOME,
        WAIT_RECONNECT_RESUME,
        COOLDOWN_RESTART
    }

    private WatchdogState state = WatchdogState.INACTIVE;
    private boolean userStopped = false;
    private boolean armedFor24x7 = false;
    private long stateStartMs = 0L;
    private long lastCmdMs = 0L;
    private int backAttempts = 0;
    private int backupHomeAttempts = 0;
    private int restartCountInWindow = 0;
    private long restartWindowStartMs = 0L;
    private String lastReason = "";

    private double lastX = Double.NaN;
    private double lastY = Double.NaN;
    private double lastZ = Double.NaN;
    private String lastDim = "";

    public boolean isRecovering() {
        return state != WatchdogState.INACTIVE;
    }

    public boolean isArmedFor24x7() {
        return armedFor24x7 && !userStopped;
    }

    public String getHudLabel() {
        long now = System.currentTimeMillis();
        return switch (state) {
            case WAIT_TELEPORT_SETTLE -> {
                long rem = Math.max(0L, (8000L - (now - stateStartMs) + 999L) / 1000L);
                yield "Farm:PulihTP " + rem + "s";
            }
            case SENDING_BACK -> "Farm:Kembali(/back)";
            case SENDING_BACKUP_HOME -> "Farm:HomeCadangan";
            case WAIT_RECONNECT_RESUME -> "Farm:AutoResume";
            case COOLDOWN_RESTART -> "Farm:AutoRestart";
            default -> "";
        };
    }

    public void onUserStarted() {
        this.userStopped = false;
        this.armedFor24x7 = true;
        this.state = WatchdogState.INACTIVE;
        this.backAttempts = 0;
        this.backupHomeAttempts = 0;
        this.lastX = Double.NaN;
        this.lastDim = "";
    }

    public void onUserStopped() {
        this.userStopped = true;
        this.armedFor24x7 = false;
        this.state = WatchdogState.INACTIVE;
        this.lastX = Double.NaN;
    }

    public void onClientDisconnected() {
        this.lastX = Double.NaN;
        this.lastDim = "";
        if (armedFor24x7 && !userStopped) {
            this.state = WatchdogState.WAIT_RECONNECT_RESUME;
            this.stateStartMs = 0L;
            this.lastReason = "Disconnect/Restart";
        } else {
            this.state = WatchdogState.INACTIVE;
        }
    }

    public void triggerContextualTeleportRecovery(long now, String reason) {
        if (userStopped) return;
        this.armedFor24x7 = true;
        this.state = WatchdogState.WAIT_TELEPORT_SETTLE;
        this.stateStartMs = now;
        this.lastCmdMs = 0L;
        this.backAttempts = 0;
        this.backupHomeAttempts = 0;
        this.lastReason = reason;
    }

    public boolean triggerAbnormalRestart(long now, String reason) {
        if (userStopped || !armedFor24x7) return false;
        if (now - restartWindowStartMs > 600_000L) {
            restartWindowStartMs = now;
            restartCountInWindow = 0;
        }
        if (restartCountInWindow >= 8) {
            return false;
        }
        restartCountInWindow++;
        this.state = WatchdogState.COOLDOWN_RESTART;
        this.stateStartMs = now;
        this.lastReason = reason;
        return true;
    }

    public boolean checkUnexpectedTeleport(Minecraft mc, ModConfig cfg, long now, boolean nearFarm) {
        if (userStopped || !armedFor24x7 || state != WatchdogState.INACTIVE) {
            return false;
        }
        String dim = getDimKey(mc);
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();

        boolean jumpedFar = false;
        if (!Double.isNaN(lastX)) {
            if (!dim.equals(lastDim)) {
                jumpedFar = true;
            } else {
                double dSq = (px - lastX) * (px - lastX) + (py - lastY) * (py - lastY) + (pz - lastZ) * (pz - lastZ);
                if (dSq > 144.0) {
                    jumpedFar = true;
                }
            }
        }
        lastX = px;
        lastY = py;
        lastZ = pz;
        lastDim = dim;

        // CHANGED: Only trigger contextual teleport recovery when player actually jumped OUTSIDE the farm!
        if (!jumpedFar || nearFarm) {
            return false;
        }

        AfkGuardManager guard = AfkGuardManager.getInstance();
        if (guard.isCriticalAlertActive() || guard.hasNearbyStaff(mc, cfg)) {
            return false;
        }
        triggerContextualTeleportRecovery(now, "Teleport tak terduga (non-staff)");
        return true;
    }

    public boolean tickRecovery(Minecraft mc, ModConfig cfg, long now, boolean isNearFarm) {
        if (userStopped || state == WatchdogState.INACTIVE) {
            return false;
        }
        AfkGuardManager guard = AfkGuardManager.getInstance();
        if (guard.isCriticalAlertActive() || guard.hasNearbyStaff(mc, cfg)) {
            this.state = WatchdogState.INACTIVE;
            return false;
        }

        switch (state) {
            case WAIT_RECONNECT_RESUME -> {
                if (stateStartMs == 0L) {
                    stateStartMs = now;
                    return false;
                }
                if ((now - stateStartMs) < 3000L) {
                    return false;
                }
                if (isNearFarm) {
                    finishRecovery(cfg);
                    return true;
                }
                this.state = WatchdogState.SENDING_BACK;
                this.stateStartMs = now;
                this.lastCmdMs = 0L;
                this.backAttempts = 0;
                this.backupHomeAttempts = 0;
                return false;
            }
            case WAIT_TELEPORT_SETTLE -> {
                if (isNearFarm && (now - stateStartMs) >= 1500L) {
                    finishRecovery(cfg);
                    return true;
                }
                if ((now - stateStartMs) >= 8000L) {
                    this.state = WatchdogState.SENDING_BACK;
                    this.stateStartMs = now;
                    this.lastCmdMs = 0L;
                    this.backAttempts = 0;
                }
                return false;
            }
            case SENDING_BACK -> {
                if (isNearFarm && (now - lastCmdMs) >= 600L) {
                    finishRecovery(cfg);
                    return true;
                }
                if (backAttempts == 0 || (backAttempts < 2 && (now - lastCmdMs) >= 2200L)) {
                    if (mc.player.connection != null) {
                        mc.player.connection.sendCommand("back");
                        backAttempts++;
                        lastCmdMs = now;
                    }
                    return false;
                }
                if ((now - lastCmdMs) >= 2600L) {
                    if (cfg.presetAutoFarmBackupHome != null && !cfg.presetAutoFarmBackupHome.isBlank()) {
                        this.state = WatchdogState.SENDING_BACKUP_HOME;
                        this.stateStartMs = now;
                        this.lastCmdMs = 0L;
                        this.backupHomeAttempts = 0;
                    } else {
                        this.state = WatchdogState.WAIT_TELEPORT_SETTLE;
                        this.stateStartMs = now;
                    }
                }
                return false;
            }
            case SENDING_BACKUP_HOME -> {
                if (isNearFarm && (now - lastCmdMs) >= 600L) {
                    finishRecovery(cfg);
                    return true;
                }
                if (backupHomeAttempts == 0 || (backupHomeAttempts < 2 && (now - lastCmdMs) >= 2500L)) {
                    String cmd = normalizeBackupCommand(cfg.presetAutoFarmBackupHome);
                    if (!cmd.isEmpty() && mc.player.connection != null) {
                        mc.player.connection.sendCommand(cmd);
                        backupHomeAttempts++;
                        lastCmdMs = now;
                    }
                    return false;
                }
                if ((now - lastCmdMs) >= 3000L) {
                    this.state = WatchdogState.WAIT_TELEPORT_SETTLE;
                    this.stateStartMs = now;
                }
                return false;
            }
            case COOLDOWN_RESTART -> {
                if ((now - stateStartMs) >= 1800L) {
                    finishRecovery(cfg);
                    return true;
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    private void finishRecovery(ModConfig cfg) {
        this.state = WatchdogState.INACTIVE;
        this.lastX = Double.NaN;
        AfkGuardManager.getInstance().grantResumeGrace(5000L);
        cfg.presetAutoFarmEnabled = true;
    }

    public static String normalizeBackupCommand(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.startsWith("/")) t = t.substring(1).trim();
        if (t.isEmpty()) return "";
        if (!t.contains(" ")) {
            return "home " + t;
        }
        return t;
    }

    public String getLastReason() {
        return lastReason;
    }

    private String getDimKey(Minecraft mc) {
        try {
            return mc.level.dimension().toString();
        } catch (Exception e) {
            return "";
        }
    }
}
