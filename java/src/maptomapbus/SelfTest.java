package maptomapbus;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks a loaded world from the inside, for the self-test (see
 * MapToMapBus_SelfTest.lua): where each map's cells, zones and world map ended
 * up. Each method returns result lines, "PASS ...", "FAIL ..." or "SKIP ...",
 * joined by "\n". Never throws.
 */
public final class SelfTest {
    private SelfTest() {}

    /** Kinds vanilla takes from the biome maps, not objects.lua, and kinds not kept as plain zones. */
    private static final Set<String> NOT_PLAIN = new HashSet<>(java.util.Arrays.asList(
            "Vegitation", "DeepForest", "Forest", "TownZone", "Farm", "FarmLand", "TrailerPark", "Nav",
            "Animal", "Basement", "Mannequin", "RoomTone", "SpawnOrigin", "WaterFlow", "WaterZone",
            "ParkingStall", "TrafficJam", "TrafficJamW", "TrafficJamE", "TrafficJamN", "TrafficJamS", "WorldGen"));

    /** Folder -> its world's folders, by map.info lots= (as Relocate groups them). */
    private static Map<String, Set<String>> worldsOf(List<String> order) throws Exception {
        Map<String, Set<String>> out = new HashMap<>();
        for (String d : order) out.put(d, new HashSet<>(Collections.singleton(d)));
        for (String d : order) {
            Object info = Relocate.mapInfo(d);
            if (info == null) continue;
            for (String l : Relocate.lotsOf(info)) {
                if (!out.containsKey(l)) continue;
                Set<String> a = out.get(d), b = out.get(l);
                if (a == b) continue;
                a.addAll(b);
                for (String x : b) out.put(x, a);
            }
        }
        return out;
    }

    private static String owner(int cx, int cy) {
        try {
            Object header = Game.callStatic("zombie.iso.IsoLot", "getHeader", new Class<?>[] {int.class, int.class}, cx, cy);
            if (header == null) return "";
            Object mf = Game.get(header, "mapFiles");
            return mf == null ? "" : Game.mapDirectoryName(mf);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Every loaded folder's cells: shown by its own world, inside the world grid. */
    public static String cells() {
        List<String> out = new ArrayList<>();
        try {
            List<String> loaded = new ArrayList<>();
            for (Object mf : Game.mapFiles()) loaded.add(Game.mapDirectoryName(mf));
            Map<String, Set<String>> worlds = worldsOf(loaded);
            Object grid = Game.call(Game.world(), "getMetaGrid", new Class<?>[0]);
            int gx0 = Game.intField(grid, "minX"), gy0 = Game.intField(grid, "minY");
            int gx1 = Game.intField(grid, "maxX"), gy1 = Game.intField(grid, "maxY");
            for (String dir : loaded) {
                int[] s = Relocate.shiftOf(dir);
                List<int[]> cells = Relocate.cellsOf(dir);
                if (cells.isEmpty()) continue;
                int foreign = 0, outside = 0, none = 0;
                String example = null;
                for (int[] c : cells) {
                    int x = c[0] + s[0], y = c[1] + s[1];
                    if (x < gx0 || x > gx1 || y < gy0 || y > gy1) outside++;
                    String o = owner(x, y);
                    if (o == null || o.isEmpty()) {
                        none++;
                    } else if (!worlds.get(dir).contains(o)) {
                        foreign++;
                        if (example == null) example = x + "," + y + " shows " + o;
                    }
                }
                String what = "\"" + dir + "\" (" + cells.size() + " cells, moved " + s[0] + "," + s[1] + ")";
                if (foreign == 0 && outside == 0 && none == 0) {
                    out.add("PASS cells: " + what + " all show its own world's ground, inside the world grid");
                } else {
                    out.add("FAIL cells: " + what + ": " + foreign + " show another world" + (example != null ? " (" + example + ")" : "")
                            + ", " + none + " show nothing, " + outside + " outside the grid " + gx0 + ".." + gx1 + " x " + gy0 + ".." + gy1);
                }
            }
            String moved = Relocate.describeForLua();
            out.add("INFO moved: " + (moved.isEmpty() ? "nothing" : moved.replace('\t', ' ')));
        } catch (Throwable t) {
            out.add("FAIL cells: " + t);
        }
        return String.join("\n", out);
    }

    /** For each moved folder: a sample of its objects.lua plain zones is registered where the map now is. */
    public static String zones() {
        List<String> out = new ArrayList<>();
        try {
            Object grid = Game.call(Game.world(), "getMetaGrid", new Class<?>[0]);
            Method zonesAt = grid.getClass().getMethod("getZonesAt", int.class, int.class, int.class);
            for (Map.Entry<String, int[]> e : Relocate.currentShifts().entrySet()) {
                int[] s = e.getValue();
                if (s[0] == 0 && s[1] == 0) continue;
                String dir = e.getKey();
                File f = new File(Game.directoryString("media/maps/" + dir + "/"), "objects.lua");
                if (!f.isFile()) continue;
                List<ZoneFile.Rec> recs;
                try {
                    recs = ZoneFile.read(f, "objects");
                } catch (Throwable t) {
                    out.add("SKIP zones: \"" + dir + "\": its objects.lua can't be read here (" + t.getMessage() + ")");
                    continue;
                }
                int tried = 0, found = 0;
                String missing = null;
                for (ZoneFile.Rec r : recs) {
                    if (tried >= 200) break;
                    if (r.geometry != null && !r.geometry.isEmpty()) continue;
                    if (r.type == null || NOT_PLAIN.contains(r.type) || r.w <= 0 || r.h <= 0) continue;
                    tried++;
                    int x = r.x + s[0] * 256 + r.w / 2, y = r.y + s[1] * 256 + r.h / 2;
                    boolean hit = false;
                    List<?> zs = (List<?>) zonesAt.invoke(grid, x, y, r.z);
                    if (zs != null) {
                        for (Object z : zs) {
                            Object type = z.getClass().getMethod("getType").invoke(z);
                            if (r.type.equals(String.valueOf(type))) { hit = true; break; }
                        }
                    }
                    if (hit) found++;
                    else if (missing == null) missing = r.type + " \"" + r.name + "\" at " + x + "," + y;
                }
                if (tried == 0) {
                    out.add("SKIP zones: \"" + dir + "\" has no plain zones to look for");
                } else if (found == tried) {
                    out.add("PASS zones: \"" + dir + "\": " + found + " of " + tried + " sampled zones are where the map now is");
                } else {
                    out.add((found * 10 >= tried * 9 ? "PASS" : "FAIL") + " zones: \"" + dir + "\": " + found + " of " + tried
                            + " sampled zones found where the map now is; first missing: " + missing);
                }
            }
            if (out.isEmpty()) out.add("SKIP zones: no map was moved");
        } catch (Throwable t) {
            out.add("FAIL zones: " + t);
        }
        return String.join("\n", out);
    }

    /**
     * Client: each moved folder's world map data, image and streets sit over the
     * map's cells where it now is. "WAIT" while world map data is still loading.
     */
    public static String worldMap() {
        List<String> out = new ArrayList<>();
        try {
            Class<?> dataCls = Game.cls("zombie.worldMap.WorldMapData");
            Method getOrCreate = dataCls.getMethod("getOrCreateData", String.class);
            for (Map.Entry<String, int[]> e : Relocate.currentShifts().entrySet()) {
                int[] s = e.getValue();
                if (s[0] == 0 && s[1] == 0) continue;
                String dir = e.getKey();
                List<int[]> cells = Relocate.cellsOf(dir);
                if (cells.isEmpty()) continue;
                int bx0 = Integer.MAX_VALUE, by0 = Integer.MAX_VALUE, bx1 = Integer.MIN_VALUE, by1 = Integer.MIN_VALUE;
                for (int[] c : cells) {
                    bx0 = Math.min(bx0, c[0] + s[0]); by0 = Math.min(by0, c[1] + s[1]);
                    bx1 = Math.max(bx1, c[0] + s[0]); by1 = Math.max(by1, c[1] + s[1]);
                }
                String folder = Game.directoryString("media/maps/" + dir + "/");
                // World map data.
                File xml = new File(folder, "worldmap.xml");
                if (xml.isFile() || new File(folder, "worldmap.xml.bin").isFile()) {
                    Object data = getOrCreate.invoke(null, Game.resolve("media/maps/" + dir + "/worldmap.xml"));
                    List<?> wcells = data == null ? null : (List<?>) Game.get(data, "cells");
                    if (wcells == null || wcells.isEmpty()) {
                        out.add("WAIT worldmap: \"" + dir + "\" world map data is still loading");
                    } else {
                        Method getCell = dataCls.getMethod("getCell", int.class, int.class);
                        int hereHits = 0, oldHits = 0, n = 0;
                        for (int i = 0; i < cells.size(); i += Math.max(1, cells.size() / 400)) {
                            int[] c = cells.get(i);
                            n++;
                            if (getCell.invoke(data, c[0] + s[0], c[1] + s[1]) != null) hereHits++;
                            if (getCell.invoke(data, c[0], c[1]) != null) oldHits++;
                        }
                        boolean ok = hereHits * 2 >= n && hereHits > oldHits;
                        out.add((ok ? "PASS" : "FAIL") + " worldmap: \"" + dir + "\": " + hereHits + " of " + n
                                + " sampled cells have world map data where the map now is (" + oldHits + " where it was)");
                    }
                }
                // Map image.
                if (new File(folder, "pyramid.zip").isFile()) {
                    Object images = Game.callStatic("zombie.worldMap.WorldMapImages", "getOrCreate",
                            new Class<?>[] {String.class}, "media/maps/" + dir);
                    if (images != null) {
                        int minX = (Integer) Game.call(images, "getMinX", new Class<?>[0]);
                        int minY = (Integer) Game.call(images, "getMinY", new Class<?>[0]);
                        int maxX = (Integer) Game.call(images, "getMaxX", new Class<?>[0]);
                        int maxY = (Integer) Game.call(images, "getMaxY", new Class<?>[0]);
                        boolean overlaps = maxX >= bx0 * 256 && minX <= (bx1 + 1) * 256 && maxY >= by0 * 256 && minY <= (by1 + 1) * 256;
                        out.add((overlaps ? "PASS" : "FAIL") + " image: \"" + dir + "\" map image covers " + minX + "," + minY + ".." + maxX + "," + maxY
                                + "; the map's cells are " + bx0 * 256 + "," + by0 * 256 + ".." + (bx1 + 1) * 256 + "," + (by1 + 1) * 256);
                    }
                }
                // Streets.
                File streetsXml = new File(folder, "streets.xml");
                if (streetsXml.isFile()) {
                    Object streets = Game.callStatic("zombie.worldMap.streets.WorldMapStreets", "getOrCreateData",
                            new Class<?>[] {String.class, String.class}, "media/maps/" + dir + "/streets.xml", streetsXml.getAbsolutePath());
                    List<?> list = (List<?>) Game.call(streets, "getStreets", new Class<?>[0]);
                    int inside = 0;
                    for (Object st : list) {
                        float x = (Float) st.getClass().getMethod("getPointX", int.class).invoke(st, 0);
                        float y = (Float) st.getClass().getMethod("getPointY", int.class).invoke(st, 0);
                        if (x >= bx0 * 256 && x <= (bx1 + 1) * 256 && y >= by0 * 256 && y <= (by1 + 1) * 256) inside++;
                    }
                    boolean ok = list.isEmpty() || inside * 10 >= list.size() * 9;
                    out.add((ok ? "PASS" : "FAIL") + " streets: \"" + dir + "\": " + inside + " of " + list.size() + " streets start on the map where it now is");
                }
            }
            // World map edges another mod sets for a moved map's old spot follow it; others stay.
            for (Map.Entry<String, int[]> e : Relocate.currentShifts().entrySet()) {
                int[] s = e.getValue();
                List<int[]> cells = Relocate.cellsOf(e.getKey());
                if ((s[0] == 0 && s[1] == 0) || cells.isEmpty()) continue;
                int x0 = Integer.MAX_VALUE, y0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, y1 = Integer.MIN_VALUE;
                for (int[] c : cells) {
                    x0 = Math.min(x0, c[0]); y0 = Math.min(y0, c[1]); x1 = Math.max(x1, c[0]); y1 = Math.max(y1, c[1]);
                }
                int[] d = Relocate.boundsShift(x0 * 256, y0 * 256, x1 * 256 + 255, y1 * 256 + 255);
                boolean ok = d != null && d[0] == s[0] && d[1] == s[1];
                out.add((ok ? "PASS" : "FAIL") + " edges: world map edges framing \"" + e.getKey() + "\"'s old spot "
                        + (d == null ? "stay put" : "move " + d[0] + "," + d[1] + " cells"));
                break;
            }
            for (Object mf : Game.mapFiles()) {
                String dir = Game.mapDirectoryName(mf);
                int[] s = Relocate.shiftOf(dir);
                if (s[0] != 0 || s[1] != 0) continue;
                int minX = Game.intField(mf, "minX"), minY = Game.intField(mf, "minY");
                int maxX = Game.intField(mf, "maxX"), maxY = Game.intField(mf, "maxY");
                if (minX > maxX) continue;
                int[] d = Relocate.boundsShift(minX * 256, minY * 256, maxX * 256 + 255, maxY * 256 + 255);
                out.add((d == null ? "PASS" : "FAIL") + " edges: world map edges framing \"" + dir + "\" (not moved) "
                        + (d == null ? "stay put" : "wrongly move " + d[0] + "," + d[1] + " cells"));
            }
            if (out.isEmpty()) out.add("SKIP worldmap: no map was moved");
        } catch (Throwable t) {
            out.add("FAIL worldmap: " + t);
        }
        return String.join("\n", out);
    }
}
