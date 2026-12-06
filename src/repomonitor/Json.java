package repomonitor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A tiny JSON reader/writer helper so the project needs no outside libraries.
 * parse() returns Map (object), List (array), String, Double, Boolean, or null.
 */
final class Json {

    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    static Object parse(String text) {
        Json j = new Json(text);
        Object v = j.value();
        j.ws();
        if (j.i != j.s.length()) throw j.error("Unexpected trailing data");
        return v;
    }

    // ---------- convenience accessors (all return a safe default if a path is missing) ----------

    /** Walks into maps with String keys and lists with Integer indexes. */
    static Object at(Object node, Object... path) {
        for (Object key : path) {
            if (key instanceof String k && node instanceof Map<?, ?> m) {
                node = m.get(k);
            } else if (key instanceof Integer idx && node instanceof List<?> l && idx >= 0 && idx < l.size()) {
                node = l.get(idx);
            } else {
                return null;
            }
        }
        return node;
    }

    static String str(Object node, Object... path) {
        Object o = at(node, path);
        return o == null ? "" : o.toString();
    }

    static int integer(Object node, Object... path) {
        return at(node, path) instanceof Number n ? n.intValue() : 0;
    }

    static boolean bool(Object node, Object... path) {
        return at(node, path) instanceof Boolean b && b;
    }

    static boolean has(Object node, String key) {
        return node instanceof Map<?, ?> m && m.containsKey(key);
    }

    /** Wraps a Java string as a JSON string literal. */
    static String quote(String text) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : text.toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.append('"').toString();
    }

    // ---------- parser ----------

    private Object value() {
        ws();
        if (i >= s.length()) throw error("Unexpected end of input");
        switch (s.charAt(i)) {
            case '{': return object();
            case '[': return array();
            case '"': return string();
            case 't': literal("true"); return Boolean.TRUE;
            case 'f': literal("false"); return Boolean.FALSE;
            case 'n': literal("null"); return null;
            default: return number();
        }
    }

    private Map<String, Object> object() {
        Map<String, Object> map = new LinkedHashMap<>();
        i++; // {
        ws();
        if (peek() == '}') { i++; return map; }
        while (true) {
            ws();
            String key = string();
            ws();
            if (next() != ':') throw error("Expected ':'");
            map.put(key, value());
            ws();
            char c = next();
            if (c == '}') return map;
            if (c != ',') throw error("Expected ',' or '}'");
        }
    }

    private List<Object> array() {
        List<Object> list = new ArrayList<>();
        i++; // [
        ws();
        if (peek() == ']') { i++; return list; }
        while (true) {
            list.add(value());
            ws();
            char c = next();
            if (c == ']') return list;
            if (c != ',') throw error("Expected ',' or ']'");
        }
    }

    private String string() {
        if (next() != '"') throw error("Expected string");
        StringBuilder sb = new StringBuilder();
        while (true) {
            char c = next();
            if (c == '"') return sb.toString();
            if (c != '\\') { sb.append(c); continue; }
            char e = next();
            switch (e) {
                case '"', '\\', '/' -> sb.append(e);
                case 'b' -> sb.append('\b');
                case 'f' -> sb.append('\f');
                case 'n' -> sb.append('\n');
                case 'r' -> sb.append('\r');
                case 't' -> sb.append('\t');
                case 'u' -> {
                    sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                    i += 4;
                }
                default -> throw error("Bad escape \\" + e);
            }
        }
    }

    private Double number() {
        int start = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        if (start == i) throw error("Unexpected character '" + s.charAt(i) + "'");
        return Double.parseDouble(s.substring(start, i));
    }

    private void literal(String word) {
        if (!s.startsWith(word, i)) throw error("Expected " + word);
        i += word.length();
    }

    private void ws() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    private char peek() {
        if (i >= s.length()) throw error("Unexpected end of input");
        return s.charAt(i);
    }

    private char next() {
        char c = peek();
        i++;
        return c;
    }

    private IllegalArgumentException error(String msg) {
        return new IllegalArgumentException("JSON error at position " + i + ": " + msg);
    }
}
