package maptomapbus;

import java.io.File;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Called from Lua as MapToMapBusJava.<method>. Lua owns the timetable and the
 * ride; Java does what Lua can't: mounting maps into the running world, the
 * ride screen, and moving the clock.
 */
public final class Api {
    private Api() {}

    /** Can these map folders (";"-separated) be mounted now? "" if so, else a translation key. */
    public static String check(String dirs) {
        try {
            if (Game.isMultiplayer()) return "IGUI_MapToMapBus_NoAddInMP";
            Set<String> loaded = split(Game.gameMap());
            for (String dir : split(dirs)) {
                if (!loaded.contains(dir) && overlap(dir) != null) return "IGUI_MapToMapBus_Overlap";
            }
            return "";
        } catch (Throwable t) {
            Log.error("check(" + dirs + ")", t);
            return "IGUI_MapToMapBus_AddFailed";
        }
    }

    /** Start mounting map folders into the running world (see {@link LiveMount}). "" or a translation key. */
    public static String mountStart(String dirs) {
        String err = check(dirs);
        return err.isEmpty() ? LiveMount.start(dirs) : err;
    }

    /** idle, parsing, parsed, done or error:<why>. */
    public static String mountState() {
        return LiveMount.state;
    }

    /** On the game thread once mountState() is "parsed": add the maps to the live world. */
    public static String mountCommit() {
        return LiveMount.commit();
    }

    // ---------- on a server: move and protect a rider the way the game's own
    // admin commands do, so the client follows and anti-cheat knows it was meant.

    /**
     * On a dedicated server: teleport a player (GameServer.sendTeleport, as the
     * /teleportto command does: it tells their client and resets the speed and
     * no-clip checks). False if it couldn't.
     */
    public static boolean serverTeleport(Object player, double x, double y, double z) {
        try {
            Game.callStatic("zombie.network.GameServer", "sendTeleport",
                    new Class<?>[] {Game.cls("zombie.characters.IsoPlayer"), float.class, float.class, float.class},
                    player, (float) x, (float) y, (float) z);
            return true;
        } catch (Throwable t) {
            Log.error("serverTeleport", t);
            return false;
        }
    }

    /**
     * On a dedicated server: make a rider a ghost that can't be hurt (or undo
     * it), and tell every client, as the /godmode command does. False if it couldn't.
     */
    public static boolean serverProtect(Object player, boolean on) {
        try {
            Game.call(player, "setGhostMode", new Class<?>[] {boolean.class, boolean.class}, on, true);
            Game.call(player, "setGodMod", new Class<?>[] {boolean.class, boolean.class}, on, true);
            Game.callStatic("zombie.network.GameServer", "sendPlayerExtraInfo",
                    new Class<?>[] {Game.cls("zombie.characters.IsoPlayer"), Game.cls("zombie.core.raknet.UdpConnection"), boolean.class},
                    player, null, true);
            return true;
        } catch (Throwable t) {
            Log.error("serverProtect", t);
            return false;
        }
    }

    /**
     * On a dedicated server: remove a zombie the way the /removezombies command
     * does (NetworkZombiePacker.deleteZombie tells the clients, then it leaves the
     * world). False if it couldn't.
     */
    public static boolean serverRemoveZombie(Object zombie) {
        try {
            Object packer = Game.callStatic("zombie.popman.NetworkZombiePacker", "getInstance", new Class<?>[0]);
            Game.call(packer, "deleteZombie", new Class<?>[] {Game.cls("zombie.characters.IsoZombie")}, zombie);
            Game.call(zombie, "removeFromWorld", new Class<?>[0]);
            Game.call(zombie, "removeFromSquare", new Class<?>[0]);
            return true;
        } catch (Throwable t) {
            Log.error("serverRemoveZombie", t);
            return false;
        }
    }

    /** Warm the OS file cache with the destination's map files (background thread). */
    public static void prefetch(String dirs) {
        Prefetch.start(dirs);
    }

    /** Put the ride screen up. Its words are passed now, in the player's language. */
    public static void rideBegin(String lineId, String lineName, String motto, String from, String dest,
                                 String stop, double hour, double tripHours, double minSeconds) {
        try {
            RideScreen.begin(lineId, lineName, motto, from, dest, stop, hour, tripHours, minSeconds);
        } catch (Throwable t) {
            Log.error("rideBegin", t);
        }
    }

    /** The ride screen's bus follows the rider's keys: -1 up the road, +1 down, 0 none. */
    public static void rideSteer(int dir) {
        RideScreen.steer(dir);
    }

    /**
     * The ride screen's words in the player's language, in this order: now
     * boarding, riding the %1, to %1, boarding at %1, on the road to %1, pulling
     * into %1, the bus turned back, %1 h %2 min to go, %1 min to go.
     */
    public static void rideWords(String nowBoarding, String riding, String to, String boardingAt, String onTheRoad,
                                 String pullingInto, String turnedBack, String hoursLeft, String minutesLeft) {
        RideScreen.setWords(new String[] {nowBoarding, riding, to, boardingAt, onTheRoad, pullingInto, turnedBack,
                hoursLeft, minutesLeft});
    }

    /** A line on the ride screen in place of the trip stage (arriving: "securing the bus stop"); "" clears it. */
    public static void rideNote(String text) {
        RideScreen.note(text);
    }

    /** Called after rideBegin: true when the ride goes to another map (town, country, town). */
    public static void rideCrossMap(boolean crossMap) {
        RideScreen.crossMap(crossMap);
    }

    /** The ride is over; a failed ride's screen fades at once. */
    public static void arrived(boolean failed) {
        RideScreen.end(failed);
    }

    /** Is the ride screen still on screen? Lua keeps the rider protected until it isn't. */
    public static boolean screenUp() {
        return RideScreen.up();
    }

    /** Drop duplicate vehicle zones in one pass (the Lua zone importer's fallback). Returns how many. */
    public static int dedupeVehicleZones() {
        try {
            return ZoneImport.dedupeVehicleZones();
        } catch (Throwable t) {
            Log.error("dedupe vehicle zones", t);
            return 0;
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

    /** First loaded map folder that shares a cell with dir's lot files, or null. */
    static String overlap(String dir) throws Exception {
        File folder = Game.mapFolder(dir);
        String[] names = folder == null ? null : folder.list();
        if (names == null) return null;
        List<Object> loaded = Game.mapFiles();
        for (String name : names) {
            if (!name.endsWith(".lotheader")) continue;
            String[] xy = name.substring(0, name.length() - ".lotheader".length()).split("_");
            if (xy.length != 2) continue;
            int cx, cy;
            try {
                cx = Integer.parseInt(xy[0].trim());
                cy = Integer.parseInt(xy[1].trim());
            } catch (NumberFormatException notACell) {
                continue;
            }
            for (Object mf : loaded) {
                if (Game.hasCell(mf, cx, cy)) return Game.mapDirectoryName(mf) + " at cell " + cx + "," + cy;
            }
        }
        return null;
    }

    static Set<String> split(String list) {
        Set<String> out = new LinkedHashSet<>();
        if (list == null) return out;
        for (String part : list.split(";")) {
            String s = part.trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }
}
