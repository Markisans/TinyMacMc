package com.tinymacgz.guard;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure decision & detection helpers for Multiplayer AFK Guard (no Minecraft dependencies).
 * Designed to be unit-tested standalone without launching the game.
 */
public final class AfkGuardLogic {
    private static final Pattern STRIP_COLOR = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");

    private static final String[] STAFF_KEYWORDS = {
            "owner", "co-owner", "coowner", "admin", "administrator",
            "staff", "developer", "dev", "moderator", "mod", "helper", "sr.mod", "srmod", "jr.mod", "jrmod", "gm"
    };

    private static final String[] SUSPICIOUS_CHAT_TOKENS = {
            "captcha", "anti-afk", "antiafk", "afk check", "macro check", "bot check",
            "verify", "verifikasi", "are you there", "kamu afk", "lagi afk", "pakai macro", "pake macro", "pakai bot", "pake bot"
    };

    private AfkGuardLogic() {
    }

    public static String stripColors(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        return STRIP_COLOR.matcher(raw).replaceAll("").trim();
    }

    public static Set<String> parseCsvLowerSet(String csv) {
        Set<String> out = new HashSet<>();
        if (csv == null || csv.isBlank()) {
            return out;
        }
        for (String part : csv.split("[,;\\n\\r]+")) {
            String t = part.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * Checks whether a player gamertag should be ignored by AFK Guard triggers (e.g. friend "cingkuuuu").
     */
    public static boolean isPlayerIgnored(String playerName, boolean whitelistEnabled, Set<String> ignoredLowerSet) {
        if (!whitelistEnabled || playerName == null || playerName.isBlank() || ignoredLowerSet == null || ignoredLowerSet.isEmpty()) {
            return false;
        }
        return ignoredLowerSet.contains(playerName.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Detects Staff members even on servers using resource-pack image prefixes:
     * checks explicit staff list, TAB team ID/name (e.g. "001_staff", "owner", "dev"),
     * team prefix/suffix text, and display name tokens.
     */
    public static boolean isStaffPlayer(
            String playerName,
            String displayName,
            String teamName,
            String teamPrefix,
            String teamSuffix,
            Set<String> extraStaffLowerSet
    ) {
        String cleanName = stripColors(playerName).toLowerCase(Locale.ROOT);
        if (!cleanName.isEmpty() && extraStaffLowerSet != null && extraStaffLowerSet.contains(cleanName)) {
            return true;
        }
        if (containsStaffToken(teamName)) {
            return true;
        }
        if (containsStaffToken(teamPrefix) || containsStaffToken(teamSuffix)) {
            return true;
        }
        // Only check displayName parts outside the raw username itself so a player named "devin" isn't falsely flagged
        String cleanDisp = stripColors(displayName).toLowerCase(Locale.ROOT);
        if (!cleanDisp.isEmpty() && !cleanDisp.equals(cleanName)) {
            String strippedUser = cleanName.isEmpty() ? cleanDisp : cleanDisp.replace(cleanName, " ");
            if (containsStaffToken(strippedUser)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsStaffToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String clean = stripColors(raw).toLowerCase(Locale.ROOT);
        String[] tokens = clean.split("[^a-z0-9.-]+");
        for (String tok : tokens) {
            if (tok.isEmpty()) continue;
            for (String kw : STAFF_KEYWORDS) {
                if (tok.equals(kw) || (kw.length() >= 4 && tok.contains(kw))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Detects sudden admin crop tampering within a ~1s sample window:
     * - Mass crop/seed disappearance (>= 22% of farmland turned empty without enough player clicks), OR
     * - Sudden instant mass maturation (>= 28% of farmland instantly jumped to mature in 1 second).
     */
    public static String detectAdminCropAnomaly(
            int prevFarm,
            int prevMature,
            int prevEmpty,
            int curFarm,
            int curMature,
            int curEmpty,
            int playerClicksDelta
    ) {
        if (prevFarm < 16 || curFarm < 16) {
            return null;
        }
        int emptyGain = curEmpty - prevEmpty;
        int matureGain = curMature - prevMature;

        // Sudden wipe of crops/seeds across a wide portion of the farm with near-zero player clicks
        if (emptyGain >= Math.max(8, (int) Math.ceil(curFarm * 0.22)) && playerClicksDelta <= 2) {
            return "Bibit/tanaman hilang mendadak (" + emptyGain + " sampel)";
        }
        // Sudden instant growth (e.g. admin bone-meal / tick speed test)
        if (matureGain >= Math.max(10, (int) Math.ceil(curFarm * 0.28))) {
            return "Tanaman matang serentak mendadak (+" + matureGain + " sampel)";
        }
        return null;
    }

    /**
     * Detects suspicious chat/whisper/captcha checks targeting the player.
     */
    public static boolean isSuspiciousChat(String rawMessage, String ownPlayerName) {
        String clean = stripColors(rawMessage).toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) {
            return false;
        }
        // Ignore standard shop/clearlag/farming automated messages
        if (clean.contains("successfully sold") || clean.contains("clearlag") || clean.contains("[tinymacgz]")) {
            return false;
        }
        for (String kw : SUSPICIOUS_CHAT_TOKENS) {
            if (clean.contains(kw)) {
                return true;
            }
        }
        if (ownPlayerName != null && !ownPlayerName.isBlank()) {
            String lowOwn = ownPlayerName.toLowerCase(Locale.ROOT);
            boolean isPrivateMsg = (clean.contains("-> me") || clean.contains("whispers") || clean.contains("[msg]")
                    || clean.contains("pesan dari") || clean.contains("from "));
            if (isPrivateMsg && clean.contains(lowOwn)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Decides priority during Action 1 (CLEAN_AND_SECURE, where harvesting is strictly forbidden):
     * Returns true if we should VACUUM floor loot first, false if we should PLANT empty farmland first.
     */
    public static boolean shouldPrioritizeVacuumBeforePlant(int floorLootItems, int emptyFarmland, int seedsInInventory) {
        if (floorLootItems <= 0) {
            return false;
        }
        if (emptyFarmland <= 0) {
            return true;
        }
        // If we don't yet have enough seeds in inventory to cover all empty farmland, MUST vacuum first!
        if (seedsInInventory < emptyFarmland) {
            return true;
        }
        // If lots of loot on floor relative to small empty farmland area -> vacuum first before ClearLag
        return floorLootItems >= Math.max(64, emptyFarmland * 2);
    }

    /**
     * CHANGED: Pure threat priority selector ensuring STAFF detections ALWAYS beat normal Player detections
     * regardless of entity iteration order in crowded hubs/lobbies.
     */
    public static String selectHigherPriorityThreat(String currentThreat, String candidateThreat) {
        if (candidateThreat == null || candidateThreat.isEmpty()) {
            return currentThreat;
        }
        if (currentThreat == null || currentThreat.isEmpty()) {
            return candidateThreat;
        }
        boolean curStaff = currentThreat.startsWith("STAFF:");
        boolean candStaff = candidateThreat.startsWith("STAFF:");
        if (candStaff && !curStaff) {
            return candidateThreat;
        }
        return currentThreat;
    }
}
