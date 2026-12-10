package com.guild.persistence.snapshot;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Confines snapshot files and restore databases to a fixed directory inside the plugin
 * data folder.
 *
 * <p>No caller ever supplies a filesystem path. A caller supplies a bare file name, which
 * is validated against a strict pattern and then resolved inside {@link #getDirectory()}.
 * This makes traversal ({@code ..}), absolute paths, drive letters, alternate separators
 * and symbolically linked files unreachable even if a caller is fed attacker-controlled
 * text.
 */
public final class SnapshotFiles {
    public static final String DIRECTORY_NAME = "snapshots";
    public static final String RESTORE_DIRECTORY_NAME = "restore";
    public static final String EXTENSION = ".yml";
    public static final String RESTORE_DATABASE_EXTENSION = ".db";
    public static final long MAX_FILE_BYTES = SafeYaml.DEFAULT_MAX_BYTES;

    private static final String FILE_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,63}\\.yml";
    private static final String BASE_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,31}";
    private static final String RESTORE_NAME_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,31}";

    private final Path directory;

    public SnapshotFiles(Path directory) {
        if (directory == null) {
            throw new NullPointerException("directory");
        }
        this.directory = directory.toAbsolutePath().normalize();
    }

    /** Builds the standard {@code <data folder>/snapshots} location. */
    public static SnapshotFiles inside(Path dataDirectory) {
        if (dataDirectory == null) {
            throw new NullPointerException("dataDirectory");
        }
        return new SnapshotFiles(dataDirectory.resolve(DIRECTORY_NAME));
    }

    public Path getDirectory() { return directory; }

    /**
     * Resolves a new snapshot file for writing.
     *
     * @param baseName  caller-chosen label, restricted to a short identifier
     * @param timestamp suffix that keeps successive exports distinct
     */
    public Path resolveForWrite(String baseName, long timestamp) {
        String label = baseName == null ? "" : baseName.trim();
        if (!label.matches(BASE_PATTERN)) {
            throw new SnapshotException("快照名称只允许字母、数字、下划线、点和连字符，且不超过 32 个字符。");
        }
        ensureDirectory();
        Path target = directory.resolve(label + "-" + timestamp + EXTENSION).normalize();
        if (!directory.equals(target.getParent())) {
            throw new SnapshotException("快照目标路径超出受控目录。");
        }
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new SnapshotException("同名快照已存在，请稍后重试。");
        }
        return target;
    }

    /** Resolves an existing snapshot file for reading, enforcing every confinement rule. */
    public Path resolveForRead(String fileName) {
        if (fileName == null) {
            throw new SnapshotException("请提供快照文件名。");
        }
        String name = fileName.trim();
        if (!name.matches(FILE_PATTERN)) {
            throw new SnapshotException("快照文件名不合法，只接受受控目录内的 " + EXTENSION + " 文件。");
        }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new SnapshotException("快照目录尚不存在。");
        }
        Path target = directory.resolve(name).normalize();
        if (!directory.equals(target.getParent())) {
            throw new SnapshotException("快照路径超出受控目录。");
        }
        if (Files.isSymbolicLink(target)) {
            throw new SnapshotException("拒绝读取符号链接形式的快照文件。");
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new SnapshotException("快照文件不存在: " + name);
        }
        try {
            if (Files.size(target) > MAX_FILE_BYTES) {
                throw new SnapshotException("快照文件超过允许的大小上限。");
            }
            requireInsideDirectory(target);
        } catch (IOException exception) {
            throw new SnapshotException("无法读取快照文件 " + name + "。", exception);
        }
        return target;
    }

    /** Directory used for SQLite restore targets; created on demand. */
    public Path restoreDirectory() {
        ensureDirectory();
        Path restore = directory.resolve(RESTORE_DIRECTORY_NAME).normalize();
        try {
            Files.createDirectories(restore);
        } catch (IOException exception) {
            throw new SnapshotException("无法创建快照恢复目录。", exception);
        }
        if (Files.isSymbolicLink(restore) || !Files.isDirectory(restore, LinkOption.NOFOLLOW_LINKS)) {
            throw new SnapshotException("快照恢复目录不是普通目录。");
        }
        return restore;
    }

    /**
     * Resolves a SQLite restore database path inside the controlled restore directory.
     * The resulting file must not already exist, so a restore can never overwrite a
     * database the server is using.
     */
    public Path resolveRestoreDatabase(String safeName) {
        Path target = restoreDatabaseCandidate(safeName);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new SnapshotException("恢复库 " + target.getFileName() + " 已存在，请换一个名称以免覆盖。");
        }
        return target;
    }

    /**
     * Resolves where a SQLite restore database <em>would</em> live without requiring the file
     * to be absent.
     *
     * <p>A preview uses this so that inspecting a planned restore target does not create the
     * database, which would otherwise make the target unusable for the import that follows.
     */
    public Path restoreDatabaseCandidate(String safeName) {
        String name = safeName == null ? "" : safeName.trim();
        if (!name.matches(RESTORE_NAME_PATTERN)) {
            throw new SnapshotException("恢复库名称只允许字母、数字、下划线、点和连字符，且不超过 32 个字符。");
        }
        Path restore = restoreDirectory();
        Path target = restore.resolve(name + RESTORE_DATABASE_EXTENSION).normalize();
        if (!restore.equals(target.getParent())) {
            throw new SnapshotException("恢复库路径超出受控目录。");
        }
        return target;
    }

    /** Lists the snapshot files currently in the controlled directory. */
    public List<Info> list() {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return Collections.emptyList();
        }
        List<Info> files = new ArrayList<Info>();
        DirectoryStream<Path> stream = null;
        try {
            stream = Files.newDirectoryStream(directory);
            for (Path path : stream) {
                String name = path.getFileName().toString();
                if (!name.toLowerCase(Locale.ROOT).endsWith(EXTENSION)) {
                    continue;
                }
                if (!name.matches(FILE_PATTERN) || Files.isSymbolicLink(path)
                        || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                files.add(new Info(name, Files.size(path), Files.getLastModifiedTime(path).toMillis()));
            }
        } catch (IOException exception) {
            throw new SnapshotException("无法列出快照目录。", exception);
        } finally {
            closeQuietly(stream);
        }
        Collections.sort(files, new java.util.Comparator<Info>() {
            @Override public int compare(Info left, Info right) {
                return left.getName().compareTo(right.getName());
            }
        });
        return files;
    }

    private void ensureDirectory() {
        try {
            Files.createDirectories(directory);
        } catch (IOException exception) {
            throw new SnapshotException("无法创建快照目录。", exception);
        }
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new SnapshotException("快照目录不是普通目录，已拒绝使用。");
        }
    }

    private void requireInsideDirectory(Path target) throws IOException {
        Path realDirectory = directory.toRealPath();
        Path realTarget = target.toRealPath();
        if (!realTarget.getParent().equals(realDirectory)) {
            throw new SnapshotException("快照文件的实际位置超出受控目录。");
        }
    }

    private static void closeQuietly(DirectoryStream<Path> stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
            // Nothing actionable: the listing has already been produced.
        }
    }

    /** One entry of the controlled directory listing. */
    public static final class Info {
        private final String name;
        private final long size;
        private final long modifiedAt;

        private Info(String name, long size, long modifiedAt) {
            this.name = name;
            this.size = size;
            this.modifiedAt = modifiedAt;
        }

        public String getName() { return name; }
        public long getSize() { return size; }
        public long getModifiedAt() { return modifiedAt; }
    }
}
