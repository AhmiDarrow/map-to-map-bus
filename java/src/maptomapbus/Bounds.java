package maptomapbus;

import java.io.File;
import java.util.List;

/**
 * Pins the world grid so every enabled map fits in it from the start.
 *
 * The game sizes its world grid (and native pathfinding, zombie population and
 * physics with it) once, when a save loads: the loaded maps' cells, widened by
 * the world-generation bounds (WorldGenParams, -250..250 by default). A map
 * mounted later mid-game must already have slots in that grid; growing it live
 * would mean restarting native systems. So before the grid is built, this
 * widens the world-generation bounds to cover the cells of every enabled map.
 * The bounds are saved with the world (map_worldgen.bin), so every later load
 * gets the same grid whatever subset of maps it loads. The only side effect is
 * procedural terrain and roads in the added columns, which nobody visits.
 */
public final class Bounds {
    private Bounds() {}

    private static int[] cached;   // minX, minY, maxX, maxY of every enabled map's lot cells

    /** OnEnter of IsoMetaGrid.CreateStep1. */
    public static void pin() {
        try {
            int[] b = enabledMapsCells();
            if (b == null) return;
            Object p = Game.getStatic("zombie.iso.worldgen.WorldGenParams", "INSTANCE");
            int minX = (Integer) Game.call(p, "getMinXCell", new Class<?>[0]);
            int minY = (Integer) Game.call(p, "getMinYCell", new Class<?>[0]);
            int maxX = (Integer) Game.call(p, "getMaxXCell", new Class<?>[0]);
            int maxY = (Integer) Game.call(p, "getMaxYCell", new Class<?>[0]);
            int nMinX = Math.min(minX, b[0]), nMinY = Math.min(minY, b[1]);
            int nMaxX = Math.max(maxX, b[2]), nMaxY = Math.max(maxY, b[3]);
            if (nMinX == minX && nMinY == minY && nMaxX == maxX && nMaxY == maxY) return;
            Game.call(p, "setMinXCell", new Class<?>[] {int.class}, nMinX);
            Game.call(p, "setMinYCell", new Class<?>[] {int.class}, nMinY);
            Game.call(p, "setMaxXCell", new Class<?>[] {int.class}, nMaxX);
            Game.call(p, "setMaxYCell", new Class<?>[] {int.class}, nMaxY);
            Log.info(String.format("world grid pinned to every enabled map: cells %d..%d x %d..%d (was %d..%d x %d..%d)",
                    nMinX, nMaxX, nMinY, nMaxY, minX, maxX, minY, maxY));
        } catch (Throwable t) {
            Log.error("pinning the world grid", t);
        }
    }

    static synchronized int[] enabledMapsCells() throws Exception {
        if (cached != null) return cached;
        Object groups = Game.cls("zombie.MapGroups").getConstructor().newInstance();
        Game.call(groups, "createGroups", new Class<?>[0]);
        List<?> maps = (List<?>) Game.call(groups, "getAllMapsInOrder", new Class<?>[0]);
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE;
        for (Object m : maps) {
            File dir = Game.mapFolder(String.valueOf(m));
            String[] names = dir == null ? null : dir.list();
            if (names == null) continue;
            for (String n : names) {
                if (!n.endsWith(".lotheader")) continue;
                String[] xy = n.substring(0, n.length() - 10).split("_");
                if (xy.length != 2) continue;
                try {
                    int x = Integer.parseInt(xy[0].trim()), y = Integer.parseInt(xy[1].trim());
                    minX = Math.min(minX, x); minY = Math.min(minY, y); maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
                } catch (NumberFormatException ignored) {
                    // not a cell file
                }
            }
        }
        if (minX > maxX) return null;
        cached = new int[] {minX, minY, maxX, maxY};
        return cached;
    }
}
