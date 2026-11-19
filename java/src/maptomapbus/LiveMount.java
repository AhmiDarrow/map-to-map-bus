package maptomapbus;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Adds map folders to the running world, with no reload: the game keeps
 * running and the ride screen keeps animating.
 *
 * 1. Off the game thread, the game's own cell loader (IsoMetaGrid's
 *    MetaGridLoaderThread.loadCell) parses the new maps' lot headers into a
 *    scratch grid, on several worker threads. The live world is not touched.
 * 2. Then one short commit on the game thread, with chunk streaming held off
 *    (a chunk loaded half way through would find no lot data, be filled with
 *    generated terrain and saved like that for good). It does what world
 *    setup does for these maps only:
 *    - registers their lot files with IsoLot, appended after the loaded maps
 *    - moves the parsed cells into the live grid, merging into any cell that
 *      zones already created
 *    - adds their buildings and rooms (consolidateBuildings, for these maps)
 *    - initIncompleteCells, addRoomsToAdjacentCells, the alarm roll
 *    - adds them to the save's map list, clears the biome cache
 *    - hands their zombie density and chunk data to the native population code
 *    - processZones, which runs ZoneImport for them first
 * The world grid must already have slots for the cells: see {@link Bounds}.
 */
public final class LiveMount {
    private LiveMount() {}

    /** Held by the chunk streamer for each chunk it loads, and by the commit. */
    public static final ReentrantLock CHUNK_LOCK = new ReentrantLock(true);   // fair: the commit's tryLock isn't starved by streaming

    static volatile String state = "idle";   // idle, parsing, parsed, error:<why>, done
    /** Bumped by reset(): parse workers of an older mount stop and drop their work. */
    private static volatile int generation;
    /** True while commit() runs processZones, so ZoneImport registers every zone kind. */
    static volatile boolean committing;
    /** The folders being committed: only they get the zone kinds vanilla registers at load. */
    static volatile java.util.Set<String> committingDirs = java.util.Collections.emptySet();
    static final AtomicInteger cellsParsed = new AtomicInteger();
    static volatile int cellsTotal = 1;
    private static List<Object> pending;     // MapFiles parsed and waiting for the commit
    private static Object scratch;            // scratch IsoMetaGrid holding the parsed cells

    /** The world is ending: forget any mount in progress and stop its workers. */
    public static void reset() {
        generation++;
        state = "idle";
        pending = null;
        scratch = null;
        cellsParsed.set(0);
        preparedCells = java.util.Collections.emptySet();
        ZoneFile.reset();
    }

    // ---------- 1. parse, off the game thread

    static String start(String dirs) {
        if ("parsing".equals(state)) return "IGUI_MapToMapBus_AddFailed";
        try {
            Object live = metaGrid();
            Set loaded = new Set(Game.gameMap());
            List<Object> files = new ArrayList<>();
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
            int priority = Game.mapFiles().size();
            Class<?> mapFilesCls = Game.cls("zombie.iso.MapFiles");
            Constructor<?> mfCtor = mapFilesCls.getConstructor(String.class, String.class, String.class, int.class);
            int total = 0;
            for (String dir : Api.split(dirs)) {
                if (loaded.has(dir)) continue;
                // The folder as IsoMetaGrid.CreateStep1 resolves it.
                String path = Game.directoryString("media/maps/" + dir + "/");
                File folder = path == null ? null : new File(path);
                if (folder == null || !folder.isDirectory()) { ZoneFile.reset(); return "IGUI_MapToMapBus_AddFailed"; }
                Object mf = mfCtor.newInstance(dir, path, folder.getAbsolutePath(), priority);
                if (!(Boolean) Game.call(mf, "load", new Class<?>[0])) continue;
                // A folder with no cells of its own (a spawn-only town folder) is not mounted.
                if (((Map<?, ?>) mapFilesCls.getField("infoHeaders").get(mf)).isEmpty()) continue;
                priority++;
                Game.call(mf, "postLoad", new Class<?>[0]);
                int[] r = {Game.intField(mf, "minX"), Game.intField(mf, "minY"), Game.intField(mf, "maxX"), Game.intField(mf, "maxY")};
                if (r[0] < Game.intField(live, "minX") || r[1] < Game.intField(live, "minY")
                        || r[2] > Game.intField(live, "maxX") || r[3] > Game.intField(live, "maxY")) {
                    Log.info("not mounting " + dir + ": its cells lie outside this world's grid (load the save once with the map enabled)");
                    ZoneFile.reset();
                    return "IGUI_MapToMapBus_AddFailed";
                }
                minX = Math.min(minX, r[0]); minY = Math.min(minY, r[1]); maxX = Math.max(maxX, r[2]); maxY = Math.max(maxY, r[3]);
                total += ((Map<?, ?>) Game.get(mf, "infoHeaders")).size();
                files.add(mf);
                // Its zone files are read alongside, so the commit only registers them.
                ZoneFile.preload(dir, path);
            }
            if (files.isEmpty()) { state = "parsed"; pending = files; return ""; }
            scratch = scratchGrid(minX, minY, maxX, maxY);
            pending = files;
            cellsTotal = Math.max(1, total);
            cellsParsed.set(0);
            state = "parsing";
            final Object grid = scratch;
            final List<Object> work = files;
            final int gen = generation;
            Thread t = new Thread(() -> parse(grid, work, gen), "MapToMapBus-mount");
            t.setDaemon(true);
            t.start();
            Log.info("mounting " + dirs + ": parsing " + total + " cells off the game thread");
            return "";
        } catch (Throwable t) {
            state = "error:" + t;
            Log.error("live mount start", t);
            ZoneFile.reset();
            return "IGUI_MapToMapBus_AddFailed";
        }
    }

    private static Object scratchGrid(int minX, int minY, int maxX, int maxY) throws Exception {
        Class<?> gridCls = Game.cls("zombie.iso.IsoMetaGrid");
        Object g = gridCls.getConstructor().newInstance();
        gridCls.getField("minX").setInt(g, minX);
        gridCls.getField("minY").setInt(g, minY);
        gridCls.getField("maxX").setInt(g, maxX);
        gridCls.getField("maxY").setInt(g, maxY);
        int w = maxX - minX + 1, h = maxY - minY + 1;
        Field grid = gridCls.getDeclaredField("grid");
        grid.setAccessible(true);
        grid.set(g, java.lang.reflect.Array.newInstance(Game.cls("zombie.iso.IsoMetaCell"), w, h));
        setPrivateInt(g, "width", w);
        setPrivateInt(g, "height", h);
        return g;
    }

    private static void parse(Object grid, List<Object> files, int gen) {
        long t0 = System.currentTimeMillis();
        try {
            Class<?> loaderCls = Game.cls("zombie.iso.IsoMetaGrid$MetaGridLoaderThread");
            Constructor<?> ctor = loaderCls.getDeclaredConstructor(Game.cls("zombie.iso.IsoMetaGrid"), int.class);
            ctor.setAccessible(true);
            Method loadCell = loaderCls.getDeclaredMethod("loadCell", Game.cls("zombie.iso.MapFiles"), int.class, int.class);
            loadCell.setAccessible(true);
            Method postLoad = loaderCls.getDeclaredMethod("postLoad");
            postLoad.setAccessible(true);
            // One job per cell, its folders in order: folders of one world may share a cell, and two
            // threads must not load into the same scratch cell (vanilla loads a cell's folders in turn).
            Map<Long, List<Object>> byCell = new java.util.LinkedHashMap<>();
            for (Object mf : files) {
                for (Object h : ((Map<?, ?>) Game.get(mf, "infoHeaders")).values()) {
                    int hx = (Integer) h.getClass().getField("cellX").get(h), hy = (Integer) h.getClass().getField("cellY").get(h);
                    byCell.computeIfAbsent(((long) hx << 32) | (hy & 0xffffffffL), k -> new ArrayList<>()).add(mf);
                }
            }
            List<int[]> cells = new ArrayList<>();
            List<List<Object>> owners = new ArrayList<>();
            for (Map.Entry<Long, List<Object>> e : byCell.entrySet()) {
                cells.add(new int[] {(int) (e.getKey() >> 32), (int) (long) e.getKey()});
                owners.add(e.getValue());
            }
            int threads = Math.max(1, Math.min(6, Runtime.getRuntime().availableProcessors() - 2));
            AtomicInteger next = new AtomicInteger();
            Throwable[] failure = new Throwable[1];
            List<Thread> workers = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                Thread w = new Thread(() -> {
                    try {
                        Object loader = ctor.newInstance(grid, 0);   // one loader per thread: it keeps per-file buffers
                        int k;
                        while ((k = next.getAndIncrement()) < cells.size() && failure[0] == null && gen == generation) {
                            int[] c = cells.get(k);
                            for (Object mf : owners.get(k)) {
                                loadCell.invoke(loader, mf, c[0], c[1]);
                                cellsParsed.incrementAndGet();
                            }
                        }
                        postLoad.invoke(loader);
                    } catch (Throwable e) {
                        failure[0] = e;
                    }
                }, "MapToMapBus-mount-" + i);
                w.setDaemon(true);
                w.setPriority(Thread.NORM_PRIORITY - 1);
                workers.add(w);
                w.start();
            }
            for (Thread w : workers) w.join();
            if (failure[0] != null) throw failure[0];
            if (gen != generation) return;   // the world ended meanwhile
            Log.info("parsed " + cells.size() + " cells on " + threads + " threads in " + (System.currentTimeMillis() - t0) + " ms");
            long r0 = System.currentTimeMillis();
            int rooms = prepareRooms(grid, files, gen);
            if (gen != generation) return;
            state = "parsed";
            Log.info("indexed " + rooms + " rooms into their cells' chunks off the game thread in " + (System.currentTimeMillis() - r0) + " ms");
        } catch (Throwable t) {
            if (gen != generation) return;
            state = "error:" + t;
            Log.error("parsing map cells", t);
        }
    }

    /** Scratch cells whose rooms are already in their chunks (prepareRooms). Identity set. */
    private static volatile java.util.Set<Object> preparedCells = java.util.Collections.emptySet();

    /**
     * The room indexing of commit step d, done ahead on the scratch cells while
     * they are not yet in the world: each building's rooms go into the chunks
     * of the first cell that lists it, in commit's own order, so the result is
     * the same. A cell that later merges into an existing live cell is indexed
     * again on the game thread (its rooms belong in the live cell's chunks).
     */
    private static int prepareRooms(Object grid, List<Object> files, int gen) throws Exception {
        Class<?> cellCls = Game.cls("zombie.iso.IsoMetaCell");
        Class<?> defCls = Game.cls("zombie.iso.BuildingDef");
        Class<?> headerCls = Game.cls("zombie.iso.LotHeader");
        Method getCellData = grid.getClass().getMethod("getCellData", int.class, int.class);
        Method addRoom = cellCls.getMethod("addRoom", Game.cls("zombie.iso.RoomDef"), int.class, int.class);
        Field cellX = headerCls.getField("cellX"), cellY = headerCls.getField("cellY");
        Field cellBuildings = cellCls.getField("buildings");
        Field defRooms = defCls.getField("rooms"), defOutside = defCls.getField("emptyoutside");
        java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        java.util.Set<Object> done = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        int n = 0;
        for (Object mf : files) {
            for (Object h : ((Map<?, ?>) Game.get(mf, "infoHeaders")).values()) {
                int cx = cellX.getInt(h), cy = cellY.getInt(h);
                Object cell = getCellData.invoke(grid, cx, cy);
                if (cell == null) continue;
                int ox = cx * 256, oy = cy * 256;
                for (Object def : (List<?>) cellBuildings.get(cell)) {
                    if (!seen.add(def)) continue;
                    for (Object room : (List<?>) defRooms.get(def)) { addRoom.invoke(cell, room, ox, oy); n++; }
                    for (Object room : (List<?>) defOutside.get(def)) { addRoom.invoke(cell, room, ox, oy); n++; }
                }
                done.add(cell);
            }
        }
        if (gen == generation) preparedCells = done;   // a world closed meanwhile keeps nothing
        return n;
    }

    // ---------- 2. commit, on the game thread

    /**
     * Everything here runs while the game waits, so it must stay short: every
     * reflection lookup is done once up front, buildings are de-duplicated with
     * an identity set (Springfield has about 150,000), and the zombie density
     * hand-off to the native code runs on its own thread afterwards. Each step
     * is timed in the log.
     */
    @SuppressWarnings("unchecked")
    static String commit() {
        if (!"parsed".equals(state)) return "IGUI_MapToMapBus_AddFailed";
        boolean locked = false;
        long t0 = System.currentTimeMillis();
        StringBuilder steps = new StringBuilder();
        try {
            locked = CHUNK_LOCK.tryLock(10, TimeUnit.SECONDS);
            if (!locked) { Log.error("chunk streaming never paused; mount postponed", null); return "IGUI_MapToMapBus_AddFailed"; }
            long t = lap(steps, "wait for chunk loader", t0);
            Object live = metaGrid();
            Class<?> gridCls = live.getClass();
            Class<?> cellCls = Game.cls("zombie.iso.IsoMetaCell");
            Class<?> mapFilesCls = Game.cls("zombie.iso.MapFiles");
            Class<?> roomCls = Game.cls("zombie.iso.RoomDef");
            Class<?> defCls = Game.cls("zombie.iso.BuildingDef");
            Class<?> headerCls = Game.cls("zombie.iso.LotHeader");
            Method getCellData = gridCls.getMethod("getCellData", int.class, int.class);
            Method setCellData = gridCls.getMethod("setCellData", int.class, int.class, cellCls);
            Method addRoom = cellCls.getMethod("addRoom", roomCls, int.class, int.class);
            Method incomplete = gridCls.getDeclaredMethod("initIncompleteCells", mapFilesCls);
            incomplete.setAccessible(true);
            Method adjacent = gridCls.getMethod("addRoomsToAdjacentCells", defCls);
            Field cellX = headerCls.getField("cellX"), cellY = headerCls.getField("cellY");
            Field cellBuildings = cellCls.getField("buildings");
            Field defRooms = defCls.getField("rooms"), defOutside = defCls.getField("emptyoutside"), defAlarmed = defCls.getField("alarmed");
            List<Object> liveBuildings = (List<Object>) gridCls.getField("buildings").get(live);
            List<Object> isoLotMapFiles = (List<Object>) Game.getStatic("zombie.iso.IsoLot", "MapFiles");
            Map<Object, Object> names = (Map<Object, Object>) Game.getStatic("zombie.iso.IsoLot", "InfoFileNames");
            Map<Object, Object> modded = (Map<Object, Object>) Game.getStatic("zombie.iso.IsoLot", "InfoFileModded");
            Map<Object, Object> headers = (Map<Object, Object>) Game.getStatic("zombie.iso.IsoLot", "InfoHeaders");
            Collection<Object> headerNames = (Collection<Object>) Game.getStatic("zombie.iso.IsoLot", "InfoHeaderNames");
            List<String> dirs = new ArrayList<>();
            List<Object> newDefs = new ArrayList<>();
            java.util.Set<Object> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            int cells = 0;
            // What to take back if a step fails half way.
            undo = new Undo(isoLotMapFiles.size(), liveBuildings.size(), new java.util.HashMap<>(names),
                    new java.util.HashMap<>(modded), new java.util.HashMap<>(headers), new ArrayList<>(headerNames));
            for (Object mf : pending) {
                Map<?, ?> mfHeaders = (Map<?, ?>) mapFilesCls.getField("infoHeaders").get(mf);
                // a. lot files, after every loaded map (MapFiles.priority is its index in this list)
                isoLotMapFiles.add(mf);
                names.putAll((Map<?, ?>) mapFilesCls.getField("infoFileNames").get(mf));
                modded.putAll((Map<?, ?>) mapFilesCls.getField("infoFileModded").get(mf));
                headers.putAll(mfHeaders);
                Collection<?> mfNames = (Collection<?>) mapFilesCls.getField("infoHeaderNames").get(mf);
                headerNames.removeAll(new java.util.HashSet<Object>(mfNames));
                headerNames.addAll(mfNames);
                dirs.add((String) mapFilesCls.getField("mapDirectoryName").get(mf));
                t = lap(steps, "register lot files", t);
                // c. the parsed cells into the live grid
                for (Object h : mfHeaders.values()) {
                    int cx = cellX.getInt(h), cy = cellY.getInt(h);
                    Object parsed = getCellData.invoke(scratch, cx, cy);
                    if (parsed == null) continue;
                    Object existing = getCellData.invoke(live, cx, cy);
                    if (existing == parsed) continue;   // shared with an earlier folder of this world: already in
                    if (existing == null) {
                        setCellData.invoke(live, cx, cy, parsed);
                        undo.newCells.add(new int[] {cx, cy});
                    } else {
                        merge(existing, parsed);
                    }
                    cells++;
                }
                t = lap(steps, "cells into grid", t);
                // d. buildings and rooms, for this map only (consolidateBuildings). Cells
                // that went in whole had their rooms indexed while parsing (prepareRooms);
                // only cells merged into existing ones are indexed here.
                java.util.Set<Object> prepared = preparedCells;
                for (Object h : mfHeaders.values()) {
                    int cx = cellX.getInt(h), cy = cellY.getInt(h);
                    Object cell = getCellData.invoke(live, cx, cy);
                    if (cell == null) continue;
                    boolean indexed = prepared.contains(cell);
                    int ox = cx * 256, oy = cy * 256;
                    for (Object def : (List<?>) cellBuildings.get(cell)) {
                        if (!seen.add(def)) continue;
                        liveBuildings.add(def);
                        newDefs.add(def);
                        if (indexed) continue;
                        for (Object room : (List<?>) defRooms.get(def)) addRoom.invoke(cell, room, ox, oy);
                        for (Object room : (List<?>) defOutside.get(def)) addRoom.invoke(cell, room, ox, oy);
                    }
                }
                t = lap(steps, "buildings and rooms", t);
                // e. incomplete cells (adjacency on 300-tile boundaries)
                incomplete.invoke(live, mf);
                t = lap(steps, "incomplete cells", t);
            }
            // f. rooms that spill into neighbouring cells, and building alarms as at world setup
            int alarmOdds = alarmOdds();
            Random rnd = new Random();
            for (Object def : newDefs) {
                adjacent.invoke(live, def);
                if (alarmOdds < 0 || ((List<?>) defRooms.get(def)).size() <= 2) continue;
                if (rnd.nextInt(alarmOdds) == 0) {
                    defAlarmed.setBoolean(def, true);
                    defCls.getField("alarmDecay").setInt(def, alarmDecay());
                }
            }
            t = lap(steps, "adjacent rooms and alarms", t);
            // g. the save's map list, explicit so no lots= chain re-expands it
            String map = Game.gameMap();
            for (String d : dirs) map = map + ";" + d;
            Game.setGameMap(map);
            // h. biome rasters are cached per cell and read per map list
            clearBiomeCache();
            t = lap(steps, "map list and biome cache", t);
            undo = null;   // committed: nothing above is taken back from here on
            // zones: processZones runs ZoneImport for maps with no zones (every zone kind, as this is a
            // live mount), then indexes everything. Chunk loading still waits: it reads these zones.
            committingDirs = new java.util.HashSet<>(dirs);
            committing = true;
            try {
                gridCls.getMethod("processZones").invoke(live);
            } finally {
                committing = false;
                committingDirs = java.util.Collections.emptySet();
            }
            CHUNK_LOCK.unlock();
            locked = false;
            t = lap(steps, "zones", t);
            // i. zombie density for the new cells, handed to the native code off the game thread
            final List<Object> files = pending;
            Thread pop = new Thread(() -> nativePopulation(live, files), "MapToMapBus-population");
            pop.setDaemon(true);
            pop.start();
            state = "done";
            Log.info("mounted " + String.join(", ", dirs) + ": " + cells + " cells, " + newDefs.size()
                    + " buildings; game thread held " + (System.currentTimeMillis() - t0) + " ms (" + steps + ")");
            pending = null;
            scratch = null;
            preparedCells = java.util.Collections.emptySet();
            ZoneFile.reset();
            return "";
        } catch (Throwable e) {
            state = "error:" + e;
            Log.error("live mount commit", e);
            rollback();
            preparedCells = java.util.Collections.emptySet();
            ZoneFile.reset();
            return "IGUI_MapToMapBus_AddFailed";
        } finally {
            if (locked) CHUNK_LOCK.unlock();
        }
    }

    /** What a commit had changed before it failed (see rollback). */
    private static final class Undo {
        final int mapFiles, buildings;
        final Map<Object, Object> names, modded, headers;
        final List<Object> headerNames;
        final List<int[]> newCells = new ArrayList<>();
        Undo(int mapFiles, int buildings, Map<Object, Object> names, Map<Object, Object> modded,
             Map<Object, Object> headers, List<Object> headerNames) {
            this.mapFiles = mapFiles; this.buildings = buildings; this.names = names;
            this.modded = modded; this.headers = headers; this.headerNames = headerNames;
        }
    }
    private static Undo undo;

    /**
     * A commit failed half way: take its lot files, new cells and buildings
     * back out, so the half-added map neither streams lot data nor blocks a
     * later attempt. Cells it merged into (made by zones before) keep the
     * parsed rooms; they are only reached through the lot files, now gone.
     */
    @SuppressWarnings("unchecked")
    private static void rollback() {
        Undo u = undo;
        undo = null;
        if (u == null) return;
        try {
            List<Object> mapFiles = (List<Object>) Game.getStatic("zombie.iso.IsoLot", "MapFiles");
            while (mapFiles.size() > u.mapFiles) mapFiles.remove(mapFiles.size() - 1);
            restore((Map<Object, Object>) Game.getStatic("zombie.iso.IsoLot", "InfoFileNames"), u.names);
            restore((Map<Object, Object>) Game.getStatic("zombie.iso.IsoLot", "InfoFileModded"), u.modded);
            restore((Map<Object, Object>) Game.getStatic("zombie.iso.IsoLot", "InfoHeaders"), u.headers);
            List<Object> headerNames = (List<Object>) Game.getStatic("zombie.iso.IsoLot", "InfoHeaderNames");
            headerNames.clear();
            headerNames.addAll(u.headerNames);
            Object live = metaGrid();
            List<Object> buildings = (List<Object>) live.getClass().getField("buildings").get(live);
            while (buildings.size() > u.buildings) buildings.remove(buildings.size() - 1);
            Method setCellData = live.getClass().getMethod("setCellData", int.class, int.class, Game.cls("zombie.iso.IsoMetaCell"));
            for (int[] c : u.newCells) setCellData.invoke(live, c[0], c[1], null);
            Log.info("commit undone: " + u.newCells.size() + " new cells and the map's lot files taken back");
        } catch (Throwable t) {
            Log.error("undoing a failed commit (reload the save before riding again)", t);
        }
    }

    private static void restore(Map<Object, Object> live, Map<Object, Object> before) {
        live.clear();
        live.putAll(before);
    }

    private static long lap(StringBuilder steps, String what, long since) {
        long now = System.currentTimeMillis();
        if (steps.length() > 0) steps.append(", ");
        steps.append(what).append(' ').append(now - since).append(" ms");
        return now;
    }

    @SuppressWarnings("unchecked")
    private static void merge(Object into, Object from) throws Exception {
        into.getClass().getField("info").set(into, from.getClass().getField("info").get(from));
        ((Map<Object, Object>) Game.get(into, "rooms")).putAll((Map<?, ?>) Game.get(from, "rooms"));
        ((List<Object>) Game.get(into, "roomList")).addAll((List<?>) Game.get(from, "roomList"));
        ((List<Object>) Game.get(into, "buildings")).addAll((List<?>) Game.get(from, "buildings"));
        Object roomsById = Game.get(into, "roomByMetaId"), buildingsById = Game.get(into, "buildingByMetaId");
        roomsById.getClass().getMethod("putAll", Game.cls("gnu.trove.map.TLongObjectMap")).invoke(roomsById, Game.get(from, "roomByMetaId"));
        buildingsById.getClass().getMethod("putAll", Game.cls("gnu.trove.map.TLongObjectMap")).invoke(buildingsById, Game.get(from, "buildingByMetaId"));
        // Chunks that zones made before the map arrived took zombie intensity 0 from the
        // missing lot header; give them the map's own.
        Object info = into.getClass().getField("info").get(into);
        if (info == null) return;
        Method hasChunk = into.getClass().getMethod("hasChunk", int.class);
        Method getChunk = into.getClass().getMethod("getChunk", int.class);
        Method intensity = Game.cls("zombie.iso.LotHeader").getMethod("getZombieIntensityForChunk",
                Game.cls("zombie.iso.LotHeader"), int.class, int.class);
        Method set = null;
        for (int i = 0; i < 1024; i++) {
            if (!(Boolean) hasChunk.invoke(into, i)) continue;
            Object chunk = getChunk.invoke(into, i);
            if (set == null) set = chunk.getClass().getMethod("setZombieIntensity", byte.class);
            int z = Math.max(0, (Integer) intensity.invoke(null, info, i % 32, i / 32));
            set.invoke(chunk, (byte) Math.min(255, z));
        }
    }

    /** IsoMetaGrid.CreateStep2's alarm decay for a newly alarmed building. */
    private static int alarmDecay() {
        try {
            Object so = Game.getStatic("zombie.SandboxOptions", "instance");
            Object opt = so.getClass().getField("alarmDecay").get(so);
            int v = (Integer) opt.getClass().getMethod("getValue").invoke(opt);
            return (Integer) so.getClass().getMethod("randomAlarmDecay", int.class).invoke(so, v);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** IsoMetaGrid.CreateStep2's alarm odds; -1 when alarms are off. */
    private static int alarmOdds() {
        try {
            Object so = Game.getStatic("zombie.SandboxOptions", "instance");
            int odds = (Boolean) Game.call(so, "doesPowerGridExist", new Class<?>[0]) ? 9 : 11;
            Object alarm = Game.get(so, "alarm");
            int v = (Integer) Game.call(alarm, "getValue", new Class<?>[0]);
            if (v == 1) return -1;
            if (v == 2) odds += 5; else if (v == 3) odds += 3; else if (v == 5) odds -= 3; else if (v == 6) odds -= 5;
            return Math.max(1, odds);
        } catch (Throwable t) {
            return -1;   // can't read the setting: no alarms rather than the wrong ones
        }
    }

    private static void clearBiomeCache() {
        try {
            Object biome = Game.call(Game.world(), "getBiomeMap", new Class<?>[0]);
            Field cache = biome.getClass().getDeclaredField("cache");
            cache.setAccessible(true);
            ((Map<?, ?>) cache.get(biome)).clear();
        } catch (Throwable t) {
            Log.error("clearing the biome cache", t);
        }
    }

    /**
     * MapCollisionData.init does this for every cell at world setup; the
     * native code learns the new cells' chunk data and zombie density here.
     * Unconfirmed that it takes effect after n_init: if not, the new map is
     * quiet until the save is next loaded.
     */
    private static void nativePopulation(Object live, List<Object> files) {
        long p0 = System.currentTimeMillis();
        try {
            Class<?> mcd = Game.cls("zombie.MapCollisionData");
            Object inst = mcd.getField("instance").get(null);
            Method initCell = mcd.getDeclaredMethod("n_initMetaCell", int.class, int.class, String.class);
            Method initChunk = mcd.getDeclaredMethod("n_initMetaChunk", int.class, int.class, int.class, int.class, int.class);
            initCell.setAccessible(true);
            initChunk.setAccessible(true);
            Method intensity = Game.cls("zombie.iso.LotHeader").getMethod("getZombieIntensityForChunk", Game.cls("zombie.iso.LotHeader"), int.class, int.class);
            Object lock = mcd.getField("renderLock").get(inst);
            int n = 0;
            synchronized (lock) {
                for (Object mf : files) {
                    Map<?, ?> fileNames = (Map<?, ?>) Game.get(mf, "infoFileNames");
                    for (Object h : ((Map<?, ?>) Game.get(mf, "infoHeaders")).values()) {
                        int cx = (Integer) h.getClass().getField("cellX").get(h), cy = (Integer) h.getClass().getField("cellY").get(h);
                        initCell.invoke(null, cx, cy, fileNames.get("chunkdata_" + cx + "_" + cy + ".bin"));
                        Object cell = Game.call(live, "getCellData", new Class<?>[] {int.class, int.class}, cx, cy);
                        Object info = cell == null ? null : cell.getClass().getField("info").get(cell);
                        for (int wy = 0; wy < 32; wy++) for (int wx = 0; wx < 32; wx++) {
                            int z = info == null ? 0 : Math.max(0, (Integer) intensity.invoke(null, info, wx, wy));
                            initChunk.invoke(null, cx, cy, wx, wy, z);
                        }
                        n++;
                    }
                }
            }
            Log.info("zombie density handed to the population code for " + n + " cells, off the game thread in " + (System.currentTimeMillis() - p0) + " ms");
        } catch (Throwable t) {
            Log.error("native zombie population for the new cells (the map stays quiet until the next load)", t);
        }
    }

    static float progress() {
        if ("done".equals(state) || "parsed".equals(state)) return 1f;
        return Math.min(1f, cellsParsed.get() / (float) cellsTotal);
    }

    // ---------- helpers

    private static Object metaGrid() throws Exception {
        return Game.call(Game.world(), "getMetaGrid", new Class<?>[0]);
    }

    private static void setPrivateInt(Object o, String name, int v) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.setInt(o, v);
    }

    /** The save's map list as a set of folder names. */
    private static final class Set {
        private final java.util.Set<String> s;
        Set(String list) { s = Api.split(list); }
        boolean has(String dir) { return s.contains(dir); }
    }
}
