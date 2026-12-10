package com.guild.persistence;

import java.nio.file.Path;

/** Immutable JDBC storage configuration. */
public final class StorageConfig {
    public enum Type { SQLITE, MYSQL }

    private final Type type;
    private final Path sqlitePath;
    private final String host;
    private final int port;
    private final String database;
    private final String username;
    private final String password;
    private final int maximumPoolSize;
    private final long busyTimeoutMillis;

    private StorageConfig(Type type, Path sqlitePath, String host, int port, String database,
                          String username, String password, int maximumPoolSize, long busyTimeoutMillis) {
        this.type = type;
        this.sqlitePath = sqlitePath;
        this.host = host;
        this.port = port;
        this.database = database;
        this.username = username;
        this.password = password;
        this.maximumPoolSize = maximumPoolSize;
        this.busyTimeoutMillis = busyTimeoutMillis;
    }

    public static StorageConfig sqlite(Path path) {
        if (path == null) {
            throw new NullPointerException("path");
        }
        return new StorageConfig(Type.SQLITE, path.toAbsolutePath(), null, 0, null, null, null, 3, 5000L);
    }

    public static StorageConfig mysql(String host, int port, String database, String username, String password) {
        if (isBlank(host) || isBlank(database) || isBlank(username)) {
            throw new IllegalArgumentException("MySQL host, database, and username are required");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid MySQL port: " + port);
        }
        return new StorageConfig(Type.MYSQL, null, host, port, database, username, password, 10, 5000L);
    }

    public StorageConfig withMaximumPoolSize(int value) {
        if (value < 1) {
            throw new IllegalArgumentException("maximumPoolSize must be positive");
        }
        return new StorageConfig(type, sqlitePath, host, port, database, username, password, value, busyTimeoutMillis);
    }

    public StorageConfig withBusyTimeoutMillis(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("busyTimeoutMillis must not be negative");
        }
        return new StorageConfig(type, sqlitePath, host, port, database, username, password, maximumPoolSize, value);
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

    private static boolean isBlank(String value) {
        return value == null || value.trim().length() == 0;
    }
}
