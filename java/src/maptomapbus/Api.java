package maptomapbus;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Called from Lua as MapToMapBusJava.<method>. Kept small: Lua owns the
 * timetable and the ride; Java owns what Lua cannot do safely, which is
 * changing the save's map list and checking cells.
 */
public final class Api {
    private Api() {}

    /** Lua checks this exists before offering rides to maps outside the save. */
    public static boolean available() {
        return true;
    }

    /** Would {@link #addMaps} work? "" if so, else the same translation key it would return. */
    public static String check(String dirs) {
        try {
            if (Game.isMultiplayer()) {
                return "IGUI_MapToMapBus_NoAddInMP";
            }
            Set<String> loaded = split(Game.gameMap());
            for (String dir : split(dirs)) {
                if (!loaded.contains(dir) && overlap(dir) != null) {
                    return "IGUI_MapToMapBus_Overlap";
                }
            }
            return "";
        } catch (Throwable t) {
            Log.error("check(" + dirs + ")", t);
            return "IGUI_MapToMapBus_AddFailed";
        }
    }

    /**
     * Add map folders (a whole world group, ";"-separated) to the save's map
     * list. The game writes the list to map_ver.bin on the next save, and the
     * new maps load when the save is loaded again.
     *
     * @return "" when added, else a translation key saying why not
     */
    public static String addMaps(String dirs) {
        try {
            if (Game.isMultiplayer()) {
                return "IGUI_MapToMapBus_NoAddInMP";
            }
            String current = Game.gameMap();
            Set<String> loaded = split(current);
            List<String> adding = new ArrayList<>();
            for (String dir : split(dirs)) {
                if (!loaded.contains(dir)) {
                    adding.add(dir);
                }
            }
            if (adding.isEmpty()) {
                return "";
            }
            for (String dir : adding) {
                String clash = overlap(dir);
                if (clash != null) {
                    Log.info("not adding " + dir + ": its cells overlap " + clash);
                    return "IGUI_MapToMapBus_Overlap";
                }
            }
            // New maps go first, as the game lists a map ahead of the maps it builds on.
            String updated = String.join(";", adding) + ";" + current;
            Game.setGameMap(updated);
            Log.info("map list is now " + updated + " (loads after save and reload)");
            return "";
        } catch (Throwable t) {
            Log.error("addMaps(" + dirs + ")", t);
            return "IGUI_MapToMapBus_AddFailed";
        }
    }

    /**
     * Arm the in-place reload (see {@link Switchover}); Lua then calls
     * getCore():quit(). Returns "" or a translation key; on "" the caller
     * must quit, as the game is now set to reload instead of showing the menu.
     */
    public static String beginSwitchover() {
        try {
            return Switchover.begin();
        } catch (Throwable t) {
            Log.error("beginSwitchover", t);
            return "IGUI_MapToMapBus_AddFailed";
        }
    }

    /**
     * Put the ride screen up for a ride to another world. Everything it shows
     * is passed now, as Lua and translations are reloaded during the ride.
     */
    public static void rideBegin(String lineId, String lineName, String motto, String from, String dest,
                                 String stop, double hour, double tripHours, double minSeconds, String newMapList) {
        try {
            RideScreen.begin(lineId, lineName, motto, from, dest, stop, hour, tripHours, minSeconds, newMapList);
        } catch (Throwable t) {
            Log.error("rideBegin", t);
        }
    }

    /** Move the game clock forward by a trip's hours (see {@link Clock}). */
    public static void advanceClock(double hours) {
        try {
            Clock.advance(hours);
        } catch (Throwable t) {
            Log.error("advanceClock(" + hours + ")", t);
        }
    }

    /** The rider is in the game again. */
    public static void arrived() {
        Switchover.arrived();
    }

    /** Warm the OS file cache with the files the reload will read (background thread). */
    public static void prefetch(String dirs) {
        Prefetch.start(dirs);
    }

    /**
     * Start mounting map folders (";"-separated, a whole world group) into the
     * running world: they are parsed off the game thread. Returns "" or a
     * translation key. Poll mountState(), then call mountCommit() (see {@link LiveMount}).
     */
    public static String mountStart(String dirs) {
        String err = check(dirs);
        if (!err.isEmpty()) return err;
        RideScreen.mounting = true;
        return LiveMount.start(dirs);
    }

    /** idle, parsing, parsed, done or error:<why>. */
    public static String mountState() {
        return LiveMount.state;
    }

    /** On the game thread once mountState() is "parsed": add the maps to the live world. */
    public static String mountCommit() {
        return LiveMount.commit();
    }

    /** First loaded map folder that shares a cell with dir's lot files, or null. */
    static String overlap(String dir) throws Exception {
        File folder = Game.mapFolder(dir);
        if (folder == null) {
            throw new IllegalStateException("map folder not found: " + dir);
        }
        String[] names = folder.list();
        if (names == null) {
            return null;
        }
        List<Object> loaded = Game.mapFiles();
        for (String name : names) {
            if (!name.endsWith(".lotheader")) {
                continue;
            }
            String[] xy = name.substring(0, name.length() - ".lotheader".length()).split("_");
            if (xy.length != 2) {
                continue;
            }
            int cx = Integer.parseInt(xy[0].trim());
            int cy = Integer.parseInt(xy[1].trim());
            for (Object mf : loaded) {
                if (Game.hasCell(mf, cx, cy)) {
                    return Game.mapDirectoryName(mf) + " at cell " + cx + "," + cy;
                }
            }
        }
        return null;
    }

    static Set<String> split(String list) {
        Set<String> out = new LinkedHashSet<>();
        if (list == null) {
            return out;
        }
        for (String part : list.split(";")) {
            String s = part.trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }
}
