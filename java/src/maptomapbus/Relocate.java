package maptomapbus;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps maps from different worlds off each other's cells.
 *
 * A "world" is a map folder plus every folder linked to it by map.info lots=
 * (the game's own grouping: town folders that borrow a map's ground, add-ons
 * that patch it). Overlaps inside a world are the map author's design and are
 * left alone. Two worlds that share cells would hide one another (the first
 * listed wins each cell), so a later world that lands on an earlier one is
 * moved, by whole 256-tile cells, to the nearest free ground. Worlds are taken
 * in the save's map order: the maps listed first keep their place.
 *
 * Nothing is copied or renamed on disk. The game reads each part of a map in
 * one place, and each is moved as it loads:
 * - cell files (MapFiles.load): the lot headers, lot packs and chunk data are
 *   filed under shifted cell numbers; their contents are cell-relative
 * - world map data (WorldMapData.onLoaded): cells are numbered in 256 tiles
 * - world map images (ImagePyramid.readInfoFile) and streets
 *   (WorldMapStreets.read): tile coordinates
 * - map.info zoomX/zoomY (the spawn screen)
 * The Lua side (MapToMapBus_Relocate.lua) moves objects.lua zones, spawn
 * points and regions as the game's Lua reads them, and the bus stops.
 *
 * The plan is a pure function of the map list and the map files, so a server
 * and its clients (same mods, same Map= list) work out the same one. In single
 * player it is also kept in the save (maptomapbus_places.txt), so maps added
 * later never move the ones already there; a save made before this existed
 * keeps its maps where they were.
 *
 * Other mods: MapToMapBusJava.shiftX(dir) / shiftY(dir) give a map folder's
 * shift in tiles (0 when it is where its author put it).
 */
public final class Relocate {
    private Relocate() {}

    /** Free cells kept between a moved world and any other. */
    static final int MARGIN = 1;
    /** How far (in cells, either way) a world may be moved. */
    static final int SEARCH = 2000;
    static final String RECORD = "maptomapbus_places.txt";

    /** Map folder -> {dx, dy} in cells, for every folder in the plan (0,0 included). */
    private static volatile Map<String, int[]> shifts = Collections.emptyMap();
    private static String planKey;
    /** Single player: the plan of the world being played. Mid-session re-plans (a mounted map joins
     *  the map list and reorders it) keep every folder where it already is. */
    private static volatile Map<String, int[]> sessionPlan;
    /** Loaded game objects already moved, and by how much: they are cached across games. */
    private static final Map<Object, int[]> applied = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<Object, String> appliedDir = Collections.synchronizedMap(new IdentityHashMap<>());

    // ------------------------------------------------------------------ plan

    /** A folder's shift in cells; {0,0} if it has none or there is no plan. */
    static int[] shiftOf(String dir) {
        ensurePlan(false);
        int[] s = shifts.get(dir);
        return s == null ? new int[] {0, 0} : s;
    }

    static Map<String, int[]> currentShifts() {
        ensurePlan(false);
        return shifts;
    }

    /** The game left its world: the next one plans afresh. */
    public static synchronized void atWorldExit() {
        sessionPlan = null;
        // The menu and the next save plan afresh, not from this save's map list and shifts.
        planKey = null;
        orderFor = null;
        shifts = Collections.emptyMap();
        boxWorlds = null;
    }

    /** IsoMetaGrid.CreateStep1: the world is loading; in single player, read and keep the save's record. */
    public static void atWorldLoad() {
        PatchFix.run();
        try {
            ensurePlan(true);
        } catch (Throwable t) {
            Log.error("relocation plan", t);
        }
    }

    static synchronized void ensurePlan(boolean worldLoad) {
        List<String> order;
        try {
            order = cachedOrder(worldLoad);
        } catch (Throwable t) {
            Log.error("relocation: the map list", t);
            return;
        }
        if (order.isEmpty()) return;
        boolean persist = worldLoad && !Game.isMultiplayer() && hasSave();
        String key = orderKey;
        if (!persist && key.equals(planKey)) return;

        Map<String, int[]> fixed = persist ? readRecord(order)
                : sessionPlan != null ? sessionPlan : Collections.<String, int[]>emptyMap();
        Map<String, int[]> plan;
        try {
            plan = plan(order, fixed);
        } catch (Throwable t) {
            Log.error("relocation plan", t);
            return;
        }
        boolean changed = !samePlan(plan, shifts);
        shifts = Collections.unmodifiableMap(plan);
        planKey = key;
        if (persist) writeRecord(plan);
        // (a brand-new game may have no save folder yet at load: it keeps its places all the same)
        if (persist || (worldLoad && !Game.isMultiplayer()) || sessionPlan != null) sessionPlan = shifts;
        if (changed) {
            describe(plan);
            reapply();
        }
    }

    private static boolean samePlan(Map<String, int[]> a, Map<String, int[]> b) {
        if (a.size() != b.size()) return false;
        for (Map.Entry<String, int[]> e : a.entrySet()) {
            int[] o = b.get(e.getKey());
            if (o == null || o[0] != e.getValue()[0] || o[1] != e.getValue()[1]) return false;
        }
        return true;
    }

    /** One line per moved world: its first folder, how many go with it, and how far. */
    private static void describe(Map<String, int[]> plan) {
        Map<String, List<String>> byShift = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> e : plan.entrySet()) {
            int[] s = e.getValue();
            if (s[0] == 0 && s[1] == 0) continue;
            byShift.computeIfAbsent(s[0] + "," + s[1], k -> new ArrayList<>()).add(e.getKey());
        }
        for (Map.Entry<String, List<String>> e : byShift.entrySet()) {
            int[] s = plan.get(e.getValue().get(0));
            int more = e.getValue().size() - 1;
            Log.info(String.format("\"%s\"%s would overlap a map listed before it: moved %d,%d cells (%d,%d tiles)",
                    e.getValue().get(0), more > 0 ? " and " + more + " linked folder" + (more > 1 ? "s" : "") : "",
                    s[0], s[1], s[0] * 256, s[1] * 256));
        }
    }

    private static String orderFor;
    private static List<String> orderCache = Collections.emptyList();
    /** orderCache joined: thousands of folder names with many maps enabled, so built once per order. */
    private static String orderKey = "";

    /** mapOrder(), worked out again only when the map list changes or a world loads (enabled mods may differ). */
    private static List<String> cachedOrder(boolean worldLoad) throws Exception {
        String gm = currentGameMap();
        if (worldLoad || gm == null || !gm.equals(orderFor)) {
            orderCache = mapOrder();
            orderFor = gm;
            orderKey = String.join(";", orderCache);
        }
        return orderCache;
    }

    static String currentGameMap() throws Exception {
        if ((Boolean) Game.getStatic("zombie.network.GameClient", "client")) {
            return (String) Game.getStatic("zombie.network.GameClient", "gameMap");
        }
        if ((Boolean) Game.getStatic("zombie.network.GameServer", "server")) {
            return (String) Game.getStatic("zombie.network.GameServer", "gameMap");
        }
        return (String) Game.getStatic("zombie.core.Core", "gameMap");
    }

    /**
     * The map folders of the game being loaded or played, in priority order:
     * the save's (or server's) Map= list, each name followed by the folders its
     * map.info lots= names, as the game resolves them (MapFiles.getLotDirectories,
     * without its side effects). In single player every other enabled map
     * follows, since the bus can mount them later.
     */
    static List<String> mapOrder() throws Exception {
        String gm = currentGameMap();
        List<String> out = new ArrayList<>();
        if (gm == null || gm.isEmpty() || gm.equals("DEFAULT")) return out;
        if (gm.contains(";")) {
            for (String s : gm.split(";")) {
                String d = s.trim();
                if (!d.isEmpty() && !out.contains(d)) out.add(d);
            }
        } else {
            addWithLots(gm.trim(), out);
        }
        if (!Game.isMultiplayer()) {
            try {
                Object groups = Game.cls("zombie.MapGroups").getConstructor().newInstance();
                Game.call(groups, "createGroups", new Class<?>[0]);
                for (Object m : (List<?>) Game.call(groups, "getAllMapsInOrder", new Class<?>[0])) {
                    String d = String.valueOf(m);
                    if (!out.contains(d)) out.add(d);
                }
            } catch (Throwable t) {
                Log.error("relocation: enabled maps", t);
            }
        }
        return out;
    }

    private static void addWithLots(String dir, List<String> out) throws Exception {
        if (out.contains(dir)) return;
        Object info = mapInfo(dir);
        if (info == null) return;
        out.add(dir);
        for (String lot : lotsOf(info)) addWithLots(lot, out);
    }

    static Object mapInfo(String dir) throws Exception {
        return Game.callStatic("zombie.gameStates.ChooseGameInfo", "getMapDetails", new Class<?>[] {String.class}, dir);
    }

    @SuppressWarnings("unchecked")
    static List<String> lotsOf(Object info) throws Exception {
        Object l = Game.call(info, "getLotDirectories", new Class<?>[0]);
        return l == null ? Collections.emptyList() : new ArrayList<>((List<String>) l);
    }

    /** The cells of a map folder, from its lot header names. */
    static List<int[]> cellsOf(String dir) {
        List<int[]> out = new ArrayList<>();
        try {
            File folder = new File(Game.directoryString("media/maps/" + dir + "/"));
            String[] names = folder.isDirectory() ? folder.list() : null;
            if (names == null) return out;
            for (String n : names) {
                if (!n.endsWith(".lotheader")) continue;
                int[] c = parseCell(n.substring(0, n.length() - ".lotheader".length()));
                if (c != null) out.add(c);
            }
        } catch (Throwable t) {
            Log.error("relocation: cells of " + dir, t);
        }
        return out;
    }

    static int[] parseCell(String xy) {
        String[] p = xy.split("_");
        if (p.length != 2) return null;
        try {
            return new int[] {Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Production plan: the game's own folder links and cell files. */
    static Map<String, int[]> plan(List<String> order, Map<String, int[]> fixed) throws Exception {
        Map<String, List<String>> lots = new HashMap<>();
        Map<String, List<int[]>> cells = new HashMap<>();
        for (String dir : order) {
            Object info = mapInfo(dir);
            lots.put(dir, info == null ? Collections.<String>emptyList() : lotsOf(info));
            cells.put(dir, cellsOf(dir));
        }
        return place(order, lots, cells, fixed);
    }

    /**
     * Pure placement, testable on its own. Folders linked by lots= (either way)
     * form one world. Worlds with a fixed (recorded) shift are placed first, the
     * rest in order of their first folder; each takes the nearest offset (by
     * |dx|+|dy|, then max, then dy, then dx) where none of its cells, nor the
     * MARGIN around them, is taken, and no cell is negative.
     */
    static Map<String, int[]> place(List<String> order, Map<String, List<String>> lots,
                                    Map<String, List<int[]>> cells, Map<String, int[]> fixed) {
        // Union-find over the listed folders.
        Map<String, String> parent = new HashMap<>();
        for (String d : order) parent.put(d, d);
        for (String d : order) {
            for (String l : lots.getOrDefault(d, Collections.emptyList())) {
                if (parent.containsKey(l)) union(parent, d, l);
            }
        }
        Map<String, List<String>> worlds = new LinkedHashMap<>();
        for (String d : order) worlds.computeIfAbsent(find(parent, d), k -> new ArrayList<>()).add(d);

        List<List<String>> sequence = new ArrayList<>();
        for (List<String> w : worlds.values()) if (fixedOf(w, fixed) != null) sequence.add(w);
        for (List<String> w : worlds.values()) if (fixedOf(w, fixed) == null) sequence.add(w);

        Occupancy occ = new Occupancy();
        Map<String, int[]> out = new LinkedHashMap<>();
        for (List<String> w : sequence) {
            Set<Long> own = new LinkedHashSet<>();
            for (String d : w) for (int[] c : cells.getOrDefault(d, Collections.emptyList())) own.add(key(c[0], c[1]));
            int[] s = fixedOf(w, fixed);
            if (s == null) s = own.isEmpty() ? new int[] {0, 0} : occ.findFree(own);
            if (s == null) {
                Log.info("no free ground within " + SEARCH + " cells for \"" + w.get(0) + "\"; it stays where it is and may be hidden");
                s = new int[] {0, 0};
            }
            occ.take(own, s[0], s[1]);
            for (String d : w) out.put(d, new int[] {s[0], s[1]});
        }
        // Keep the listed order in the result.
        Map<String, int[]> ordered = new LinkedHashMap<>();
        for (String d : order) ordered.put(d, out.get(d));
        return ordered;
    }

    private static int[] fixedOf(List<String> world, Map<String, int[]> fixed) {
        for (String d : world) {
            int[] s = fixed.get(d);
            if (s != null) return s;
        }
        return null;
    }

    private static String find(Map<String, String> parent, String d) {
        String p = parent.get(d);
        while (!p.equals(d)) {
            String g = parent.get(p);
            parent.put(d, g);
            d = p;
            p = g;
        }
        return d;
    }

    private static void union(Map<String, String> parent, String a, String b) {
        String ra = find(parent, a), rb = find(parent, b);
        if (ra.equals(rb)) return;
        // The root stays the folder listed first, so world order follows the list.
        parent.put(rb, ra);
    }

    static long key(int x, int y) {
        return ((long) x << 32) ^ (y & 0xffffffffL);
    }

    /** Taken cells, dilated by MARGIN, as a flat grid over their bounds. */
    static final class Occupancy {
        private final List<long[]> pending = new ArrayList<>();   // {x, y} cells taken, before dilation
        private boolean[] grid;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        private int w, h;

        void take(Set<Long> cells, int dx, int dy) {
            for (long k : cells) {
                int x = (int) (k >> 32) + dx, y = (int) k + dy;
                pending.add(new long[] {x, y});
                minX = Math.min(minX, x - MARGIN); minY = Math.min(minY, y - MARGIN);
                maxX = Math.max(maxX, x + MARGIN); maxY = Math.max(maxY, y + MARGIN);
            }
            grid = null;
        }

        private void build() {
            w = maxX - minX + 1;
            h = maxY - minY + 1;
            grid = new boolean[w * h];
            for (long[] c : pending) {
                int x = (int) c[0], y = (int) c[1];
                for (int ax = -MARGIN; ax <= MARGIN; ax++) {
                    for (int ay = -MARGIN; ay <= MARGIN; ay++) grid[(x + ax - minX) * h + (y + ay - minY)] = true;
                }
            }
        }

        boolean isTaken(int x, int y) {
            if (x < minX || x > maxX || y < minY || y > maxY) return false;
            return grid[(x - minX) * h + (y - minY)];
        }

        /** cs is ordered so that a clash tends to show early (see findFree). */
        boolean fits(int[] xs, int[] ys, int bx0, int by0, int bx1, int by1, int dx, int dy) {
            if (bx0 + dx < 0 || by0 + dy < 0) return false;
            if (bx1 + dx < minX || bx0 + dx > maxX || by1 + dy < minY || by0 + dy > maxY) return true;
            for (int i = 0; i < xs.length; i++) if (isTaken(xs[i] + dx, ys[i] + dy)) return false;
            return true;
        }

        int[] findFree(Set<Long> own) {
            if (pending.isEmpty()) return new int[] {0, 0};
            if (grid == null) build();
            // Spread the cells out (every 97th first, and so on), so a clash is found after a few looks.
            long[] all = new long[own.size()];
            int n = 0;
            for (long k : own) all[n++] = k;
            int[] xs = new int[n], ys = new int[n];
            int i = 0;
            final int STRIDE = 97;
            for (int start = 0; start < STRIDE; start++) {
                for (int j = start; j < n; j += STRIDE) {
                    xs[i] = (int) (all[j] >> 32);
                    ys[i] = (int) all[j];
                    i++;
                }
            }
            int bx0 = Integer.MAX_VALUE, by0 = Integer.MAX_VALUE, bx1 = Integer.MIN_VALUE, by1 = Integer.MIN_VALUE;
            for (int j = 0; j < n; j++) {
                bx0 = Math.min(bx0, xs[j]); by0 = Math.min(by0, ys[j]); bx1 = Math.max(bx1, xs[j]); by1 = Math.max(by1, ys[j]);
            }
            int[][] ring = new int[4 * SEARCH + 4][];
            for (int d = 0; d <= SEARCH; d++) {
                // |dx|+|dy| == d; then smaller max(|dx|,|dy|); then dy, then dx.
                int r = 0;
                for (int dx = -d; dx <= d; dx++) {
                    int rest = d - Math.abs(dx);
                    ring[r++] = new int[] {dx, rest};
                    if (rest != 0) ring[r++] = new int[] {dx, -rest};
                }
                java.util.Arrays.sort(ring, 0, r, (a, b) -> {
                    int ma = Math.max(Math.abs(a[0]), Math.abs(a[1])), mb = Math.max(Math.abs(b[0]), Math.abs(b[1]));
                    if (ma != mb) return Integer.compare(ma, mb);
                    if (a[1] != b[1]) return Integer.compare(a[1], b[1]);
                    return Integer.compare(a[0], b[0]);
                });
                for (int k = 0; k < r; k++) {
                    if (fits(xs, ys, bx0, by0, bx1, by1, ring[k][0], ring[k][1])) return ring[k];
                }
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ the save's record (single player)

    private static boolean hasSave() {
        try {
            File f = saveFile(RECORD);
            return f != null && f.getParentFile() != null && f.getParentFile().isDirectory();
        } catch (Throwable t) {
            return false;
        }
    }

    private static File saveFile(String name) throws Exception {
        Object fs = Game.getStatic("zombie.ZomboidFileSystem", "instance");
        return (File) Game.call(fs, "getFileInCurrentSave", new Class<?>[] {String.class}, name);
    }

    /** dir -> shift kept in the save; a save made before relocation existed keeps its listed maps in place. */
    private static Map<String, int[]> readRecord(List<String> order) {
        Map<String, int[]> out = new LinkedHashMap<>();
        try {
            File f = saveFile(RECORD);
            if (f.isFile()) {
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    String[] p = line.split("\t");
                    if (p.length != 3) continue;
                    try {
                        out.put(p[0], new int[] {Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim())});
                    } catch (NumberFormatException ignored) {
                        // not a record line
                    }
                }
                return out;
            }
            if (saveFile("map_meta.bin").isFile()) {
                String gm = (String) Game.getStatic("zombie.core.Core", "gameMap");
                List<String> inSave = new ArrayList<>();
                if (gm != null && gm.contains(";")) {
                    for (String s : gm.split(";")) if (!s.trim().isEmpty()) inSave.add(s.trim());
                } else if (gm != null) {
                    addWithLots(gm.trim(), inSave);
                }
                for (String d : inSave) out.put(d, new int[] {0, 0});
                Log.info("this save was made before maps were moved apart: its maps keep their place");
            }
        } catch (Throwable t) {
            Log.error("reading " + RECORD, t);
        }
        return out;
    }

    private static void writeRecord(Map<String, int[]> plan) {
        try {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, int[]> e : plan.entrySet()) {
                sb.append(e.getKey()).append('\t').append(e.getValue()[0]).append('\t').append(e.getValue()[1]).append('\n');
            }
            Files.write(saveFile(RECORD).toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            Log.error("writing " + RECORD, t);
        }
    }

    // ------------------------------------------------------------------ moving what the game loads

    private interface Mover {
        void move(Object o, int dxCells, int dyCells) throws Exception;
    }

    private static final Map<Object, Mover> movers = Collections.synchronizedMap(new IdentityHashMap<>());

    /** Bring a loaded object to its folder's current shift (it may hold an older game's). */
    private static void moveTo(Object o, String dir, Mover m) {
        if (o == null || dir == null) return;
        int[] want = shiftOf(dir);
        int[] had = applied.get(o);
        int ddx = want[0] - (had == null ? 0 : had[0]);
        int ddy = want[1] - (had == null ? 0 : had[1]);
        // Recorded before moving: a move can re-enter here (WorldMapData.onLoaded is patched).
        int[] prev = applied.put(o, want);
        try {
            if (ddx != 0 || ddy != 0) m.move(o, ddx, ddy);
            appliedDir.put(o, dir);
            movers.put(o, m);
        } catch (Throwable t) {
            if (prev == null) applied.remove(o); else applied.put(o, prev);
            Log.error("moving " + o.getClass().getSimpleName() + " of " + dir, t);
        }
    }

    /** The plan changed: move cached world map data, images, streets and map infos to it. */
    private static void reapply() {
        List<Object> objs;
        synchronized (applied) {
            objs = new ArrayList<>(applied.keySet());
        }
        for (Object o : objs) moveTo(o, appliedDir.get(o), movers.get(o));
        // Also what the game cached before (or without) our hooks seeing it load.
        try {
            for (Map.Entry<?, ?> e : ((Map<?, ?>) Game.getStatic("zombie.worldMap.WorldMapData", "s_fileNameToData")).entrySet()) {
                Object data = e.getValue();
                if (data == null || ((List<?>) Game.get(data, "cells")).isEmpty()) continue;   // still loading: onLoaded moves it
                moveTo(data, dirOfPath(String.valueOf(e.getKey())), Relocate::moveWorldMapData);
            }
        } catch (Throwable t) {
            Log.error("relocation: cached world map data", t);
        }
        try {
            Field imgs = Game.cls("zombie.worldMap.WorldMapImages").getDeclaredField("s_filenameToImages");
            imgs.setAccessible(true);
            for (Map.Entry<?, ?> e : ((Map<?, ?>) imgs.get(null)).entrySet()) {
                Field pf = e.getValue().getClass().getDeclaredField("pyramid");
                pf.setAccessible(true);
                moveTo(pf.get(e.getValue()), dirOfPath(String.valueOf(e.getKey())), Relocate::movePyramid);
            }
        } catch (Throwable t) {
            Log.error("relocation: cached world map images", t);
        }
        try {
            for (Object st : ((Map<?, ?>) Game.getStatic("zombie.worldMap.streets.WorldMapStreets", "s_fileNameToData")).values()) {
                afterStreetsRead(st);
            }
        } catch (Throwable t) {
            Log.error("relocation: cached streets", t);
        }
        try {
            for (Map.Entry<String, int[]> e : shifts.entrySet()) {
                Object info = mapInfo(e.getKey());
                if (info != null) moveTo(info, e.getKey(), Relocate::moveMapInfo);
            }
        } catch (Throwable t) {
            Log.error("relocation: map.info", t);
        }
    }

    /** The map folder named in a path under media/maps, or null. */
    static String dirOfPath(String path) {
        if (path == null) return null;
        String p = path.replace('\\', '/');
        int i = p.lastIndexOf("/maps/");
        if (i < 0) return null;
        String rest = p.substring(i + "/maps/".length());
        int j = rest.indexOf('/');
        return j <= 0 ? null : rest.substring(0, j);
    }

    private static final Pattern HEADER = Pattern.compile("^(-?\\d+)_(-?\\d+)\\.lotheader$");
    private static final Pattern PACK = Pattern.compile("^world_(-?\\d+)_(-?\\d+)\\.lotpack$");
    private static final Pattern CHUNKDATA = Pattern.compile("^chunkdata_(-?\\d+)_(-?\\d+)\\.bin$");

    static String shiftedName(String name, int dx, int dy) {
        for (Pattern p : new Pattern[] {HEADER, PACK, CHUNKDATA}) {
            Matcher m = p.matcher(name);
            if (!m.matches()) continue;
            int x = Integer.parseInt(m.group(1)) + dx, y = Integer.parseInt(m.group(2)) + dy;
            return name.substring(0, m.start(1)) + x + "_" + y + name.substring(m.end(2));
        }
        return name;
    }

    /** OnExit of MapFiles.load: file this folder's cells under their shifted numbers. */
    @SuppressWarnings("unchecked")
    public static void afterMapFilesLoad(Object mf) {
        try {
            String dir = Game.mapDirectoryName(mf);
            int[] s = shiftOf(dir);
            if (s[0] == 0 && s[1] == 0) return;
            int dx = s[0], dy = s[1];
            Map<String, Object> headers = (Map<String, Object>) Game.get(mf, "infoHeaders");
            List<String> names = (List<String>) Game.get(mf, "infoHeaderNames");
            Map<String, String> files = (Map<String, String>) Game.get(mf, "infoFileNames");
            Map<String, Object> modded = (Map<String, Object>) Game.get(mf, "infoFileModded");

            Class<?> lhCls = Game.cls("zombie.iso.LotHeader");
            Constructor<?> lhCtor = lhCls.getConstructor(int.class, int.class);
            Map<String, Object> newHeaders = new HashMap<>();
            for (Map.Entry<String, Object> e : headers.entrySet()) {
                String nn = shiftedName(e.getKey(), dx, dy);
                Object old = e.getValue();
                Object h = lhCtor.newInstance(Game.intField(old, "cellX") + dx, Game.intField(old, "cellY") + dy);
                for (String f : new String[] {"fixed2x", "mapFiles", "absoluteFilePath", "width", "height", "minLevel", "maxLevel", "version"}) {
                    Field fl = lhCls.getField(f);
                    fl.set(h, fl.get(old));
                }
                lhCls.getField("fileName").set(h, nn);
                newHeaders.put(nn, h);
            }
            headers.clear();
            headers.putAll(newHeaders);
            List<String> newNames = new ArrayList<>();
            for (String n : names) newNames.add(shiftedName(n, dx, dy));
            names.clear();
            names.addAll(newNames);
            Map<String, String> newFiles = new HashMap<>();
            for (Map.Entry<String, String> e : files.entrySet()) newFiles.put(shiftedName(e.getKey(), dx, dy), e.getValue());
            files.clear();
            files.putAll(newFiles);
            Map<String, Object> newModded = new HashMap<>();
            for (Map.Entry<String, Object> e : modded.entrySet()) newModded.put(shiftedName(e.getKey(), dx, dy), e.getValue());
            modded.clear();
            modded.putAll(newModded);

            Class<?> mfCls = mf.getClass();
            int minX = mfCls.getField("minX").getInt(mf), maxX = mfCls.getField("maxX").getInt(mf);
            if (minX <= maxX) {
                mfCls.getField("minX").setInt(mf, minX + dx);
                mfCls.getField("maxX").setInt(mf, maxX + dx);
                mfCls.getField("minY").setInt(mf, mfCls.getField("minY").getInt(mf) + dy);
                mfCls.getField("maxY").setInt(mf, mfCls.getField("maxY").getInt(mf) + dy);
            }
        } catch (Throwable t) {
            Log.error("moving the cells of a map folder", t);
        }
    }

    /** OnEnter of WorldMapData.onLoaded: number its cells where the map now is. */
    public static void beforeWorldMapLoaded(Object data) {
        try {
            Object path = Game.call(data, "getPath", new Class<?>[0]);
            String dir = dirOfPath(path == null ? null : String.valueOf(Game.call(path, "getPath", new Class<?>[0])));
            moveTo(data, dir, Relocate::moveWorldMapData);
        } catch (Throwable t) {
            Log.error("moving world map data", t);
        }
    }

    private static void moveWorldMapData(Object data, int dx, int dy) throws Exception {
        Object lookup = Game.get(data, "cellLookup");
        boolean loaded = !(Boolean) lookup.getClass().getMethod("isEmpty").invoke(lookup);
        for (Object cell : (List<?>) Game.get(data, "cells")) {
            Field fx = cell.getClass().getField("x"), fy = cell.getClass().getField("y");
            fx.setInt(cell, fx.getInt(cell) + dx);
            fy.setInt(cell, fy.getInt(cell) + dy);
        }
        // Moved again after loading (another game's plan): rebuild its lookup.
        if (loaded) Game.call(data, "onLoaded", new Class<?>[0]);
    }


    /** OnExit of ImagePyramid.readInfoFile: the image's bounds, in tiles. */
    public static void afterPyramidInfo(Object pyramid) {
        try {
            Field zf = pyramid.getClass().getDeclaredField("zipFile");
            zf.setAccessible(true);
            moveTo(pyramid, dirOfPath((String) zf.get(pyramid)), Relocate::movePyramid);
        } catch (Throwable t) {
            Log.error("moving a world map image", t);
        }
    }

    private static void movePyramid(Object pyramid, int dx, int dy) throws Exception {
        for (String f : new String[] {"minX", "maxX"}) addInt(pyramid, f, dx * 256);
        for (String f : new String[] {"minY", "maxY"}) addInt(pyramid, f, dy * 256);
    }

    private static void addInt(Object o, String field, int by) throws Exception {
        Field f = o.getClass().getDeclaredField(field);
        f.setAccessible(true);
        f.setInt(o, f.getInt(o) + by);
    }

    /** OnExit of WorldMapStreets.read: street points are in tiles. */
    public static void afterStreetsRead(Object streets) {
        try {
            String rel = (String) Game.call(streets, "getRelativeFileName", new Class<?>[0]);
            String abs = (String) Game.call(streets, "getAbsoluteFileName", new Class<?>[0]);
            String dir = dirOfPath(rel);
            if (dir == null) dir = dirOfPath(abs);
            moveTo(streets, dir, Relocate::moveStreets);
        } catch (Throwable t) {
            Log.error("moving streets", t);
        }
    }

    private static void moveStreets(Object streets, int dx, int dy) throws Exception {
        Object lookup = Game.call(streets, "getLookup", new Class<?>[0]);
        List<?> list = new ArrayList<>((List<?>) Game.call(streets, "getStreets", new Class<?>[0]));
        Class<?> streetCls = Game.cls("zombie.worldMap.streets.WorldMapStreet");
        Method remove = lookup.getClass().getMethod("removeStreet", streetCls);
        Method add = lookup.getClass().getMethod("addStreet", streetCls);
        Method n = streetCls.getMethod("getNumPoints");
        Method gx = streetCls.getMethod("getPointX", int.class), gy = streetCls.getMethod("getPointY", int.class);
        Method set = streetCls.getMethod("setPoint", int.class, float.class, float.class);
        float tx = dx * 256f, ty = dy * 256f;
        for (Object s : list) {
            remove.invoke(lookup, s);
            int count = (Integer) n.invoke(s);
            for (int i = 0; i < count; i++) {
                set.invoke(s, i, (Float) gx.invoke(s, i) + tx, (Float) gy.invoke(s, i) + ty);
            }
            add.invoke(lookup, s);
        }
        try {
            Method init = streets.getClass().getDeclaredMethod("initObscuredCells");
            init.setAccessible(true);
            Field oc = streets.getClass().getDeclaredField("obscuredCells");
            oc.setAccessible(true);
            Object cells = oc.get(streets);
            cells.getClass().getMethod("clear").invoke(cells);
            init.invoke(streets);
        } catch (Throwable t) {
            Log.error("street cells hidden by other maps", t);
        }
    }

    private static void moveMapInfo(Object info, int dx, int dy) throws Exception {
        float zx = (Float) Game.call(info, "getZoomX", new Class<?>[0]);
        float zy = (Float) Game.call(info, "getZoomY", new Class<?>[0]);
        if (zx == 0 && zy == 0) return;
        Game.call(info, "setZoomX", new Class<?>[] {float.class}, zx + dx * 256f);
        Game.call(info, "setZoomY", new Class<?>[] {float.class}, zy + dy * 256f);
    }

    /** Move zone records read from a folder's objects.lua (the bus mod's own reader). */
    static List<ZoneFile.Rec> shiftRecs(String dir, List<ZoneFile.Rec> recs) {
        int[] s = shiftOf(dir);
        if (recs == null || (s[0] == 0 && s[1] == 0)) return recs;
        int tx = s[0] * 256, ty = s[1] * 256;
        for (ZoneFile.Rec r : recs) {
            r.x += tx;
            r.y += ty;
            if (r.points != null) {
                for (int i = 0; i + 1 < r.points.length; i += 2) {
                    r.points[i] += tx;
                    r.points[i + 1] += ty;
                }
            }
        }
        return recs;
    }

    // ------------------------------------------------------------------ world map edges set by other mods

    /** A moved world: its shift (cells), folders, and the box of its cells where its author put them. */
    private static final class Moved {
        int dx, dy;
        final Set<String> dirs = new java.util.HashSet<>();
        int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE;
    }

    private static List<Moved> movedCache;
    private static Map<String, int[]> movedFor;

    private static synchronized List<Moved> movedWorlds() {
        Map<String, int[]> plan = currentShifts();
        if (plan == movedFor && movedCache != null) return movedCache;
        Map<String, Moved> byShift = new LinkedHashMap<>();
        for (Map.Entry<String, int[]> e : plan.entrySet()) {
            int[] s = e.getValue();
            if (s[0] == 0 && s[1] == 0) continue;
            Moved m = byShift.computeIfAbsent(s[0] + "," + s[1], k -> new Moved());
            m.dx = s[0];
            m.dy = s[1];
            m.dirs.add(e.getKey());
            for (int[] c : cellsOf(e.getKey())) {
                m.x0 = Math.min(m.x0, c[0]); m.y0 = Math.min(m.y0, c[1]);
                m.x1 = Math.max(m.x1, c[0]); m.y1 = Math.max(m.y1, c[1]);
            }
        }
        List<Moved> out = new ArrayList<>();
        for (Moved m : byShift.values()) if (m.x0 <= m.x1) out.add(m);
        movedCache = out;
        movedFor = plan;
        return out;
    }

    private static long overlapCells(int ax0, int ay0, int ax1, int ay1, int bx0, int by0, int bx1, int by1) {
        long w = Math.min(ax1, bx1) - Math.max(ax0, bx0) + 1L, h = Math.min(ay1, by1) - Math.max(ay0, by0) + 1L;
        return w <= 0 || h <= 0 ? 0 : w * h;
    }

    /** Does any cell in the box show ground of a folder outside these? (sampled on big boxes) */
    private static boolean otherGroundIn(int cx0, int cy0, int cx1, int cy1, Set<String> own) {
        long n = (cx1 - cx0 + 1L) * (cy1 - cy0 + 1L);
        int step = (int) Math.max(1, Math.ceil(Math.sqrt(n / 40000.0)));
        for (int x = cx0; x <= cx1; x += step) {
            for (int y = cy0; y <= cy1; y += step) {
                Object h;
                try {
                    h = Game.callStatic("zombie.iso.IsoLot", "getHeader", new Class<?>[] {int.class, int.class}, x, y);
                    if (h == null) continue;
                    Object mf = Game.get(h, "mapFiles");
                    if (mf != null && !own.contains(Game.mapDirectoryName(mf))) return true;
                } catch (Throwable t) {
                    return true;   // can't tell: leave the box alone
                }
            }
        }
        return false;
    }

    /**
     * What to do with world map edges set for a moved map's old spot: {dx, dy,
     * grow} (cells; grow 1 = widen the edges to take in the new spot as well,
     * 0 = move them; always 0 now), or null to leave them. Edges that frame
     * most of a moved map's old box (a map of the whole of it) move with it,
     * unless they already frame most of its new one. Smaller edges inside its
     * old box (its town maps) move with it, unless another map's ground is
     * shown there now (vanilla's paper maps of Kentucky stay on Kentucky).
     * The world map and mini map are then framed to the world the player is in
     * (MapToMapBus_WorldMap.lua).
     */
    static int[] boundsShift(int minX, int minY, int maxX, int maxY) {
        int cx0 = Math.floorDiv(minX, 256), cy0 = Math.floorDiv(minY, 256);
        int cx1 = Math.floorDiv(maxX, 256), cy1 = Math.floorDiv(maxY, 256);
        if (cx1 < cx0 || cy1 < cy0) return null;
        for (Moved m : movedWorlds()) {
            long oldArea = (m.x1 - m.x0 + 1L) * (m.y1 - m.y0 + 1L);
            long onOld = overlapCells(cx0, cy0, cx1, cy1, m.x0, m.y0, m.x1, m.y1);
            long onNew = overlapCells(cx0, cy0, cx1, cy1, m.x0 + m.dx, m.y0 + m.dy, m.x1 + m.dx, m.y1 + m.dy);
            if (onOld * 10 >= oldArea * 9 && onNew * 2 < oldArea) return new int[] {m.dx, m.dy, 0};
            boolean inside = cx0 >= m.x0 && cy0 >= m.y0 && cx1 <= m.x1 && cy1 <= m.y1;
            if (inside && !otherGroundIn(cx0, cy0, cx1, cy1, m.dirs)) return new int[] {m.dx, m.dy, 0};
        }
        return null;
    }

    /** OnExit of WorldMap.setBoundsInSquares: see {@link #boundsShift}. */
    public static void afterSetBounds(Object worldMap) {
        try {
            if (movedWorlds().isEmpty()) return;
            Class<?> c = worldMap.getClass();
            int minX = c.getField("minX").getInt(worldMap), minY = c.getField("minY").getInt(worldMap);
            int maxX = c.getField("maxX").getInt(worldMap), maxY = c.getField("maxY").getInt(worldMap);
            int[] d = boundsShift(minX, minY, maxX, maxY);
            if (d == null) return;
            int tx = d[0] * 256, ty = d[1] * 256;
            boolean grow = d[2] == 1;
            c.getField("minX").setInt(worldMap, grow ? Math.min(minX, minX + tx) : minX + tx);
            c.getField("maxX").setInt(worldMap, grow ? Math.max(maxX, maxX + tx) : maxX + tx);
            c.getField("minY").setInt(worldMap, grow ? Math.min(minY, minY + ty) : minY + ty);
            c.getField("maxY").setInt(worldMap, grow ? Math.max(maxY, maxY + ty) : maxY + ty);
        } catch (Throwable t) {
            Log.error("moving world map edges", t);
        }
    }

    // ------------------------------------------------------------------ each world its own world map

    /** Loaded folder -> the folders of its world (linked by map.info lots=, either way). */
    static Map<String, Set<String>> worldsOf(List<String> order) throws Exception {
        Map<String, Set<String>> out = new HashMap<>();
        for (String d : order) out.put(d, new java.util.HashSet<>(Collections.singleton(d)));
        for (String d : order) {
            Object info = mapInfo(d);
            if (info == null) continue;
            for (String l : lotsOf(info)) {
                if (!out.containsKey(l)) continue;
                Set<String> a = out.get(d), b = out.get(l);
                if (a == b) continue;
                if (a.size() < b.size()) { Set<String> s = a; a = b; b = s; }   // the smaller joins the larger
                a.addAll(b);
                for (String x : b) out.put(x, a);
            }
        }
        return out;
    }

    /**
     * The box, in tiles, of the loaded cells of the world whose ground is at
     * (x, y): "minX,minY,maxX,maxY". "" when only one world is loaded (the
     * world map is the game's own then) or no map has that spot.
     */
    /** The loaded worlds, for worldBox (asked every couple of seconds by the mini map): redone when maps load. */
    private static Map<String, Set<String>> boxWorlds;
    private static boolean boxSingle;
    private static int boxFor = -1;

    static String worldBox(double x, double y) {
        try {
            List<Object> mfs = Game.mapFiles();
            if (boxWorlds == null || boxFor != mfs.size()) {
                List<String> dirs = new ArrayList<>();
                for (Object mf : mfs) dirs.add(Game.mapDirectoryName(mf));
                Map<String, Set<String>> w = worldsOf(dirs);
                Set<Set<String>> withCells = Collections.newSetFromMap(new IdentityHashMap<>());
                for (Object mf : mfs) {
                    if (Game.intField(mf, "minX") <= Game.intField(mf, "maxX")) withCells.add(w.get(Game.mapDirectoryName(mf)));
                }
                boxWorlds = w;
                boxSingle = withCells.size() < 2;
                boxFor = mfs.size();
            }
            Map<String, Set<String>> worlds = boxWorlds;
            if (boxSingle) return "";
            String owner = Api.cellMap(x, y);
            if (owner == null || owner.isEmpty() || !worlds.containsKey(owner)) return "";
            Set<String> world = worlds.get(owner);
            int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE;
            for (Object mf : mfs) {
                if (!world.contains(Game.mapDirectoryName(mf))) continue;
                int a = Game.intField(mf, "minX"), b = Game.intField(mf, "maxX");
                if (a > b) continue;
                x0 = Math.min(x0, a); x1 = Math.max(x1, b);
                y0 = Math.min(y0, Game.intField(mf, "minY")); y1 = Math.max(y1, Game.intField(mf, "maxY"));
            }
            if (x0 > x1) return "";
            return (x0 * 256) + "," + (y0 * 256) + "," + (x1 * 256 + 255) + "," + (y1 * 256 + 255);
        } catch (Throwable t) {
            Log.error("worldBox", t);
            return "";
        }
    }

    // ------------------------------------------------------------------ world map labels (worldmap-annotations.lua)

    /** The labels list being filled by WorldMapSymbolsV2.initDefaultAnnotations, and where each folder's batch starts. */
    private static Object annotating;
    private static final List<Object[]> batches = new ArrayList<>();   // {dir, first index}

    private static int symbolCount(Object symbols) throws Exception {
        return (Integer) symbols.getClass().getMethod("getSymbolCount").invoke(symbols);
    }

    /** OnEnter of WorldMapSymbolsV2.initDefaultAnnotations: start noting whose labels are added. */
    public static void beforeAnnotations(Object symbolsV2) {
        try {
            Field f = symbolsV2.getClass().getDeclaredField("uiSymbols");
            f.setAccessible(true);
            annotating = f.get(symbolsV2);
            batches.clear();
        } catch (Throwable t) {
            annotating = null;
            Log.error("world map labels", t);
        }
    }

    /** OnEnter of LuaManager.GlobalObject.reloadLuaFile: while labels load, a new folder's batch starts here. */
    public static void beforeLuaFile(String path) {
        Object symbols = annotating;
        if (symbols == null || path == null) return;
        String p = path.replace(java.io.File.separatorChar, '/');
        if (!p.endsWith("/worldmap-annotations.lua")) return;
        try {
            batches.add(new Object[] {dirOfPath(p), symbolCount(symbols)});
        } catch (Throwable t) {
            Log.error("world map labels", t);
        }
    }

    /** OnExit of initDefaultAnnotations: move each moved folder's labels with its map. */
    public static void afterAnnotations() {
        Object symbols = annotating;
        annotating = null;
        if (symbols == null) return;
        try {
            int end = symbolCount(symbols), moved = 0;
            Method get = symbols.getClass().getMethod("getSymbolByIndex", int.class);
            for (int i = batches.size() - 1; i >= 0; i--) {
                String dir = (String) batches.get(i)[0];
                int from = (Integer) batches.get(i)[1];
                int[] s = dir == null ? new int[] {0, 0} : shiftOf(dir);
                if (s[0] != 0 || s[1] != 0) {
                    for (int k = from; k < end; k++) {
                        Object sym = get.invoke(symbols, k);
                        Field fx = field(sym.getClass(), "x"), fy = field(sym.getClass(), "y");
                        fx.setFloat(sym, fx.getFloat(sym) + s[0] * 256f);
                        fy.setFloat(sym, fy.getFloat(sym) + s[1] * 256f);
                        moved++;
                    }
                }
                end = from;
            }
            batches.clear();
            if (moved > 0) {
                symbols.getClass().getMethod("invalidateLayout").invoke(symbols);
                Log.info("moved " + moved + " world map labels with their maps");
            }
        } catch (Throwable t) {
            Log.error("moving world map labels", t);
        }
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // look in the superclass
            }
        }
        throw new NoSuchFieldException(name);
    }

    static String describeForLua() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, int[]> e : currentShifts().entrySet()) {
            int[] s = e.getValue();
            if (s[0] == 0 && s[1] == 0) continue;
            if (sb.length() > 0) sb.append(';');
            sb.append(e.getKey()).append('\t').append(s[0] * 256).append('\t').append(s[1] * 256);
        }
        return sb.toString();
    }

}
