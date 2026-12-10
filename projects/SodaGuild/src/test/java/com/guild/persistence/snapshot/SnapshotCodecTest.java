package com.guild.persistence.snapshot;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Envelope validation, digest behaviour and tamper detection of the snapshot codec. */
public final class SnapshotCodecTest {
    private static final SnapshotTables TABLES = SnapshotTables.standard();
    private final SnapshotCodec codec = new SnapshotCodec(TABLES);

    @Test
    public void roundTripsThroughTextWithAnIdenticalDigest() {
        SnapshotDocument original = document(guildRows("Alpha", "Beta"));
        SnapshotDocument decoded = codec.read(codec.write(original));

        assertEquals(original.getDigest(), decoded.getDigest());
        assertEquals(original.getFormatVersion(), decoded.getFormatVersion());
        assertEquals(original.getSchemaVersion(), decoded.getSchemaVersion());
        assertEquals(original.getProductVersion(), decoded.getProductVersion());
        assertEquals(original.getCreatedAt(), decoded.getCreatedAt());
        assertEquals(rows(original, SnapshotTables.GUILDS), rows(decoded, SnapshotTables.GUILDS));
    }

    @Test
    public void digestIgnoresRowOrderButNotContent() {
        List<Map<String, Object>> rows = guildRows("Alpha", "Beta");
        List<Map<String, Object>> reversed = new ArrayList<Map<String, Object>>(rows);
        Collections.reverse(reversed);
        SnapshotDocument ordered = document(rows);
        SnapshotDocument reordered = document(reversed);
        assertEquals(ordered.getDigest(), reordered.getDigest());

        SnapshotDocument changed = document(guildRows("Alpha", "Gamma"));
        assertNotEquals(ordered.getDigest(), changed.getDigest());
    }

    @Test
    public void digestCoversTheRedactionList() {
        List<SnapshotDocument.Table> plain = new ArrayList<SnapshotDocument.Table>();
        plain.add(new SnapshotDocument.Table(SnapshotTables.GUILDS,
                Arrays.asList("guild_id", "guild_name"), Arrays.asList("guild_id"),
                Collections.<String>emptyList(), Collections.<Map<String, Object>>emptyList()));
        List<SnapshotDocument.Table> redacted = new ArrayList<SnapshotDocument.Table>();
        redacted.add(new SnapshotDocument.Table(SnapshotTables.GUILDS,
                Arrays.asList("guild_id", "guild_name"), Arrays.asList("guild_id"),
                Arrays.asList("guild_name"), Collections.<Map<String, Object>>emptyList()));
        assertNotEquals(SnapshotCodec.digest(plain), SnapshotCodec.digest(redacted));
    }

    @Test
    public void rejectsTamperedValues() {
        String text = codec.write(document(guildRows("Alpha", "Beta")));
        String tampered = text.replace("'Beta'", "'Gamma'");
        assertNotEquals(text, tampered);
        try {
            codec.read(tampered);
            fail("a modified value must fail the digest check");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("SHA-256"));
        }
    }

    @Test
    public void rejectsUnallowlistedTable() {
        String text = codec.write(document(guildRows("Alpha")));
        String injected = text.replace("name: 'guilds'", "name: 'guilds_v3_legacy'");
        assertNotEquals(text, injected);
        try {
            codec.read(injected);
            fail("a table outside the allowlist must be rejected");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("未允许"));
        }
    }

    @Test
    public void rejectsSqlInATableName() {
        Map<String, Object> tree = codec.encode(document(guildRows("Alpha")));
        List<?> tables = (List<?>) tree.get("tables");
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) tables.get(0);
        first.put("name", "guilds; DROP TABLE guilds");
        try {
            codec.decode(tree);
            fail("an identifier carrying SQL must be rejected");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("表名不合法"));
        }
    }

    @Test
    public void rejectsColumnOutsideTheDeclaredList() {
        Map<String, Object> tree = codec.encode(document(guildRows("Alpha")));
        List<?> tables = (List<?>) tree.get("tables");
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) tables.get(0);
        List<?> rows = (List<?>) first.get("rows");
        @SuppressWarnings("unchecked")
        Map<String, Object> row = (Map<String, Object>) rows.get(0);
        row.put("unexpected_column", "x");
        try {
            codec.decode(tree);
            fail("a row column that was not declared must be rejected");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("未声明的列"));
        }
    }

    @Test
    public void rejectsDeclaredCountMismatch() {
        Map<String, Object> tree = codec.encode(document(guildRows("Alpha", "Beta")));
        @SuppressWarnings("unchecked")
        Map<String, Object> counts = (Map<String, Object>) tree.get("counts");
        counts.put(SnapshotTables.GUILDS, Long.valueOf(99L));
        try {
            codec.decode(tree);
            fail("a count that disagrees with the rows must be rejected");
        } catch (SnapshotException expected) {
            assertFalse(expected.getConflicts().isEmpty());
        }
    }

    @Test
    public void rejectsForeignDocumentType() {
        Map<String, Object> tree = codec.encode(document(guildRows("Alpha")));
        tree.put("format", "luckperms-snapshot");
        try {
            codec.decode(tree);
            fail("a foreign document type must be rejected");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("不是 SodaGuild 快照"));
        }
    }

    @Test
    public void rejectsUnsupportedVersionNumbers() {
        Map<String, Object> formatVersion = codec.encode(document(guildRows("Alpha")));
        formatVersion.put("format-version", Long.valueOf(2L));
        try {
            codec.decode(formatVersion);
            fail("a newer format version must be rejected");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("格式版本"));
        }

        Map<String, Object> schemaVersion = codec.encode(document(guildRows("Alpha")));
        schemaVersion.put("schema-version", Long.valueOf(9L));
        try {
            codec.decode(schemaVersion);
            fail("a different structure version must be rejected");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("数据结构版本"));
        }
    }

    @Test
    public void rejectsNonScalarRowValues() {
        Map<String, Object> tree = codec.encode(document(guildRows("Alpha")));
        List<?> tables = (List<?>) tree.get("tables");
        @SuppressWarnings("unchecked")
        Map<String, Object> first = (Map<String, Object>) tables.get(0);
        List<?> rows = (List<?>) first.get("rows");
        @SuppressWarnings("unchecked")
        Map<String, Object> row = (Map<String, Object>) rows.get(0);
        row.put("guild_name", new LinkedHashMap<String, Object>());
        try {
            codec.decode(tree);
            fail("a nested object in a row must be rejected");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("不支持的值类型"));
        }
    }

    // ------------------------------------------------------------------ helpers

    private static SnapshotDocument document(List<Map<String, Object>> guildRows) {
        List<SnapshotDocument.Table> tables = new ArrayList<SnapshotDocument.Table>();
        tables.add(new SnapshotDocument.Table(SnapshotTables.GUILDS,
                Arrays.asList("guild_id", "guild_name", "level"),
                Arrays.asList("guild_id"),
                Collections.<String>emptyList(),
                guildRows));
        return new SnapshotDocument(SnapshotFormat.FORMAT_VERSION, SnapshotFormat.SCHEMA_VERSION,
                "1.0.0", 1_700_000_000_000L, tables, SnapshotCodec.digest(tables));
    }

    private static List<Map<String, Object>> guildRows(String... names) {
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        long id = 1L;
        for (String name : names) {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("guild_id", Long.valueOf(id++));
            row.put("guild_name", name);
            row.put("level", Long.valueOf(1L));
            rows.add(row);
        }
        return rows;
    }

    private static List<Map<String, Object>> rows(SnapshotDocument document, String table) {
        SnapshotDocument.Table found = document.table(table);
        return found == null ? Collections.<Map<String, Object>>emptyList() : found.getRows();
    }
}
