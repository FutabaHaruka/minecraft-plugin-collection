package com.guild.persistence.snapshot;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Bounds and rejections of the restricted YAML subset used by snapshot files. */
public final class SafeYamlTest {
    private final SafeYaml yaml = new SafeYaml();

    @Test
    public void roundTripsNestedStructuresAndScalars() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("format", "sodaguild-snapshot");
        root.put("format-version", Long.valueOf(1));
        root.put("public", Boolean.TRUE);
        root.put("missing", null);
        root.put("empty-map", new LinkedHashMap<String, Object>());
        root.put("empty-list", new ArrayList<Object>());

        List<Object> tables = new ArrayList<Object>();
        Map<String, Object> table = new LinkedHashMap<String, Object>();
        table.put("name", "guilds");
        List<Object> columns = new ArrayList<Object>();
        columns.add("guild_id");
        columns.add("guild_name");
        table.put("columns", columns);
        List<Object> rows = new ArrayList<Object>();
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("guild_id", Long.valueOf(7));
        row.put("guild_name", "Alpha");
        rows.add(row);
        table.put("rows", rows);
        tables.add(table);
        root.put("tables", tables);

        String text = SafeYaml.write(root);
        Object parsed = yaml.parse(text);
        assertEquals(root, parsed);
    }

    @Test
    public void escapesControlCharactersAndQuotes() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("motd", "第一行\n第二行\t制表\r\n引号'与\"和\\反斜杠");
        String text = SafeYaml.write(root);
        assertFalse("a literal newline must not survive into the value line", text.contains("第一行\n第二行"));
        Object parsed = yaml.parse(text);
        assertEquals(root, parsed);
    }

    @Test
    public void parsesPlainNumbersBooleansAndIdentifiers() {
        Object parsed = yaml.parse("a: 42\nb: -7\nc: true\nd: false\ne: guilds\n");
        Map<String, Object> map = asMap(parsed);
        assertEquals(Long.valueOf(42L), map.get("a"));
        assertEquals(Long.valueOf(-7L), map.get("b"));
        assertEquals(Boolean.TRUE, map.get("c"));
        assertEquals(Boolean.FALSE, map.get("d"));
        assertEquals("guilds", map.get("e"));
    }

    @Test
    public void rejectsAnchorsAliasesAndTags() {
        assertRejected("a: &anchor 1\nb: *anchor\n");
        assertRejected("a: !java.lang.Runtime value\n");
        assertRejected("a: !!binary abc\n");
    }

    @Test
    public void rejectsBlockScalarsAndNonEmptyFlowCollections() {
        assertRejected("a: |\n  text\n");
        assertRejected("a: >\n  text\n");
        assertRejected("a: [1, 2]\n");
        assertRejected("a: {b: 1}\n");
    }

    @Test
    public void rejectsDirectivesComplexKeysAndTabs() {
        assertRejected("%YAML 1.2\n---\na: 1\n");
        assertRejected("? complex\n: value\n");
        assertRejected("a:\t1\n");
        assertRejected("a: 1\n\tb: 2\n");
    }

    @Test
    public void rejectsDuplicateKeys() {
        assertRejected("a: 1\na: 2\n");
    }

    @Test
    public void rejectsInconsistentIndentation() {
        assertRejected("a:\n    b: 1\n  c: 2\n");
    }

    @Test
    public void rejectsNestingBeyondTheDepthLimit() {
        StringBuilder deep = new StringBuilder();
        for (int level = 0; level < 12; level++) {
            StringBuilder line = new StringBuilder();
            for (int space = 0; space < level * 2; space++) {
                line.append(' ');
            }
            deep.append(line).append("k").append(level).append(":\n");
        }
        try {
            yaml.parse(deep.toString());
            fail("depth limit must reject deeply nested input");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("嵌套"));
        }
    }

    @Test
    public void rejectsValuesBeyondTheLengthLimit() {
        StringBuilder longValue = new StringBuilder();
        for (int index = 0; index < 64; index++) {
            longValue.append("0123456789");
        }
        SafeYaml bounded = new SafeYaml(SafeYaml.DEFAULT_MAX_BYTES, SafeYaml.DEFAULT_MAX_LINES,
                SafeYaml.DEFAULT_MAX_DEPTH, 32);
        try {
            bounded.parse("a: '" + longValue + "'\n");
            fail("value length limit must reject oversized values");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("长度"));
        }
    }

    @Test
    public void rejectsInputBeyondTheByteLimit() {
        StringBuilder big = new StringBuilder();
        for (int index = 0; index < 200; index++) {
            big.append("key").append(index).append(": 'value'\n");
        }
        SafeYaml bounded = new SafeYaml(128, SafeYaml.DEFAULT_MAX_LINES, SafeYaml.DEFAULT_MAX_DEPTH,
                SafeYaml.DEFAULT_MAX_VALUE_LENGTH);
        try {
            bounded.parse(big.toString());
            fail("byte limit must reject oversized input");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("大小上限"));
        }
    }

    @Test
    public void rejectsUnterminatedAndInvalidEscapes() {
        assertRejected("a: 'unterminated\n");
        assertRejected("a: \"unterminated\n");
        assertRejected("a: \"bad \\q escape\"\n");
        assertRejected("a: \"bad \\u12\"\n");
    }

    @Test
    public void onlyProducesPlainValueTypes() {
        Object parsed = yaml.parse("a: 'text'\nb: 3\nc: true\nd:\ne: []\nf: {}\n");
        assertPlainTypes(parsed, 0);
    }

    @Test
    public void treatsEmptyDocumentAsAnError() {
        try {
            yaml.parse("\n\n# only comments\n");
            fail("an empty document is not a snapshot");
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage().contains("为空"));
        }
    }

    @Test
    public void preservesNullValueDistinctFromEmptyString() {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("null-value", null);
        root.put("empty-value", "");
        Map<String, Object> parsed = asMap(yaml.parse(SafeYaml.write(root)));
        assertNull(parsed.get("null-value"));
        assertEquals("", parsed.get("empty-value"));
    }

    private void assertRejected(String text) {
        try {
            yaml.parse(text);
            fail("expected rejection of: " + text.replace("\n", "\\n"));
        } catch (SnapshotException expected) {
            assertTrue(expected.getMessage() != null && expected.getMessage().length() > 0);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        assertTrue("expected a mapping but found " + value.getClass(), value instanceof Map);
        return (Map<String, Object>) value;
    }

    private static void assertPlainTypes(Object value, int depth) {
        assertTrue("nesting is unexpectedly deep", depth < 8);
        if (value == null || value instanceof String || value instanceof Long || value instanceof Boolean) {
            return;
        }
        if (value instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                assertTrue("keys must be strings", entry.getKey() instanceof String);
                assertPlainTypes(entry.getValue(), depth + 1);
            }
            return;
        }
        if (value instanceof List) {
            for (Object item : (List<?>) value) {
                assertPlainTypes(item, depth + 1);
            }
            return;
        }
        fail("unexpected value type in parsed tree: " + value.getClass().getName());
    }
}
