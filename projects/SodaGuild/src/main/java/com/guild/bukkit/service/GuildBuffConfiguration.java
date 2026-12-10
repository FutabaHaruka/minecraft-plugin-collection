package com.guild.bukkit.service;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Immutable parser model for the legacy-compatible buff.yml format. */
final class GuildBuffConfiguration {
    enum Mode { POTION, COMMAND, BOTH, NONE }

    static final class Definition {
        private final Mode mode;
        private final Map<String, Integer> effects;
        private final long grantIntervalMillis;
        private final int durationTicks;
        private final List<String> commands;
        private final boolean ambient;
        private final boolean particles;

        private Definition(Mode mode, Map<String, Integer> effects, long grantIntervalMillis,
                           int durationTicks, List<String> commands, boolean ambient, boolean particles) {
            this.mode = mode;
            this.effects = Collections.unmodifiableMap(new LinkedHashMap<String, Integer>(effects));
            this.grantIntervalMillis = grantIntervalMillis;
            this.durationTicks = durationTicks;
            this.commands = Collections.unmodifiableList(new ArrayList<String>(commands));
            this.ambient = ambient;
            this.particles = particles;
        }

        Mode getMode() { return mode; }
        Map<String, Integer> getEffects() { return effects; }
        long getGrantIntervalMillis() { return grantIntervalMillis; }
        int getDurationTicks() { return durationTicks; }
        List<String> getCommands() { return commands; }
        boolean isAmbient() { return ambient; }
        boolean hasParticles() { return particles; }
    }

    private final boolean enabled;
    private final Map<Integer, Definition> definitions;

    private GuildBuffConfiguration(boolean enabled, Map<Integer, Definition> definitions) {
        this.enabled = enabled;
        this.definitions = Collections.unmodifiableMap(new LinkedHashMap<Integer, Definition>(definitions));
    }

    boolean isEnabled() { return enabled; }
    Definition forLevel(int level) { return definitions.get(Integer.valueOf(level)); }

    java.util.Set<String> potionNames() {
        java.util.Set<String> names = new java.util.LinkedHashSet<String>();
        for (Definition definition : definitions.values()) {
            if (definition.mode == Mode.POTION || definition.mode == Mode.BOTH) {
                names.addAll(definition.effects.keySet());
            }
        }
        return names;
    }

    /** Longest configured grant interval, or 0 when no level is configured. */
    long maxGrantIntervalMillis() {
        long longest = 0L;
        for (Definition definition : definitions.values()) {
            if (definition.getGrantIntervalMillis() > longest) {
                longest = definition.getGrantIntervalMillis();
            }
        }
        return longest;
    }

    static GuildBuffConfiguration disabled() {
        return new GuildBuffConfiguration(false, Collections.<Integer, Definition>emptyMap());
    }

    static GuildBuffConfiguration fromYaml(YamlConfiguration yaml) {
        long intervalSeconds = positiveLong(yaml.getLong("check-interval-seconds", 60L), "check-interval-seconds");
        if (intervalSeconds > Long.MAX_VALUE / 1000L) {
            throw new IllegalArgumentException("buff check interval is too large");
        }
        long fallbackInterval = intervalSeconds * 1000L;
        Map<Integer, Map<String, Object>> levels = new LinkedHashMap<Integer, Map<String, Object>>();
        ConfigurationSection section = yaml.getConfigurationSection("levels");
        if (section != null) {
            for (String key : section.getKeys(false)) {
                try {
                    int level = Integer.parseInt(key);
                    if (level > 0) {
                        ConfigurationSection levelSection = section.getConfigurationSection(key);
                        if (levelSection != null) {
                            levels.put(Integer.valueOf(level), values(levelSection));
                        }
                    }
                } catch (NumberFormatException ignored) {
                    // A non-numeric key cannot ever match a guild level.
                }
            }
        }
        return fromValues(yaml.getBoolean("enabled", false), fallbackInterval, levels);
    }

    /** Package-visible pure parser used by tests without a Bukkit server. */
    static GuildBuffConfiguration fromValues(boolean enabled, long fallbackIntervalMillis,
                                             Map<Integer, Map<String, Object>> levels) {
        if (fallbackIntervalMillis <= 0L) {
            throw new IllegalArgumentException("fallbackIntervalMillis must be positive");
        }
        if (levels == null) {
            throw new NullPointerException("levels");
        }
        Map<Integer, Definition> parsed = new LinkedHashMap<Integer, Definition>();
        for (Map.Entry<Integer, Map<String, Object>> entry : levels.entrySet()) {
            Integer level = entry.getKey();
            if (level == null || level.intValue() <= 0) {
                throw new IllegalArgumentException("buff level must be positive");
            }
            parsed.put(level, parseDefinition(entry.getValue(), fallbackIntervalMillis));
        }
        return new GuildBuffConfiguration(enabled, parsed);
    }

    private static Definition parseDefinition(Map<String, Object> values, long fallbackIntervalMillis) {
        if (values == null) {
            throw new IllegalArgumentException("buff level definition must not be null");
        }
        Mode mode;
        try {
            mode = Mode.valueOf(string(values.get("type"), "NONE").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("buff type must be POTION, COMMAND, BOTH or NONE", exception);
        }
        long intervalSeconds = positiveLong(number(values, fallbackIntervalMillis / 1000L,
                "grant-interval-seconds", "grant-interval", "interval-seconds", "interval"), "grant interval");
        Map<?, ?> potion = nested(values, "potion");
        Map<?, ?> command = nested(values, "command");
        long potionDuration = number(potion, potion.isEmpty() ? 60L : 1800L, "duration-seconds");
        long durationSeconds = positiveLong(number(values, potionDuration, "duration-seconds", "duration"), "duration");
        if (intervalSeconds > Long.MAX_VALUE / 1000L) {
            throw new IllegalArgumentException("buff grant interval is too large");
        }
        if (durationSeconds > Integer.MAX_VALUE / 20L) {
            throw new IllegalArgumentException("buff duration is too large");
        }
        boolean legacyEffects = !values.containsKey("effects") && potion.containsKey("effects");
        Map<String, Integer> effects = parseEffects(legacyEffects ? potion.get("effects") : values.get("effects"));
        if (legacyEffects) effects.replaceAll((type, level) -> Math.max(0, level - 1));
        Object commands = values.containsKey("commands") ? values.get("commands") : command.get("commands");
        boolean ambient = potion.isEmpty() || Boolean.TRUE.equals(potion.get("ambient"));
        boolean particles = !Boolean.FALSE.equals(potion.get("particles"));
        return new Definition(mode, effects, intervalSeconds * 1000L, (int) (durationSeconds * 20L),
                parseStrings(commands), ambient, particles);
    }

    private static Map<?, ?> nested(Map<String, Object> values, String key) {
        Object section = values.get(key);
        return section instanceof Map ? (Map<?, ?>) section : Collections.emptyMap();
    }

    private static Map<String, Integer> parseEffects(Object raw) {
        Map<String, Integer> result = new LinkedHashMap<String, Integer>();
        if (raw == null) {
            return result;
        }
        if (raw instanceof Map) {
            Map<?, ?> map = (Map<?, ?>) raw;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                addEffect(result, String.valueOf(entry.getKey()) + ":" + String.valueOf(entry.getValue()));
            }
            return result;
        }
        if (raw instanceof Iterable) {
            for (Object value : (Iterable<?>) raw) {
                addEffect(result, String.valueOf(value));
            }
            return result;
        }
        addEffect(result, String.valueOf(raw));
        return result;
    }

    private static void addEffect(Map<String, Integer> effects, String raw) {
        int separator = raw.lastIndexOf(':');
        if (separator <= 0 || separator == raw.length() - 1) {
            throw new IllegalArgumentException("buff effect must use TYPE:amplifier: " + raw);
        }
        String type = raw.substring(0, separator).trim().toUpperCase(Locale.ROOT);
        if (type.length() == 0) {
            throw new IllegalArgumentException("buff effect type must not be empty");
        }
        try {
            int amplifier = Integer.parseInt(raw.substring(separator + 1).trim());
            if (amplifier < 0) {
                throw new IllegalArgumentException("buff effect amplifier must not be negative");
            }
            effects.put(type, Integer.valueOf(amplifier));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("invalid buff effect amplifier: " + raw, exception);
        }
    }

    private static List<String> parseStrings(Object raw) {
        List<String> result = new ArrayList<String>();
        if (raw == null) {
            return result;
        }
        if (raw instanceof Iterable) {
            for (Object value : (Iterable<?>) raw) {
                addCommand(result, String.valueOf(value));
            }
        } else {
            addCommand(result, String.valueOf(raw));
        }
        return result;
    }

    private static void addCommand(List<String> commands, String command) {
        String trimmed = command.trim();
        if (trimmed.length() > 0) {
            commands.add(trimmed);
        }
    }

    private static long number(Map<?, ?> values, long defaultValue, String... keys) {
        for (String key : keys) {
            Object raw = values.get(key);
            if (raw != null) {
                if (raw instanceof Number) {
                    return ((Number) raw).longValue();
                }
                try {
                    return Long.parseLong(String.valueOf(raw).trim());
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException(key + " must be a number", exception);
                }
            }
        }
        return defaultValue;
    }

    private static String string(Object value, String defaultValue) {
        return value == null ? defaultValue : String.valueOf(value).trim();
    }

    private static long positiveLong(long value, String name) {
        if (value <= 0L) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        return value;
    }

    private static Map<String, Object> values(ConfigurationSection section) {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (Map.Entry<String, Object> entry : section.getValues(false).entrySet()) {
            Object value = entry.getValue();
            result.put(entry.getKey(), value instanceof ConfigurationSection
                    ? values((ConfigurationSection) value) : value);
        }
        return result;
    }
}
