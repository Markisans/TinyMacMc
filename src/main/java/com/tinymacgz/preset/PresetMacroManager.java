package com.tinymacgz.preset;

import com.mojang.blaze3d.platform.InputConstants;
import com.tinymacgz.blackjack.BlackjackManager;
import com.tinymacgz.config.ModConfig;
import com.tinymacgz.guard.AfkGuardManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

public class PresetMacroManager {
    private static final PresetMacroManager INSTANCE = new PresetMacroManager();
    public static final int RELEVANT_MODS_MASK = GLFW.GLFW_MOD_CONTROL | GLFW.GLFW_MOD_SHIFT | GLFW.GLFW_MOD_ALT;

    private long lastAutoSellMs = 0L;
    private long lastAutoRepairMs = 0L;
    private long lastAutoEatCmdMs = 0L;
    private long lastAutoCmdMs = 0L;

    // State Auto Eat (mode FOOD)
    private boolean eatingFood = false;
    private int eatPreviousSlot = -1;
    private int eatFoodSlot = -1;
    private long eatStartMs = 0L;
    private long lastEatAttemptMs = 0L;

    // State Auto Hold Click
    private boolean holdingLeft = false;
    private boolean holdingRight = false;

    public static PresetMacroManager getInstance() {
        return INSTANCE;
    }

    public void tick(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) {
            onDisconnected(mc);
            return;
        }

        ModConfig cfg = ModConfig.get();
        long now = System.currentTimeMillis();

        // CHANGED: Unified conflict arbitration — suppress competing presets while AFK Guard or Blackjack is active!
        boolean guardAlertActive = AfkGuardManager.getInstance().isAlertActive();
        boolean bjActive = BlackjackManager.getInstance().isSessionActive();

        // 1. Auto Sell Inventory (yields to Auto Farm and AFK Guard alerts!)
        if (cfg.presetAutoSellEnabled && !guardAlertActive && !AutoFarmManager.getInstance().isManagingSelling()) {
            tickAutoSell(mc, cfg, now);
        }

        // 2. Auto Repair / Fix (yields while AFK Guard is actively evacuating/idle)
        if (cfg.presetAutoRepairEnabled && !guardAlertActive) {
            tickAutoRepair(mc, cfg, now);
        }

        // 3. Auto Eat (Mode FOOD atau Mode COMMAND; yields during active AFK Guard alert)
        if (cfg.presetAutoEatEnabled && !guardAlertActive) {
            tickAutoEat(mc, cfg, now);
        } else if (eatingFood) {
            stopEatingFood(mc);
        }

        // CHANGED: Auto Hold Click yields to Auto Farm, Auto Gacha, Blackjack, and AFK Guard
        if (cfg.presetAutoHoldEnabled && !eatingFood && !guardAlertActive && !bjActive
                && !cfg.presetAutoFarmEnabled && !cfg.presetAutoGachaEnabled) {
            tickAutoHold(mc, cfg);
        } else {
            releaseHoldButtons(mc);
        }

        // 5. Auto Command Berkala (yields during AFK Guard alert)
        if (cfg.presetAutoCmdEnabled && !guardAlertActive) {
            tickAutoCommand(mc, cfg, now);
        }

        // 6. Auto Trade Villager (Manual & Autonomous multi-floor mode; yields to Auto Gacha & AFK Guard!)
        if (!AutoGachaManager.getInstance().isActive() && !guardAlertActive) {
            AutoTradeManager.getInstance().tick(mc, eatingFood);
        }

        // CHANGED: 7. Auto Gacha Villager (inside Preset Macro)
        AutoGachaManager.getInstance().tick(mc, eatingFood);

        // 8. Standalone Auto Farm
        AutoFarmManager.getInstance().tick(mc, eatingFood);
    }

    private void tickAutoSell(Minecraft mc, ModConfig cfg, long now) {
        long cooldownMs = cfg.presetAutoSellCooldownSec * 1000L;
        if (now - lastAutoSellMs < cooldownMs) {
            return;
        }

        Inventory inv = mc.player.getInventory();
        int emptySlots = 0;
        for (int i = 0; i < 36; i++) {
            if (inv.getItem(i).isEmpty()) {
                emptySlots++;
            }
        }

        if (emptySlots <= cfg.presetAutoSellFreeSlots) {
            if (sendCommandInstant(mc, cfg.presetAutoSellCommand)) {
                lastAutoSellMs = now;
            }
        }
    }

    private void tickAutoRepair(Minecraft mc, ModConfig cfg, long now) {
        long cooldownMs = cfg.presetAutoRepairCooldownSec * 1000L;
        if (now - lastAutoRepairMs < cooldownMs) {
            return;
        }

        ItemStack held = mc.player.getMainHandItem();
        if (held.isEmpty() || !held.isDamageableItem()) {
            return;
        }

        int maxDamage = held.getMaxDamage();
        if (maxDamage <= 0) {
            return;
        }

        int remaining = Math.max(0, maxDamage - held.getDamageValue());
        double pct = (remaining * 100.0) / maxDamage;

        if (pct <= cfg.presetAutoRepairMinPercent) {
            if (sendCommandInstant(mc, cfg.presetAutoRepairCommand)) {
                lastAutoRepairMs = now;
            }
        }
    }

    private void tickAutoEat(Minecraft mc, ModConfig cfg, long now) {
        int foodLevel = mc.player.getFoodData().getFoodLevel();

        if ("COMMAND".equals(cfg.presetAutoEatMode)) {
            if (eatingFood) {
                stopEatingFood(mc);
            }
            long cooldownMs = cfg.presetAutoEatCooldownSec * 1000L;
            if (foodLevel <= cfg.presetAutoEatMinHunger && now - lastAutoEatCmdMs >= cooldownMs) {
                if (sendCommandInstant(mc, cfg.presetAutoEatCommand)) {
                    lastAutoEatCmdMs = now;
                }
            }
            return;
        }

        // Mode FOOD: hanya makan saat tidak membuka layar GUI
        if (mc.screen != null) {
            if (eatingFood) {
                stopEatingFood(mc);
            }
            return;
        }

        if (eatingFood) {
            ItemStack current = mc.player.getInventory().getItem(eatFoodSlot);
            boolean timedOut = (now - eatStartMs) > 4500L;
            boolean foodGone = current.isEmpty() || !current.has(DataComponents.FOOD);

            if ((cfg.presetAutoEatMinHunger < 20 && foodLevel >= 20) || foodGone || timedOut) {
                stopEatingFood(mc);
                return;
            }

            if (mc.player.getInventory().getSelectedSlot() != eatFoodSlot) {
                mc.player.getInventory().setSelectedSlot(eatFoodSlot);
            }
            mc.options.keyUse.setDown(true);
            return;
        }

        if (foodLevel <= cfg.presetAutoEatMinHunger && now - lastEatAttemptMs >= 1500L) {
            int foodSlot = findFoodInHotbar(mc.player.getInventory());
            if (foodSlot >= 0) {
                releaseHoldButtons(mc);
                eatPreviousSlot = mc.player.getInventory().getSelectedSlot();
                eatFoodSlot = foodSlot;
                eatStartMs = now;
                lastEatAttemptMs = now;
                eatingFood = true;

                mc.player.getInventory().setSelectedSlot(eatFoodSlot);
                mc.options.keyUse.setDown(true);
            }
        }
    }

    private int findFoodInHotbar(Inventory inv) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.has(DataComponents.FOOD)) {
                return i;
            }
        }
        return -1;
    }

    private void stopEatingFood(Minecraft mc) {
        if (!eatingFood) return;
        eatingFood = false;
        if (mc != null && mc.options != null) {
            mc.options.keyUse.setDown(false);
        }
        if (mc != null && mc.player != null && eatPreviousSlot >= 0 && eatPreviousSlot < 9) {
            mc.player.getInventory().setSelectedSlot(eatPreviousSlot);
        }
        eatPreviousSlot = -1;
        eatFoodSlot = -1;
    }

    private void tickAutoHold(Minecraft mc, ModConfig cfg) {
        if (mc.screen != null) {
            releaseHoldButtons(mc);
            return;
        }

        if ("RIGHT".equals(cfg.presetAutoHoldButton)) {
            if (holdingLeft) {
                mc.options.keyAttack.setDown(false);
                holdingLeft = false;
            }
            mc.options.keyUse.setDown(true);
            holdingRight = true;
        } else {
            if (holdingRight) {
                mc.options.keyUse.setDown(false);
                holdingRight = false;
            }
            mc.options.keyAttack.setDown(true);
            holdingLeft = true;
        }
    }

    private void releaseHoldButtons(Minecraft mc) {
        if (mc != null && mc.options != null) {
            if (holdingLeft) {
                mc.options.keyAttack.setDown(false);
                holdingLeft = false;
            }
            if (holdingRight) {
                mc.options.keyUse.setDown(false);
                holdingRight = false;
            }
        } else {
            holdingLeft = false;
            holdingRight = false;
        }
    }

    private void tickAutoCommand(Minecraft mc, ModConfig cfg, long now) {
        long intervalMs = cfg.presetAutoCmdIntervalSec * 1000L;
        if (lastAutoCmdMs == 0L) {
            lastAutoCmdMs = now;
            return;
        }
        if (now - lastAutoCmdMs >= intervalMs) {
            if (sendCommandInstant(mc, cfg.presetAutoCmdCommand)) {
                lastAutoCmdMs = now;
            }
        }
    }

    private boolean sendCommandInstant(Minecraft mc, String rawCommand) {
        if (mc == null || mc.player == null || mc.player.connection == null) {
            return false;
        }
        if (rawCommand == null || rawCommand.isBlank()) {
            return false;
        }
        String cmd = rawCommand.trim();
        if (cmd.startsWith("/")) {
            cmd = cmd.substring(1).trim();
        }
        if (cmd.isEmpty()) {
            return false;
        }
        mc.player.connection.sendCommand(cmd);
        return true;
    }

    public void onDisconnected(Minecraft mc) {
        if (eatingFood) {
            stopEatingFood(mc);
        }
        releaseHoldButtons(mc);
        AutoTradeManager.getInstance().onDisconnected();
        AutoGachaManager.getInstance().onDisconnected(mc);
        AutoFarmManager.getInstance().onDisconnected(mc);
        lastAutoCmdMs = 0L;
    }

    // CHANGED: Disable only the 6 standard Preset Macro modules (keeps Auto Farm independent)
    public void disableStandardPresetsOnly(Minecraft mc) {
        ModConfig cfg = ModConfig.get();
        cfg.presetAutoSellEnabled = false;
        cfg.presetAutoRepairEnabled = false;
        cfg.presetAutoEatEnabled = false;
        cfg.presetAutoHoldEnabled = false;
        cfg.presetAutoCmdEnabled = false;
        cfg.presetAutoTradeEnabled = false;
        cfg.presetAutoGachaEnabled = false;
        ModConfig.save();
        if (eatingFood) {
            stopEatingFood(mc);
        }
        releaseHoldButtons(mc);
        AutoTradeManager.getInstance().onDisconnected();
        AutoGachaManager.getInstance().onDisconnected(mc);
    }

    public void disableAll(Minecraft mc) {
        disableStandardPresetsOnly(mc);
        ModConfig cfg = ModConfig.get();
        cfg.presetAutoFarmEnabled = false;
        ModConfig.save();
        // CHANGED: User-triggered disableAll must call stop() so Watchdog stays OFF (never auto-restarts!)
        AutoFarmManager.getInstance().stop(mc, "", false);
    }

    public boolean handleKeybindPress(Minecraft mc, KeyEvent keyEvent) {
        if (mc == null || mc.player == null || mc.screen != null) {
            return false;
        }

        int key = keyEvent.key();
        int mods = keyEvent.modifiers() & RELEVANT_MODS_MASK;
        if (key <= 0 || isModifierOnlyKey(key)) {
            return false;
        }

        ModConfig cfg = ModConfig.get();
        boolean matched = false;

        if (matchesBind(key, mods, cfg.presetAutoSellKey, cfg.presetAutoSellMods)) {
            cfg.presetAutoSellEnabled = !cfg.presetAutoSellEnabled;
            notifyToggle(mc, "Auto Sell", cfg.presetAutoSellEnabled);
            matched = true;
        }
        if (matchesBind(key, mods, cfg.presetAutoRepairKey, cfg.presetAutoRepairMods)) {
            cfg.presetAutoRepairEnabled = !cfg.presetAutoRepairEnabled;
            notifyToggle(mc, "Auto Repair", cfg.presetAutoRepairEnabled);
            matched = true;
        }
        if (matchesBind(key, mods, cfg.presetAutoEatKey, cfg.presetAutoEatMods)) {
            cfg.presetAutoEatEnabled = !cfg.presetAutoEatEnabled;
            if (!cfg.presetAutoEatEnabled) {
                stopEatingFood(mc);
            }
            notifyToggle(mc, "Auto Eat", cfg.presetAutoEatEnabled);
            matched = true;
        }
        if (matchesBind(key, mods, cfg.presetAutoHoldKey, cfg.presetAutoHoldMods)) {
            cfg.presetAutoHoldEnabled = !cfg.presetAutoHoldEnabled;
            if (!cfg.presetAutoHoldEnabled) {
                releaseHoldButtons(mc);
            }
            notifyToggle(mc, "Auto Hold Click", cfg.presetAutoHoldEnabled);
            matched = true;
        }
        if (matchesBind(key, mods, cfg.presetAutoCmdKey, cfg.presetAutoCmdMods)) {
            cfg.presetAutoCmdEnabled = !cfg.presetAutoCmdEnabled;
            lastAutoCmdMs = System.currentTimeMillis();
            notifyToggle(mc, "Auto Command", cfg.presetAutoCmdEnabled);
            matched = true;
        }
        if (matchesBind(key, mods, cfg.presetAutoTradeKey, cfg.presetAutoTradeMods)) {
            cfg.presetAutoTradeEnabled = !cfg.presetAutoTradeEnabled;
            notifyToggle(mc, "Auto Trade", cfg.presetAutoTradeEnabled);
            matched = true;
        }
        // CHANGED: Keybind toggle for Auto Gacha Villager
        if (matchesBind(key, mods, cfg.presetAutoGachaKey, cfg.presetAutoGachaMods)) {
            cfg.presetAutoGachaEnabled = !cfg.presetAutoGachaEnabled;
            if (!cfg.presetAutoGachaEnabled) {
                AutoGachaManager.getInstance().onDisconnected(mc);
            }
            notifyToggle(mc, "Auto Gacha", cfg.presetAutoGachaEnabled);
            matched = true;
        }
        if (matchesBind(key, mods, cfg.presetAutoFarmKey, cfg.presetAutoFarmMods)) {
            cfg.presetAutoFarmEnabled = !cfg.presetAutoFarmEnabled;
            if (!cfg.presetAutoFarmEnabled) {
                // CHANGED: Manual keybind OFF must call stop() so Watchdog treats it as USER STOP (never auto-restarts!)
                AutoFarmManager.getInstance().stop(mc, "", false);
            }
            notifyToggle(mc, "Auto Farm", cfg.presetAutoFarmEnabled);
            matched = true;
        }

        if (matched) {
            ModConfig.save();
        }
        return matched;
    }

    private boolean matchesBind(int key, int mods, int bindKey, int bindMods) {
        return bindKey > 0 && key == bindKey && mods == (bindMods & RELEVANT_MODS_MASK);
    }

    private void notifyToggle(Minecraft mc, String presetName, boolean enabled) {
        if (mc.player != null) {
            String color = enabled ? "§a" : "§c";
            String state = enabled ? "ON" : "OFF";
            mc.player.sendOverlayMessage(Component.literal(color + "✦ Preset " + presetName + ": " + state));
        }
    }

    public boolean hasActivePresets() {
        return ModConfig.get().hasAnyPresetEnabled() || AutoFarmManager.getInstance().isCalibrating();
    }

    public String getActivePresetsSummary() {
        ModConfig cfg = ModConfig.get();
        List<String> active = new ArrayList<>();
        if (cfg.presetAutoSellEnabled) active.add("Sell");
        if (cfg.presetAutoRepairEnabled) active.add("Repair");
        if (cfg.presetAutoEatEnabled) active.add("Eat");
        if (cfg.presetAutoHoldEnabled) active.add("Hold");
        if (cfg.presetAutoCmdEnabled) active.add("Cmd");
        if (cfg.presetAutoTradeEnabled) active.add(AutoTradeManager.getInstance().getHudLabel());
        if (cfg.presetAutoGachaEnabled) active.add(AutoGachaManager.getInstance().getHudLabel());
        if (cfg.presetAutoFarmEnabled || AutoFarmManager.getInstance().isCalibrating()) {
            active.add(AutoFarmManager.getInstance().getHudLabel());
        }
        return String.join(", ", active);
    }

    public static boolean isModifierOnlyKey(int keyCode) {
        return keyCode == GLFW.GLFW_KEY_LEFT_CONTROL
                || keyCode == GLFW.GLFW_KEY_RIGHT_CONTROL
                || keyCode == GLFW.GLFW_KEY_LEFT_SHIFT
                || keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT
                || keyCode == GLFW.GLFW_KEY_LEFT_ALT
                || keyCode == GLFW.GLFW_KEY_RIGHT_ALT
                || keyCode == GLFW.GLFW_KEY_LEFT_SUPER
                || keyCode == GLFW.GLFW_KEY_RIGHT_SUPER;
    }

    public static String formatKeybind(int keyCode, int modifiers) {
        if (keyCode <= 0) {
            return "Not Bound";
        }
        StringBuilder sb = new StringBuilder();
        int cleanMods = modifiers & RELEVANT_MODS_MASK;
        if ((cleanMods & GLFW.GLFW_MOD_CONTROL) != 0) sb.append("Ctrl+");
        if ((cleanMods & GLFW.GLFW_MOD_ALT) != 0) sb.append("Alt+");
        if ((cleanMods & GLFW.GLFW_MOD_SHIFT) != 0) sb.append("Shift+");

        String keyName = InputConstants.Type.KEYSYM.getOrCreate(keyCode).getDisplayName().getString();
        if (keyName == null || keyName.isBlank()) {
            keyName = "Key " + keyCode;
        }
        sb.append(keyName.toUpperCase());
        return sb.toString();
    }
}
