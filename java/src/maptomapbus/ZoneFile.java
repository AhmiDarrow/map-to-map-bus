package maptomapbus;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads a map's objects.lua (and regions.lua) without Lua.
 *
 * A big map's objects.lua is one table literal of zones: Springfield's is 17 MB
 * holding about 148,000 of them. Run through Lua on the game thread, that read
 * was most of a live mount's pause. This parses the same literal in Java, on a
 * worker thread while the bus drives, into plain records the game thread then
 * registers directly (ZoneImport).
 *
 * The format is what map tools write: {@code objects = { { name = "", type = "",
 * x = 1, y = 2, z = 0, width = 3, height = 4, properties = { ... } }, ... }},
 * with optional geometry, points and lineWidth. The parser reads any Lua table
 * constructor (strings, numbers, booleans, nested tables, comments); anything
 * else (code, function calls) is a ParseError and the caller falls back to Lua.
 */
public final class ZoneFile {
    private ZoneFile() {}

    /** One zone as written in the file. */
    public static final class Rec {
        public String name, type, geometry;
        public int x, y, z, w, h;
        public Map<String, Object> properties;   // null when the file has none
        public int[] points;                     // geometry zones only
        public Object lineWidth;
    }

    public static final class ParseError extends Exception {
        ParseError(String msg) { super(msg); }
    }

    // ---------- preparsing while the bus drives

    private static final Map<String, Thread> running = new ConcurrentHashMap<>();
    private static final Map<String, Object> results = new ConcurrentHashMap<>();   // List<Rec> or Throwable
    /** Bumped by reset(): a worker from before it drops its result instead of keeping it alive. */
    private static volatile int generation;

    /** Start reading a map's zone files on a worker thread. */
    static void preload(String dir, String folder) {
        if (running.containsKey(dir) || results.containsKey(dir)) return;
        final int gen = generation;
        Thread t = new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                List<Rec> recs = readMap(folder);
                if (gen != generation) return;
                results.put(dir, recs);
                if (gen != generation) results.remove(dir, recs);
                Log.info("read " + recs.size() + " zones for " + dir + " off the game thread in " + (System.currentTimeMillis() - t0) + " ms");
            } catch (Throwable e) {
                if (gen != generation) return;
                results.put(dir, e);
                if (gen != generation) results.remove(dir, e);
                Log.info("could not read the zones of " + dir + " in Java (" + e.getMessage() + "); Lua will read them");
            } finally {
                running.remove(dir, Thread.currentThread());
            }
        }, "MapToMapBus-zones");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        running.put(dir, t);
        t.start();
    }

    /** The map's zones: from the preload (waiting for it if still going), else read now. Null on a parse error. */
    @SuppressWarnings("unchecked")
    static List<Rec> take(String dir, String folder) {
        Thread t = running.get(dir);
        if (t != null) {
            try { t.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        Object r = results.remove(dir);
        if (r instanceof List) return (List<Rec>) r;
        if (r instanceof Throwable) return null;
        try {
            return readMap(folder);
        } catch (Throwable e) {
            Log.info("could not read the zones of " + dir + " in Java (" + e.getMessage() + "); Lua will read them");
            return null;
        }
    }

    /** Forget every preloaded map (a ride ended, failed, or the world closed). */
    static void reset() {
        generation++;
        running.clear();   // an older worker drops its result; a new preload must not wait on it
        results.clear();
    }

    /** objects.lua then regions.lua of a map folder (either may be missing). */
    public static List<Rec> readMap(String folder) throws IOException, ParseError {
        List<Rec> out = new ArrayList<>();
        for (String[] f : new String[][] {{"objects.lua", "objects"}, {"regions.lua", "regions"}}) {
            File file = new File(folder, f[0]);
            if (file.isFile()) out.addAll(read(file, f[1]));
        }
        return out;
    }

    /** The zones a file assigns to the global `global`. */
    public static List<Rec> read(File file, String global) throws IOException, ParseError {
        String src = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        Parser p = new Parser(src);
        List<Rec> out = new ArrayList<>();
        while (true) {
            p.skip();
            if (p.end()) break;
            String name = p.ident();
            p.skip();
            p.expect('=');
            Object value = p.value();
            if (name.equals(global) && value instanceof Table) {
                for (Object o : ((Table) value).array) {
                    if (o instanceof Table) out.add(rec((Table) o));
                }
            }
        }
        return out;
    }

    private static Rec rec(Table t) {
        Rec r = new Rec();
        r.name = str(t.map.get("name"));
        r.type = str(t.map.get("type"));
        r.x = num(t.map.get("x"));
        r.y = num(t.map.get("y"));
        r.z = num(t.map.get("z"));
        r.w = num(t.map.get("width"));
        r.h = num(t.map.get("height"));
        Object g = t.map.get("geometry");
        r.geometry = g instanceof String ? (String) g : null;
        Object pts = t.map.get("points");
        if (pts instanceof Table) {
            List<Object> a = ((Table) pts).array;
            r.points = new int[a.size()];
            for (int i = 0; i < a.size(); i++) r.points[i] = num(a.get(i));
        }
        r.lineWidth = t.map.get("lineWidth");
        Object props = t.map.get("properties");
        if (props instanceof Table) r.properties = ((Table) props).flat();
        return r;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static int num(Object o) { return o instanceof Double ? (int) (double) (Double) o : 0; }

    /** A Lua table: its array part and its keyed part. */
    static final class Table {
        final List<Object> array = new ArrayList<>();
        final Map<String, Object> map = new LinkedHashMap<>();

        /** Keyed and array parts in one map (array keys as 1, 2, ... as Lua numbers). */
        Map<String, Object> flat() {
            Map<String, Object> m = new LinkedHashMap<>(map);
            for (int i = 0; i < array.size(); i++) m.put(Integer.toString(i + 1), array.get(i));
            return m;
        }
    }

    static final class Parser {
        private final String s;
        private int i;

        Parser(String s) { this.s = s; }

        boolean end() { return i >= s.length(); }

        void skip() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == ';' || c == '﻿') { i++; continue; }
                if (c == '-' && i + 1 < s.length() && s.charAt(i + 1) == '-') {
                    i += 2;
                    int level = longBracket();
                    if (level >= 0) {
                        String close = "]" + "=".repeat(level) + "]";
                        int e = s.indexOf(close, i);
                        i = e < 0 ? s.length() : e + close.length();
                    } else {
                        while (i < s.length() && s.charAt(i) != '\n') i++;
                    }
                    continue;
                }
                break;
            }
        }

        /** At "[", "[=[" ...: consume it and return its level; else -1 and consume nothing. */
        private int longBracket() {
            if (i >= s.length() || s.charAt(i) != '[') return -1;
            int j = i + 1, level = 0;
            while (j < s.length() && s.charAt(j) == '=') { j++; level++; }
            if (j < s.length() && s.charAt(j) == '[') { i = j + 1; return level; }
            return -1;
        }

        void expect(char c) throws ParseError {
            if (i >= s.length() || s.charAt(i) != c) throw err("expected '" + c + "'");
            i++;
        }

        String ident() throws ParseError {
            int st = i;
            while (i < s.length() && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
            if (st == i) throw err("expected a name");
            return s.substring(st, i);
        }

        Object value() throws ParseError {
            skip();
            if (i >= s.length()) throw err("unexpected end");
            char c = s.charAt(i);
            if (c == '{') return table();
            if (c == '"' || c == '\'') return string(c);
            if (c == '[') {
                int level = longBracket();
                if (level >= 0) {
                    String close = "]" + "=".repeat(level) + "]";
                    int e = s.indexOf(close, i);
                    if (e < 0) throw err("unclosed long string");
                    String v = s.substring(i, e);
                    i = e + close.length();
                    return v;
                }
            }
            if (c == '-' || c == '.' || (c >= '0' && c <= '9')) return number();
            String word = ident();
            switch (word) {
                case "true": return Boolean.TRUE;
                case "false": return Boolean.FALSE;
                case "nil": return null;
                default: throw err("unexpected '" + word + "'");
            }
        }

        private Table table() throws ParseError {
            expect('{');
            Table t = new Table();
            while (true) {
                skip();
                if (i >= s.length()) throw err("unclosed table");
                char c = s.charAt(i);
                if (c == '}') { i++; return t; }
                if (c == ',') { i++; continue; }
                if (c == '[' && i + 1 < s.length() && s.charAt(i + 1) != '[' && s.charAt(i + 1) != '=') {
                    i++;
                    Object k = value();
                    skip();
                    expect(']');
                    skip();
                    expect('=');
                    Object v = value();
                    if (k instanceof Double && (Double) k == Math.rint((Double) k) && (Double) k == t.array.size() + 1) t.array.add(v);
                    else t.map.put(key(k), v);
                    continue;
                }
                if (Character.isLetter(c) || c == '_') {
                    int save = i;
                    String name = ident();
                    skip();
                    if (i < s.length() && s.charAt(i) == '=' && (i + 1 >= s.length() || s.charAt(i + 1) != '=')) {
                        i++;
                        t.map.put(name, value());
                        continue;
                    }
                    i = save;
                }
                t.array.add(value());
            }
        }

        private static String key(Object k) {
            if (k instanceof Double && (Double) k == Math.rint((Double) k)) return Long.toString((long) (double) (Double) k);
            return String.valueOf(k);
        }

        private String string(char q) throws ParseError {
            i++;
            StringBuilder b = null;
            int st = i;
            while (true) {
                if (i >= s.length()) throw err("unclosed string");
                char c = s.charAt(i);
                if (c == q) {
                    String v = b == null ? s.substring(st, i) : b.append(s, st, i).toString();
                    i++;
                    return v;
                }
                if (c == '\n') throw err("newline in string");
                if (c == '\\') {
                    if (b == null) b = new StringBuilder();
                    b.append(s, st, i);
                    i++;
                    if (i >= s.length()) throw err("unclosed string");
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': b.append('\n'); break;
                        case 't': b.append('\t'); break;
                        case 'r': b.append('\r'); break;
                        case '\\': b.append('\\'); break;
                        case '"': b.append('"'); break;
                        case '\'': b.append('\''); break;
                        case '\n': b.append('\n'); break;
                        default:
                            if (e >= '0' && e <= '9') {
                                int v = e - '0', n = 1;
                                while (n < 3 && i < s.length() && Character.isDigit(s.charAt(i))) { v = v * 10 + (s.charAt(i++) - '0'); n++; }
                                b.append((char) v);
                            } else {
                                b.append(e);
                            }
                    }
                    st = i;
                    continue;
                }
                i++;
            }
        }

        private Double number() throws ParseError {
            int st = i;
            if (s.charAt(i) == '-') i++;
            if (i + 1 < s.length() && s.charAt(i) == '0' && (s.charAt(i + 1) == 'x' || s.charAt(i + 1) == 'X')) {
                i += 2;
                int hs = i;
                while (i < s.length() && Character.digit(s.charAt(i), 16) >= 0) i++;
                long v = Long.parseLong(s.substring(hs, i), 16);
                return (double) (s.charAt(st) == '-' ? -v : v);
            }
            while (i < s.length()) {
                char c = s.charAt(i);
                if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E'
                        || ((c == '-' || c == '+') && (s.charAt(i - 1) == 'e' || s.charAt(i - 1) == 'E'))) i++;
                else break;
            }
            try {
                return Double.parseDouble(s.substring(st, i));
            } catch (NumberFormatException e) {
                throw err("bad number");
            }
        }

        private ParseError err(String what) {
            int line = 1;
            for (int k = 0; k < Math.min(i, s.length()); k++) if (s.charAt(k) == '\n') line++;
            return new ParseError(what + " at line " + line);
        }
    }
}
