package com.guild.bukkit.gui.admin;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Snapshot export/preview/import callbacks for the admin panel's storage page.
 *
 * <p>The panel owns only presentation and the confirmation flow. Every call here is
 * wired by the plugin to the real storage facade, which performs blocking JDBC work on
 * a worker thread; the panel therefore only ever sees completed futures and never
 * blocks the primary thread. Implementations must reject a file name that is not a
 * plain snapshot name inside the controlled directory; the panel additionally asks the
 * administrator to retype the selected name before an import.</p>
 */
public interface GuildStorageActions {
    /** Writes a new snapshot and reports what it contains. */
    CompletableFuture<ExportResult> export(String baseName);

    /** Lists the snapshot file names available in the controlled directory. */
    CompletableFuture<List<String>> list();

    /** Read-only pre-check of one snapshot against the configured target storage. */
    CompletableFuture<Preview> preview(String fileName);

    /**
     * Loads one snapshot into an empty isolated target and reports the outcome.
     *
     * <p>{@code expectedDigest} is the digest the administrator was shown on the preview
     * page. The implementation must reject the import when the file digest no longer
     * matches, so a snapshot rewritten between preview and confirmation cannot be loaded
     * unnoticed.</p>
     */
    CompletableFuture<ImportResult> importSnapshot(String fileName, String expectedDigest);

    /** Result of writing one snapshot. */
    final class ExportResult {
        private final String fileName;
        private final String sha256;
        private final List<String> counts;
        private final List<String> warnings;

        public ExportResult(String fileName, String sha256, List<String> counts, List<String> warnings) {
            this.fileName = fileName == null ? "" : fileName;
            this.sha256 = sha256 == null ? "" : sha256;
            this.counts = copy(counts);
            this.warnings = copy(warnings);
        }

        public String getFileName() { return fileName; }
        public String getSha256() { return sha256; }
        public List<String> getCounts() { return counts; }
        public List<String> getWarnings() { return warnings; }
    }

    /** Read-only pre-check result; a preview never changes anything. */
    final class Preview {
        private final boolean loadable;
        private final String digest;
        private final List<String> counts;
        private final List<String> conflicts;
        private final List<String> warnings;

        public Preview(boolean loadable, String digest, List<String> counts, List<String> conflicts,
                       List<String> warnings) {
            this.loadable = loadable;
            this.digest = digest == null ? "" : digest;
            this.counts = copy(counts);
            this.conflicts = copy(conflicts);
            this.warnings = copy(warnings);
        }

        public boolean isLoadable() { return loadable; }
        public String getDigest() { return digest; }
        public List<String> getCounts() { return counts; }
        public List<String> getConflicts() { return conflicts; }
        public List<String> getWarnings() { return warnings; }
    }

    /** Result of loading one snapshot. */
    final class ImportResult {
        private final String digest;
        private final List<String> counts;
        private final List<String> warnings;

        public ImportResult(String digest, List<String> counts, List<String> warnings) {
            this.digest = digest == null ? "" : digest;
            this.counts = copy(counts);
            this.warnings = copy(warnings);
        }

        public String getDigest() { return digest; }
        public List<String> getCounts() { return counts; }
        public List<String> getWarnings() { return warnings; }
    }

    static List<String> copy(List<String> values) {
        return Collections.unmodifiableList(new ArrayList<String>(
                values == null ? Collections.<String>emptyList() : values));
    }
}
