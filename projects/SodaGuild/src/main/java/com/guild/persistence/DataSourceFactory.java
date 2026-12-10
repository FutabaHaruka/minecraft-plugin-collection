package com.guild.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Properties;
import javax.sql.DataSource;

/** Builds the pooled datasource used by all persistence adapters. */
public final class DataSourceFactory {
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
            config.setDataSource(mysqlDataSource(storage));
            config.setUsername(storage.getUsername());
            config.setPassword(storage.getPassword());
        }
        return new HikariDataSource(config);
    }

    private static DataSource mysqlDataSource(StorageConfig storage) {
        String jdbcUrl = "jdbc:mysql://" + storage.getHost() + ":" + storage.getPort() + "/"
                + storage.getDatabase() + "?useUnicode=true&characterEncoding=utf8&useSSL=false&serverTimezone=UTC";
        try {
            // The application classpath supplies Connector/J. Use its datasource directly to bypass
            // DriverManager discovery, which can select the server's legacy MySQL driver.
            Class<?> type = Class.forName("com.mysql.cj.jdbc.MysqlDataSource", true, ClassLoader.getSystemClassLoader());
            DataSource dataSource = type.asSubclass(DataSource.class).getConstructor().newInstance();
            type.getMethod("setURL", String.class).invoke(dataSource, jdbcUrl);
            return dataSource;
        } catch (ReflectiveOperationException | ClassCastException | LinkageError exception) {
            throw new PersistenceException("Could not load the MySQL datasource. Install a compatible official "
                    + "MySQL Connector/J JAR, such as 8.0.33 for Java 8, on the server JVM application classpath "
                    + "and start the server with -cp and its main class.", exception);
        }
    }
}
