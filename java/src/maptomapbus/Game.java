package maptomapbus;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * The game's classes, reached by reflection. The game is compiled for Java 25;
 * this jar is built with an older JDK, so it cannot link to them directly.
 */
public final class Game {
    private Game() {}

    // Lookups are cached: these helpers run per cell, per stop and per frame.
    private static final java.util.concurrent.ConcurrentHashMap<String, Class<?>> classes = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<MemberKey, Field> fields = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<MemberKey, Method> methods = new java.util.concurrent.ConcurrentHashMap<>();

    private static final class MemberKey {
        final Class<?> owner;
        final String name;
        final Class<?>[] types;
        final int hash;

        MemberKey(Class<?> owner, String name, Class<?>[] types) {
            this.owner = owner;
            this.name = name;
            this.types = types;
            this.hash = (owner.hashCode() * 31 + name.hashCode()) * 31 + java.util.Arrays.hashCode(types);
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object o) {
            if (!(o instanceof MemberKey)) return false;
            MemberKey k = (MemberKey) o;
            return k.owner == owner && k.name.equals(name) && java.util.Arrays.equals(k.types, types);
        }
    }

    static Class<?> cls(String name) throws ClassNotFoundException {
        Class<?> c = classes.get(name);
        if (c == null) {
            c = Class.forName(name, false, Game.class.getClassLoader());
            classes.put(name, c);
        }
        return c;
    }

    static Field field(Class<?> owner, String name) throws NoSuchFieldException {
        MemberKey k = new MemberKey(owner, name, null);
        Field f = fields.get(k);
        if (f == null) {
            f = owner.getField(name);
            fields.put(k, f);
        }
        return f;
    }

    static Method method(Class<?> owner, String name, Class<?>[] types) throws NoSuchMethodException {
        MemberKey k = new MemberKey(owner, name, types);
        Method m = methods.get(k);
        if (m == null) {
            m = owner.getMethod(name, types);
            methods.put(new MemberKey(owner, name, types.clone()), m);
        }
        return m;
    }

    static Object getStatic(String className, String field) throws Exception {
        return field(cls(className), field).get(null);
    }

    static Object get(Object target, String field) throws Exception {
        return field(target.getClass(), field).get(target);
    }

    static Object call(Object target, String method, Class<?>[] types, Object... args) throws Exception {
        return method(target.getClass(), method, types).invoke(target, args);
    }

    static Object callStatic(String className, String method, Class<?>[] types, Object... args) throws Exception {
        return method(cls(className), method, types).invoke(null, args);
    }

    static Object world() throws Exception {
        return getStatic("zombie.iso.IsoWorld", "instance");
    }

    /** The save's map list, e.g. "Springfield, Missouri;Muldraugh, KY". */
    static String gameMap() throws Exception {
        return (String) call(world(), "getMap", new Class<?>[0]);
    }

    static void setGameMap(String map) throws Exception {
        call(world(), "setMap", new Class<?>[] {String.class}, map);
    }

    /** One entry per lot folder loaded in this world (zombie.iso.MapFiles). */
    static List<Object> mapFiles() throws Exception {
        return new ArrayList<>((List<?>) getStatic("zombie.iso.IsoLot", "MapFiles"));
    }

    static String mapDirectoryName(Object mapFiles) throws Exception {
        return (String) get(mapFiles, "mapDirectoryName");
    }

    static boolean hasCell(Object mapFiles, int cellX, int cellY) throws Exception {
        return (Boolean) call(mapFiles, "hasCell", new Class<?>[] {int.class, int.class}, cellX, cellY);
    }

    static boolean hasCell300(Object mapFiles, int x, int y) throws Exception {
        return (Boolean) call(mapFiles, "hasCell300", new Class<?>[] {int.class, int.class}, x, y);
    }

    static int intField(Object target, String field) throws Exception {
        return (Integer) get(target, field);
    }

    /** Absolute path the game resolves for a path under the active mods and game folder. */
    static String resolve(String relativePath) throws Exception {
        Object fs = getStatic("zombie.ZomboidFileSystem", "instance");
        return (String) call(fs, "getString", new Class<?>[] {String.class}, relativePath);
    }

    /**
     * A map's folder on disk, wherever it lives (game, Workshop, mods). The
     * game resolves files through the active mods, not folders, so this
     * resolves the map's map.info and takes its parent. Null if not found.
     */
    static java.io.File mapFolder(String dir) throws Exception {
        java.io.File info = new java.io.File(resolve("media/maps/" + dir + "/map.info"));
        return info.isFile() ? info.getParentFile() : null;
    }

    /** A folder as the game resolves it through the active mods (as IsoMetaGrid.CreateStep1 does). */
    static String directoryString(String relativePath) throws Exception {
        Object fs = getStatic("zombie.ZomboidFileSystem", "instance");
        return (String) call(fs, "getDirectoryString", new Class<?>[] {String.class}, relativePath);
    }

    /** A file shipped in an active mod (or the game), as the game resolves it. */
    static java.io.File modFile(String relativePath) throws Exception {
        java.io.File f = new java.io.File(resolve(relativePath));
        if (!f.isFile()) {
            throw new java.io.FileNotFoundException(relativePath);
        }
        return f;
    }

    static boolean isMultiplayer() {
        try {
            return (Boolean) getStatic("zombie.network.GameClient", "client")
                    || (Boolean) getStatic("zombie.network.GameServer", "server");
        } catch (Exception e) {
            return false;
        }
    }

    /** Call a global Lua function; false if it is missing or failed. */
    static boolean callLua(String function, Object... args) {
        try {
            Object fn = callStatic("zombie.Lua.LuaManager", "getFunctionObject", new Class<?>[] {String.class}, function);
            if (fn == null) {
                Log.error("Lua function " + function + " not found", null);
                return false;
            }
            Object caller = getStatic("zombie.Lua.LuaManager", "caller");
            Object thread = getStatic("zombie.Lua.LuaManager", "thread");
            // pcallvoid(KahluaThread, Object function, Object[] args).
            Method pcall = null;
            for (Method m : caller.getClass().getMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getName().equals("pcallvoid") && p.length == 3
                        && p[0].isInstance(thread) && p[1] == Object.class && p[2] == Object[].class) {
                    pcall = m;
                    break;
                }
            }
            if (pcall == null) {
                Log.error("LuaCaller.pcallvoid not found", null);
                return false;
            }
            pcall.invoke(caller, thread, fn, (Object) args);
            return true;
        } catch (Throwable t) {
            Log.error("calling Lua " + function, t);
            return false;
        }
    }
}
