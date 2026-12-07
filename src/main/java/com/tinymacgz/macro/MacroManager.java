package com.tinymacgz.macro;

import com.mojang.blaze3d.platform.Window;
import com.tinymacgz.config.ModConfig;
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
    private final Random random = new Random();

    private boolean recording = false;
    private boolean playing = false;
    private boolean replayingInput = false;

    private MacroData currentMacro = new MacroData("unsaved");

    // Recording state
    private long recordStartNs = 0L;
    private long lastMoveRecordMs = -100L;
    private boolean hasLastMousePos = false;
    private double lastMouseX = 0.0;
    private double lastMouseY = 0.0;

    // Playback state
    private int eventIndex = 0;
    private int completedLoops = 0;
    private long nextEventExecuteMs = 0L;
    private boolean waitingLoopDelay = false;

    // Track tombol yang sedang ditekan agar bisa dilepas rapi saat Stop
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

    public void toggleRecording() {
        if (recording) {
            stopRecording();
        } else {
            startRecording();
        }
    }

    public void startRecording() {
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
        sendClientNote("§c● TinyMacGz: Rekaman dimulai! Tekan F6 lagi untuk selesai.");
    }

    public void stopRecording() {
        if (!recording) return;
        this.recording = false;
        this.currentMacro.recalculateStats();
        this.statusBanner = "Recorded " + currentMacro.events.size() + " events";
        sendClientNote("§a■ TinyMacGz: Rekaman selesai (" + currentMacro.clickCount + " klik, " +
                String.format("%.2f", currentMacro.durationMs / 1000.0) + "d). Buka menu (G) untuk simpan/putar.");
    }

    public void togglePlayback() {
        if (playing) {
            emergencyStop(true);
        } else {
            startPlayback();
        }
    }

    public void startPlayback() {
        if (recording) {
            stopRecording();
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        if (currentMacro == null || currentMacro.events.isEmpty()) {
            sendClientNote("§e[TinyMacGz] Belum ada rekaman! Tekan F6 untuk merekam atau muat makro dari GUI (G).");
            return;
        }

        // Tutup GUI TinyMacGz sendiri jika masih terbuka
        if (mc.screen instanceof TinyMacGzScreen) {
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
        sendClientNote("§a▶ TinyMacGz: Memutar '" + currentMacro.name + "' (Loop: " + loopStr + "). Tekan F8 untuk stop.");
    }

    public void emergencyStop(boolean notify) {
        boolean wasActive = recording || playing;
        recording = false;
        playing = false;
        waitingLoopDelay = false;
        releaseHeldInputs();
        if (wasActive) {
            statusBanner = "Stopped";
            if (notify) {
                sendClientNote("§6■ TinyMacGz: Dihentikan.");
            }
        }
    }

    // ====================== RECORDING HOOKS ======================

    public void onRecordMouseMove(double xpos, double ypos) {
        if (!recording || replayingInput) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof TinyMacGzScreen) return;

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

        // Sampling cerdas ~16ms agar file makro tetap ringan namun gerakan kursor halus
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
        if (mc.screen instanceof TinyMacGzScreen) return;

        long elapsedMs = (System.nanoTime() - recordStartNs) / 1_000_000L;
        boolean inGui = mc.screen != null && !mc.mouseHandler.isMouseGrabbed();
        double[] rel = toRelativeGuiPos(mc.getWindow(), mc.mouseHandler.xpos(), mc.mouseHandler.ypos());

        currentMacro.events.add(MacroEvent.mouseButton(elapsedMs, button, action, modifiers, inGui, rel[0], rel[1]));
    }

    public void onRecordMouseScroll(double xOff, double yOff) {
        if (!recording || replayingInput) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof TinyMacGzScreen) return;

        long elapsedMs = (System.nanoTime() - recordStartNs) / 1_000_000L;
        boolean inGui = mc.screen != null && !mc.mouseHandler.isMouseGrabbed();
        currentMacro.events.add(MacroEvent.mouseScroll(elapsedMs, xOff, yOff, inGui));
    }

    public void onRecordKey(int key, int scancode, int action, int modifiers) {
        if (!recording || replayingInput) return;
        if (!ModConfig.get().recordKeyboard) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof TinyMacGzScreen) return;

        long elapsedMs = (System.nanoTime() - recordStartNs) / 1_000_000L;
        boolean inGui = mc.screen != null;
        currentMacro.events.add(MacroEvent.key(elapsedMs, key, scancode, action, modifiers, inGui));
    }

    // ====================== PLAYBACK ENGINE ======================

    public void updatePlayback() {
        if (!playing || replayingInput) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || currentMacro == null || currentMacro.events.isEmpty()) {
            emergencyStop(false);
            return;
        }

        // Jangan jalankan makro di dalam menu pengaturan TinyMacGz
        if (mc.screen instanceof TinyMacGzScreen) {
            return;
        }

        long now = System.currentTimeMillis();

        // Eksekusi semua event yang sudah jatuh tempo pada frame ini (dibatasi 8 per frame agar tidak lag)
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

                // Tunggu loop delay + variasi humanizer sebelum mengulang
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
                // Akan memicu pengecekan loop di iterasi berikutnya
                nextEventExecuteMs = now;
            }
        }
    }

    private void dispatchEvent(Minecraft mc, MacroEvent event) {
        Window window = mc.getWindow();
        long handle = window.handle();
        MouseHandlerInvoker mouseInvoker = (MouseHandlerInvoker) mc.mouseHandler;
        KeyboardHandlerInvoker keyInvoker = (KeyboardHandlerInvoker) mc.keyboardHandler;

        replayingInput = true;
        try {
            switch (event.type) {
                case MOUSE_MOVE_GUI -> {
                    if (mc.screen != null && !mc.mouseHandler.isMouseGrabbed()) {
                        double[] screenPos = fromRelativeGuiPos(window, event.x, event.y, false);
                        GLFW.glfwSetCursorPos(handle, screenPos[0], screenPos[1]);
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
                    // Pastikan kursor tepat di titik target sebelum klik GUI (plus micro pixel jitter jika Humanizer ON)
                    if (event.inGui && mc.screen != null && !mc.mouseHandler.isMouseGrabbed()) {
                        double[] screenPos = fromRelativeGuiPos(window, event.x, event.y, event.action == GLFW.GLFW_PRESS);
                        GLFW.glfwSetCursorPos(handle, screenPos[0], screenPos[1]);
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
            // Distribusi Gaussian (lebih natural seperti manusia dibanding uniform random)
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
        double guiW = window.getGuiScaledWidth();
        double guiH = window.getGuiScaledHeight();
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

        double guiW = window.getGuiScaledWidth();
        double guiH = window.getGuiScaledHeight();
        double scrW = Math.max(1.0, window.getScreenWidth());
        double scrH = Math.max(1.0, window.getScreenHeight());

        double targetGuiX = (guiW / 2.0) + relGuiX + jitterX;
        double targetGuiY = (guiH / 2.0) + relGuiY + jitterY;

        double targetScreenX = targetGuiX * scrW / guiW;
        double targetScreenY = targetGuiY * scrH / guiH;
        return new double[]{targetScreenX, targetScreenY};
    }

    private void sendClientNote(String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(message), true);
        }
    }
}
