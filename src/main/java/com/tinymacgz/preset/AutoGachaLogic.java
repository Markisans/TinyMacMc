package com.tinymacgz.preset;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure decision & matching helpers for AutoGachaManager v2.3.0 (no Minecraft dependencies).
 * Supports Vanilla level-clamped rules, AdvancedEnchantments books (HoverName + Lore),
 * AE scrolls/trackers, user custom keywords, neighbor workstation protection,
 * multi-villager rotation, and guaranteed fallback trade locking.
 */
public final class AutoGachaLogic {
    private static final Pattern STRIP_COLOR = Pattern.compile("§[0-9a-fk-orxA-FK-ORX]");

    private AutoGachaLogic() {
    }

    public record AimAngles(float yaw, float pitch) {
    }

    public record EncodedTarget(String baseId, int level) {
    }

    public record VillagerSpot(
            int entityId,
            double x,
            double y,
            double z,
            String professionId,
            int level
    ) {
        public boolean isEmployed() {
            return !"none".equals(normalizeProfessionId(professionId));
        }

        public boolean isLocked() {
            return level > 1;
        }
    }

    public record OfferLockCandidate(
            int offerIndex,
            boolean affordable,
            int costWeight
    ) {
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
     * CHANGED: Returns true if an existing workstation block belongs to a neighboring employed/locked villager
     * and therefore MUST NOT be claimed or broken when starting gacha on another villager!
     */
    public static boolean isProtectedWorkstation(
            double wsX,
            double wsY,
            double wsZ,
            int targetVillagerId,
            double targetX,
            double targetY,
            double targetZ,
            List<VillagerSpot> nearbyVillagers
    ) {
        if (nearbyVillagers == null || nearbyVillagers.isEmpty()) {
            return false;
        }
        double distTargetSq = sqDist3(wsX, wsY, wsZ, targetX, targetY, targetZ);
        for (VillagerSpot v : nearbyVillagers) {
            if (v == null || v.entityId() == targetVillagerId) {
                continue;
            }
            if (!v.isEmployed() && !v.isLocked()) {
                continue;
            }
            double dOtherSq = sqDist3(wsX, wsY, wsZ, v.x(), v.y(), v.z());
            if (dOtherSq <= 1.85 * 1.85) {
                return true;
            }
            if (dOtherSq <= 2.8 * 2.8 && dOtherSq <= distTargetSq + 0.25) {
                return true;
            }
        }
        return false;
    }

    /**
     * CHANGED: When starting on an unemployed villager ("none") with a workstation ready in inventory,
     * ALWAYS place a fresh workstation in front of the unemployed villager instead of touching a neighbor's workstation.
     */
    /**
     * CHANGED (v2.3.1): An unemployed villager ("none") with a workstation in hotbar/inventory MUST ALWAYS
     * receive a freshly placed workstation in front of it instead of claiming/breaking any nearby lectern!
     */
    public static boolean shouldPlaceFreshWorkstation(
            String targetVillagerProf,
            boolean hasWorkstationInInventory,
            boolean hasUnprotectedAdjacentWs
    ) {
        if ("none".equals(normalizeProfessionId(targetVillagerProf)) && hasWorkstationInInventory) {
            return true;
        }
        return !hasUnprotectedAdjacentWs && hasWorkstationInInventory;
    }

    /**
     * CHANGED: Picks which offer index to execute 1x to permanently lock the villager's trades:
     * 1. Prefer the matched target offer if affordable.
     * 2. Otherwise fallback to the cheapest affordable offer on the same villager (e.g. Paper -> Emerald).
     */
    public static int chooseLockOfferIndex(List<OfferLockCandidate> candidates, int matchedOfferIndex) {
        if (candidates == null || candidates.isEmpty()) {
            return -1;
        }
        for (OfferLockCandidate c : candidates) {
            if (c != null && c.offerIndex() == matchedOfferIndex && c.affordable()) {
                return matchedOfferIndex;
            }
        }
        int bestIdx = -1;
        int bestWeight = Integer.MAX_VALUE;
        for (OfferLockCandidate c : candidates) {
            if (c == null || !c.affordable()) continue;
            if (c.costWeight() < bestWeight) {
                bestWeight = c.costWeight();
                bestIdx = c.offerIndex();
            }
        }
        return bestIdx;
    }

    /**
     * CHANGED: Multi-villager target selector.
     */
    public static int chooseNextMultiVillagerId(
            List<VillagerSpot> candidates,
            String targetProfessionId,
            int excludeVillagerId,
            int crosshairVillagerId,
            Map<Integer, Long> slowCooldownUntil,
            long now,
            double playerX,
            double playerY,
            double playerZ
    ) {
        if (candidates == null || candidates.isEmpty()) {
            return -1;
        }
        String wantProf = normalizeProfessionId(targetProfessionId);

        if (crosshairVillagerId >= 0 && crosshairVillagerId != excludeVillagerId) {
            for (VillagerSpot v : candidates) {
                if (v != null && v.entityId() == crosshairVillagerId && !v.isLocked()
                        && !isOnCooldown(v.entityId(), slowCooldownUntil, now)) {
                    return v.entityId();
                }
            }
        }

        int bestId = -1;
        double bestScore = Double.POSITIVE_INFINITY;
        for (VillagerSpot v : candidates) {
            if (v == null || v.isLocked() || v.entityId() == excludeVillagerId) {
                continue;
            }
            if (isOnCooldown(v.entityId(), slowCooldownUntil, now)) {
                continue;
            }
            double dist = Math.sqrt(sqDist3(v.x(), v.y(), v.z(), playerX, playerY, playerZ));
            String prof = normalizeProfessionId(v.professionId());
            double penalty = "none".equals(prof) ? 0.0 : (wantProf.equals(prof) ? 1.5 : 4.0);
            double score = dist + penalty;
            if (score < bestScore) {
                bestScore = score;
                bestId = v.entityId();
            }
        }
        if (bestId >= 0) {
            return bestId;
        }

        long earliestUntil = Long.MAX_VALUE;
        for (VillagerSpot v : candidates) {
            if (v == null || v.isLocked()) continue;
            long until = (slowCooldownUntil != null) ? slowCooldownUntil.getOrDefault(v.entityId(), 0L) : 0L;
            if (v.entityId() == excludeVillagerId) {
                until += 5_000L;
            }
            if (until < earliestUntil) {
                earliestUntil = until;
                bestId = v.entityId();
            }
        }
        return bestId;
    }

    public static boolean shouldRotateSlowVillager(int consecutiveClaimTimeouts, int unlockedVillagerCount) {
        return unlockedVillagerCount >= 2 && consecutiveClaimTimeouts >= 2;
    }

    private static boolean isOnCooldown(int id, Map<Integer, Long> map, long now) {
        if (map == null) return false;
        Long until = map.get(id);
        return until != null && now < until;
    }

    private static double sqDist3(double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x1 - x2;
        double dy = y1 - y2;
        double dz = z1 - z2;
        return dx * dx + dy * dy + dz * dz;
    }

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
