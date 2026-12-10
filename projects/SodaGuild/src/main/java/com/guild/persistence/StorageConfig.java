package com.guild.persistence;

import java.nio.file.Path;
import java.util.Locale;

/** Immutable JDBC storage configuration for one of the supported backends. */
public final class StorageConfig {
    public enum Type {
        SQLITE("sqlite"),
        MYSQL("mysql"),
        MARIADB("mariadb"),
        POSTGRESQL("postgresql");

        private final String key;

        Type(String key) {
            this.key = key;
        }

        /** Exact {@code storage.type} value accepted in config.yml. */
        public String key() {
            return key;
        }

        /** Human-readable backend name used in diagnostics and error messages. */
        public String displayName() {
            switch (this) {
                case SQLITE:
                    return "SQLite";
                case MYSQL:
                    return "MySQL";
                case MARIADB:
                    return "MariaDB";
                default:
                    return "PostgreSQL";
            }
        }

        public static Type fromKey(String value) {
            if (value == null) {
                return null;
            }
            String normalized = value.trim().toLowerCase(Locale.ROOT);
            for (Type type : values()) {
                if (type.key.equals(normalized)) {
                    return type;
                }
            }
            return null;
        }
    }

    private final Type type;
    private final Path sqlitePath;
    private final String host;
    private final int port;
    private final String database;
    private final String username;
    private final String password;
    private final int maximumPoolSize;
    private final long busyTimeoutMillis;
    private final boolean allowNewDatabase;

    private StorageConfig(Type type, Path sqlitePath, String host, int port, String database, String username,
                          String password, int maximumPoolSize, long busyTimeoutMillis, boolean allowNewDatabase) {
        this.type = type;
        this.sqlitePath = sqlitePath;
        this.host = host;
        this.port = port;
        this.database = database;
        this.username = username;
        this.password = password;
        this.maximumPoolSize = maximumPoolSize;
        this.busyTimeoutMillis = busyTimeoutMillis;
        this.allowNewDatabase = allowNewDatabase;
    }

    public static StorageConfig sqlite(Path path) {
        if (path == null) {
            throw new NullPointerException("path");
        }
        // A missing SQLite file inside a verified fresh data directory is the normal first start.
        return new StorageConfig(Type.SQLITE, path.toAbsolutePath(), null, 0, null, null, null, 3, 5000L, true);
    }

    public static StorageConfig mysql(String host, int port, String database, String username, String password) {
        return server(Type.MYSQL, host, port, database, username, password);
    }

    public static StorageConfig mariadb(String host, int port, String database, String username, String password) {
        return server(Type.MARIADB, host, port, database, username, password);
    }

    public static StorageConfig postgresql(String host, int port, String database, String username, String password) {
        return server(Type.POSTGRESQL, host, port, database, username, password);
    }

    private static StorageConfig server(Type type, String host, int port, String database, String username,
                                        String password) {
        if (isBlank(host) || isBlank(database) || isBlank(username)) {
            throw new IllegalArgumentException(type.displayName() + " host, database, and username are required");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid " + type.displayName() + " port: " + port);
        }
        // An external database must already hold a verified schema unless the server owner opts in.
        return new StorageConfig(type, null, host, port, database, username, password, 10, 5000L, false);
    }

    public StorageConfig withMaximumPoolSize(int value) {
        if (value < 1) {
            throw new IllegalArgumentException("maximumPoolSize must be positive");
        }
        return new StorageConfig(type, sqlitePath, host, port, database, username, password, value,
                busyTimeoutMillis, allowNewDatabase);
    }

    public StorageConfig withBusyTimeoutMillis(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("busyTimeoutMillis must not be negative");
        }
        return new StorageConfig(type, sqlitePath, host, port, database, username, password, maximumPoolSize,
                value, allowNewDatabase);
    }

    /** {@code storage.initialize-empty-database}: allow creating the v4 schema in an empty database. */
    public StorageConfig withAllowNewDatabase(boolean value) {
        return new StorageConfig(type, sqlitePath, host, port, database, username, password, maximumPoolSize,
                busyTimeoutMillis, value);
    }

    public Type getType() { return type; }
    public Path getSqlitePath() { return sqlitePath; }
    public String getHost() { return host; }
    public int getPort() { return port; }
    public String getDatabase() { return database; }
    public String getUsername() { return username; }
    public String getPassword() { return password; }
    public int getMaximumPoolSize() { return maximumPoolSize; }
    public long getBusyTimeoutMillis() { return busyTimeoutMillis; }
    public boolean isAllowNewDatabase() { return allowNewDatabase; }

    public boolean isSqlite() { return type == Type.SQLITE; }

    /** Credential-free description for logs and diagnostics. */
    public String describe() {
        if (type == Type.SQLITE) {
            return "sqlite:" + sqlitePath;
        }
        return type.key() + "://" + host + ":" + port + "/" + database;
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().length() == 0;
    }
}
