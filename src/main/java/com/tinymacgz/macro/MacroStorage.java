package com.tinymacgz.macro;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.tinymacgz.config.ModConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public class MacroStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static String sanitizeFileName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "macro_1";
        }
        String trimmed = raw.trim();
        if (trimmed.toLowerCase(java.util.Locale.ROOT).endsWith(".json")) {
            trimmed = trimmed.substring(0, trimmed.length() - 5);
        }
        String cleaned = trimmed.replaceAll("[^a-zA-Z0-9_\\- ]", "_");
        return cleaned.isBlank() ? "macro_1" : cleaned;
    }

    public static Path resolveMacroPath(String name) {
        return ModConfig.getMacrosDir().resolve(sanitizeFileName(name) + ".json");
    }

    public static boolean saveMacro(MacroData data, String fileName) {
        if (data == null || data.events.isEmpty()) {
            return false;
        }
        try {
            Files.createDirectories(ModConfig.getMacrosDir());
            String safeName = sanitizeFileName(fileName);
            data.name = safeName;
            data.recalculateStats();
            Path path = resolveMacroPath(safeName);
            Files.writeString(path, GSON.toJson(data));
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public static MacroData loadMacro(String fileName) {
        try {
            Path path = resolveMacroPath(fileName);
            if (!Files.exists(path)) {
                return null;
            }
            String json = Files.readString(path);
            MacroData data = GSON.fromJson(json, MacroData.class);
            if (data != null) {
                if (data.events == null) {
                    data.events = new ArrayList<>();
                }
                data.name = sanitizeFileName(fileName);
                data.recalculateStats();
            }
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean deleteMacro(String fileName) {
        try {
            return Files.deleteIfExists(resolveMacroPath(fileName));
        } catch (IOException e) {
            return false;
        }
    }

    public static List<MacroEntry> listMacros() {
        List<MacroEntry> list = new ArrayList<>();
        Path dir = ModConfig.getMacrosDir();
        try {
            Files.createDirectories(dir);
            try (Stream<Path> stream = Files.list(dir)) {
                stream.filter(p -> p.toString().endsWith(".json"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase()))
                        .forEach(p -> {
                            String fname = p.getFileName().toString();
                            String baseName = fname.substring(0, fname.length() - 5);
                            MacroData data = loadMacro(baseName);
                            if (data != null) {
                                list.add(new MacroEntry(baseName, data.events.size(), data.clickCount, data.durationMs));
                            } else {
                                list.add(new MacroEntry(baseName, 0, 0, 0));
                            }
                        });
            }
        } catch (IOException ignored) {
        }
        return list;
    }

    public record MacroEntry(String name, int eventCount, int clickCount, long durationMs) {
    }
}
