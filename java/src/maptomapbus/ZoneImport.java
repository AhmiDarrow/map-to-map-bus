package maptomapbus;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Brings back the zones of a map added to an existing save.
 *
 * On load the game registers every map's objects.lua zones (OnLoadMapZones),
 * then map_zone.bin and map_animals.bin replace them with the zones saved last
 * time. A map added since that save has nothing saved, so its parking stalls,
 * vehicle, geometry, region and animal zones are lost. Before the game
 * indexes zones (processZones), this finds every loaded map with no zone
 * anywhere on its cells and registers its objects.lua zones again. The next
 * save writes them to map_zone.bin, so each map is done once; a map whose
 * objects.lua has no zones is simply checked again each load.
 *
 * The files are read in Java (ZoneFile): for a live mount, on a worker thread
 * while the bus drives, so the game thread only registers. Registration goes
 * the way vanilla's metazoneHandler.lua does it, kind by kind. Duplicate
 * parking stalls are dropped on the way in with a hash set, in place of the
 * game's checkVehiclesZones, which compares every vehicle zone with every
 * other. A file the Java reader can't read goes to the Lua importer
 * (MapToMapBus_Zones.lua) as before.
 */
public final class ZoneImport {
    private ZoneImport() {}

    private static volatile boolean running;

    /** Kinds Build 42 builds from the biome maps, never from objects.lua. */
    private static final Set<String> BIOME = Set.of("Vegitation", "DeepForest", "Forest", "TownZone", "Farm",
            "FarmLand", "TrailerPark", "Nav");
    /** Kinds vanilla registers on every load (here only for a live mount). */
    private static final Set<String> EVERY_LOAD = Set.of("Basement", "Mannequin", "RoomTone", "SpawnOrigin",
            "WaterFlow", "WaterZone");

    public static void run(Object metaGrid) {
        if (running || Game.isMultiplayer()) {
            return;
        }
        running = true;
        try {
            Set<Long> occupied = new HashSet<>();
            java.lang.reflect.Field zx = null, zy = null;
            for (Object zone : (List<?>) Game.get(metaGrid, "zones")) {
                if (zx == null) { zx = zone.getClass().getField("x"); zy = zone.getClass().getField("y"); }
                occupied.add(key(Math.floorDiv(zx.getInt(zone), 300), Math.floorDiv(zy.getInt(zone), 300)));
            }
            for (Object mf : Game.mapFiles()) {
                String dir = Game.mapDirectoryName(mf);
                // Spawn-only folders (vanilla's town folders) have no cells of their own.
                if (!hasAnyCell(mf) || hasAnyZone(mf, occupied)) {
                    continue;
                }
                // On a live mount the zone kinds vanilla registers only at load come in too.
                boolean live = LiveMount.committing && LiveMount.committingDirs.contains(dir);
                Log.info("no saved zones on " + dir + "; importing them from its objects.lua");
                long t0 = System.currentTimeMillis();
                List<ZoneFile.Rec> recs = Relocate.shiftRecs(dir, ZoneFile.take(dir, Game.directoryString("media/maps/" + dir + "/")));
                long read = System.currentTimeMillis() - t0;
                if (recs != null) {
                    try {
                        register(metaGrid, mf, dir, recs, live, read);
                        continue;
                    } catch (Throwable t) {
                        // Missing game method (another game version?): Lua does it instead.
                        Log.error("zone import in Java for " + dir + "; Lua will import them", t);
                    }
                }
                Game.callLua("MapToMapBus_ImportZones", dir, live);
            }
        } catch (Throwable t) {
            Log.error("zone import", t);
        } finally {
            running = false;
        }
    }

    // ---------- registering, as metazoneHandler.lua does

    private static void register(Object metaGrid, Object mapFiles, String dir, List<ZoneFile.Rec> recs, boolean live,
            long readMs) throws Exception {
        long t0 = System.currentTimeMillis();
        Object world = Game.world();
        Class<?> tableCls = Game.cls("se.krka.kahlua.vm.KahluaTable");
        Class<?> w = world.getClass(), g = metaGrid.getClass();
        Class<?> I = int.class, S = String.class, F = float.class;
        Method regZone = w.getMethod("registerZone", S, S, I, I, I, I, I);
        Method regVehicle = w.getMethod("registerVehiclesZone", S, S, I, I, I, I, I, tableCls);
        Method regAnimal = g.getMethod("registerAnimalZone", S, S, I, I, I, I, I, tableCls);
        Method regGeometry = g.getMethod("registerGeometryZone", S, S, I, S, tableCls, tableCls);
        Method regWorldGen = g.getMethod("registerWorldGenZone", S, S, I, I, I, I, I, tableCls);
        Method regMannequin = w.getMethod("registerMannequinZone", S, S, I, I, I, I, I, tableCls);
        Method regRoomTone = w.getMethod("registerRoomTone", S, S, I, I, I, I, I, tableCls);
        Method regSpawnOrigin = w.getMethod("registerSpawnOrigin", I, I, I, I, tableCls);
        Method regWaterFlow = w.getMethod("registerWaterFlow", F, F, F, F);
        Method regWaterZone = w.getMethod("registerWaterZone", F, F, F, F, F, F);
        Tables tables = new Tables();

        Set<Long> stalls = vehicleKeys(metaGrid);
        int n = 0, dupes = 0, failed = 0, outside = 0;
        ImportBounds bounds = live ? ImportBounds.fromMapFiles(mapFiles) : null;
        List<ZoneFile.Rec> basements = new ArrayList<>();
        for (ZoneFile.Rec v : recs) {
            String type = v.type;
            if (bounds != null && !bounds.intersects(v)) {
                outside++;
                continue;
            }
            try {
                if (EVERY_LOAD.contains(type)) {
                    if (!live) continue;
                    Map<String, Object> p = v.properties;
                    switch (type) {
                        case "Mannequin":
                            if (p == null) continue;
                            regMannequin.invoke(world, v.name, type, v.x, v.y, v.z, v.w, v.h, tables.of(p));
                            break;
                        case "RoomTone":
                            continue;   // vanilla ignores these in objects.lua; roomtones.lua has them (below)
                        case "SpawnOrigin":
                            regSpawnOrigin.invoke(world, v.x, v.y, v.w, v.h, tables.of(p));
                            break;
                        case "WaterFlow": {
                            Object dirn = p == null ? null : p.get("WaterDirection"), speed = p == null ? null : p.get("WaterSpeed");
                            if (!(dirn instanceof Double) || !(speed instanceof Double)) continue;
                            regWaterFlow.invoke(world, (float) v.x, (float) v.y, ((Double) dirn).floatValue(), ((Double) speed).floatValue());
                            break;
                        }
                        case "WaterZone": {
                            if (p == null || !p.containsKey("WaterGround") || !p.containsKey("WaterShore")) continue;
                            regWaterZone.invoke(world, (float) v.x, (float) v.y, (float) (v.x + v.w), (float) (v.y + v.h),
                                    truthy(p.get("WaterShore")) ? 1f : 0f, truthy(p.get("WaterGround")) ? 1f : 0f);
                            break;
                        }
                        default:   // Basement: through the Lua API, after the rest
                            basements.add(v);
                            continue;
                    }
                } else if (BIOME.contains(type)) {
                    continue;
                } else if (type.equals("Animal")) {
                    if (v.geometry != null) regGeometry.invoke(metaGrid, v.name, type, v.z, v.geometry, tables.points(v.points), tables.of(v.properties));
                    else regAnimal.invoke(metaGrid, v.name, type, v.x, v.y, v.z, v.w, v.h, tables.of(v.properties));
                } else if (type.equals("Region") || type.equals("BuildingName")) {
                    regZone.invoke(world, v.name, type, v.x, v.y, v.z, v.w, v.h);
                } else if (v.geometry != null) {
                    Map<String, Object> p = v.properties;
                    if (v.lineWidth instanceof Double) {
                        p = p == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(p);
                        p.put("LineWidth", v.lineWidth);
                    }
                    regGeometry.invoke(metaGrid, v.name, type, v.z, v.geometry, tables.points(v.points), tables.of(p));
                } else if (type.equals("WorldGen")) {
                    regWorldGen.invoke(metaGrid, v.name, type, v.x, v.y, v.z, v.w, v.h, tables.of(v.properties));
                } else if (type.equals("ParkingStall") || type.equals("Vehicle")) {
                    if (!stalls.add(rectKey(v.x, v.y, v.w, v.h))) {
                        dupes++;
                        continue;
                    }
                    Object vz = regVehicle.invoke(world, v.name, type, v.x, v.y, v.z, v.w, v.h, tables.of(v.properties));
                    if (vz == null) regZone.invoke(world, v.name, type, v.x, v.y, v.z, v.w, v.h);
                } else {
                    regZone.invoke(world, v.name, type, v.x, v.y, v.z, v.w, v.h);
                }
                n++;
            } catch (Throwable t) {
                if (failed++ < 5) Log.info("zone " + type + " at " + v.x + "," + v.y + " in " + dir + ": " + t);
            }
        }
        if (live) n += everyLoadFiles(world, dir, regRoomTone, regSpawnOrigin, tables, bounds);
        for (ZoneFile.Rec v : basements) {
            if (Game.callLua("MapToMapBus_RegisterBasement", dir, v.name, v.type, (double) v.x, (double) v.y, (double) v.z,
                    (double) v.w, (double) v.h, tables.of(v.properties))) n++;
        }
        Log.info("imported " + n + " zones for " + dir + (live ? " (live mount)" : "") + " in " + (System.currentTimeMillis() - t0)
                + " ms on the game thread (reading: " + readMs + " ms waited); " + dupes + " duplicate parking stalls dropped"
                + (outside > 0 ? "; " + outside + " outside the mounted map skipped" : "")
                + (failed > 0 ? "; " + failed + " failed" : ""));
    }

    // Live mounts can ship the complete zone files with only a subset of the map's
    // cells. Avoid work the running world cannot use. Preserve geometry crossing
    // the edge and the margin IsoMetaGrid allows beyond its 256-tile cells.
    record ImportBounds(double minX, double minY, double maxX, double maxY) {
        private static final int CELL_TILES = 256;
        private static final int ENGINE_MARGIN = 100;

        static ImportBounds fromMapFiles(Object mapFiles) throws Exception {
            return fromCells(Game.intField(mapFiles, "minX"), Game.intField(mapFiles, "minY"),
                    Game.intField(mapFiles, "maxX"), Game.intField(mapFiles, "maxY"));
        }

        static ImportBounds fromCells(int minX, int minY, int maxX, int maxY) {
            return new ImportBounds(minX * (double) CELL_TILES - ENGINE_MARGIN, minY * (double) CELL_TILES - ENGINE_MARGIN,
                    (maxX + 1.0) * CELL_TILES + ENGINE_MARGIN, (maxY + 1.0) * CELL_TILES + ENGINE_MARGIN);
        }

        boolean intersects(double x0, double y0, double x1, double y1) {
            return x1 >= minX && y1 >= minY && x0 <= maxX && y0 <= maxY;
        }

        boolean intersects(ZoneFile.Rec zone) {
            // Water flows are point samples. Other records have a rectangle or
            // explicit geometry; keep records with unexpected geometry for the engine.
            if (zone.geometry == null)
                return intersects(zone.x, zone.y, zone.x + (double) Math.max(0, zone.w),
                        zone.y + (double) Math.max(0, zone.h));
            int[] points = zone.points;
            if (points == null || points.length < 2 || points.length % 2 != 0) return true;
            int x0 = points[0], y0 = points[1], x1 = x0, y1 = y0;
            for (int i = 2; i < points.length; i += 2) {
                x0 = Math.min(x0, points[i]);
                y0 = Math.min(y0, points[i + 1]);
                x1 = Math.max(x1, points[i]);
                y1 = Math.max(y1, points[i + 1]);
            }
            double pad = zone.lineWidth instanceof Number width ? Math.abs(width.doubleValue()) : 0;
            return intersects(x0 - pad, y0 - pad, x1 + pad, y1 + pad);
        }
    }

    /**
     * What vanilla registers from a map's own files at every load, for a map
     * mounted mid-game: roomtones.lua (loadRoomTones), spawnOrigins.lua
     * (doSpawnOrigins) and the streets' nav zones from streets.xml
     * (registerNavZones, done here for this map only).
     */
    private static int everyLoadFiles(Object world, String dir, Method regRoomTone, Method regSpawnOrigin,
            Tables tables, ImportBounds bounds) {
        int n = 0;
        String folder;
        try {
            folder = Game.directoryString("media/maps/" + dir + "/");
        } catch (Throwable t) {
            return 0;
        }
        try {
            java.io.File f = new java.io.File(folder, "roomtones.lua");
            if (f.isFile()) {
                for (ZoneFile.Rec v : Relocate.shiftRecs(dir, ZoneFile.read(f, "objects"))) {
                    if (!"RoomTone".equals(v.type) || v.properties == null || !bounds.intersects(v)) continue;
                    regRoomTone.invoke(world, v.name, v.type, v.x, v.y, v.z, v.w, v.h, tables.of(v.properties));
                    n++;
                }
            }
        } catch (Throwable t) {
            Log.info("room tones of " + dir + ": " + t);
        }
        try {
            java.io.File f = new java.io.File(folder, "spawnOrigins.lua");
            if (f.isFile()) {
                for (ZoneFile.Rec v : Relocate.shiftRecs(dir, ZoneFile.read(f, "objects"))) {
                    if (!"SpawnOrigin".equals(v.type) || !bounds.intersects(v)) continue;
                    regSpawnOrigin.invoke(world, v.x, v.y, v.w, v.h, tables.of(v.properties));
                    n++;
                }
            }
        } catch (Throwable t) {
            Log.info("spawn origins of " + dir + ": " + t);
        }
        try {
            String rel = "media/maps/" + dir + "/streets.xml";
            java.io.File f = new java.io.File(folder, "streets.xml");
            if (f.isFile()) {
                Object data = Game.callStatic("zombie.worldMap.streets.WorldMapStreets", "getOrCreateData",
                        new Class<?>[] {String.class, String.class}, rel, f.getAbsolutePath());
                if (data != null) registerStreetZones(data, dir, bounds);
            }
        } catch (Throwable t) {
            Log.info("street nav zones of " + dir + ": " + t);
        }
        return n;
    }

    private static void registerStreetZones(Object data, String dir, ImportBounds bounds) throws Exception {
        Class<?> streetClass = Game.cls("zombie.worldMap.streets.WorldMapStreet");
        Method minX = streetClass.getMethod("getMinX"), minY = streetClass.getMethod("getMinY");
        Method maxX = streetClass.getMethod("getMaxX"), maxY = streetClass.getMethod("getMaxY");
        Method register = streetClass.getMethod("registerNavZones");
        int skipped = 0;
        // Road nav rectangles can extend past the centreline. Leave a whole cell
        // of slack and keep streets that straddle the boundary in their original order.
        double pad = ImportBounds.CELL_TILES;
        for (Object street : (List<?>) data.getClass().getMethod("getStreets").invoke(data)) {
            if (bounds.intersects(((Number) minX.invoke(street)).doubleValue() - pad,
                    ((Number) minY.invoke(street)).doubleValue() - pad,
                    ((Number) maxX.invoke(street)).doubleValue() + pad,
                    ((Number) maxY.invoke(street)).doubleValue() + pad)) {
                register.invoke(street);
            } else {
                skipped++;
            }
        }
        if (skipped > 0) Log.info(dir + ": skipped nav zones for " + skipped + " streets outside the mounted map");
    }

    private static boolean truthy(Object o) {
        return o != null && !Boolean.FALSE.equals(o);
    }

    /** Lua tables for zone properties and points, made the game's way. */
    private static final class Tables {
        private final Object platform;
        private final Method newTable, rawset;

        Tables() throws Exception {
            platform = Game.getStatic("zombie.Lua.LuaManager", "platform");
            newTable = platform.getClass().getMethod("newTable");
            rawset = Game.cls("se.krka.kahlua.vm.KahluaTable").getMethod("rawset", Object.class, Object.class);
        }

        Object of(Map<String, Object> m) throws Exception {
            if (m == null) return null;
            Object t = newTable.invoke(platform);
            for (Map.Entry<String, Object> e : m.entrySet()) {
                Object v = e.getValue();
                if (v instanceof ZoneFile.Table) v = of(((ZoneFile.Table) v).flat());
                if (v == null) continue;
                String k = e.getKey();
                // Array keys go in as Lua numbers, the rest as strings.
                Object key = k.chars().allMatch(Character::isDigit) && !k.isEmpty() ? (Object) Double.valueOf(k) : k;
                rawset.invoke(t, key, v);
            }
            return t;
        }

        Object points(int[] pts) throws Exception {
            Object t = newTable.invoke(platform);
            if (pts != null) for (int i = 0; i < pts.length; i++) rawset.invoke(t, (double) (i + 1), (double) pts[i]);
            return t;
        }
    }

    // ---------- duplicate vehicle zones, in one pass

    private static long rectKey(int x, int y, int w, int h) {
        return ((long) (x & 0xFFFFF) << 44) | ((long) (y & 0xFFFFF) << 24) | ((long) (w & 0xFFF) << 12) | (h & 0xFFF);
    }

    private static Set<Long> vehicleKeys(Object metaGrid) throws Exception {
        Set<Long> keys = new HashSet<>();
        for (Object z : (List<?>) Game.get(metaGrid, "vehiclesZones")) {
            keys.add(rectKey(Game.intField(z, "x"), Game.intField(z, "y"), Game.intField(z, "w"), Game.intField(z, "h")));
        }
        return keys;
    }

    /**
     * What IsoMetaGrid.checkVehiclesZones does (keep the first vehicle zone of
     * each position and size, drop later ones), in one pass instead of
     * comparing every pair. For the Lua importer's fallback path.
     */
    static int dedupeVehicleZones() throws Exception {
        Object metaGrid = Game.call(Game.world(), "getMetaGrid", new Class<?>[0]);
        List<?> list = (List<?>) Game.get(metaGrid, "vehiclesZones");
        Set<Long> seen = new HashSet<>();
        int before = list.size();
        list.removeIf(z -> {
            try {
                return !seen.add(rectKey(Game.intField(z, "x"), Game.intField(z, "y"), Game.intField(z, "w"), Game.intField(z, "h")));
            } catch (Exception e) {
                return false;
            }
        });
        return before - list.size();
    }

    // ---------- which maps need it

    private static boolean hasAnyCell(Object mf) throws Exception {
        int minX = Game.intField(mf, "minCell300X");
        int minY = Game.intField(mf, "minCell300Y");
        int maxX = Game.intField(mf, "maxCell300X");
        int maxY = Game.intField(mf, "maxCell300Y");
        if (maxX < minX || maxY < minY) {
            return false;
        }
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                if (Game.hasCell300(mf, x, y)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasAnyZone(Object mf, Set<Long> occupied) throws Exception {
        int minX = Game.intField(mf, "minCell300X");
        int minY = Game.intField(mf, "minCell300Y");
        int maxX = Game.intField(mf, "maxCell300X");
        int maxY = Game.intField(mf, "maxCell300Y");
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                if (occupied.contains(key(x, y)) && Game.hasCell300(mf, x, y)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static long key(int x, int y) {
        return ((long) x << 32) ^ (y & 0xffffffffL);
    }
}
