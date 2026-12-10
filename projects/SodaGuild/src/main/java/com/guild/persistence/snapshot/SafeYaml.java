package com.guild.persistence.snapshot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded reader and writer for the deliberately restricted YAML subset used by
 * SodaGuild snapshot files.
 *
 * <p>The subset exists so that snapshot parsing can be audited line by line:
 * <ul>
 *   <li>block mappings and block sequences only; no flow collections</li>
 *   <li>scalars are single-quoted, double-quoted, or a bare number/boolean/identifier</li>
 *   <li>anchors, aliases, tags, directives, complex keys and block scalars are rejected,
 *       so no alias expansion ("billion laughs") and no tag-driven class construction
 *       is reachable</li>
 *   <li>the parsed tree only ever contains {@link Map}, {@link List}, {@link String},
 *       {@link Long}, {@link Boolean} and {@code null}</li>
 *   <li>byte size, line count, nesting depth, key length and value length are capped</li>
 *   <li>duplicate keys, tab characters and inconsistent indentation are rejected</li>
 * </ul>
 *
 * <p>Everything the writer emits parses back to an equal tree, so a snapshot can be
 * re-read for digest verification without a second code path.
 */
public final class SafeYaml {
    public static final int DEFAULT_MAX_BYTES = 64 * 1024 * 1024;
    public static final int DEFAULT_MAX_LINES = 2_000_000;
    public static final int DEFAULT_MAX_DEPTH = 8;
    public static final int DEFAULT_MAX_VALUE_LENGTH = 1024 * 1024;
    public static final int DEFAULT_MAX_KEYS_PER_MAPPING = 256;
    public static final int DEFAULT_MAX_ITEMS_PER_SEQUENCE = 2_000_000;

    private static final String KEY_PATTERN = "[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}";
    private static final String PLAIN_PATTERN = "[A-Za-z0-9_][A-Za-z0-9_.+-]{0,127}";
    private static final String INTEGER_PATTERN = "-?(?:0|[1-9][0-9]{0,18})";

    private final int maxBytes;
    private final int maxLines;
    private final int maxDepth;
    private final int maxValueLength;

    public SafeYaml() {
        this(DEFAULT_MAX_BYTES, DEFAULT_MAX_LINES, DEFAULT_MAX_DEPTH, DEFAULT_MAX_VALUE_LENGTH);
    }

    public SafeYaml(int maxBytes, int maxLines, int maxDepth, int maxValueLength) {
        if (maxBytes < 1 || maxLines < 1 || maxDepth < 1 || maxValueLength < 1) {
            throw new IllegalArgumentException("SafeYaml limits must be positive");
        }
        this.maxBytes = maxBytes;
        this.maxLines = maxLines;
        this.maxDepth = maxDepth;
        this.maxValueLength = maxValueLength;
    }

    // ---------------------------------------------------------------- reading

    /** Parses a snapshot document body into maps, lists, strings, longs, booleans and nulls. */
    public Object parse(String text) {
        if (text == null) {
            throw new SnapshotException("快照内容为空。");
        }
        if (text.length() > maxBytes) {
            throw new SnapshotException("快照超过允许的大小上限（" + maxBytes + " 字节）。");
        }
        List<Line> lines = tokenize(text);
        if (lines.isEmpty()) {
            throw new SnapshotException("快照内容为空。");
        }
        Cursor cursor = new Cursor(lines);
        Object root = parseNode(cursor, lines.get(0).indent, 0);
        if (cursor.hasNext()) {
            throw new SnapshotException("第 " + cursor.peek().number + " 行缩进不正确，无法解析快照。");
        }
        return root;
    }

    private List<Line> tokenize(String text) {
        List<Line> lines = new ArrayList<Line>();
        int number = 0;
        int start = 0;
        int length = text.length();
        while (start <= length) {
            int end = text.indexOf('\n', start);
            String raw = end < 0 ? text.substring(start) : text.substring(start, end);
            start = end < 0 ? length + 1 : end + 1;
            number++;
            if (number > maxLines) {
                throw new SnapshotException("快照超过允许的行数上限（" + maxLines + " 行）。");
            }
            if (raw.endsWith("\r")) {
                raw = raw.substring(0, raw.length() - 1);
            }
            if (raw.indexOf('\t') >= 0) {
                throw new SnapshotException("第 " + number + " 行包含制表符，快照只允许空格缩进。");
            }
            int indent = 0;
            while (indent < raw.length() && raw.charAt(indent) == ' ') {
                indent++;
            }
            String body = raw.substring(indent);
            if (body.length() == 0 || body.charAt(0) == '#') {
                continue;
            }
            lines.add(new Line(number, indent, body));
        }
        return lines;
    }

    private Object parseNode(Cursor cursor, int indent, int depth) {
        if (depth > maxDepth) {
            throw new SnapshotException("快照嵌套超过允许的层数（" + maxDepth + " 层）。");
        }
        Line line = cursor.peek();
        if (line.indent != indent) {
            throw new SnapshotException("第 " + line.number + " 行缩进不一致，无法解析快照。");
        }
        if (line.isItem()) {
            return parseSequence(cursor, indent, depth);
        }
        return parseMapping(cursor, indent, depth);
    }

    private Map<String, Object> parseMapping(Cursor cursor, int indent, int depth) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        while (cursor.hasNext()) {
            Line line = cursor.peek();
            if (line.indent < indent) {
                break;
            }
            if (line.indent > indent) {
                throw new SnapshotException("第 " + line.number + " 行缩进不一致，无法解析快照。");
            }
            if (line.isItem()) {
                break;
            }
            Entry entry = splitEntry(line);
            if (map.containsKey(entry.key)) {
                throw new SnapshotException("第 " + line.number + " 行出现重复键 " + entry.key + "。");
            }
            if (map.size() >= DEFAULT_MAX_KEYS_PER_MAPPING) {
                throw new SnapshotException("第 " + line.number + " 行所在映射的键数量超过上限。");
            }
            cursor.advance();
            map.put(entry.key, readValue(entry, indent, depth, cursor, line.number));
        }
        return map;
    }

    private List<Object> parseSequence(Cursor cursor, int indent, int depth) {
        List<Object> list = new ArrayList<Object>();
        int itemIndent = indent + 2;
        while (cursor.hasNext()) {
            Line line = cursor.peek();
            if (line.indent != indent || !line.isItem()) {
                break;
            }
            if (list.size() >= DEFAULT_MAX_ITEMS_PER_SEQUENCE) {
                throw new SnapshotException("第 " + line.number + " 行所在序列的元素数量超过上限。");
            }
            String rest = line.body.length() > 1 ? line.body.substring(2) : "";
            cursor.advance();
            if (rest.length() == 0) {
                list.add(cursor.hasNext() && cursor.peek().indent > indent
                        ? parseNode(cursor, cursor.peek().indent, depth + 1) : null);
                continue;
            }
            Entry inline = trySplitEntry(rest);
            if (inline == null) {
                list.add(parseScalar(rest, line.number));
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put(inline.key, readValue(inline, itemIndent, depth, cursor, line.number));
            while (cursor.hasNext()) {
                Line next = cursor.peek();
                if (next.indent != itemIndent || next.isItem()) {
                    break;
                }
                Entry entry = splitEntry(next);
                if (item.containsKey(entry.key)) {
                    throw new SnapshotException("第 " + next.number + " 行出现重复键 " + entry.key + "。");
                }
                cursor.advance();
                item.put(entry.key, readValue(entry, itemIndent, depth, cursor, next.number));
            }
            list.add(item);
        }
        return list;
    }

    private Object readValue(Entry entry, int indent, int depth, Cursor cursor, int lineNumber) {
        if (entry.rest.length() > 0) {
            return parseScalar(entry.rest, lineNumber);
        }
        if (cursor.hasNext() && cursor.peek().indent > indent) {
            return parseNode(cursor, cursor.peek().indent, depth + 1);
        }
        return null;
    }

    private Entry splitEntry(Line line) {
        Entry entry = trySplitEntry(line.body);
        if (entry == null) {
            throw new SnapshotException("第 " + line.number + " 行不是合法的键值对，无法解析快照。");
        }
        return entry;
    }

    /** Returns null when the text is not a {@code key: value} pair outside quotes. */
    private Entry trySplitEntry(String text) {
        if (text.length() == 0 || text.charAt(0) == '\'' || text.charAt(0) == '"') {
            return null;
        }
        int colon = text.indexOf(':');
        if (colon <= 0) {
            return null;
        }
        if (colon + 1 < text.length() && text.charAt(colon + 1) != ' ') {
            return null;
        }
        String key = text.substring(0, colon);
        if (!key.matches(KEY_PATTERN)) {
            return null;
        }
        String rest = text.substring(colon + 1).trim();
        return new Entry(key, rest);
    }

    private Object parseScalar(String text, int lineNumber) {
        if (text.length() > maxValueLength) {
            throw new SnapshotException("第 " + lineNumber + " 行的值超过允许的长度上限。");
        }
        char first = text.charAt(0);
        if (first == '\'') {
            return parseSingleQuoted(text, lineNumber);
        }
        if (first == '"') {
            return parseDoubleQuoted(text, lineNumber);
        }
        // Only the empty flow collections are accepted; they exist so the writer can
        // represent an empty mapping or sequence without inventing a placeholder value.
        if ("{}".equals(text)) {
            return new LinkedHashMap<String, Object>();
        }
        if ("[]".equals(text)) {
            return new ArrayList<Object>();
        }
        if ("true".equals(text)) {
            return Boolean.TRUE;
        }
        if ("false".equals(text)) {
            return Boolean.FALSE;
        }
        if (text.matches(INTEGER_PATTERN)) {
            try {
                return Long.valueOf(text);
            } catch (NumberFormatException exception) {
                throw new SnapshotException("第 " + lineNumber + " 行的数字超出范围。", exception);
            }
        }
        if (text.matches(PLAIN_PATTERN)) {
            return text;
        }
        throw new SnapshotException("第 " + lineNumber + " 行含有快照格式不允许的值；"
                + "锚点、别名、标签、多行标量和流式集合都不被接受。");
    }

    private String parseSingleQuoted(String text, int lineNumber) {
        if (text.length() < 2 || text.charAt(text.length() - 1) != '\'') {
            throw new SnapshotException("第 " + lineNumber + " 行的单引号字符串未闭合。");
        }
        StringBuilder value = new StringBuilder(text.length());
        for (int index = 1; index < text.length() - 1; index++) {
            char current = text.charAt(index);
            if (current == '\'') {
                if (index + 1 < text.length() - 1 && text.charAt(index + 1) == '\'') {
                    value.append('\'');
                    index++;
                } else {
                    throw new SnapshotException("第 " + lineNumber + " 行的单引号字符串含有未转义的引号。");
                }
            } else {
                value.append(current);
            }
        }
        return value.toString();
    }

    private String parseDoubleQuoted(String text, int lineNumber) {
        if (text.length() < 2 || text.charAt(text.length() - 1) != '"') {
            throw new SnapshotException("第 " + lineNumber + " 行的双引号字符串未闭合。");
        }
        StringBuilder value = new StringBuilder(text.length());
        for (int index = 1; index < text.length() - 1; index++) {
            char current = text.charAt(index);
            if (current != '\\') {
                value.append(current);
                continue;
            }
            index++;
            if (index >= text.length() - 1) {
                throw new SnapshotException("第 " + lineNumber + " 行的转义序列不完整。");
            }
            char escaped = text.charAt(index);
            switch (escaped) {
                case '\\': value.append('\\'); break;
                case '"': value.append('"'); break;
                case '\'': value.append('\''); break;
                case 'n': value.append('\n'); break;
                case 'r': value.append('\r'); break;
                case 't': value.append('\t'); break;
                case '0': value.append('\0'); break;
                case 'u':
                    if (index + 4 >= text.length()) {
                        throw new SnapshotException("第 " + lineNumber + " 行的 \\u 转义不完整。");
                    }
                    String hex = text.substring(index + 1, index + 5);
                    if (!hex.matches("[0-9A-Fa-f]{4}")) {
                        throw new SnapshotException("第 " + lineNumber + " 行的 \\u 转义不是四位十六进制。");
                    }
                    value.append((char) Integer.parseInt(hex, 16));
                    index += 4;
                    break;
                default:
                    throw new SnapshotException("第 " + lineNumber + " 行含有不支持的转义序列 \\" + escaped + "。");
            }
        }
        return value.toString();
    }

    // ---------------------------------------------------------------- writing

    /** Serializes a tree produced by {@link #parse(String)} back into canonical YAML text. */
    public static String write(Object tree) {
        StringBuilder text = new StringBuilder(4096);
        writeNode(text, tree, 0);
        return text.toString();
    }

    private static void writeNode(StringBuilder text, Object node, int indent) {
        if (node instanceof Map) {
            writeMapping(text, (Map<?, ?>) node, indent);
        } else if (node instanceof List) {
            writeSequence(text, (List<?>) node, indent);
        } else {
            throw new SnapshotException("快照写出的根节点必须是映射或序列。");
        }
    }

    private static void writeMapping(StringBuilder text, Map<?, ?> map, int indent) {
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            spaces(text, indent);
            writeEntry(text, entry, indent);
        }
    }

    private static void writeSequence(StringBuilder text, List<?> list, int indent) {
        for (Object item : list) {
            spaces(text, indent);
            text.append('-');
            if (item instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) item;
                if (map.isEmpty()) {
                    text.append(" {}\n");
                    continue;
                }
                text.append(' ');
                boolean first = true;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!first) {
                        text.append('\n');
                        spaces(text, indent + 2);
                    }
                    first = false;
                    writeEntry(text, entry, indent + 2);
                }
            } else if (item instanceof List) {
                if (((List<?>) item).isEmpty()) {
                    text.append(" []\n");
                } else {
                    text.append('\n');
                    writeSequence(text, (List<?>) item, indent + 2);
                }
            } else if (item == null) {
                text.append('\n');
            } else {
                text.append(' ').append(scalar(item)).append('\n');
            }
        }
    }

    /** Writes one {@code key: value} line, recursing into nested blocks at {@code indent + 2}. */
    private static void writeEntry(StringBuilder text, Map.Entry<?, ?> entry, int indent) {
        Object value = entry.getValue();
        text.append(String.valueOf(entry.getKey())).append(':');
        if (value instanceof Map) {
            if (((Map<?, ?>) value).isEmpty()) {
                text.append(" {}\n");
            } else {
                text.append('\n');
                writeMapping(text, (Map<?, ?>) value, indent + 2);
            }
        } else if (value instanceof List) {
            if (((List<?>) value).isEmpty()) {
                text.append(" []\n");
            } else {
                text.append('\n');
                writeSequence(text, (List<?>) value, indent + 2);
            }
        } else if (value == null) {
            text.append('\n');
        } else {
            text.append(' ').append(scalar(value)).append('\n');
        }
    }

    private static void spaces(StringBuilder text, int count) {
        for (int index = 0; index < count; index++) {
            text.append(' ');
        }
    }

    private static String scalar(Object value) {
        if (value instanceof Long) {
            return value.toString();
        }
        if (value instanceof Boolean) {
            return value.toString();
        }
        String text = String.valueOf(value);
        if (needsEscapes(text)) {
            return doubleQuoted(text);
        }
        return "'" + text.replace("'", "''") + "'";
    }

    private static boolean needsEscapes(String text) {
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (current < 0x20 || current == 0x7f) {
                return true;
            }
        }
        return false;
    }

    private static String doubleQuoted(String text) {
        StringBuilder escaped = new StringBuilder(text.length() + 16);
        escaped.append('"');
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            switch (current) {
                case '\\': escaped.append("\\\\"); break;
                case '"': escaped.append("\\\""); break;
                case '\n': escaped.append("\\n"); break;
                case '\r': escaped.append("\\r"); break;
                case '\t': escaped.append("\\t"); break;
                default:
                    if (current < 0x20 || current == 0x7f) {
                        escaped.append(String.format("\\u%04x", Integer.valueOf(current)));
                    } else {
                        escaped.append(current);
                    }
                    break;
            }
        }
        escaped.append('"');
        return escaped.toString();
    }

    // ----------------------------------------------------------------- support

    private static final class Line {
        private final int number;
        private final int indent;
        private final String body;

        private Line(int number, int indent, String body) {
            this.number = number;
            this.indent = indent;
            this.body = body;
        }

        private boolean isItem() {
            return body.charAt(0) == '-' && (body.length() == 1 || body.charAt(1) == ' ');
        }
    }

    private static final class Entry {
        private final String key;
        private final String rest;

        private Entry(String key, String rest) {
            this.key = key;
            this.rest = rest;
        }
    }

    private static final class Cursor {
        private final List<Line> lines;
        private int index;

        private Cursor(List<Line> lines) {
            this.lines = lines;
        }

        private boolean hasNext() {
            return index < lines.size();
        }

        private Line peek() {
            return lines.get(index);
        }

        private void advance() {
            index++;
        }
    }
}
