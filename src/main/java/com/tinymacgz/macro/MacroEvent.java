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

    public double x;
    public double y;

    public int code;
    public int scancode;
    public int action;
    public int modifiers;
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
