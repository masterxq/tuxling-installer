package tuxling.installer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small JSON reader: objects become LinkedHashMap, arrays List, numbers Long or Double. */
public final class Json {
    private final String s;
    private int i;

    private Json(String s) { this.s = s; }

    public static Object lies(String text) {
        Json j = new Json(text);
        j.leer();
        Object v = j.wert();
        j.leer();
        if (j.i != j.s.length()) throw j.fehler("characters after the end");
        return v;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> objekt(Object o, String wo) {
        if (!(o instanceof Map)) throw new IllegalArgumentException(wo + ": object expected");
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    public static List<Object> liste(Object o, String wo) {
        if (o == null) return List.of();
        if (!(o instanceof List)) throw new IllegalArgumentException(wo + ": list expected");
        return (List<Object>) o;
    }

    public static String text(Map<String, Object> m, String k, String vorgabe) {
        Object o = m.get(k);
        if (o == null) {
            if (vorgabe == null) throw new IllegalArgumentException("key " + k + " missing");
            return vorgabe;
        }
        if (!(o instanceof String)) throw new IllegalArgumentException(k + ": text expected");
        return (String) o;
    }

    public static long zahl(Map<String, Object> m, String k, long vorgabe) {
        Object o = m.get(k);
        if (o == null) return vorgabe;
        if (!(o instanceof Long)) throw new IllegalArgumentException(k + ": integer expected");
        return (Long) o;
    }

    public static boolean wahr(Map<String, Object> m, String k, boolean vorgabe) {
        Object o = m.get(k);
        if (o == null) return vorgabe;
        if (!(o instanceof Boolean)) throw new IllegalArgumentException(k + ": true/false expected");
        return (Boolean) o;
    }

    /** Writes a value as JSON with two spaces of indentation (same layout as Python's json.dumps(indent=2)). */
    public static String schreibe(Object o) {
        StringBuilder b = new StringBuilder();
        schreibe(b, o, "");
        return b.append('\n').toString();
    }

    private static void schreibe(StringBuilder b, Object o, String ein) {
        if (o instanceof Map<?, ?> m) {
            if (m.isEmpty()) { b.append("{}"); return; }
            b.append("{\n");
            int i = 0;
            for (var e : m.entrySet()) {
                b.append(ein).append("  ");
                zeichenkette(b, String.valueOf(e.getKey()));
                b.append(": ");
                schreibe(b, e.getValue(), ein + "  ");
                b.append(++i < m.size() ? ",\n" : "\n");
            }
            b.append(ein).append('}');
        } else if (o instanceof List<?> l) {
            if (l.isEmpty()) { b.append("[]"); return; }
            b.append("[\n");
            for (int i = 0; i < l.size(); i++) {
                b.append(ein).append("  ");
                schreibe(b, l.get(i), ein + "  ");
                b.append(i + 1 < l.size() ? ",\n" : "\n");
            }
            b.append(ein).append(']');
        } else if (o instanceof String s) {
            zeichenkette(b, s);
        } else {
            b.append(o);
        }
    }

    private static void zeichenkette(StringBuilder b, String s) {
        b.append('"');
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }

    private IllegalArgumentException fehler(String was) {
        return new IllegalArgumentException("JSON: " + was + " at position " + i);
    }

    private void leer() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
    }

    private Object wert() {
        if (i >= s.length()) throw fehler("unexpected end");
        char c = s.charAt(i);
        switch (c) {
            case '{': return obj();
            case '[': return arr();
            case '"': return str();
            case 't': return wort("true", Boolean.TRUE);
            case 'f': return wort("false", Boolean.FALSE);
            case 'n': return wort("null", null);
            default: return num();
        }
    }

    private Object wort(String w, Object v) {
        if (!s.startsWith(w, i)) throw fehler("unknown word");
        i += w.length();
        return v;
    }

    private Map<String, Object> obj() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++;
        leer();
        if (i < s.length() && s.charAt(i) == '}') { i++; return m; }
        while (true) {
            leer();
            if (i >= s.length() || s.charAt(i) != '"') throw fehler("key expected");
            String k = str();
            leer();
            if (i >= s.length() || s.charAt(i) != ':') throw fehler("':' expected");
            i++;
            leer();
            if (m.put(k, wert()) != null) throw fehler("duplicate key " + k);
            leer();
            if (i >= s.length()) throw fehler("unexpected end");
            char c = s.charAt(i++);
            if (c == '}') return m;
            if (c != ',') throw fehler("',' or '}' expected");
        }
    }

    private List<Object> arr() {
        List<Object> l = new ArrayList<>();
        i++;
        leer();
        if (i < s.length() && s.charAt(i) == ']') { i++; return l; }
        while (true) {
            leer();
            l.add(wert());
            leer();
            if (i >= s.length()) throw fehler("unexpected end");
            char c = s.charAt(i++);
            if (c == ']') return l;
            if (c != ',') throw fehler("',' or ']' expected");
        }
    }

    private String str() {
        StringBuilder b = new StringBuilder();
        i++;
        while (true) {
            if (i >= s.length()) throw fehler("unterminated string");
            char c = s.charAt(i++);
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            char e = s.charAt(i++);
            switch (e) {
                case '"': case '\\': case '/': b.append(e); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                default: throw fehler("unknown escape sequence");
            }
        }
    }

    private Object num() {
        int a = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++;
        String t = s.substring(a, i);
        if (t.isEmpty()) throw fehler("value expected");
        if (t.matches("-?\\d+")) return Long.parseLong(t);
        return Double.parseDouble(t);
    }
}
