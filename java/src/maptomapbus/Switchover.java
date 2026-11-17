package maptomapbus;

import java.lang.reflect.Field;

/**
 * Reloads the current save in place, for a ride to a map that is not in it yet.
 *
 * The game's own route is: save, IngameState.exit() (tears down the world and
 * reloads every mod's Lua with the "default" mod list), main menu, a second
 * full Lua reload with the save's mods (ResetLua "currentGame"), then
 * GameLoadingState. With a long mod list the two reloads take minutes.
 *
 * Here the save's mods are copied into the "default" list for the length of
 * exit(), so its one reload already loads the right mods. exit() then goes
 * straight to GameLoadingState instead of the main menu, and the "click to
 * start" wait is skipped. All teardown and loading is the game's own code;
 * only the mod list exit() reloads and the state it hands over to change.
 * The player's real "default" list is put back right after exit().
 */
public final class Switchover {
    private Switchover() {}

    static final String BACKUP = "mapToMapBus_savedDefault";

    /** True from begin() until IngameState.exit() has finished. */
    static volatile boolean active;
    /** True from begin() until the rider is in the game again. */
    static volatile boolean autoStart;

    /** Call just before Core.quit(). Returns "" or a translation key. */
    static String begin() throws Exception {
        if (Game.isMultiplayer()) {
            return "IGUI_MapToMapBus_NoAddInMP";
        }
        Object ingame = Game.getStatic("zombie.gameStates.IngameState", "instance");
        if (ingame == null) {
            return "IGUI_MapToMapBus_AddFailed";
        }
        Object def = activeMods("default");
        Object current = activeMods("currentGame");
        if (def == null || current == null || ((java.util.List<?>) Game.call(current, "getMods", new Class<?>[0])).isEmpty()) {
            return "IGUI_MapToMapBus_AddFailed";
        }
        Class<?> am = Game.cls("zombie.modding.ActiveMods");
        Game.call(activeMods(BACKUP), "copyFrom", new Class<?>[] {am}, def);
        Game.call(def, "copyFrom", new Class<?>[] {am}, current);
        Object loading = Game.cls("zombie.gameStates.GameLoadingState").getConstructor().newInstance();
        Field redirect = ingame.getClass().getDeclaredField("redirectState");
        redirect.setAccessible(true);
        redirect.set(ingame, loading);
        active = true;
        autoStart = true;
        RideScreen.setPhase(RideScreen.Phase.SAVING);
        Log.info("switchover armed: one mod reload with the save's mods, then straight to loading");
        return "";
    }

    /** OnExit of IngameState.exit(): put the player's own "default" mod list back. */
    public static void afterExit() {
        if (!active) {
            return;
        }
        active = false;
        try {
            Class<?> am = Game.cls("zombie.modding.ActiveMods");
            Game.call(activeMods("default"), "copyFrom", new Class<?>[] {am}, activeMods(BACKUP));
            Log.info("switchover: world torn down, mods reloaded, default mod list restored");
        } catch (Throwable t) {
            Log.error("restoring the default mod list", t);
        }
    }

    /** OnEnter of GameLoadingState.update(): press "click to start" for the rider. */
    public static void loadingUpdate(Object state) {
        if (!autoStart || state == null) {
            return;
        }
        try {
            Field f = state.getClass().getDeclaredField("forceDone");
            f.setAccessible(true);
            f.setBoolean(state, true);
        } catch (Throwable t) {
            autoStart = false;
            Log.error("skipping click to start", t);
        }
    }

    static void arrived() {
        autoStart = false;
        RideScreen.end();
        Log.info("rider is in the game again");
    }

    private static Object activeMods(String id) throws Exception {
        return Game.callStatic("zombie.modding.ActiveMods", "getById", new Class<?>[] {String.class}, id);
    }
}
