package com.tinymacgz.macro;

import java.util.ArrayList;
import java.util.List;

public class MacroData {
    public String name = "untitled";
    public long durationMs = 0;
    public int clickCount = 0;
    public List<MacroEvent> events = new ArrayList<>();

    public MacroData() {
    }

    public MacroData(String name) {
        this.name = name;
    }

    public void recalculateStats() {
        int clicks = 0;
        long maxTime = 0;
        for (MacroEvent e : events) {
            if (e.timeMs > maxTime) {
                maxTime = e.timeMs;
            }
            if (e.type == MacroEvent.Type.MOUSE_BUTTON && e.action == 1) {
                clicks++;
            }
        }
        this.clickCount = clicks;
        this.durationMs = maxTime;
    }
}
