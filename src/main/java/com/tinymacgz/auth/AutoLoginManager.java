package com.tinymacgz.auth;

import com.mojang.blaze3d.platform.Window;
import com.tinymacgz.config.ModConfig;
import com.tinymacgz.gui.AutoLoginScreen;
import com.tinymacgz.gui.TinyMacGzScreen;
import com.tinymacgz.mixin.MouseHandlerInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonInfo;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

public class AutoLoginManager {
    private static final AutoLoginManager INSTANCE = new AutoLoginManager();
    private final Random random = new Random();

    private enum Stage {
        IDLE,
        WAIT_BEFORE_FILL,
        WAIT_BEFORE_CLICK,
        RELEASE_CLICK
    }

    private Stage stage = Stage.IDLE;
    private Screen trackedScreen = null;
    private Screen lastCompletedScreen = null;
    private long stageTargetTimeMs = 0L;
    private long lastAttemptTimeMs = 0L;

    public static AutoLoginManager getInstance() {
        return INSTANCE;
    }

    public void tick(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        if (!cfg.autoLoginEnabled || cfg.autoLoginPassword == null || cfg.autoLoginPassword.isEmpty()) {
            reset();
            return;
        }

        Screen screen = mc.screen;
        if (screen == null || screen instanceof TinyMacGzScreen || screen instanceof AutoLoginScreen) {
            if (stage == Stage.RELEASE_CLICK) {
                releaseLeftClick(mc);
            }
            reset();
            if (screen == null) {
                lastCompletedScreen = null;
            }
            return;
        }

        // Jika layar berubah, reset state yang sedang berjalan
        if (trackedScreen != null && trackedScreen != screen) {
            if (stage == Stage.RELEASE_CLICK) {
                releaseLeftClick(mc);
            }
            reset();
        }

        // Jangan ulangi pada instance layar yang sama persis
        if (screen == lastCompletedScreen) {
            return;
        }

        long now = System.currentTimeMillis();

        if (stage == Stage.IDLE) {
            // Cooldown 4 detik antar percobaan login agar tidak spam jika password salah
            if (now - lastAttemptTimeMs < 4000L) {
                return;
            }

            if (isPasswordDialogScreen(screen, cfg)) {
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

                // Isi password ke kotak input pertama yang aktif
                EditBox passwordBox = boxes.get(0);
                passwordBox.setFocused(true);
                passwordBox.setValue(cfg.autoLoginPassword);

                int clickPause = cfg.humanize ? (220 + random.nextInt(180)) : 120;
                stageTargetTimeMs = now + clickPause;
                stage = Stage.WAIT_BEFORE_CLICK;
            }
            case WAIT_BEFORE_CLICK -> {
                List<EditBox> boxes = new ArrayList<>();
                List<AbstractButton> buttons = new ArrayList<>();
                collectWidgets(screen, boxes, buttons);

                AbstractButton loginBtn = findLoginButton(buttons, cfg.autoLoginButtonText);
                if (loginBtn == null || !loginBtn.active || !loginBtn.visible) {
                    lastCompletedScreen = screen;
                    lastAttemptTimeMs = now;
                    reset();
                    return;
                }

                // Klik tombol Log In lewat pipeline MouseHandler asli Minecraft
                pressButtonCenter(mc, loginBtn, cfg.humanize);
                stageTargetTimeMs = now + 55L;
                stage = Stage.RELEASE_CLICK;
            }
            case RELEASE_CLICK -> {
                releaseLeftClick(mc);
                lastCompletedScreen = screen;
                lastAttemptTimeMs = now;
                reset();
            }
            default -> reset();
        }
    }

    private boolean isPasswordDialogScreen(Screen screen, ModConfig cfg) {
        List<EditBox> boxes = new ArrayList<>();
        List<AbstractButton> buttons = new ArrayList<>();
        collectWidgets(screen, boxes, buttons);

        if (boxes.isEmpty() || buttons.isEmpty()) {
            return false;
        }

        AbstractButton loginBtn = findLoginButton(buttons, cfg.autoLoginButtonText);
        if (loginBtn == null) {
            return false;
        }

        String title = screen.getTitle().getString().toLowerCase(Locale.ROOT);
        if (title.contains("password") || title.contains("login") || title.contains("log in") || title.contains("masuk")) {
            return true;
        }

        // Cek juga jika ada tombol "Logout" / "Keluar" bersama tombol "Log In" + EditBox
        for (AbstractButton b : buttons) {
            String msg = b.getMessage().getString().toLowerCase(Locale.ROOT);
            if (msg.contains("logout") || msg.contains("log out")) {
                return true;
            }
        }
        return false;
    }

    private AbstractButton findLoginButton(List<AbstractButton> buttons, String targetText) {
        String wanted = targetText == null ? "log in" : targetText.trim().toLowerCase(Locale.ROOT);
        for (AbstractButton btn : buttons) {
            String msg = btn.getMessage().getString().trim().toLowerCase(Locale.ROOT);
            if (msg.equals(wanted)) {
                return btn;
            }
        }
        for (AbstractButton btn : buttons) {
            String msg = btn.getMessage().getString().trim().toLowerCase(Locale.ROOT);
            if (msg.contains(wanted) || msg.equals("login") || msg.equals("log in")) {
                return btn;
            }
        }
        return null;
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

    private void pressButtonCenter(Minecraft mc, AbstractButton btn, boolean humanize) {
        Window window = mc.getWindow();
        long handle = window.handle();

        double jitterX = humanize ? (random.nextDouble() * 6.0 - 3.0) : 0.0;
        double jitterY = humanize ? (random.nextDouble() * 4.0 - 2.0) : 0.0;

        double guiX = btn.getX() + (btn.getWidth() / 2.0) + jitterX;
        double guiY = btn.getY() + (btn.getHeight() / 2.0) + jitterY;

        double scrX = guiX * window.getScreenWidth() / Math.max(1.0, window.getGuiScaledWidth());
        double scrY = guiY * window.getScreenHeight() / Math.max(1.0, window.getGuiScaledHeight());

        MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
        GLFW.glfwSetCursorPos(handle, scrX, scrY);
        invoker.tinymacgz$invokeOnMove(handle, scrX, scrY);
        invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(0, 0), GLFW.GLFW_PRESS);
    }

    private void releaseLeftClick(Minecraft mc) {
        if (mc == null || mc.getWindow() == null) return;
        long handle = mc.getWindow().handle();
        MouseHandlerInvoker invoker = (MouseHandlerInvoker) mc.mouseHandler;
        invoker.tinymacgz$invokeOnButton(handle, new MouseButtonInfo(0, 0), GLFW.GLFW_RELEASE);
    }

    private void reset() {
        stage = Stage.IDLE;
        trackedScreen = null;
        stageTargetTimeMs = 0L;
    }
}
