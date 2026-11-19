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

    /** The ride gave up on a mount (timeout or failure): stop its workers and let go of the parsed cells. */
    public static void mountCancel() {
        if (!"done".equals(LiveMount.state)) LiveMount.reset();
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
            // The client learns of the change a moment later and its packets still
            // carry the old god/ghost state; anti-cheat allows that only 500 ms for a
            // non-admin, so give it the game's own grace (as role changes do).
            try {
                Object ai = Game.call(player, "getNetworkCharacterAI", new Class<?>[0]);
                Game.call(ai, "setCheckAccessLevelDelay", new Class<?>[] {long.class}, 5000L);
            } catch (Throwable t) {
                Log.error("serverProtect: anti-cheat grace", t);
            }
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

    /**
     * The map folder whose ground the game shows at tile (x, y): where map
     * folders overlap, each cell is the first listed map's. "" if no map has
     * that cell, null if it couldn't tell.
     */
    public static String cellMap(double x, double y) {
        try {
            Object header = Game.callStatic("zombie.iso.IsoLot", "getHeader",
                    new Class<?>[] {int.class, int.class},
                    (int) Math.floor(x / 256.0), (int) Math.floor(y / 256.0));
            if (header == null) return "";
            Object mf = Game.get(header, "mapFiles");
            return mf == null ? "" : Game.mapDirectoryName(mf);
        } catch (Throwable t) {
            Log.error("cellMap", t);
            return null;
        }
    }

    /**
     * How far a map folder was moved to keep it off maps listed before it, in
     * tiles (0 when it is where its author put it). For other mods with spots
     * of their own on a map: add this to them. See {@link Relocate}.
     */
    public static double shiftX(String dir) {
        try {
            return Relocate.shiftOf(dir)[0] * 256.0;
        } catch (Throwable t) {
            Log.error("shiftX(" + dir + ")", t);
            return 0;
        }
    }

    /** As {@link #shiftX}, north to south. */
    public static double shiftY(String dir) {
        try {
            return Relocate.shiftOf(dir)[1] * 256.0;
        } catch (Throwable t) {
            Log.error("shiftY(" + dir + ")", t);
            return 0;
        }
    }

    /** Every moved folder: "dir<TAB>dxTiles<TAB>dyTiles" joined by ";"; "" if none moved. */
    public static String shifts() {
        try {
            return Relocate.describeForLua();
        } catch (Throwable t) {
            Log.error("shifts", t);
            return "";
        }
    }

    /**
     * The world map frame for a player at (x, y): the box of the world whose
     * ground is there, "minX,minY,maxX,maxY" in tiles; "" when only one world
     * is loaded or it can't tell. See MapToMapBus_WorldMap.lua.
     */
    public static String worldBox(double x, double y) {
        return Relocate.worldBox(x, y);
    }

    /** Self-test checks (see {@link SelfTest}): result lines joined by newlines. */
    public static String selfTestCells() { return SelfTest.cells(); }

    public static String selfTestZones() { return SelfTest.zones(); }

    public static String selfTestWorldMap() { return SelfTest.worldMap(); }

    /** Pause (true) or resume a rider's body: wounds, healing, infection (see {@link BodyPause}). */
    public static void pauseBody(Object character, boolean on) {
        BodyPause.set(character, on);
    }

    /** Is this character's body paused? */
    public static boolean bodyPaused(Object character) {
        return BodyPause.isPaused(character);
    }

    /** Once the game has booted (Lua OnGameBoot): see {@link PatchFix}. */
    public static void bootDone() {
        PatchFix.run();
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

    /** The bus waits at the stop for other passengers (true) or pulls away now (false). */
    public static void rideHold(boolean waiting) {
        RideScreen.hold(waiting);
    }

    /** Called after rideBegin: the ride's length in miles, shown as miles to go. */
    public static void rideMiles(double miles) {
        RideScreen.miles(miles);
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

    /** overlap() answers by folder, map list and shift: it lists the folder and asks every loaded map per cell. */
    private static final java.util.Map<String, String> overlapCache = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile String overlapFor;

    /** First loaded map folder that shares a cell with dir's lot files, or null. */
    static String overlap(String dir) throws Exception {
        String gm = Game.gameMap();
        if (!gm.equals(overlapFor)) {   // maps were added: every answer may change
            overlapCache.clear();
            overlapFor = gm;
        }
        int[] s = Relocate.shiftOf(dir);
        String key = dir + "|" + s[0] + "," + s[1];
        String hit = overlapCache.get(key);
        if (hit != null) return hit.isEmpty() ? null : hit;
        String r = findOverlap(dir);
        overlapCache.put(key, r == null ? "" : r);   // bounded by the enabled folders
        return r;
    }

    private static String findOverlap(String dir) throws Exception {
        File folder = Game.mapFolder(dir);
        String[] names = folder == null ? null : folder.list();
        if (names == null) return null;
        List<Object> loaded = Game.mapFiles();
        int[] shift = Relocate.shiftOf(dir);   // where the map goes in this world
        for (String name : names) {
            if (!name.endsWith(".lotheader")) continue;
            String[] xy = name.substring(0, name.length() - ".lotheader".length()).split("_");
            if (xy.length != 2) continue;
            int cx, cy;
            try {
                cx = Integer.parseInt(xy[0].trim()) + shift[0];
                cy = Integer.parseInt(xy[1].trim()) + shift[1];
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
