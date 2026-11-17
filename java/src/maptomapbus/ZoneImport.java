package maptomapbus;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Brings back the zones of a map added to an existing save.
 *
 * On load the game registers every map's objects.lua zones (OnLoadMapZones),
 * then map_zone.bin and map_animals.bin replace them with the zones saved last
 * time. A map added since that save has nothing saved, so its parking stalls,
 * vehicle, geometry, region and animal zones are lost. Before the game
 * indexes zones (processZones), this finds every loaded map with no zone
 * anywhere on its cells and has Lua register its objects.lua zones again.
 * The next save writes them to map_zone.bin, so each map is done once; a map
 * whose objects.lua has no zones is simply checked again each load.
 */
public final class ZoneImport {
    private ZoneImport() {}

    private static volatile boolean running;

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
                Log.info("no saved zones on " + dir + "; importing them from its objects.lua");
                // On a live mount the zone kinds vanilla registers only at load come in too.
                Game.callLua("MapToMapBus_ImportZones", dir, LiveMount.committing);
            }
        } catch (Throwable t) {
            Log.error("zone import", t);
        } finally {
            running = false;
        }
    }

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
