package com.tinymacgz.auth;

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
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.regex.Pattern;

public class AutoLoginManager {
    private static final AutoLoginManager INSTANCE = new AutoLoginManager();
    private final Random random = new Random();

    private static final String[] LOGIN_KEYWORDS = {
            "log in", "login", "masuk", "sign in", "signin", "submit", "confirm", "continue", "lanjut", "ok", "enter"
    };

    private static final String[] EXCLUDED_KEYWORDS = {
            "logout", "log out", "keluar", "cancel", "batal", "back", "kembali",
            "disconnect", "exit", "close", "tutup", "register", "daftar", "forgot", "lupa", "help", "bantuan"
    };

    private enum Stage {
        IDLE,
        WAIT_BEFORE_FILL,
        WAIT_BUTTON_READY,
        WAIT_BEFORE_CLICK,
        RELEASE_CLICK,
        VERIFY_OR_FALLBACK,
        RELEASE_FALLBACK_KEY
    }

    private Stage stage = Stage.IDLE;
    private Screen trackedScreen = null;
    private Screen lastCompletedScreen = null;
    private long stageTargetTimeMs = 0L;
    private long lastAttemptTimeMs = 0L;
    private long waitButtonStartMs = 0L;
    private boolean injectingInput = false;

    public static AutoLoginManager getInstance() {
        return INSTANCE;
    }

    public boolean isInjectingInput() {
        return injectingInput;
    }

    public void tick(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.autoLoginEnabled || cfg.autoLoginPassword == null || cfg.autoLoginPassword.isEmpty()) {
            cleanupActiveInputs(mc);
            reset();
            return;
        }

        Screen screen = mc.screen;
        if (screen == null
                || screen instanceof TinyMacGzScreen
                || screen instanceof AutoLoginScreen
                || screen instanceof ConfirmDeleteScreen
                || screen instanceof PresetMacroScreen
                || screen instanceof AutoTradeConfigScreen
                || screen instanceof AutoGachaConfigScreen
                || screen instanceof AfkGuardConfigScreen
                || screen instanceof AddTradePickerScreen
                || screen instanceof AutoFarmConfigScreen
                || screen instanceof BlackjackConfigScreen) {
            cleanupActiveInputs(mc);
            reset();
            if (screen == null) {
                lastCompletedScreen = null;
            }
            return;
        }

        if (trackedScreen != null && trackedScreen != screen) {
            cleanupActiveInputs(mc);
            reset();
        }

        if (screen == lastCompletedScreen) {
            return;
        }

        long now = System.currentTimeMillis();

        if (stage == Stage.IDLE) {
            if (now - lastAttemptTimeMs < 4000L) {
                return;
            }

            if (isPasswordDialogScreen(screen)) {
                trackedScreen = screen;
                int jitter = cfg.humanize ? random.nextInt(180) : 0;
                stageTargetTimeMs = now + cfg.autoLoginDelayMs + jitter;
                stage = Stage.WAIT_BEFORE_FILL;
            }
            return;
        }

        if (now < stageTargetTimeMs) {
            return;
        }

        switch (stage) {
            case WAIT_BEFORE_FILL -> {
                List<EditBox> boxes = new ArrayList<>();
                List<AbstractButton> buttons = new ArrayList<>();
                collectWidgets(screen, boxes, buttons);

                if (boxes.isEmpty()) {
                    reset();
                    return;
                }

                EditBox passwordBox = boxes.get(0);
                screen.setFocused(passwordBox);
                passwordBox.setFocused(true);
                passwordBox.setValue(cfg.autoLoginPassword);

                waitButtonStartMs = now;
                int pause = cfg.humanize ? (220 + random.nextInt(160)) : 120;
                stageTargetTimeMs = now + pause;
                stage = Stage.WAIT_BUTTON_READY;
            }
            case WAIT_BUTTON_READY -> {
                List<EditBox> boxes = new ArrayList<>();
                List<AbstractButton> buttons = new ArrayList<>();
                collectWidgets(screen, boxes, buttons);

                AbstractButton loginBtn = autoDetectLoginButton(buttons);
                if (loginBtn == null || !loginBtn.visible) {
                    lastCompletedScreen = screen;
                    lastAttemptTimeMs = now;
                    reset();
                    return;
                }

                if (!loginBtn.active) {
                    if (now - waitButtonStartMs > 4000L) {
                        lastCompletedScreen = screen;
                        lastAttemptTimeMs = now;
                        reset();
                    } else {
                        stageTargetTimeMs = now + 150L;
                    }
                    return;
                }

                moveCursorToButton(mc, loginBtn, cfg.humanize);
                stageTargetTimeMs = now + (cfg.humanize ? (110L + random.nextInt(70)) : 80L);
                stage = Stage.WAIT_BEFORE_CLICK;
            }
            case WAIT_BEFORE_CLICK -> {
                List<EditBox> boxes = new ArrayList<>();
                List<AbstractButton> buttons = new ArrayList<>();
                collectWidgets(screen, boxes, buttons);

                AbstractButton loginBtn = autoDetectLoginButton(buttons);
                if (loginBtn == null || !loginBtn.active || !loginBtn.visible) {
                    lastCompletedScreen = screen;
                    lastAttemptTimeMs = now;
                    reset();
                    return;
                }

                for (EditBox box : boxes) {
                    box.setFocused(false);
                }
                screen.setFocused(loginBtn);

                moveCursorToButton(mc, loginBtn, cfg.humanize);
                pressLeftClick(mc);

                stageTargetTimeMs = now + 60L;
                stage = Stage.RELEASE_CLICK;
            }
            case RELEASE_CLICK -> {
                releaseLeftClick(mc);
                stageTargetTimeMs = now + 450L;
                stage = Stage.VERIFY_OR_FALLBACK;
            }
            case VERIFY_OR_FALLBACK -> {
                List<EditBox> boxes = new ArrayList<>();
                List<AbstractButton> buttons = new ArrayList<>();
                collectWidgets(screen, boxes, buttons);

                AbstractButton loginBtn = autoDetectLoginButton(buttons);
                if (loginBtn != null && loginBtn.active && loginBtn.visible) {
                    for (EditBox box : boxes) {
                        box.setFocused(false);
                    }
                    screen.setFocused(loginBtn);
                    pressKey(mc, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_PRESS);
                    stageTargetTimeMs = now + 60L;
                    stage = Stage.RELEASE_FALLBACK_KEY;
                } else {
                    lastCompletedScreen = screen;
                    lastAttemptTimeMs = now;
                    reset();
                }
            }
            case RELEASE_FALLBACK_KEY -> {
                pressKey(mc, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_RELEASE);
                lastCompletedScreen = screen;
                lastAttemptTimeMs = now;
                reset();
            }
            default -> reset();
        }
    }

    private void cleanupActiveInputs(Minecraft mc) {
        if (stage == Stage.RELEASE_CLICK) {
            releaseLeftClick(mc);
        } else if (stage == Stage.RELEASE_FALLBACK_KEY) {
            pressKey(mc, GLFW.GLFW_KEY_ENTER, GLFW.GLFW_RELEASE);
        }
    }

    private boolean isPasswordDialogScreen(Screen screen) {
        List<EditBox> boxes = new ArrayList<>();
        List<AbstractButton> buttons = new ArrayList<>();
        collectWidgets(screen, boxes, buttons);

        if (boxes.isEmpty() || buttons.isEmpty()) {
            return false;
        }

        AbstractButton loginBtn = autoDetectLoginButton(buttons);
        if (loginBtn == null) {
            return false;
        }

        String title = screen.getTitle().getString().toLowerCase(Locale.ROOT);
        if (title.contains("password") || title.contains("login") || title.contains("log in")
                || title.contains("masuk") || title.contains("auth") || title.contains("sign in")) {
            return true;
        }

        for (AbstractButton b : buttons) {
            String msg = b.getMessage().getString().toLowerCase(Locale.ROOT);
            if (msg.contains("logout") || msg.contains("log out")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Auto-detect tombol login secara otomatis tanpa perlu input nama tombol dari user:
     * 1. Prioritas cocok persis dengan kata kunci login umum.
     * 2. Prioritas mengandung kata kunci login umum (dan bukan tombol batal/logout).
     * 3. Fallback: tombol aktif pertama di layar dialog yang bukan tombol keluar/batal.
     */
    private AbstractButton autoDetectLoginButton(List<AbstractButton> buttons) {
        // 1. Exact match
        for (String kw : LOGIN_KEYWORDS) {
            for (AbstractButton btn : buttons) {
                String msg = btn.getMessage().getString().trim().toLowerCase(Locale.ROOT);
                if (msg.equals(kw)) {
                    return btn;
                }
            }
        }

        // 2. Whole-word match (agar "ok" tidak pernah salah cocok dengan "book" atau "token")
        for (String kw : LOGIN_KEYWORDS) {
            for (AbstractButton btn : buttons) {
                String msg = btn.getMessage().getString().trim().toLowerCase(Locale.ROOT);
                if (containsWholePhrase(msg, kw) && !isExcludedButton(msg)) {
                    return btn;
                }
            }
        }

        // 3. Universal fallback: tombol non-excluded pertama
        for (AbstractButton btn : buttons) {
            String msg = btn.getMessage().getString().trim().toLowerCase(Locale.ROOT);
            if (!msg.isEmpty() && !isExcludedButton(msg)) {
                return btn;
            }
        }

        return null;
    }

    private boolean isExcludedButton(String msgLower) {
        for (String bad : EXCLUDED_KEYWORDS) {
            if (containsWholePhrase(msgLower, bad)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsWholePhrase(String textLower, String phraseLower) {
        if (textLower == null || textLower.isEmpty() || phraseLower == null || phraseLower.isEmpty()) {
            return false;
        }
        String regex = "(^|[^a-z0-9])" + Pattern.quote(phraseLower) + "($|[^a-z0-9])";
        return Pattern.compile(regex).matcher(textLower).find();
    }

    private void collectWidgets(ContainerEventHandler container, List<EditBox> boxes, List<AbstractButton> buttons) {
        for (GuiEventListener child : container.children()) {
            if (child instanceof EditBox editBox && editBox.visible) {
                boxes.add(editBox);
            } else if (child instanceof AbstractButton button && button.visible) {
                buttons.add(button);
            }
            if (child instanceof ContainerEventHandler nested) {
                collectWidgets(nested, boxes, buttons);
            }
        }
    }

    private void moveCursorToButton(Minecraft mc, AbstractButton btn, boolean humanize) {
        injectingInput = true;
        try {
            Window window = mc.getWindow();
            long handle = window.handle();

            double jitterX = humanize ? (random.nextDouble() * 6.0 - 3.0) : 0.0;
            double jitterY = humanize ? (random.nextDouble() * 4.0 - 2.0) : 0.0;

            double guiX = btn.getX() + (btn.getWidth() / 2.0) + jitterX;
            double guiY = btn.getY() + (btn.getHeight() / 2.0) + jitterY;

            double scrX = guiX * window.getScreenWidth() / Math.max(1.0, window.getGuiScaledWidth());
            double scrY = guiY * window.getScreenHeight() / Math.max(1.0, window.getGuiScaledHeight());

            MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
            if (mc.isWindowActive()) {
                GLFW.glfwSetCursorPos(handle, scrX, scrY);
            }
            invoker.tinymacgz$invokeOnMove(handle, scrX, scrY);
        } finally {
            injectingInput = false;
        }
    }

    private void pressLeftClick(Minecraft mc) {
        if (mc == null || mc.getWindow() == null) return;
        injectingInput = true;
        try {
            long handle = mc.getWindow().handle();
            MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
            invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(0, 0), GLFW.GLFW_PRESS);
        } finally {
            injectingInput = false;
        }
    }

    private void releaseLeftClick(Minecraft mc) {
        if (mc == null || mc.getWindow() == null) return;
        injectingInput = true;
        try {
            long handle = mc.getWindow().handle();
            MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
            invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(0, 0), GLFW.GLFW_RELEASE);
        } finally {
            injectingInput = false;
        }
    }

    private void pressKey(Minecraft mc, int keyCode, int action) {
        if (mc == null || mc.getWindow() == null) return;
        injectingInput = true;
        try {
            long handle = mc.getWindow().handle();
            KeyboardHandlerInvoker invoker = (KeyboardHandlerInvoker) mc.keyboardHandler;
            invoker.tinymacgz$invokeKeyPress(handle, action, new KeyEvent(keyCode, 0, 0));
        } finally {
            injectingInput = false;
        }
    }

    private void reset() {
        stage = Stage.IDLE;
        trackedScreen = null;
        stageTargetTimeMs = 0L;
        waitButtonStartMs = 0L;
    }
}
