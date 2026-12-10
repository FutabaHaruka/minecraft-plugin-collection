package com.guild.bukkit.pixelmon;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable, fail-closed model of the optional Pixelmon gameplay section in buff.yml.
 *
 * <p>Every feature is disabled by default and independent from the ordinary Bukkit buff
 * section. Levels are cumulative thresholds: a guild at level 15 receives the definition
 * configured for level 10 when the next configured level is 20.</p>
 */
public final class PixelmonBuffSettings {

    public enum Feature {
        BATTLE_EXPERIENCE("battle-experience", 5, "percent"),
        CATCH_COMBO_BASELINE("catch-combo-baseline", 3, "first captures"),
        CAPTURE_RATE("capture-rate", 5, "percent"),
        BREEDING_SPEED("breeding-speed", 5, "percent"),
        MOVE_SKILL_COOLDOWN("move-skill-cooldown", 5, "percent"),
        EXTRA_EVS("extra-evs", 5, "percent"),
        EGG_HATCHING("egg-hatching", 5, "percent");

        private final String key;
        private final int cap;
        private final String unit;

        Feature(String key, int cap, String unit) {
            this.key = key;
            this.cap = cap;
            this.unit = unit;
        }

        public String key() { return key; }
        public int cap() { return cap; }
        public String unit() { return unit; }

        static Feature byKey(String key) {
            for (Feature feature : values()) {
                if (feature.key.equals(key)) return feature;
            }
            return null;
        }
    }

    /** One configured level row: the threshold level and the clamped value for the feature. */
    public static final class Tier {
        private final int level;
        private final int value;

        Tier(int level, int value) {
            this.level = level;
            this.value = value;
        }

        public int getLevel() { return level; }
        public int getValue() { return value; }

        @Override
        public String toString() { return level + ":" + value; }
    }

    /** One parsed level row before the per-feature cap is applied. */
    static final class RawTier {
        final int level;
        final int value;

        RawTier(int level, int value) {
            this.level = level;
            this.value = value;
        }
    }
    private final boolean enabled;
    private final Map<Feature, Boolean> switches;
    private final Map<Feature, List<Tier>> tiers;

    /** Rows as written by the administrator, kept for features that apply their own cap. */
    private final Map<Feature, List<RawTier>> rawTiers;

    private PixelmonBuffSettings(boolean enabled, Map<Feature, Boolean> switches,
                                 Map<Feature, List<Tier>> tiers, Map<Feature, List<RawTier>> rawTiers) {
        this.enabled = enabled;
        this.switches = Collections.unmodifiableMap(new EnumMap<Feature, Boolean>(switches));
        this.tiers = Collections.unmodifiableMap(copyTiers(tiers));
        this.rawTiers = Collections.unmodifiableMap(copyRawTiers(rawTiers));
    }

    private static Map<Feature, List<Tier>> copyTiers(Map<Feature, List<Tier>> source) {
        Map<Feature, List<Tier>> copy = new EnumMap<Feature, List<Tier>>(Feature.class);
        for (Map.Entry<Feature, List<Tier>> entry : source.entrySet()) {
            copy.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<Tier>(entry.getValue())));
        }
        return copy;
    }

    private static Map<Feature, List<RawTier>> copyRawTiers(Map<Feature, List<RawTier>> source) {
        Map<Feature, List<RawTier>> copy = new EnumMap<Feature, List<RawTier>>(Feature.class);
        for (Map.Entry<Feature, List<RawTier>> entry : source.entrySet()) {
            copy.put(entry.getKey(), Collections.unmodifiableList(new ArrayList<RawTier>(entry.getValue())));
        }
        return copy;
    }

    /** Everything off; used when the section is missing or the master switch is false. */
    public static PixelmonBuffSettings disabled() {
        Map<Feature, Boolean> switches = new EnumMap<Feature, Boolean>(Feature.class);
        Map<Feature, List<Tier>> tiers = new EnumMap<Feature, List<Tier>>(Feature.class);
        Map<Feature, List<RawTier>> rawTiers = new EnumMap<Feature, List<RawTier>>(Feature.class);
        for (Feature feature : Feature.values()) {
            switches.put(feature, Boolean.FALSE);
            tiers.put(feature, Collections.<Tier>emptyList());
            rawTiers.put(feature, Collections.<RawTier>emptyList());
        }
        return new PixelmonBuffSettings(false, switches, tiers, rawTiers);
    }

    /**
     * Builds the model from the whole buff.yml tree. The optional section lives under
     * {@code pixelmon:} so the ordinary Bukkit buff switches stay untouched; a tree that is
     * already the section itself (no {@code pixelmon} child) is read as-is. Throws
     * IllegalArgumentException for any value the administrator cannot reasonably expect to
     * work, so a reload keeps the previous configuration instead of running half-configured
     * rules.
     */
    public static PixelmonBuffSettings parse(Object yaml) {
        Section root = Section.of(yaml, "pixelmon");
        if (root.isEmpty()) root = Section.of(yaml, "");
        boolean enabled = root.bool("enabled", false);
        if (!enabled) return disabled();

        Map<Feature, Boolean> switches = new EnumMap<Feature, Boolean>(Feature.class);
        Map<Feature, List<Tier>> tiers = new EnumMap<Feature, List<Tier>>(Feature.class);
        Map<Feature, List<RawTier>> rawTiers = new EnumMap<Feature, List<RawTier>>(Feature.class);
        for (Feature feature : Feature.values()) {
            Section section = root.section(feature.key());
            switches.put(feature, section.bool("enabled", false));
            List<RawTier> rows = parseTiers(section, feature);
            rawTiers.put(feature, rows);
            List<Tier> clamped = new ArrayList<Tier>(rows.size());
            for (RawTier row : rows) {
                clamped.add(new Tier(row.level, Math.min(row.value, feature.cap())));
            }
            tiers.put(feature, clamped);
        }
        return new PixelmonBuffSettings(true, switches, tiers, rawTiers);
    }

    private static List<RawTier> parseTiers(Section section, Feature feature) {
        List<String> raw = section.stringList("levels");
        if (raw.isEmpty()) {
            return Collections.emptyList();
        }
        Map<Integer, Integer> parsed = new LinkedHashMap<Integer, Integer>();
        for (String entry : raw) {
            if (entry == null) {
                throw new IllegalArgumentException(feature.key() + ".levels contains an empty entry");
            }
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) continue;
            int separator = trimmed.indexOf(':');
            if (separator <= 0 || separator == trimmed.length() - 1) {
                throw new IllegalArgumentException(feature.key() + ".levels entry '" + trimmed
                        + "' must look like 'level:value'");
            }
            int level = positiveInt(trimmed.substring(0, separator).trim(),
                    feature.key() + ".levels level", trimmed);
            int value = positiveInt(trimmed.substring(separator + 1).trim(),
                    feature.key() + ".levels value", trimmed);
            if (parsed.containsKey(Integer.valueOf(level))) {
                throw new IllegalArgumentException(feature.key() + ".levels declares guild level "
                        + level + " twice");
            }
            parsed.put(Integer.valueOf(level), Integer.valueOf(value));
        }
        List<Integer> levels = new ArrayList<Integer>(parsed.keySet());
        Collections.sort(levels);
        List<RawTier> result = new ArrayList<RawTier>(levels.size());
        for (Integer level : levels) {
            result.add(new RawTier(level.intValue(), parsed.get(level).intValue()));
        }
        return result;
    }

    private static int positiveInt(String text, String what, String entry) {
        final int value;
        try {
            value = Integer.parseInt(text);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException(what + " of entry '" + entry + "' is not a whole number", error);
        }
        if (value <= 0) {
            throw new IllegalArgumentException(what + " of entry '" + entry + "' must be positive");
        }
        return value;
    }

    public boolean isEnabled() { return enabled; }

    public boolean isFeatureEnabled(Feature feature) {
        if (!enabled || feature == null) return false;
        Boolean value = switches.get(feature);
        return value != null && value.booleanValue() && !tiersOf(feature).isEmpty();
    }

    /** True when at least one feature would actually do something. */
    public boolean hasActiveFeature() {
        for (Feature feature : Feature.values()) {
            if (isFeatureEnabled(feature)) return true;
        }
        return false;
    }

    public List<Tier> tiersOf(Feature feature) {
        List<Tier> list = tiers.get(feature);
        return list == null ? Collections.<Tier>emptyList() : list;
    }

    /**
     * Value of the highest configured tier whose level the guild reaches, or zero when the
     * guild is below the first tier or the feature is off.
     */
    public int valueFor(Feature feature, int guildLevel) {
        if (!isFeatureEnabled(feature) || guildLevel <= 0) return 0;
        int value = 0;
        for (Tier tier : tiersOf(feature)) {
            if (tier.getLevel() > guildLevel) break;
            value = tier.getValue();
        }
        return value;
    }

    /**
     * Minimal read-only view over a Bukkit configuration section. Missing paths resolve to
     * empty values; only malformed values are rejected.
     */
    static final class Section {
        private final Object source;

        private Section(Object source) {
            this.source = source;
        }

        static Section of(Object root, String path) {
            if (root == null) return new Section(null);
            if (path.isEmpty()) return new Section(root);
            try {
                Object value = root.getClass().getMethod("getConfigurationSection", String.class).invoke(root, path);
                return new Section(value);
            } catch (Throwable error) {
                throw new IllegalArgumentException("cannot read buff.yml path '" + path + "'", error);
            }
        }

        boolean bool(String key, boolean fallback) {
            if (source == null) return fallback;
            try {
                Object value = source.getClass().getMethod("getBoolean", String.class, boolean.class)
                        .invoke(source, key, Boolean.valueOf(fallback));
                return value instanceof Boolean ? ((Boolean) value).booleanValue() : fallback;
            } catch (Throwable error) {
                throw new IllegalArgumentException("buff.yml value '" + key + "' must be true or false", error);
            }
        }

        /** True when the section itself is absent (or the tree is not a section at all). */
        boolean isEmpty() {
            return source == null;
        }

        Section section(String key) {
            if (source == null) return new Section(null);
            try {
                Object value = source.getClass().getMethod("getConfigurationSection", String.class)
                        .invoke(source, key);
                return new Section(value);
            } catch (Throwable error) {
                throw new IllegalArgumentException("buff.yml path '" + key + "' must be a section", error);
            }
        }

        List<String> stringList(String key) {
            List<String> result = new ArrayList<String>();
            if (source == null) return result;
            final Object value;
            try {
                value = source.getClass().getMethod("getStringList", String.class).invoke(source, key);
            } catch (Throwable error) {
                throw new IllegalArgumentException("buff.yml list '" + key + "' cannot be read", error);
            }
            if (!(value instanceof List)) return result;
            for (Object element : (List<?>) value) {
                result.add(element == null ? null : String.valueOf(element));
            }
            return result;
        }
    }
}
