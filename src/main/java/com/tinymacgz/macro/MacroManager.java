package com.tinymacgz.macro;

import com.mojang.blaze3d.platform.Window;
import com.tinymacgz.config.ModConfig;
import com.tinymacgz.gui.AutoLoginScreen;
import com.tinymacgz.gui.ConfirmDeleteScreen;
import com.tinymacgz.gui.PresetMacroScreen;
import com.tinymacgz.gui.AfkGuardConfigScreen;
import com.tinymacgz.gui.AutoGachaConfigScreen;
import com.tinymacgz.gui.AutoTradeConfigScreen;
import com.tinymacgz.gui.AddTradePickerScreen;
import com.tinymacgz.gui.AutoFarmConfigScreen;
import com.tinymacgz.gui.BlackjackConfigScreen;
import com.tinymacgz.gui.TinyMacGzScreen;
import com.tinymacgz.mixin.KeyboardHandlerInvoker;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;

public class MacroManager {
    private static final MacroManager INSTANCE = new MacroManager();
    private static final long AUTO_RESUME_STABILIZE_MS = 2500L;
    private final Random random = new Random();

    private boolean recording = false;
    private boolean playing = false;
    private boolean replayingInput = false;

    private MacroData currentMacro = new MacroData("unsaved");

    private long recordStartNs = 0L;
    private long lastMoveRecordMs = -100L;
    private boolean hasLastMousePos = false;
    private double lastMouseX = 0.0;
    private double lastMouseY = 0.0;

    private int eventIndex = 0;
    private int completedLoops = 0;
    private long nextEventExecuteMs = 0L;
    private boolean waitingLoopDelay = false;

    // Auto-Resume state (selalu aktif secara default di latar belakang)
    private boolean pendingAutoResume = false;
    private int savedEventIndex = 0;
    private int savedCompletedLoops = 0;
    private boolean savedWaitingLoopDelay = false;
    private long savedRemainingDelayMs = 0L;
    private long worldReadySinceMs = 0L;

    private final Set<Integer> activeMouseButtons = new HashSet<>();
    private final Map<Integer, Integer> activeKeys = new HashMap<>();

    private String statusBanner = "Ready";

    public static MacroManager getInstance() {
        return INSTANCE;
    }

    public void init() {
        MacroData last = MacroStorage.loadMacro(ModConfig.get().lastMacroName);
        if (last != null && !last.events.isEmpty()) {
            this.currentMacro = last;
            this.statusBanner = "Loaded: " + last.name;
        }
    }

    public boolean isRecording() {
        return recording;
    }

    public boolean isPlaying() {
        return playing;
    }

    public boolean isReplayingInput() {
        return replayingInput;
    }

    public boolean hasPendingAutoResume() {
        return pendingAutoResume;
    }

    public boolean isWaitingLoopDelay() {
        return waitingLoopDelay;
    }

    /**
     * Sisa waktu hitung mundur delay (ms) untuk ditampilkan di HUD dengan format "xxx s".
     */
    public long getRemainingDelayMs() {
        if (!playing) return 0L;
        return Math.max(0L, nextEventExecuteMs - System.currentTimeMillis());
    }

    public void onLoopDelayUpdated(int oldDelayMs, int newDelayMs) {
        if (playing && waitingLoopDelay && oldDelayMs != newDelayMs) {
            long delta = (long) newDelayMs - (long) oldDelayMs;
            long now = System.currentTimeMillis();
            this.nextEventExecuteMs = Math.max(now + 20L, this.nextEventExecuteMs + delta);
        }
    }

    public long getAutoResumeCountdownMs() {
        if (!pendingAutoResume || worldReadySinceMs == 0L) {
            return AUTO_RESUME_STABILIZE_MS;
        }
        long elapsed = System.currentTimeMillis() - worldReadySinceMs;
        return Math.max(0L, AUTO_RESUME_STABILIZE_MS - elapsed);
    }

    public MacroData getCurrentMacro() {
        return currentMacro;
    }

    public void setCurrentMacro(MacroData data) {
        if (data != null) {
            this.currentMacro = data;
            this.statusBanner = "Loaded: " + data.name;
        }
    }

    public int getCompletedLoops() {
        return completedLoops;
    }

    public int getEventIndex() {
        return eventIndex;
    }

    public long getRecordingElapsedMs() {
        if (!recording) return 0;
        return (System.nanoTime() - recordStartNs) / 1_000_000L;
    }

    public String getStatusBanner() {
        return statusBanner;
    }

    private boolean isOwnScreen(Minecraft mc) {
        return mc.screen instanceof TinyMacGzScreen
                || mc.screen instanceof AutoLoginScreen
                || mc.screen instanceof ConfirmDeleteScreen
                || mc.screen instanceof PresetMacroScreen
                || mc.screen instanceof AutoTradeConfigScreen
                || mc.screen instanceof AutoGachaConfigScreen
                || mc.screen instanceof AfkGuardConfigScreen
                || mc.screen instanceof AddTradePickerScreen
                || mc.screen instanceof AutoFarmConfigScreen
                || mc.screen instanceof BlackjackConfigScreen;
    }

    public void toggleRecording() {
        if (recording) {
            stopRecording();
        } else {
            startRecording();
        }
    }

    public void startRecording() {
        clearPendingAutoResume();
        if (playing) {
            emergencyStop(false);
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        this.currentMacro = new MacroData("recorded");
        this.recordStartNs = System.nanoTime();
        this.lastMoveRecordMs = -100L;
        this.hasLastMousePos = true;
        this.lastMouseX = mc.mouseHandler.xpos();
        this.lastMouseY = mc.mouseHandler.ypos();
        this.recording = true;
        this.statusBanner = "Recording...";
        sendClientNote("§c● TinyMacGz: Rekaman dimulai.");
    }

    public void stopRecording() {
        if (!recording) return;
        this.recording = false;
        this.currentMacro.recalculateStats();
        this.statusBanner = "Recorded " + currentMacro.events.size() + " events";
        sendClientNote("§a■ TinyMacGz: Rekaman selesai (" + currentMacro.clickCount + " klik, " +
                String.format("%.2f", currentMacro.durationMs / 1000.0) + "s).");
    }

    public void togglePlayback() {
        if (playing || pendingAutoResume) {
            emergencyStop(true);
        } else {
            startPlayback();
        }
    }

    public void startPlayback() {
        clearPendingAutoResume();
        if (recording) {
            stopRecording();
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        if (currentMacro == null || currentMacro.events.isEmpty()) {
            sendClientNote("§e[TinyMacGz] Belum ada rekaman yang dimuat.");
            return;
        }

        if (isOwnScreen(mc)) {
            mc.setScreen(null);
        }

        this.playing = true;
        this.eventIndex = 0;
        this.completedLoops = 0;
        this.waitingLoopDelay = false;

        long now = System.currentTimeMillis();
        long firstDelay = scaledDelay(currentMacro.events.get(0).timeMs, false);
        this.nextEventExecuteMs = now + Math.max(40L, firstDelay);
        this.statusBanner = "Playing: " + currentMacro.name;

        String loopStr = ModConfig.get().infiniteLoop ? "∞" : String.valueOf(ModConfig.get().loopCount);
        sendClientNote("§a▶ TinyMacGz: Memutar '" + currentMacro.name + "' (Loop: " + loopStr + ").");
    }

    public void emergencyStop(boolean notify) {
        boolean wasActive = recording || playing || pendingAutoResume;
        recording = false;
        playing = false;
        waitingLoopDelay = false;
        clearPendingAutoResume();
        releaseHeldInputs();
        if (wasActive) {
            statusBanner = "Stopped";
            if (notify) {
                sendClientNote("§6■ TinyMacGz: Dihentikan.");
            }
        }
    }

    // ====================== AUTO-RESUME ENGINE ======================

    public void onClientDisconnected() {
        if (recording) {
            recording = false;
            currentMacro.recalculateStats();
        }

        if (playing && currentMacro != null && !currentMacro.events.isEmpty()) {
            long now = System.currentTimeMillis();
            this.savedEventIndex = this.eventIndex;
            this.savedCompletedLoops = this.completedLoops;
            this.savedWaitingLoopDelay = this.waitingLoopDelay;
            this.savedRemainingDelayMs = Math.max(0L, this.nextEventExecuteMs - now);
            this.pendingAutoResume = true;
            this.worldReadySinceMs = 0L;

            this.playing = false;
            this.waitingLoopDelay = false;
            releaseHeldInputs();
            this.statusBanner = "Paused (Disconnected)";
        } else if (pendingAutoResume) {
            this.worldReadySinceMs = 0L;
        }
    }

    public void tickAutoResume(Minecraft mc) {
        if (!pendingAutoResume || playing || recording) {
            return;
        }

        if (currentMacro == null || currentMacro.events.isEmpty()) {
            clearPendingAutoResume();
            return;
        }

        if (mc.player == null || mc.level == null || mc.screen != null) {
            worldReadySinceMs = 0L;
            return;
        }

        long now = System.currentTimeMillis();
        if (worldReadySinceMs == 0L) {
            worldReadySinceMs = now;
            return;
        }

        if (now - worldReadySinceMs < AUTO_RESUME_STABILIZE_MS) {
            return;
        }

        this.playing = true;
        this.eventIndex = Math.min(this.savedEventIndex, this.currentMacro.events.size());
        this.completedLoops = this.savedCompletedLoops;
        this.waitingLoopDelay = this.savedWaitingLoopDelay;
        this.nextEventExecuteMs = now + this.savedRemainingDelayMs;
        this.statusBanner = "Playing: " + currentMacro.name;

        long resumeDelay = this.savedRemainingDelayMs;
        clearPendingAutoResume();

        String loopStr = ModConfig.get().infiniteLoop ? "∞" : String.valueOf(ModConfig.get().loopCount);
        sendClientNote(String.format(
                "§a▶ TinyMacGz: Auto-Resume '%s' (Loop %d/%s, %d s).",
                currentMacro.name, completedLoops + 1, loopStr, (resumeDelay + 999L) / 1000L
        ));
    }

    private void clearPendingAutoResume() {
        this.pendingAutoResume = false;
        this.savedEventIndex = 0;
        this.savedCompletedLoops = 0;
        this.savedWaitingLoopDelay = false;
        this.savedRemainingDelayMs = 0L;
        this.worldReadySinceMs = 0L;
    }

    // ====================== RECORDING HOOKS ======================

    public void onRecordMouseMove(double xpos, double ypos) {
        if (!recording || replayingInput) return;
        Minecraft mc = Minecraft.getInstance();
        if (isOwnScreen(mc)) return;

        long elapsedMs = (System.nanoTime() - recordStartNs) / 1_000_000L;
        boolean inGui = mc.screen != null && !mc.mouseHandler.isMouseGrabbed();

        if (!hasLastMousePos) {
            lastMouseX = xpos;
            lastMouseY = ypos;
            hasLastMousePos = true;
            return;
        }

        double dx = xpos - lastMouseX;
        double dy = ypos - lastMouseY;
        lastMouseX = xpos;
        lastMouseY = ypos;

        if (!ModConfig.get().recordMouseMove) {
            return;
        }

        if (elapsedMs - lastMoveRecordMs < 16L) {
            return;
        }
        lastMoveRecordMs = elapsedMs;

        if (inGui) {
            double[] rel = toRelativeGuiPos(mc.getWindow(), xpos, ypos);
            currentMacro.events.add(MacroEvent.mouseMoveGui(elapsedMs, rel[0], rel[1]));
        } else if (Math.abs(dx) > 0.01 || Math.abs(dy) > 0.01) {
            currentMacro.events.add(MacroEvent.mouseMove3D(elapsedMs, dx, dy));
        }
    }

    public void onRecordMouseButton(int button, int action, int modifiers) {
        if (!recording || replayingInput) return;
        Minecraft mc = Minecraft.getInstance();
        if (isOwnScreen(mc)) return;

        long elapsedMs = (System.nanoTime() - recordStartNs) / 1_000_000L;
        boolean inGui = mc.screen != null && !mc.mouseHandler.isMouseGrabbed();
        double[] rel = toRelativeGuiPos(mc.getWindow(), mc.mouseHandler.xpos(), mc.mouseHandler.ypos());

        currentMacro.events.add(MacroEvent.mouseButton(elapsedMs, button, action, modifiers, inGui, rel[0], rel[1]));
    }

    public void onRecordMouseScroll(double xOff, double yOff) {
        if (!recording || replayingInput) return;
        Minecraft mc = Minecraft.getInstance();
        if (isOwnScreen(mc)) return;

        long elapsedMs = (System.nanoTime() - recordStartNs) / 1_000_000L;
        boolean inGui = mc.screen != null && !mc.mouseHandler.isMouseGrabbed();
        currentMacro.events.add(MacroEvent.mouseScroll(elapsedMs, xOff, yOff, inGui));
    }

    public void onRecordKey(int key, int scancode, int action, int modifiers) {
        if (!recording || replayingInput) return;
        if (!ModConfig.get().recordKeyboard) return;
        Minecraft mc = Minecraft.getInstance();
        if (isOwnScreen(mc)) return;

        long elapsedMs = (System.nanoTime() - recordStartNs) / 1_000_000L;
        boolean inGui = mc.screen != null;
        currentMacro.events.add(MacroEvent.key(elapsedMs, key, scancode, action, modifiers, inGui));
    }

    // ====================== PLAYBACK ENGINE ======================

    public void updatePlayback() {
        if (!playing || replayingInput) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) {
            onClientDisconnected();
            return;
        }
        if (currentMacro == null || currentMacro.events.isEmpty()) {
            emergencyStop(false);
            return;
        }

        if (isOwnScreen(mc)) {
            return;
        }

        long now = System.currentTimeMillis();

        int processed = 0;
        while (playing && now >= nextEventExecuteMs && processed < 8) {
            processed++;

            if (waitingLoopDelay) {
                waitingLoopDelay = false;
                eventIndex = 0;
                long firstGap = scaledDelay(currentMacro.events.get(0).timeMs, true);
                nextEventExecuteMs = now + firstGap;
                if (now < nextEventExecuteMs) {
                    break;
                }
            }

            if (eventIndex >= currentMacro.events.size()) {
                completedLoops++;
                ModConfig cfg = ModConfig.get();
                if (!cfg.infiniteLoop && completedLoops >= cfg.loopCount) {
                    emergencyStop(false);
                    statusBanner = "Finished (" + completedLoops + " loops)";
                    sendClientNote("§a✔ TinyMacGz: Selesai menjalankan " + completedLoops + " pengulangan.");
                    return;
                }

                long loopPause = cfg.loopDelayMs;
                if (cfg.humanize && cfg.timingJitterMs > 0) {
                    int extraJitter = Math.max(cfg.timingJitterMs, (int) Math.min(800, loopPause * 0.06));
                    loopPause += randomSigned(extraJitter);
                }
                waitingLoopDelay = true;
                nextEventExecuteMs = now + Math.max(20L, loopPause);
                break;
            }

            MacroEvent event = currentMacro.events.get(eventIndex);
            dispatchEvent(mc, event);

            long prevTime = event.timeMs;
            eventIndex++;

            if (eventIndex < currentMacro.events.size()) {
                long rawDelta = Math.max(0L, currentMacro.events.get(eventIndex).timeMs - prevTime);
                boolean applyJitter = currentMacro.events.get(eventIndex).type != MacroEvent.Type.MOUSE_MOVE_GUI
                        && currentMacro.events.get(eventIndex).type != MacroEvent.Type.MOUSE_MOVE_3D;
                nextEventExecuteMs = now + scaledDelay(rawDelta, applyJitter);
            } else {
                nextEventExecuteMs = now;
            }
        }
    }

    private void dispatchEvent(Minecraft mc, MacroEvent event) {
        Window window = mc.getWindow();
        long handle = window.handle();
        MouseHandlerInvoker mouseInvoker = (MouseHandlerInvoker) mc.mouseHandler;
        KeyboardHandlerInvoker keyInvoker = (KeyboardHandlerInvoker) mc.keyboardHandler;

        // Jangan geser kursor OS Windows saat Minecraft tidak aktif / di-minimize
        boolean moveOsCursor = mc.isWindowActive()
                && window.getScreenWidth() > 0
                && window.getScreenHeight() > 0;

        replayingInput = true;
        try {
            switch (event.type) {
                case MOUSE_MOVE_GUI -> {
                    if (mc.screen != null && !mc.mouseHandler.isMouseGrabbed()) {
                        double[] screenPos = fromRelativeGuiPos(window, event.x, event.y, false);
                        if (moveOsCursor) {
                            GLFW.glfwSetCursorPos(handle, screenPos[0], screenPos[1]);
                        }
                        mouseInvoker.tinymacgz$invokeOnMove(handle, screenPos[0], screenPos[1]);
                    }
                }
                case MOUSE_MOVE_3D -> {
                    if (mc.mouseHandler.isMouseGrabbed()) {
                        double targetX = mc.mouseHandler.xpos() + event.x;
                        double targetY = mc.mouseHandler.ypos() + event.y;
                        mouseInvoker.tinymacgz$invokeOnMove(handle, targetX, targetY);
                    }
                }
                case MOUSE_BUTTON -> {
                    if (event.inGui && mc.screen != null && !mc.mouseHandler.isMouseGrabbed()) {
                        double[] screenPos = fromRelativeGuiPos(window, event.x, event.y, event.action == GLFW.GLFW_PRESS);
                        if (moveOsCursor) {
                            GLFW.glfwSetCursorPos(handle, screenPos[0], screenPos[1]);
                        }
                        mouseInvoker.tinymacgz$invokeOnMove(handle, screenPos[0], screenPos[1]);
                    }

                    if (event.action == GLFW.GLFW_PRESS) {
                        activeMouseButtons.add(event.code);
                    } else if (event.action == GLFW.GLFW_RELEASE) {
                        activeMouseButtons.remove(event.code);
                    }

                    mouseInvoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(event.code, event.modifiers), event.action);
                }
                case MOUSE_SCROLL -> {
                    mouseInvoker.tinymacgz$invokeOnScroll(handle, event.x, event.y);
                }
                case KEY -> {
                    if (event.action == GLFW.GLFW_PRESS) {
                        activeKeys.put(event.code, event.scancode);
                    } else if (event.action == GLFW.GLFW_RELEASE) {
                        activeKeys.remove(event.code);
                    }
                    keyInvoker.tinymacgz$invokeKeyPress(handle, event.action, new KeyEvent(event.code, event.scancode, event.modifiers));
                }
            }
        } finally {
            replayingInput = false;
        }
    }

    private void releaseHeldInputs() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) {
            activeMouseButtons.clear();
            activeKeys.clear();
            return;
        }
        long handle = mc.getWindow().handle();
        MouseHandlerInvoker mouseInvoker = (MouseHandlerInvoker) mc.mouseHandler;
        KeyboardHandlerInvoker keyInvoker = (KeyboardHandlerInvoker) mc.keyboardHandler;

        replayingInput = true;
        try {
            for (int btn : new HashSet<>(activeMouseButtons)) {
                mouseInvoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(btn, 0), GLFW.GLFW_RELEASE);
            }
            activeMouseButtons.clear();

            for (Map.Entry<Integer, Integer> entry : new HashMap<>(activeKeys).entrySet()) {
                keyInvoker.tinymacgz$invokeKeyPress(handle, GLFW.GLFW_RELEASE, new KeyEvent(entry.getKey(), entry.getValue(), 0));
            }
            activeKeys.clear();
        } finally {
            replayingInput = false;
        }
    }

    private long scaledDelay(long rawMs, boolean allowHumanJitter) {
        ModConfig cfg = ModConfig.get();
        double scaled = rawMs / Math.max(0.1, cfg.playbackSpeed);
        if (allowHumanJitter && cfg.humanize && cfg.timingJitterMs > 0) {
            double gaussian = random.nextGaussian() * (cfg.timingJitterMs * 0.45);
            double clamped = Math.max(-cfg.timingJitterMs, Math.min(cfg.timingJitterMs, gaussian));
            scaled += clamped;
        }
        return Math.max(0L, Math.round(scaled));
    }

    private int randomSigned(int maxAbs) {
        if (maxAbs <= 0) return 0;
        double g = random.nextGaussian() * (maxAbs * 0.45);
        return (int) Math.max(-maxAbs, Math.min(maxAbs, Math.round(g)));
    }

    private double[] toRelativeGuiPos(Window window, double screenX, double screenY) {
        double guiW = Math.max(1.0, window.getGuiScaledWidth());
        double guiH = Math.max(1.0, window.getGuiScaledHeight());
        double scrW = Math.max(1.0, window.getScreenWidth());
        double scrH = Math.max(1.0, window.getScreenHeight());

        double guiX = screenX * guiW / scrW;
        double guiY = screenY * guiH / scrH;
        return new double[]{guiX - (guiW / 2.0), guiY - (guiH / 2.0)};
    }

    private double[] fromRelativeGuiPos(Window window, double relGuiX, double relGuiY, boolean applyPixelJitter) {
        ModConfig cfg = ModConfig.get();
        double jitterX = 0.0;
        double jitterY = 0.0;
        if (applyPixelJitter && cfg.humanize && cfg.pixelJitterPx > 0) {
            jitterX = (random.nextDouble() * 2.0 - 1.0) * cfg.pixelJitterPx;
            jitterY = (random.nextDouble() * 2.0 - 1.0) * cfg.pixelJitterPx;
        }

        double guiW = Math.max(1.0, window.getGuiScaledWidth());
        double guiH = Math.max(1.0, window.getGuiScaledHeight());
        double scrW = Math.max(1.0, window.getScreenWidth());
        double scrH = Math.max(1.0, window.getScreenHeight());

        Minecraft mc = Minecraft.getInstance();
        double centerGuiX = (mc.screen != null) ? (mc.screen.width / 2.0) : (guiW / 2.0);
        double centerGuiY = (mc.screen != null) ? (mc.screen.height / 2.0) : (guiH / 2.0);

        double targetGuiX = centerGuiX + relGuiX + jitterX;
        double targetGuiY = centerGuiY + relGuiY + jitterY;

        double targetScreenX = targetGuiX * scrW / guiW;
        double targetScreenY = targetGuiY * scrH / guiH;
        return new double[]{targetScreenX, targetScreenY};
    }

    private void sendClientNote(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendOverlayMessage(Component.literal(message));
        }
    }
}
