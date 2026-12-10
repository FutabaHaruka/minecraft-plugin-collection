package com.guild.persistence.snapshot;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Converts between {@link SnapshotDocument} and the on-disk YAML text.
 *
 * <p>Everything a file contributes is validated here before a single row reaches the
 * database: the document type, both version numbers, the declared row counts, the table
 * allowlist, identifier shape, row shape and value types, and finally the SHA-256 digest
 * over the canonical row set.
 *
 * <p>The digest is computed over a canonical encoding of the data (tables sorted by name,
 * columns in declared order, rows sorted by their stable key) rather than over raw bytes.
 * Reordering rows therefore does not change the digest, while any change to a stored value
 * does, and a snapshot exported from one backend verifies identically on another.
 */
public final class SnapshotCodec {
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final String DIGEST_PATTERN = "[0-9a-f]{64}";
    private static final String IDENTIFIER = "[a-z0-9_]{1,64}";

    private final SnapshotTables tables;
    private final SafeYaml yaml;

    public SnapshotCodec(SnapshotTables tables) {
        this(tables, new SafeYaml());
    }

    public SnapshotCodec(SnapshotTables tables, SafeYaml yaml) {
        if (tables == null || yaml == null) {
            throw new NullPointerException(tables == null ? "tables" : "yaml");
        }
        this.tables = tables;
        this.yaml = yaml;
    }

    public SnapshotTables getTables() { return tables; }

    // ----------------------------------------------------------------- writing

    /** Serializes a document, including its digest, as snapshot YAML. */
    public String write(SnapshotDocument document) {
        if (document == null) {
            throw new NullPointerException("document");
        }
        return SafeYaml.write(encode(document));
    }

    /** Builds the YAML tree for a document. Exposed for tests that assert the wire shape. */
    public Map<String, Object> encode(SnapshotDocument document) {
        Map<String, Object> root = new LinkedHashMap<String, Object>();
        root.put("format", SnapshotFormat.FORMAT);
        root.put("format-version", Long.valueOf(document.getFormatVersion()));
        root.put("schema-version", Long.valueOf(document.getSchemaVersion()));
        root.put("product-version", document.getProductVersion());
        root.put("created-at", Long.valueOf(document.getCreatedAt()));
        root.put("created-at-iso", Instant.ofEpochMilli(document.getCreatedAt()).toString());
        root.put("digest-sha256", document.getDigest());
        Map<String, Object> counts = new LinkedHashMap<String, Object>();
        for (SnapshotDocument.Table table : document.getTables()) {
            counts.put(table.getName(), Long.valueOf(table.getRows().size()));
        }
        root.put("counts", counts);
        List<Object> encodedTables = new ArrayList<Object>();
        for (SnapshotDocument.Table table : document.getTables()) {
            Map<String, Object> encoded = new LinkedHashMap<String, Object>();
            encoded.put("name", table.getName());
            encoded.put("keys", new ArrayList<Object>(table.getKeys()));
            encoded.put("columns", new ArrayList<Object>(table.getColumns()));
            encoded.put("redacted", new ArrayList<Object>(table.getRedacted()));
            List<Object> rows = new ArrayList<Object>(table.getRows().size());
            for (Map<String, Object> row : table.getRows()) {
                Map<String, Object> encodedRow = new LinkedHashMap<String, Object>();
                for (String column : table.getColumns()) {
                    encodedRow.put(column, row.get(column));
                }
                rows.add(encodedRow);
            }
            encoded.put("rows", rows);
            encodedTables.add(encoded);
        }
        root.put("tables", encodedTables);
        return root;
    }

    // ----------------------------------------------------------------- reading

    /** Parses and fully validates snapshot text, then verifies the digest. */
    public SnapshotDocument read(String text) {
        Object parsed = yaml.parse(text);
        if (!(parsed instanceof Map)) {
            throw new SnapshotException("快照根节点必须是映射。");
        }
        return decode(asMap(parsed, "快照根节点"));
    }

    /** Validates an already-parsed tree into a document and verifies the digest. */
    public SnapshotDocument decode(Map<String, Object> root) {
        String format = requireString(root, "format");
        if (!SnapshotFormat.FORMAT.equals(format)) {
            throw new SnapshotException("不是 SodaGuild 快照文件（format=" + format + "）。");
        }
        int formatVersion = (int) requireLong(root, "format-version");
        if (formatVersion != SnapshotFormat.FORMAT_VERSION) {
            throw new SnapshotException("快照格式版本为 " + formatVersion + "，本插件只支持 "
                    + SnapshotFormat.FORMAT_VERSION + "。");
        }
        int schemaVersion = (int) requireLong(root, "schema-version");
        if (schemaVersion != SnapshotFormat.SCHEMA_VERSION) {
            throw new SnapshotException("快照的数据结构版本为 " + schemaVersion + "，本插件只支持 "
                    + SnapshotFormat.SCHEMA_VERSION + "。请使用对应版本的插件导出或导入。");
        }
        String productVersion = requireString(root, "product-version");
        long createdAt = requireLong(root, "created-at");
        String declaredDigest = requireString(root, "digest-sha256");
        if (!declaredDigest.matches(DIGEST_PATTERN)) {
            throw new SnapshotException("快照的 digest-sha256 不是 64 位小写十六进制。");
        }

        Map<String, Long> declaredCounts = requireCounts(root);
        List<SnapshotDocument.Table> tables = new ArrayList<SnapshotDocument.Table>();
        Set<String> seen = new LinkedHashSet<String>();
        Object encodedTables = root.get("tables");
        if (!(encodedTables instanceof List)) {
            throw new SnapshotException("快照缺少 tables 序列。");
        }
        for (Object item : (List<?>) encodedTables) {
            SnapshotDocument.Table table = decodeTable(asMap(item, "tables 项"));
            if (!seen.add(table.getName())) {
                throw new SnapshotException("快照重复出现表 " + table.getName() + "。");
            }
            tables.add(table);
        }

        List<String> conflicts = new ArrayList<String>();
        for (SnapshotDocument.Table table : tables) {
            Long declared = declaredCounts.get(table.getName());
            if (declared == null) {
                conflicts.add("counts 缺少表 " + table.getName() + " 的行数");
            } else if (declared.longValue() != table.getRows().size()) {
                conflicts.add("表 " + table.getName() + " 声明 " + declared + " 行，实际 "
                        + table.getRows().size() + " 行");
            }
        }
        for (String name : declaredCounts.keySet()) {
            if (!seen.contains(name)) {
                conflicts.add("counts 声明了未出现在 tables 中的表 " + name);
            }
        }
        if (!conflicts.isEmpty()) {
            throw new SnapshotException("快照行数校验失败。", conflicts);
        }

        String computed = digest(tables);
        if (!computed.equals(declaredDigest)) {
            throw new SnapshotException("快照校验失败：内容与 SHA-256 不一致，文件可能已损坏或被修改。");
        }
        return new SnapshotDocument(formatVersion, schemaVersion, productVersion, createdAt, tables, declaredDigest);
    }

    private SnapshotDocument.Table decodeTable(Map<String, Object> encoded) {
        String name = requireString(encoded, "name");
        if (!name.matches(IDENTIFIER)) {
            throw new SnapshotException("快照中的表名不合法: " + name);
        }
        if (tables.find(name) == null) {
            throw new SnapshotException("快照包含未允许导出的表 " + name + "，已拒绝。");
        }
        List<String> columns = requireIdentifiers(encoded, "columns");
        if (columns.isEmpty()) {
            throw new SnapshotException("表 " + name + " 没有列定义。");
        }
        List<String> keys = requireIdentifiers(encoded, "keys");
        for (String key : keys) {
            if (!columns.contains(key)) {
                throw new SnapshotException("表 " + name + " 的稳定键 " + key + " 不在列定义中。");
            }
        }
        List<String> redacted = requireIdentifiers(encoded, "redacted");
        for (String column : redacted) {
            if (!columns.contains(column)) {
                throw new SnapshotException("表 " + name + " 的脱敏列 " + column + " 不在列定义中。");
            }
        }
        Object encodedRows = encoded.get("rows");
        if (!(encodedRows instanceof List)) {
            throw new SnapshotException("表 " + name + " 缺少 rows 序列。");
        }
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        int index = 0;
        for (Object item : (List<?>) encodedRows) {
            index++;
            Map<String, Object> row = asMap(item, "表 " + name + " 的第 " + index + " 行");
            Map<String, Object> normalized = new LinkedHashMap<String, Object>();
            for (String column : columns) {
                Object value = row.get(column);
                requireScalar(value, name, column);
                normalized.put(column, value);
            }
            for (String column : row.keySet()) {
                if (!columns.contains(column)) {
                    throw new SnapshotException("表 " + name + " 的第 " + index + " 行含有未声明的列 " + column + "。");
                }
            }
            rows.add(normalized);
        }
        return new SnapshotDocument.Table(name, columns, keys, redacted, rows);
    }

    private Map<String, Long> requireCounts(Map<String, Object> root) {
        Object value = root.get("counts");
        if (!(value instanceof Map)) {
            throw new SnapshotException("快照缺少 counts 映射。");
        }
        Map<String, Long> counts = new LinkedHashMap<String, Long>();
        for (Map.Entry<String, Object> entry : asMap(value, "counts").entrySet()) {
            String name = entry.getKey();
            if (!name.matches(IDENTIFIER) || tables.find(name) == null) {
                throw new SnapshotException("counts 含有未允许的表 " + name + "。");
            }
            if (!(entry.getValue() instanceof Long) || ((Long) entry.getValue()).longValue() < 0L) {
                throw new SnapshotException("counts 中表 " + name + " 的行数不是非负整数。");
            }
            counts.put(name, (Long) entry.getValue());
        }
        return counts;
    }

    private List<String> requireIdentifiers(Map<String, Object> encoded, String key) {
        Object value = encoded.get(key);
        if (value == null) {
            return Collections.emptyList();
        }
        if (!(value instanceof List)) {
            throw new SnapshotException("快照字段 " + key + " 必须是序列。");
        }
        List<String> result = new ArrayList<String>();
        for (Object item : (List<?>) value) {
            if (!(item instanceof String) || !((String) item).matches(IDENTIFIER)) {
                throw new SnapshotException("快照字段 " + key + " 含有不合法的标识符: " + item);
            }
            result.add((String) item);
        }
        return result;
    }

    private static void requireScalar(Object value, String table, String column) {
        if (value == null || value instanceof String || value instanceof Long || value instanceof Boolean) {
            return;
        }
        throw new SnapshotException("表 " + table + " 的列 " + column + " 含有快照格式不支持的值类型。");
    }

    private static String requireString(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String)) {
            throw new SnapshotException("快照缺少字符串字段 " + key + "。");
        }
        return (String) value;
    }

    private static long requireLong(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof Long)) {
            throw new SnapshotException("快照缺少整数字段 " + key + "。");
        }
        return ((Long) value).longValue();
    }

    private static Map<String, Object> asMap(Object value, String description) {
        if (!(value instanceof Map)) {
            throw new SnapshotException(description + " 必须是映射。");
        }
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    // ------------------------------------------------------------------ digest

    /** Canonical SHA-256 over the given tables; independent of row and table order. */
    public static String digest(List<SnapshotDocument.Table> tables) {
        List<SnapshotDocument.Table> ordered = new ArrayList<SnapshotDocument.Table>(tables);
        Collections.sort(ordered, new Comparator<SnapshotDocument.Table>() {
            @Override public int compare(SnapshotDocument.Table left, SnapshotDocument.Table right) {
                return left.getName().compareTo(right.getName());
            }
        });
        StringBuilder canonical = new StringBuilder(8192);
        for (SnapshotDocument.Table table : ordered) {
            canonical.append("T").append(table.getName()).append('\n');
            canonical.append("C").append(table.getColumns().size()).append('\n');
            for (String column : table.getColumns()) {
                canonical.append("c").append(column).append('\n');
            }
            canonical.append("K").append(table.getKeys().size()).append('\n');
            for (String key : table.getKeys()) {
                canonical.append("k").append(key).append('\n');
            }
            List<String> redacted = new ArrayList<String>(table.getRedacted());
            Collections.sort(redacted);
            canonical.append("D").append(redacted.size()).append('\n');
            for (String column : redacted) {
                canonical.append("d").append(column).append('\n');
            }
            List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>(table.getRows());
            Collections.sort(rows, rowComparator(table));
            canonical.append("R").append(rows.size()).append('\n');
            for (Map<String, Object> row : rows) {
                for (String column : table.getColumns()) {
                    appendValue(canonical, row.get(column));
                }
            }
        }
        canonical.append("END\n");
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            byte[] hash = sha256.digest(canonical.toString().getBytes(UTF_8));
            StringBuilder hex = new StringBuilder(64);
            for (byte value : hash) {
                hex.append(String.format("%02x", Integer.valueOf(value & 0xff)));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError("SHA-256 is required by the Java platform", exception);
        }
    }

    private static Comparator<Map<String, Object>> rowComparator(final SnapshotDocument.Table table) {
        final List<String> sortColumns = table.getKeys().isEmpty() ? table.getColumns() : table.getKeys();
        return new Comparator<Map<String, Object>>() {
            @Override public int compare(Map<String, Object> left, Map<String, Object> right) {
                for (String column : sortColumns) {
                    int result = sortKey(left.get(column)).compareTo(sortKey(right.get(column)));
                    if (result != 0) {
                        return result;
                    }
                }
                return 0;
            }
        };
    }

    private static String sortKey(Object value) {
        if (value == null) {
            return "0:";
        }
        if (value instanceof Long) {
            return "1:" + value;
        }
        if (value instanceof Boolean) {
            return "2:" + value;
        }
        return "3:" + value;
    }

    private static void appendValue(StringBuilder canonical, Object value) {
        if (value == null) {
            canonical.append("N\n");
        } else if (value instanceof Long) {
            canonical.append("I").append(value).append('\n');
        } else if (value instanceof Boolean) {
            canonical.append("B").append(value).append('\n');
        } else {
            String text = String.valueOf(value);
            canonical.append("S").append(text.length()).append(':').append(text).append('\n');
        }
    }
}
