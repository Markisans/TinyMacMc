package com.tinymacgz.preset;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure decision & matching helpers for AutoGachaManager v2 (no Minecraft dependencies).
 * Supports Vanilla level-clamped rules, AdvancedEnchantments books (HoverName + Lore),
 * AE scrolls/trackers, and user custom keywords.
 */
public final class AutoGachaLogic {
    private static final Pattern STRIP_COLOR = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");

    private AutoGachaLogic() {
    }

    public record AimAngles(float yaw, float pitch) {
    }

    public record EncodedTarget(String baseId, int level) {
    }

    public static String stripColors(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return STRIP_COLOR.matcher(raw).replaceAll("").trim();
    }

    public static String normalizeProfessionId(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return "none";
        }
        String trimmed = rawId.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        return (colon >= 0) ? trimmed.substring(colon + 1) : trimmed;
    }

    public static boolean isWoodWorkstation(String profId) {
        String id = normalizeProfessionId(profId);
        return switch (id) {
            case "librarian", "fletcher", "farmer", "toolsmith", "cartographer", "fisherman", "shepherd" -> true;
            default -> false;
        };
    }

    /**
     * Parses a stored target token "ruleId@level" (or legacy "ruleId") and clamps level strictly to [1..maxLevel].
     */
    public static EncodedTarget parseTargetToken(String rawToken, int maxLevel) {
        int safeMax = Math.max(1, maxLevel);
        if (rawToken == null || rawToken.isBlank()) {
            return new EncodedTarget("", safeMax);
        }
        int at = rawToken.lastIndexOf('@');
        if (at > 0 && at < rawToken.length() - 1) {
            String base = rawToken.substring(0, at);
            try {
                int lvl = Integer.parseInt(rawToken.substring(at + 1).trim());
                return new EncodedTarget(base, Math.max(1, Math.min(safeMax, lvl)));
            } catch (NumberFormatException ignored) {
            }
        }
        return new EncodedTarget(rawToken.trim(), safeMax);
    }

    public static String encodeTargetToken(String baseId, int level, int maxLevel) {
        int clamped = Math.max(1, Math.min(Math.max(1, maxLevel), level));
        return baseId + "@" + clamped;
    }

    public static int parseRomanOrInt(String raw) {
        if (raw == null || raw.isBlank()) return 0;
        String t = raw.trim().toUpperCase(Locale.ROOT);
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException ignored) {
        }
        int total = 0;
        int prev = 0;
        for (int i = t.length() - 1; i >= 0; i--) {
            int val = switch (t.charAt(i)) {
                case 'I' -> 1;
                case 'V' -> 5;
                case 'X' -> 10;
                case 'L' -> 50;
                case 'C' -> 100;
                default -> 0;
            };
            if (val == 0) return 0;
            if (val < prev) total -= val;
            else total += val;
            prev = val;
        }
        return total;
    }

    /**
     * Matches vanilla trade offers with selected target level and optional max emerald cost.
     */
    public static boolean matchesTargetOffer(
            boolean isBookRule,
            String ruleEnchantId,
            int ruleEnchantLevel,
            boolean itemPairMatches,
            int offerEmeraldCost,
            int maxEmeraldCost,
            String offerEnchantId,
            int offerEnchantLevel
    ) {
        if (!itemPairMatches) {
            return false;
        }
        if (maxEmeraldCost > 0 && offerEmeraldCost > maxEmeraldCost) {
            return false;
        }
        if (isBookRule) {
            if (ruleEnchantId == null || offerEnchantId == null) {
                return false;
            }
            return ruleEnchantId.equalsIgnoreCase(offerEnchantId) && offerEnchantLevel == ruleEnchantLevel;
        }
        return true;
    }

    /**
     * Matches an AdvancedEnchantments custom enchant book (e.g. HoverName "Carrot Planter III")
     * strictly checking word boundary before enchant name + exact Roman/integer level!
     * Ensures "Carrot Planter III" matches level 3 and NEVER falsely matches "Potato Planter III" or "Replanter I".
     */
    public static boolean matchesAeBookText(
            String hoverName,
            List<String> loreLines,
            String targetEnchantName,
            int targetLevel,
            int offerEmeraldCost,
            int maxEmeraldCost
    ) {
        if (maxEmeraldCost > 0 && offerEmeraldCost > maxEmeraldCost) {
            return false;
        }
        if (targetEnchantName == null || targetEnchantName.isBlank()) {
            return false;
        }
        String quoted = Pattern.quote(targetEnchantName.trim().toLowerCase(Locale.ROOT));
        Pattern pat = Pattern.compile("(?i)(?<![a-z])" + quoted + "(?:\\s+([ivxlcdm]+|\\d+))?(?![a-z0-9])");

        String cleanHover = stripColors(hoverName).toLowerCase(Locale.ROOT);
        if (matchesBookPatternLine(cleanHover, pat, targetLevel)) {
            return true;
        }
        if (loreLines != null) {
            for (String line : loreLines) {
                String clean = stripColors(line).toLowerCase(Locale.ROOT);
                if (matchesBookPatternLine(clean, pat, targetLevel)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesBookPatternLine(String cleanLine, Pattern pat, int targetLevel) {
        if (cleanLine == null || cleanLine.isEmpty()) return false;
        Matcher m = pat.matcher(cleanLine);
        while (m.find()) {
            String lvlStr = m.group(1);
            if (lvlStr == null || lvlStr.isEmpty()) {
                if (targetLevel <= 1) return true;
            } else {
                int parsed = parseRomanOrInt(lvlStr);
                if (parsed == targetLevel) return true;
            }
        }
        return false;
    }

    /**
     * Matches an AdvancedEnchantments scroll/tracker/item (e.g. "Ultimate Scroll", "Black Scroll", "BlockTrak", "Block Track").
     */
    public static boolean matchesAeItemText(
            String hoverName,
            List<String> loreLines,
            String keyword,
            int offerEmeraldCost,
            int maxEmeraldCost
    ) {
        if (maxEmeraldCost > 0 && offerEmeraldCost > maxEmeraldCost) {
            return false;
        }
        if (keyword == null || keyword.isBlank()) {
            return false;
        }
        String kw = keyword.trim().toLowerCase(Locale.ROOT);
        String compactKw = kw.replace(" ", "");
        String cleanHover = stripColors(hoverName).toLowerCase(Locale.ROOT);
        if (cleanHover.contains(kw) || cleanHover.replace(" ", "").contains(compactKw)) {
            return true;
        }
        // For tier scrolls ("ultimate", "elite", etc.), require "scroll" or "book" context in hover/lore so random items don't false-match
        boolean isTierWord = kw.equals("simple") || kw.equals("unique") || kw.equals("elite")
                || kw.equals("ultimate") || kw.equals("legendary") || kw.equals("fabled") || kw.equals("mythic");
        if (isTierWord) {
            boolean hasScrollContext = cleanHover.contains("scroll") || cleanHover.contains("enchant");
            if (cleanHover.contains(kw) && hasScrollContext) {
                return true;
            }
            if (loreLines != null) {
                for (String l : loreLines) {
                    String cl = stripColors(l).toLowerCase(Locale.ROOT);
                    if (cl.contains(kw) && (cl.contains("scroll") || cl.contains("book") || cleanHover.contains("scroll"))) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (loreLines != null) {
            for (String l : loreLines) {
                String cl = stripColors(l).toLowerCase(Locale.ROOT);
                if (cl.contains(kw) || cl.replace(" ", "").contains(compactKw)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static AimAngles computeAimAngles(double eyeX, double eyeY, double eyeZ, double tx, double ty, double tz) {
        double dx = tx - eyeX;
        double dy = ty - eyeY;
        double dz = tz - eyeZ;
        double horiz = Math.max(1e-4, Math.hypot(dx, dz));
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.max(-89.0, Math.min(89.0, Math.toDegrees(-Math.atan2(dy, horiz))));
        return new AimAngles(yaw, pitch);
    }
}
