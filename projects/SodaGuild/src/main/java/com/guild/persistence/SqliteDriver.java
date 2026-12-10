package com.guild.persistence;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.CodeSource;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Enumeration;
import java.util.Properties;
import javax.sql.DataSource;

/** Uses SodaGuild's packaged SQLite even when the server provides an older driver. */
public final class SqliteDriver {
    private SqliteDriver() { }

    public static Connection connect(String jdbcUrl, Properties properties) throws SQLException {
        return dataSource(jdbcUrl, properties).getConnection();
    }

    public static DataSource dataSource(String jdbcUrl, Properties properties) {
        Properties settings = new Properties();
        if (properties != null) {
            for (String key : properties.stringPropertyNames()) {
                settings.setProperty(key, properties.getProperty(key));
            }
        }
        try {
            Object configuration = Bindings.CONFIG.newInstance(settings);
            DataSource source = (DataSource) Bindings.DATA_SOURCE.newInstance(configuration);
            Bindings.SET_URL.invoke(source, jdbcUrl);
            return source;
        } catch (ReflectiveOperationException exception) {
            throw new PersistenceException("Could not configure the SodaGuild SQLite driver", exception);
        }
    }

    private static final class Bindings {
        private static final Constructor<?> CONFIG;
        private static final Constructor<?> DATA_SOURCE;
        private static final Method SET_URL;

        static {
            CodeSource source = SqliteDriver.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                throw new PersistenceException("Could not locate the SodaGuild SQLite driver");
            }
            URL location = source.getLocation();
            ClassLoader applicationLoader = SqliteDriver.class.getClassLoader();
            boolean packaged = !location.getPath().endsWith("/");
            ClassLoader driverLoader = packaged ? new PrivateLoader(location, applicationLoader) : applicationLoader;
            try {
                Class<?> config = Class.forName("org.sqlite.SQLiteConfig", true, driverLoader);
                Class<?> dataSource = Class.forName("org.sqlite.SQLiteDataSource", true, driverLoader);
                if (packaged) {
                    Class.forName("org.sqlite.JDBC", true, driverLoader);
                    driverLoader.loadClass(DriverRegistration.class.getName()).getMethod("remove").invoke(null);
                }
                CONFIG = config.getConstructor(Properties.class);
                DATA_SOURCE = dataSource.getConstructor(config);
                SET_URL = dataSource.getMethod("setUrl", String.class);
            } catch (ReflectiveOperationException exception) {
                throw new PersistenceException("Could not load the SodaGuild SQLite driver", exception);
            }
        }
    }

    private static final class PrivateLoader extends URLClassLoader {
        private PrivateLoader(URL jar, ClassLoader parent) {
            super(new URL[]{jar}, parent);
        }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith("org.sqlite.") && !name.equals(DriverRegistration.class.getName())) {
                return super.loadClass(name, resolve);
            }
            Class<?> type = findLoadedClass(name);
            if (type == null) {
                type = findClass(name);
            }
            if (resolve) {
                resolveClass(type);
            }
            return type;
        }

        @Override
        public URL getResource(String name) {
            if (name.startsWith("org/sqlite/") || name.startsWith("META-INF/maven/org.xerial/sqlite-jdbc/")) {
                return findResource(name);
            }
            return super.getResource(name);
        }
    }

    /** DriverManager requires the deregistration caller to be in the driver's own loader. */
    public static final class DriverRegistration {
        private DriverRegistration() { }

        public static void remove() throws SQLException {
            ClassLoader owner = DriverRegistration.class.getClassLoader();
            Enumeration<Driver> drivers = DriverManager.getDrivers();
            while (drivers.hasMoreElements()) {
                Driver driver = drivers.nextElement();
                if (driver.getClass().getClassLoader() == owner) {
                    DriverManager.deregisterDriver(driver);
                }
            }
        }
    }
}
