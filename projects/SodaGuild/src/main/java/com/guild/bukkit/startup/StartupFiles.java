package com.guild.bukkit.startup;

import com.guild.bukkit.service.GuildBuffService;
import com.guild.persistence.SqliteDriver;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Prepares configuration and snapshots on a file worker before opening the live repository. */
public final class StartupFiles {
    static final String PENDING = ".sodaguild-import-pending";
    static final String COMPLETE = ".sodaguild-import-complete";
    private static final String LOCK = ".sodaguild-instance.lock";
    private static final String CONFIG = "config.yml";
    private static final String BUFF = "buff.yml";
    private static final String DEFAULT_LANGUAGE = "lang/zh_cn.yml";
    private static final String[] SQLITE_SIDECARS = {"-wal", "-shm", "-journal"};

    private final Path directory;
    private final Path legacy;
    private final Function<String, InputStream> resources;
    private final Consumer<String> warning;

    private StartupFiles(Path directory, Function<String, InputStream> resources, Consumer<String> warning) {
        this.directory = directory.toAbsolutePath().normalize();
        this.legacy = this.directory.resolveSibling("Guild");
        this.resources = resources;
        this.warning = warning;
    }

    public static PreparedStartup prepare(Path directory, Function<String, InputStream> resources,
                                          Consumer<String> warning) throws IOException {
        return new StartupFiles(directory, resources, warning).prepare();
    }

    public static YamlConfiguration reloadConfig(Path directory, Function<String, InputStream> resources,
                                                 Consumer<String> warning) throws IOException {
        StartupFiles startup = new StartupFiles(directory, resources, warning);
        YamlConfiguration defaults = startup.readResource(CONFIG);
        return startup.config(startup.directory.resolve(CONFIG), defaults).yaml;
    }

    private PreparedStartup prepare() throws IOException {
        directory(directory, true);
        if (directory.equals(legacy) || (attributes(legacy) != null && Files.isSameFile(directory, legacy))) {
            throw new IOException("SodaGuild 数据目录与旧 Guild 目录指向同一位置: " + directory);
        }
        FileChannel lease = lockDirectory();
        try {
            StartupConfig config = prepareStorage();
            ensureResource(directory, DEFAULT_LANGUAGE);
            ensureResource(directory, BUFF);
            YamlConfiguration messages = readMessages(config);
            Path buffFile = directory.resolve(BUFF);
            GuildBuffService.Snapshot buffs = null;
            try {
                buffs = GuildBuffService.readSnapshot(buffFile);
            } catch (IOException | IllegalArgumentException failure) {
                warning.accept("无法加载 buff.yml，BUFF 暂停发放。" + failure.getMessage());
            }
            return new PreparedStartup(lease, config, messages, buffFile, buffs);
        } catch (IOException | RuntimeException | Error failure) {
            try {
                lease.close();
            } catch (IOException closing) {
                failure.addSuppressed(closing);
            }
            throw failure;
        }
    }

    private FileChannel lockDirectory() throws IOException {
        Path path = directory.resolve(LOCK);
        regular(path, false);
        FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        try {
            FileLock acquired = channel.tryLock();
            if (acquired != null) return channel;
        } catch (OverlappingFileLockException ignored) {
            // An enable or shutdown in this JVM still holds the data directory.
        } catch (IOException | RuntimeException failure) {
            try {
                channel.close();
            } catch (IOException closing) {
                failure.addSuppressed(closing);
            }
            throw failure;
        }
        channel.close();
        throw new IOException("SodaGuild 数据目录仍被另一个实例或正在关闭的实例使用: " + directory);
    }

    private StartupConfig prepareStorage() throws IOException {
        Path pending = directory.resolve(PENDING);
        if (attributes(pending) != null) throw pending(pending);
        YamlConfiguration defaults = readResource(CONFIG);
        Path destinationConfig = directory.resolve(CONFIG);
        Path completion = directory.resolve(COMPLETE);
        if (regular(destinationConfig, false)) {
            StartupConfig configured = config(destinationConfig, defaults);
            boolean imported = regular(completion, false);
            if (imported) verifyCompletedImport(configured, completion);
            boolean oldData = !imported && hasLegacyData();
            if (oldData && !configured.explicitStorage) {
                throw new IOException("Guild 与 SodaGuild 都有数据。请在 SodaGuild 的 v4 配置中写明 storage.type 并指向已有目标库。");
            }
            checkBackupDirectory(configured);
            if (configured.database != null) {
                boolean existing = regular(configured.database, false);
                checkSidecars(configured.database, false);
                if (!existing) {
                    if (oldData || imported || !onlyBootstrapFiles(directory, configured)) {
                        throw new IOException("配置的 SQLite 文件不存在，且有旧目录、导入记录或候选恢复文件: "
                                + configured.database + "。请核实并配置现有目标库。");
                    }
                    installFreshDatabase(configured, pending);
                } else {
                    if (Files.size(configured.database) == 0L) {
                        throw new IOException("配置的 SQLite 文件为空: " + configured.database + "。请从已核实的备份恢复。");
                    }
                    if (oldData) rejectSharedDatabase(configured.database);
                }
            }
            if (oldData) warning.accept("已使用 SodaGuild 的显式存储配置，Guild 目录中的数据需要单独处理。");
            return configured;
        }
        if (attributes(completion) != null || !onlyBootstrapFiles(directory, null)) {
            throw new IOException("SodaGuild 目录已有文件，但缺少 config.yml: " + directory
                    + "。请从已核实的备份恢复配置并指向已有目标库。");
        }
        if (hasLegacyData()) return importLegacy(defaults, pending);

        StartupConfig fresh = new StartupConfig(readResource(CONFIG), defaults, directory, warning);
        checkBackupDirectory(fresh);
        stage(pending, () -> {
            copyResource(CONFIG, pending.resolve(CONFIG));
            createStagedDatabase(fresh, pending);
            publish(pending, directory.relativize(fresh.database), directory.getFileSystem().getPath(CONFIG));
        });
        return fresh;
    }

    private void rejectSharedDatabase(Path destination) throws IOException {
        Path[] oldCandidates = {legacy.resolve(directory.relativize(destination)), legacy.resolve(StartupConfig.LEGACY_DATABASE)};
        for (Path candidate : oldCandidates) {
            if (regular(candidate, false) && Files.isSameFile(destination, candidate)) {
                throw new IOException("配置的 SQLite 与旧 Guild 共用同一个文件: " + candidate + "。请配置独立副本。");
            }
        }
    }

    private boolean hasLegacyData() throws IOException {
        if (!directory(legacy, false)) return false;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(legacy)) {
            return files.iterator().hasNext();
        }
    }

    private StartupConfig importLegacy(YamlConfiguration defaults, Path pending) throws IOException {
        if (attributes(legacy.resolve(PENDING)) != null) throw pending(legacy.resolve(PENDING));
        Path oldConfig = legacy.resolve(CONFIG);
        if (!regular(oldConfig, false)) {
            throw new IOException("旧 Guild 目录缺少 config.yml: " + legacy + "。请恢复配置或明确配置 SodaGuild 的现有目标库。");
        }
        StartupConfig source = config(oldConfig, defaults);
        if (source.database == null) {
            throw new IOException("旧 Guild 配置指向 MySQL。请独立验证目标库，并在 SodaGuild 中明确配置 v4 MySQL 存储。");
        }
        Path relativeDatabase = directory.relativize(source.database);
        Path oldDatabase = legacy.resolve(relativeDatabase);
        checkSidecars(oldDatabase, true);
        if (!regular(oldDatabase, false)) {
            throw new IOException("旧配置指定的 SQLite 文件不存在: " + oldDatabase
                    + "。请核实原库与备份，恢复该文件或明确配置已有目标库。");
        }
        checkBackupDirectory(source);
        List<Path> files = new ArrayList<>();
        files.add(relativeDatabase);
        files.add(legacy.getFileSystem().getPath(CONFIG));
        addExistingAsset(files, BUFF);
        Set<String> languages = new LinkedHashSet<>(Arrays.asList("zh_cn", "zh_tw", "en_US", "en_us", source.language));
        for (String language : languages) addExistingAsset(files, "lang/" + language + ".yml");
        stage(pending, () -> {
            Path stagedConfig = pending.resolve(CONFIG);
            for (Path file : files) copyStable(legacy.resolve(file), pending.resolve(file));
            checkSidecars(oldDatabase, true);
            if (!Arrays.equals(digest(oldConfig), digest(stagedConfig))) {
                throw new IOException("旧 config.yml 在读取期间发生变化: " + oldConfig);
            }
            StartupConfig staged = config(stagedConfig, defaults);
            if (!source.database.equals(staged.database) || source.legacy != staged.legacy
                    || !source.language.equals(staged.language)) {
                throw new IOException("旧配置在确定数据库和语言路径后发生变化: " + oldConfig);
            }
            verifySnapshot(pending.resolve(relativeDatabase));
            if (!Arrays.equals(digest(oldDatabase), digest(pending.resolve(relativeDatabase)))) {
                throw new IOException("旧 SQLite 数据库在验证期间发生变化: " + oldDatabase + "。请停用所有写入方后重试。");
            }
            checkSidecars(oldDatabase, true);
            publish(pending, files.toArray(new Path[0]));
            Files.write(directory.resolve(COMPLETE), Collections.singleton(portable(relativeDatabase)),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        });
        return config(directory.resolve(CONFIG), defaults);
    }

    private void addExistingAsset(List<Path> files, String name) throws IOException {
        Path path = legacy.getFileSystem().getPath(name);
        if (regular(legacy.resolve(path), false) && !files.contains(path)) files.add(path);
    }

    private void verifyCompletedImport(StartupConfig config, Path marker) throws IOException {
        try (BufferedReader record = new BufferedReader(reader(marker))) {
            if (config.database == null || !portable(directory.relativize(config.database)).equals(record.readLine())
                    || record.readLine() != null) {
                throw new IOException("当前存储设置与已导入记录不一致: " + marker + "。请恢复指向导入库的配置。");
            }
        }
    }

    private static String portable(Path relative) {
        return relative.toString().replace('\\', '/');
    }

    private StartupConfig config(Path path, YamlConfiguration defaults) throws IOException {
        try (Reader reader = reader(path)) {
            return new StartupConfig(StartupConfig.read(reader, path.toString()), defaults, directory, warning);
        }
    }

    private void checkBackupDirectory(StartupConfig config) throws IOException {
        directory(config.backupDirectory, false);
    }

    private boolean onlyBootstrapFiles(Path path, StartupConfig config) throws IOException {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(path)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (path.equals(directory) && LOCK.equals(name)) continue;
                if (config == null) return false;
                if (path.equals(directory) && (CONFIG.equals(name) || BUFF.equals(name))) {
                    regular(file, true);
                } else if (file.equals(directory.resolve("lang"))) {
                    directory(file, false);
                } else if (config.database.startsWith(file) || config.backupDirectory.startsWith(file)) {
                    directory(file, false);
                    if (!onlyBootstrapFiles(file, config)) return false;
                } else {
                    return false;
                }
            }
        }
        return true;
    }

    private void installFreshDatabase(StartupConfig config, Path pending) throws IOException {
        stage(pending, () -> {
            createStagedDatabase(config, pending);
            publish(pending, directory.relativize(config.database));
        });
    }

    private void createStagedDatabase(StartupConfig config, Path stage) throws IOException {
        Path file = stage.resolve(directory.relativize(config.database));
        directory(file.getParent(), true);
        try (Connection connection = connect(file, "rwc"); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA user_version = 0");
        } catch (SQLException exception) {
            throw new IOException("无法初始化新的 SQLite 文件: " + file, exception);
        }
    }

    private void ensureResource(Path root, String name) throws IOException {
        Path path = root.resolve(name);
        if (!regular(path, false)) copyResource(name, path);
    }

    private void copyResource(String name, Path target) throws IOException {
        directory(target.getParent(), true);
        try (InputStream resource = resource(name)) {
            Files.copy(resource, target);
        }
    }

    private InputStream resource(String name) throws IOException {
        InputStream stream = resources.apply(name);
        if (stream == null) throw new IOException("插件缺少内置资源: " + name);
        return stream;
    }

    private YamlConfiguration readResource(String name) throws IOException {
        try (Reader reader = new InputStreamReader(resource(name), StandardCharsets.UTF_8)) {
            return StartupConfig.read(reader, name);
        }
    }

    private YamlConfiguration readMessages(StartupConfig config) throws IOException {
        Path selected = directory.resolve("lang/" + config.language + ".yml");
        if (!regular(selected, false) && "en_us".equalsIgnoreCase(config.language)) {
            selected = directory.resolve("lang/en_US.yml");
        }
        if (!regular(selected, false)) selected = directory.resolve(DEFAULT_LANGUAGE);
        YamlConfiguration messages;
        try (BufferedReader reader = new BufferedReader(reader(selected))) {
            messages = config.legacy ? readLegacyMessages(reader) : StartupConfig.read(reader, selected.toString());
        }
        messages.setDefaults(readResource(DEFAULT_LANGUAGE));
        return messages;
    }

    private static YamlConfiguration readLegacyMessages(BufferedReader reader) throws IOException {
        YamlConfiguration result = new YamlConfiguration();
        String line;
        while ((line = reader.readLine()) != null) {
            String entry = line.trim();
            int separator = entry.indexOf(':');
            if (entry.startsWith("#") || separator < 1) continue;
            String value = entry.substring(separator + 1).trim();
            if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                    || (value.startsWith("'") && value.endsWith("'")))) {
                value = value.substring(1, value.length() - 1);
            }
            if (!value.isEmpty()) result.set(entry.substring(0, separator).trim(), value);
        }
        return result;
    }

    private void stage(Path pending, FileAction action) throws IOException {
        Files.createDirectory(pending);
        try {
            action.run();
            List<Path> entries;
            try (Stream<Path> paths = Files.walk(pending)) {
                entries = paths.sorted(Collections.reverseOrder()).collect(Collectors.toList());
            }
            for (Path entry : entries) Files.delete(entry);
        } catch (IOException | RuntimeException failure) {
            throw new IOException(failure.getMessage() + "。保留待检查的暂存目录: " + pending, failure);
        }
    }

    private void publish(Path pending, Path... files) throws IOException {
        for (Path file : files) {
            Path target = directory.resolve(file);
            directory(target.getParent(), true);
            try (InputStream input = input(pending.resolve(file))) {
                Files.copy(input, target);
            }
        }
    }

    private static void copyStable(Path source, Path destination) throws IOException {
        regular(source, true);
        directory(destination.getParent(), true);
        BasicFileAttributes before = attributes(source);
        MessageDigest checksum = sha256();
        try (DigestInputStream in = new DigestInputStream(input(source), checksum)) {
            Files.copy(in, destination);
        }
        BasicFileAttributes after = attributes(source);
        if (after == null || before.size() != after.size() || !Objects.equals(before.fileKey(), after.fileKey())
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !Arrays.equals(checksum.digest(), digest(destination))) {
            throw new IOException("复制期间源文件或副本发生变化: " + source);
        }
    }

    private static void verifySnapshot(Path snapshot) throws IOException {
        try (Connection connection = connect(snapshot, "ro&immutable=1"); Statement statement = connection.createStatement()) {
            try (ResultSet rows = statement.executeQuery("PRAGMA quick_check")) {
                if (!rows.next() || !"ok".equals(rows.getString(1)) || rows.next()) {
                    throw new IOException("SQLite 副本 quick_check 未通过: " + snapshot);
                }
            }
            try (ResultSet columns = statement.executeQuery("PRAGMA table_info(guilds)")) {
                while (columns.next()) {
                    String column = columns.getString("name");
                    if (columns.getInt("pk") == 1 && ("name".equals(column) || "guild_id".equals(column))) return;
                }
            }
            throw new IOException("SQLite 副本缺少可识别的 v3/v4 guilds 主键: " + snapshot);
        } catch (SQLException exception) {
            throw new IOException("无法验证 SQLite 副本: " + snapshot, exception);
        }
    }

    private static Connection connect(Path file, String mode) throws SQLException {
        return SqliteDriver.connect("jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=" + mode, new Properties());
    }

    private static byte[] digest(Path path) throws IOException {
        MessageDigest digest = sha256();
        try (DigestInputStream input = new DigestInputStream(input(path), digest)) {
            byte[] buffer = new byte[65536];
            while (input.read(buffer) != -1) {
                // DigestInputStream updates the checksum as bytes are read.
            }
        }
        return digest.digest();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static void checkSidecars(Path database, boolean offlineSource) throws IOException {
        for (String suffix : SQLITE_SIDECARS) {
            Path file = database.resolveSibling(database.getFileName() + suffix);
            if (regular(file, false) && offlineSource && !"-shm".equals(suffix) && Files.size(file) > 0L) {
                throw new IOException("旧 SQLite 存在未清理的 " + suffix + "（" + Files.size(file) + " 字节）: " + file
                        + "。请保留源文件与日志，确认旧库已完成 checkpoint 或回滚恢复后再导入。");
            }
        }
    }

    private static IOException pending(Path path) {
        return new IOException("发现未完成的导入: " + path + "。请停服并保留源库和暂存文件，核实已发布的目标文件后再恢复。");
    }

    private static InputStream input(Path path) throws IOException {
        regular(path, true);
        return Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS);
    }

    public static YamlConfiguration readYaml(Path path) throws IOException {
        try (Reader reader = reader(path)) {
            return StartupConfig.read(reader, path.toString());
        }
    }

    private static Reader reader(Path path) throws IOException {
        return new InputStreamReader(input(path), StandardCharsets.UTF_8);
    }

    private static boolean regular(Path path, boolean required) throws IOException {
        if (!directory(path.getParent(), false)) {
            if (!required) return false;
            throw new NoSuchFileException(path.toString());
        }
        BasicFileAttributes found = attributes(path);
        if (found == null && !required) return false;
        if (found == null || !found.isRegularFile() || found.isOther() || redirected(path)) {
            throw new IOException("需要数据目录中的普通文件，拒绝链接或其他文件类型: " + path);
        }
        return true;
    }

    private static boolean directory(Path path, boolean create) throws IOException {
        if (path.getParent() != null && !directory(path.getParent(), create)) return false;
        BasicFileAttributes found = attributes(path);
        if (found == null) {
            if (!create) return false;
            Files.createDirectory(path);
        } else if (!found.isDirectory() || found.isOther() || redirected(path)) {
            throw new IOException("需要普通目录，拒绝链接或其他文件类型: " + path);
        }
        return true;
    }

    private static boolean redirected(Path path) throws IOException {
        // Both calls canonicalize Windows 8.3 names; only the second follows links.
        return !path.toRealPath(LinkOption.NOFOLLOW_LINKS).equals(path.toRealPath());
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        try {
            return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        } catch (NoSuchFileException exception) {
            return null;
        }
    }

    @FunctionalInterface
    private interface FileAction {
        void run() throws IOException;
    }
}
