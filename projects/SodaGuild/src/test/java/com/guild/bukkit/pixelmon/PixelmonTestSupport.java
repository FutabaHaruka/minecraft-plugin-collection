package com.guild.bukkit.pixelmon;

import org.bukkit.Color;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.Configuration;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.serialization.ConfigurationSerializable;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Shared helpers for the Pixelmon tests.
 *
 * <p>{@link MapSection} is an in-memory configuration section used instead of a real
 * YamlConfiguration so the tests never depend on a Bukkit server or a YAML parser. Only the
 * accessors the plugin uses are meaningful; the rest are inert stubs required by the
 * interface.</p>
 */
public final class PixelmonTestSupport {

    public static final UUID PLAYER = UUID.fromString("11111111-2222-3333-4444-555555555555");
    public static final UUID OTHER_PLAYER = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa");

    private PixelmonTestSupport() {
    }

    /** Builds a settings object from the same YAML shape as buff.yml. */
    public static PixelmonBuffSettings settings(boolean enabled, Map<String, Map<String, Object>> features) {
        return PixelmonBuffSettings.parse(new MapSection(sectionTree(enabled, features)));
    }

    /** The {@code pixelmon:} section as a whole buff.yml would hold it. */
    public static Map<String, Object> sectionTree(boolean enabled, Map<String, Map<String, Object>> features) {
        Map<String, Object> root = new HashMap<String, Object>();
        root.put("enabled", Boolean.valueOf(enabled));
        for (Map.Entry<String, Map<String, Object>> entry : features.entrySet()) {
            root.put(entry.getKey(), entry.getValue());
        }
        return root;
    }

    /** A whole buff.yml tree: ordinary buff keys plus the optional pixelmon section. */
    public static MapSection wholeFile(boolean enabled, Map<String, Map<String, Object>> features) {
        Map<String, Object> file = new HashMap<String, Object>();
        file.put("enabled", Boolean.TRUE);
        file.put("check-interval-seconds", Integer.valueOf(60));
        file.put("levels", new HashMap<String, Object>());
        file.put("pixelmon", sectionTree(enabled, features));
        return new MapSection(file);
    }

    /** Feature map with an "enabled" flag and a level list. */
    public static Map<String, Object> feature(boolean enabled, String... levels) {
        Map<String, Object> section = new HashMap<String, Object>();
        section.put("enabled", Boolean.valueOf(enabled));
        List<String> list = new ArrayList<String>();
        for (String level : levels) {
            list.add(level);
        }
        section.put("levels", list);
        return section;
    }

    public static Map<String, Map<String, Object>> features() {
        return new LinkedHashMap<String, Map<String, Object>>();
    }

    public static Map<String, Map<String, Object>> with(Map<String, Map<String, Object>> features,
                                                        String key, Map<String, Object> section) {
        features.put(key, section);
        return features;
    }

    /** In-memory ConfigurationSection backed by nested maps. */
    public static final class MapSection implements ConfigurationSection {
        private final Map<String, Object> values;
        private String path = "";
        private MapSection parent;

        public MapSection(Map<String, Object> values) {
            this.values = values == null ? new HashMap<String, Object>() : values;
        }

        private MapSection(Map<String, Object> values, String path, MapSection parent) {
            this.values = values == null ? new HashMap<String, Object>() : values;
            this.path = path;
            this.parent = parent;
        }

        @Override
        public int getInt(String key, int def) {
            Object value = values.get(key);
            return value instanceof Number ? ((Number) value).intValue() : def;
        }

        @Override
        public int getInt(String key) {
            return getInt(key, 0);
        }

        @Override
        public long getLong(String key, long def) {
            Object value = values.get(key);
            return value instanceof Number ? ((Number) value).longValue() : def;
        }

        @Override
        public long getLong(String key) {
            return getLong(key, 0L);
        }

        @Override
        public double getDouble(String key, double def) {
            Object value = values.get(key);
            return value instanceof Number ? ((Number) value).doubleValue() : def;
        }

        @Override
        public double getDouble(String key) {
            return getDouble(key, 0D);
        }

        @Override
        public boolean getBoolean(String key, boolean def) {
            Object value = values.get(key);
            if (value instanceof Boolean) return ((Boolean) value).booleanValue();
            if (value instanceof String) return Boolean.parseBoolean(((String) value).trim());
            return def;
        }

        @Override
        public boolean getBoolean(String key) {
            return getBoolean(key, false);
        }

        @Override
        public String getString(String key, String def) {
            Object value = values.get(key);
            return value == null ? def : String.valueOf(value);
        }

        @Override
        public String getString(String key) {
            return getString(key, null);
        }

        @Override
        public List<String> getStringList(String key) {
            List<String> result = new ArrayList<String>();
            Object value = values.get(key);
            if (value instanceof List) {
                for (Object element : (List<?>) value) {
                    result.add(element == null ? null : String.valueOf(element));
                }
            }
            return result;
        }

        @Override
        @SuppressWarnings("unchecked")
        public ConfigurationSection getConfigurationSection(String key) {
            Object value = values.get(key);
            if (value instanceof ConfigurationSection) return (ConfigurationSection) value;
            if (value instanceof Map) {
                return new MapSection((Map<String, Object>) value, join(key), this);
            }
            return null;
        }

        @Override
        public boolean isConfigurationSection(String key) {
            return getConfigurationSection(key) != null;
        }

        private String join(String key) {
            return path.isEmpty() ? key : path + "." + key;
        }

        @Override
        public Set<String> getKeys(boolean deep) {
            return values.keySet();
        }

        @Override
        public Map<String, Object> getValues(boolean deep) {
            return values;
        }

        @Override
        public boolean contains(String key) {
            return values.containsKey(key);
        }

        @Override
        public boolean contains(String key, boolean ignoreDefault) {
            return values.containsKey(key);
        }

        @Override
        public boolean isSet(String key) {
            return values.containsKey(key);
        }

        @Override
        public String getCurrentPath() {
            return path;
        }

        @Override
        public String getName() {
            int separator = path.lastIndexOf('.');
            return separator < 0 ? path : path.substring(separator + 1);
        }

        @Override
        public Configuration getRoot() {
            return null;
        }

        @Override
        public ConfigurationSection getParent() {
            return parent;
        }

        @Override
        public Object get(String key) {
            return values.get(key);
        }

        @Override
        public Object get(String key, Object def) {
            Object value = values.get(key);
            return value == null ? def : value;
        }

        @Override
        public void set(String key, Object value) {
            values.put(key, value);
        }

        @Override
        public ConfigurationSection createSection(String key) {
            Map<String, Object> created = new HashMap<String, Object>();
            values.put(key, created);
            return new MapSection(created, join(key), this);
        }

        @Override
        public ConfigurationSection createSection(String key, Map<?, ?> map) {
            Map<String, Object> created = new HashMap<String, Object>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                created.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            values.put(key, created);
            return new MapSection(created, join(key), this);
        }

        @Override
        public boolean isString(String key) { return values.get(key) instanceof String; }

        @Override
        public boolean isInt(String key) { return values.get(key) instanceof Integer; }

        @Override
        public boolean isBoolean(String key) { return values.get(key) instanceof Boolean; }

        @Override
        public boolean isDouble(String key) { return values.get(key) instanceof Double; }

        @Override
        public boolean isLong(String key) { return values.get(key) instanceof Long; }

        @Override
        public boolean isList(String key) { return values.get(key) instanceof List; }

        @Override
        public List<?> getList(String key) {
            Object value = values.get(key);
            return value instanceof List ? (List<?>) value : null;
        }

        @Override
        public List<?> getList(String key, List<?> def) {
            List<?> value = getList(key);
            return value == null ? def : value;
        }

        @Override
        public List<Integer> getIntegerList(String key) { return new ArrayList<Integer>(); }

        @Override
        public List<Boolean> getBooleanList(String key) { return new ArrayList<Boolean>(); }

        @Override
        public List<Double> getDoubleList(String key) { return new ArrayList<Double>(); }

        @Override
        public List<Float> getFloatList(String key) { return new ArrayList<Float>(); }

        @Override
        public List<Long> getLongList(String key) { return new ArrayList<Long>(); }

        @Override
        public List<Byte> getByteList(String key) { return new ArrayList<Byte>(); }

        @Override
        public List<Character> getCharacterList(String key) { return new ArrayList<Character>(); }

        @Override
        public List<Short> getShortList(String key) { return new ArrayList<Short>(); }

        @Override
        public List<Map<?, ?>> getMapList(String key) { return new ArrayList<Map<?, ?>>(); }

        @Override
        public <T extends ConfigurationSerializable> T getSerializable(String key, Class<T> type) {
            return null;
        }

        @Override
        public <T extends ConfigurationSerializable> T getSerializable(String key, Class<T> type, T def) {
            return def;
        }

        @Override
        public Vector getVector(String key) { return null; }

        @Override
        public Vector getVector(String key, Vector def) { return def; }

        @Override
        public boolean isVector(String key) { return false; }

        @Override
        public OfflinePlayer getOfflinePlayer(String key) { return null; }

        @Override
        public OfflinePlayer getOfflinePlayer(String key, OfflinePlayer def) { return def; }

        @Override
        public boolean isOfflinePlayer(String key) { return false; }

        @Override
        public ItemStack getItemStack(String key) { return null; }

        @Override
        public ItemStack getItemStack(String key, ItemStack def) { return def; }

        @Override
        public boolean isItemStack(String key) { return false; }

        @Override
        public Color getColor(String key) { return null; }

        @Override
        public Color getColor(String key, Color def) { return def; }

        @Override
        public boolean isColor(String key) { return false; }

        @Override
        public ConfigurationSection getDefaultSection() { return null; }

        @Override
        public void addDefault(String key, Object value) { values.put(key, value); }
    }
}
