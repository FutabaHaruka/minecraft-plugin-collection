package com.guild.bukkit.startup;

import com.guild.persistence.StorageConfig;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;

/** Validates explicitly configured values before installing the runtime defaults. */
final class StartupConfig {
    static final String LEGACY_DATABASE = "guilds.db";
    final YamlConfiguration yaml;
    final boolean legacy;
    final boolean explicitStorage;
    final StorageConfig storage;
    final StorageConfig restoreTarget;
    final Path database;
    final Path backupDirectory;
    final boolean autoMigrate;
    final String language;

    StartupConfig(YamlConfiguration yaml, YamlConfiguration defaults, Path directory, Consumer<String> warning) {
        this.yaml = yaml;
        Object version = yaml.get("config-version");
        legacy = version instanceof Number && "1.1".equals(version.toString());
        if (!legacy && (!(version instanceof Integer) || ((Integer) version) != 4)) {
            throw invalid("config-version", "必须为旧版 1.1 或现行 4");
        }
        explicitStorage = !legacy && yaml.get("storage.type") != null;
        section(yaml, "migration", false);
        autoMigrate = bool(yaml, "migration.auto-migrate", true);
        backupDirectory = relative(directory, text(yaml, "migration.backup-directory", "backups", false),
                "migration.backup-directory");
        language = text(yaml, "language", "zh_cn", false);
        if (!language.matches("[A-Za-z0-9_-]+")) {
            throw invalid("language", "只允许字母、数字、下划线与连字符");
        }

        if (legacy) {
            if (yaml.contains("storage")) {
                throw invalid("storage", "旧版 config-version 1.1 不可混用 storage，请明确改用版本 4");
            }
            section(yaml, "database", false);
            if (!"sqlite".equalsIgnoreCase(text(yaml, "database.type", "sqlite", false))) {
                throw invalid("database.type", "已核实的 Guild v3 始终使用 guilds.db。请核实实际数据来源，使用明确的 v4 配置后再启动");
            }
            for (String key : yaml.getKeys(true)) {
                if (!yaml.isConfigurationSection(key) && !"database.type".equals(key) && !defaults.contains(key)) {
                    warning.accept("保留旧配置项 " + key + "，其旧版语义未转换。");
                }
            }
            database = directory.resolve(LEGACY_DATABASE);
            storage = StorageConfig.sqlite(database);
            restoreTarget = null;
        } else {
            section(yaml, "storage", false);
            String type = text(yaml, "storage.type", "sqlite", false).toLowerCase(Locale.ROOT);
            boolean allowNewDatabase = bool(yaml, "storage.initialize-empty-database", false);
            if ("sqlite".equals(type)) {
                // Retained for compatibility: storage.mysql.pool-size historically bounded every backend.
                int poolSize = integer(yaml, "storage.mysql.pool-size", 8, 1, Integer.MAX_VALUE);
                database = relative(directory, text(yaml, "storage.sqlite-file", "guilds.db", false), "storage.sqlite-file");
                storage = StorageConfig.sqlite(database).withMaximumPoolSize(poolSize);
            } else if ("mysql".equals(type) || "mariadb".equals(type) || "postgresql".equals(type)) {
                String section = "storage." + type;
                section(yaml, section, true);
                String host = host(yaml, section);
                String name = databaseName(yaml, section);
                int port = integer(yaml, section + ".port", "postgresql".equals(type) ? 5432 : 3306, 1, 65535);
                int poolSize = integer(yaml, section + ".pool-size", 8, 1, Integer.MAX_VALUE);
                String username = text(yaml, section + ".username", null, false);
                String password = text(yaml, section + ".password", "", true);
                database = null;
                storage = server(type, host, port, name, username, password, section)
                        .withMaximumPoolSize(poolSize).withAllowNewDatabase(allowNewDatabase);
            } else {
                throw invalid("storage.type", "必须为 sqlite、mysql、mariadb 或 postgresql");
            }
            restoreTarget = restoreTarget(yaml, storage);
        }
        if (database != null && backupDirectory.startsWith(database)) {
            throw invalid("migration.backup-directory", "不能与 SQLite 路径重叠");
        }
        yaml.setDefaults(defaults);
    }

    static YamlConfiguration read(Reader reader, String name) throws IOException {
        YamlConfiguration result = new YamlConfiguration();
        try {
            result.load(reader);
        } catch (InvalidConfigurationException exception) {
            // SnakeYAML can include full configuration lines, including passwords, in its errors.
            throw new IOException("无法解析 " + name + "。请检查 YAML 格式。");
        }
        return result;
    }

    private static String host(YamlConfiguration yaml, String section) {
        String host = text(yaml, section + ".host", null, false);
        if (!host.matches("[A-Za-z0-9_.-]+|\\[[0-9A-Fa-f:.]+\\]")) {
            throw invalid(section + ".host", "必须为主机名、IPv4 或用方括号包围的 IPv6 地址");
        }
        return host;
    }

    private static String databaseName(YamlConfiguration yaml, String section) {
        String name = text(yaml, section + ".database", null, false);
        if (!name.matches("[A-Za-z0-9_$-]+")) {
            throw invalid(section + ".database", "包含 JDBC URL 不支持的库名字符");
        }
        return name;
    }

    private static StorageConfig server(String type, String host, int port, String database, String username,
                                        String password, String section) {
        if ("mysql".equals(type)) {
            return StorageConfig.mysql(host, port, database, username, password);
        }
        if ("mariadb".equals(type)) {
            return StorageConfig.mariadb(host, port, database, username, password);
        }
        if ("postgresql".equals(type)) {
            return StorageConfig.postgresql(host, port, database, username, password);
        }
        throw invalid(section + ".type", "远程存储只支持 mysql、mariadb 或 postgresql");
    }

    /**
     * Parses the optional {@code storage.restore-target} section with the same field layout as the
     * active storage, so a snapshot import can address an isolated server database. Credentials come
     * only from this file; no runtime input path is accepted.
     */
    private static StorageConfig restoreTarget(YamlConfiguration yaml, StorageConfig active) {
        String key = "storage.restore-target";
        if (yaml.get(key) == null) {
            return null;
        }
        section(yaml, key, true);
        String type = text(yaml, key + ".type", null, false).toLowerCase(Locale.ROOT);
        if (!"mysql".equals(type) && !"mariadb".equals(type) && !"postgresql".equals(type)) {
            throw invalid(key + ".type", "必须为 mysql、mariadb 或 postgresql。本地文件目标请直接使用快照文件");
        }
        String host = host(yaml, key);
        String name = databaseName(yaml, key);
        int port = integer(yaml, key + ".port", "postgresql".equals(type) ? 5432 : 3306, 1, 65535);
        int poolSize = integer(yaml, key + ".pool-size", 4, 1, Integer.MAX_VALUE);
        String username = text(yaml, key + ".username", null, false);
        String password = text(yaml, key + ".password", "", true);
        boolean allowNewDatabase = bool(yaml, key + ".initialize-empty-database", true);
        if (active != null && !active.isSqlite() && active.getHost().equalsIgnoreCase(host)
                && active.getPort() == port && active.getDatabase().equalsIgnoreCase(name)) {
            throw invalid(key, "不能与当前启用的存储指向同一个数据库");
        }
        return server(type, host, port, name, username, password, key)
                .withMaximumPoolSize(poolSize).withAllowNewDatabase(allowNewDatabase);
    }

    private static Path relative(Path directory, String value, String key) {
        Path resolved = directory;
        String[] parts = value.replace('\\', '/').split("/", -1);
        for (String part : parts) {
            if (part.isEmpty() || part.endsWith(".") || part.endsWith(" ")
                    || part.matches(".*[<>:\"|?*#\\p{Cntrl}].*")
                    || part.matches("(?i)(CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9])(?:\\..*)?")) {
                throw invalid(key, "必须为数据目录内无穿越的相对路径");
            }
            resolved = resolved.resolve(part);
        }
        String first = parts[0].toLowerCase(Locale.ROOT);
        if (first.equals("config.yml") || first.equals("buff.yml") || first.equals("lang") || first.startsWith(".sodaguild-")) {
            throw invalid(key, "与 SodaGuild 配置文件或启动记录路径冲突");
        }
        String last = parts[parts.length - 1].toLowerCase(Locale.ROOT);
        if (last.endsWith("-wal") || last.endsWith("-shm") || last.endsWith("-journal")) {
            throw invalid(key, "不能使用 SQLite 日志或共享内存文件作为路径");
        }
        return resolved;
    }

    private static void section(YamlConfiguration yaml, String key, boolean required) {
        Object value = yaml.get(key);
        if ((required || value != null) && !(value instanceof ConfigurationSection)) {
            throw invalid(key, "必须为配置节");
        }
    }

    private static String text(YamlConfiguration yaml, String key, String fallback, boolean allowBlank) {
        Object value = yaml.get(key);
        if (value == null && fallback != null) return fallback;
        if (!(value instanceof String) || (!allowBlank && ((String) value).trim().isEmpty())) {
            throw invalid(key, "必须为" + (allowBlank ? "" : "非空") + "字符串");
        }
        return allowBlank ? (String) value : ((String) value).trim();
    }

    private static boolean bool(YamlConfiguration yaml, String key, boolean fallback) {
        Object value = yaml.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Boolean)) throw invalid(key, "必须为 true 或 false");
        return (Boolean) value;
    }

    private static int integer(YamlConfiguration yaml, String key, int fallback, int min, int max) {
        Object value = yaml.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Integer) || ((Integer) value) < min || ((Integer) value) > max) {
            throw invalid(key, "必须为 " + min + " 到 " + max + " 的整数");
        }
        return (Integer) value;
    }

    private static IllegalArgumentException invalid(String key, String message) {
        return new IllegalArgumentException("config.yml 的 " + key + " " + message);
    }
}
