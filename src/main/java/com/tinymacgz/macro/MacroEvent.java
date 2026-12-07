package com.tinymacgz.macro;

public class MacroEvent {
    public enum Type {
        MOUSE_MOVE_GUI,
        MOUSE_MOVE_3D,
        MOUSE_BUTTON,
        MOUSE_SCROLL,
        KEY
    }

    public Type type;
    public long timeMs;

    // Untuk GUI: koordinat relatif terhadap titik tengah layar GUI (guiX - guiWidth/2)
    // Untuk 3D: delta pergerakan mouse (dx, dy)
    // Untuk SCROLL: xoffset, yoffset
    public double x;
    public double y;

    // Untuk MOUSE_BUTTON: button (0=kiri, 1=kanan, 2=tengah)
    // Untuk KEY: GLFW key code
    public int code;

    // Untuk KEY: scancode
    public int scancode;

    // GLFW action: 0=RELEASE, 1=PRESS, 2=REPEAT
    public int action;

    // GLFW modifiers (Shift, Ctrl, Alt)
    public int modifiers;

    // Apakah saat event ini direkam, posisi berada di dalam Screen/GUI
    public boolean inGui;

    public MacroEvent() {
    }

    public static MacroEvent mouseMoveGui(long timeMs, double relGuiX, double relGuiY) {
        MacroEvent e = new MacroEvent();
        e.type = Type.MOUSE_MOVE_GUI;
        e.timeMs = timeMs;
        e.x = relGuiX;
        e.y = relGuiY;
        e.inGui = true;
        return e;
    }

    public static MacroEvent mouseMove3D(long timeMs, double dx, double dy) {
        MacroEvent e = new MacroEvent();
        e.type = Type.MOUSE_MOVE_3D;
        e.timeMs = timeMs;
        e.x = dx;
        e.y = dy;
        e.inGui = false;
        return e;
    }

    public static MacroEvent mouseButton(long timeMs, int button, int action, int modifiers, boolean inGui, double relGuiX, double relGuiY) {
        MacroEvent e = new MacroEvent();
        e.type = Type.MOUSE_BUTTON;
        e.timeMs = timeMs;
        e.code = button;
        e.action = action;
        e.modifiers = modifiers;
        e.inGui = inGui;
        e.x = relGuiX;
        e.y = relGuiY;
        return e;
    }

    public static MacroEvent mouseScroll(long timeMs, double xOff, double yOff, boolean inGui) {
        MacroEvent e = new MacroEvent();
        e.type = Type.MOUSE_SCROLL;
        e.timeMs = timeMs;
        e.x = xOff;
        e.y = yOff;
        e.inGui = inGui;
        return e;
    }

    public static MacroEvent key(long timeMs, int key, int scancode, int action, int modifiers, boolean inGui) {
        MacroEvent e = new MacroEvent();
        e.type = Type.KEY;
        e.timeMs = timeMs;
        e.code = key;
        e.scancode = scancode;
        e.action = action;
        e.modifiers = modifiers;
        e.inGui = inGui;
        return e;
    }
}
