package com.guild.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.util.Properties;
import javax.sql.DataSource;

/** Builds the pooled datasource used by all persistence adapters. */
public final class DataSourceFactory {
    private static final String MYSQL_DATASOURCE = "com.mysql.cj.jdbc.MysqlDataSource";
    private static final String MARIADB_DATASOURCE = "org.mariadb.jdbc.MariaDbDataSource";
    private static final String POSTGRESQL_DATASOURCE = "org.postgresql.ds.PGSimpleDataSource";

    private DataSourceFactory() { }

    public static HikariDataSource create(StorageConfig storage) {
        if (storage == null) {
            throw new NullPointerException("storage");
        }
        HikariConfig config = new HikariConfig();
        config.setPoolName("GuildPersistencePool");
        config.setMaximumPoolSize(storage.getMaximumPoolSize());
        config.setMinimumIdle(1);
        config.setConnectionTimeout(10000L);
        config.setValidationTimeout(5000L);

        if (storage.getType() == StorageConfig.Type.SQLITE) {
            try {
                java.nio.file.Path parent = storage.getSqlitePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
            } catch (IOException exception) {
                throw new PersistenceException("Could not create SQLite database directory", exception);
            }
            Properties properties = new Properties();
            properties.setProperty("foreign_keys", "true");
            properties.setProperty("busy_timeout", Long.toString(storage.getBusyTimeoutMillis()));
            properties.setProperty("journal_mode", "WAL");
            properties.setProperty("synchronous", "NORMAL");
            config.setDataSource(SqliteDriver.dataSource("jdbc:sqlite:" + storage.getSqlitePath(), properties));
            config.setMaximumPoolSize(Math.min(storage.getMaximumPoolSize(), 4));
        } else {
            // The application classpath supplies the driver. Use its datasource directly to bypass
            // DriverManager discovery, which can select the server's legacy MySQL driver.
            config.setDataSource(serverDataSource(storage));
            config.setUsername(storage.getUsername());
            config.setPassword(storage.getPassword());
        }
        return new HikariDataSource(config);
    }

    private static DataSource serverDataSource(StorageConfig storage) {
        switch (storage.getType()) {
            case MYSQL:
                return serverDataSource(MYSQL_DATASOURCE,
                        "jdbc:mysql://" + address(storage) + "/" + storage.getDatabase()
                                + "?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=UTC",
                        storage, "Could not load the MySQL datasource. Install a compatible official "
                                + "MySQL Connector/J JAR, such as 8.0.33 for Java 8, on the server JVM application "
                                + "classpath and start the server with -cp and its main class.");
            case MARIADB:
                return serverDataSource(MARIADB_DATASOURCE,
                        "jdbc:mariadb://" + address(storage) + "/" + storage.getDatabase(),
                        storage, "Could not load the MariaDB datasource. Install a Java 8 compatible MariaDB "
                                + "Connector/J JAR (2.7.x or 3.x) on the server JVM application classpath and start "
                                + "the server with -cp and its main class.");
            case POSTGRESQL:
                return serverDataSource(POSTGRESQL_DATASOURCE,
                        "jdbc:postgresql://" + address(storage) + "/" + storage.getDatabase(),
                        storage, "Could not load the PostgreSQL datasource. Install a Java 8 compatible PostgreSQL "
                                + "JDBC driver JAR (42.x) on the server JVM application classpath and start the "
                                + "server with -cp and its main class.");
            default:
                throw new PersistenceException("Unsupported storage type: " + storage.getType());
        }
    }

    private static String address(StorageConfig storage) {
        return storage.getHost() + ":" + storage.getPort();
    }

    private static DataSource serverDataSource(String className, String jdbcUrl, StorageConfig storage,
                                               String requirement) {
        try {
            Class<?> type = Class.forName(className, true, ClassLoader.getSystemClassLoader());
            DataSource source = instantiate(type, jdbcUrl);
            // A driver DataSource is used as-is, so the credentials must live on it.
            setStringProperty(source, new String[] { "setUser", "setUsername" }, storage.getUsername());
            setStringProperty(source, new String[] { "setPassword" }, storage.getPassword());
            return source;
        } catch (ReflectiveOperationException | ClassCastException | LinkageError exception) {
            throw new PersistenceException(requirement, exception);
        }
    }

    private static DataSource instantiate(Class<?> type, String jdbcUrl) throws ReflectiveOperationException {
        Constructor<?> noArguments = null;
        try {
            noArguments = type.getConstructor();
        } catch (NoSuchMethodException expected) {
            // Older MariaDB connectors only expose a URL constructor.
        }
        if (noArguments == null) {
            return type.asSubclass(DataSource.class).getConstructor(String.class).newInstance(jdbcUrl);
        }
        DataSource source = (DataSource) noArguments.newInstance();
        setStringProperty(source, new String[] { "setURL", "setUrl" }, jdbcUrl);
        return source;
    }

    private static void setStringProperty(DataSource source, String[] candidates, String value)
            throws ReflectiveOperationException {
        if (value == null) {
            return;
        }
        for (String candidate : candidates) {
            try {
                source.getClass().getMethod(candidate, String.class).invoke(source, value);
                return;
            } catch (NoSuchMethodException missing) {
                // Try the next driver-specific spelling.
            }
        }
        throw new NoSuchMethodException(source.getClass().getName() + " cannot accept " + candidates[0]);
    }
}
