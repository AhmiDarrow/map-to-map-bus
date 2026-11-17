package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Once per Lua file loaded: during the reload, keep the ride screen moving. */
@Patch(className = "zombie.Lua.LuaManager", methodName = "RunLuaInternal")
public final class PatchRunLua {
    private PatchRunLua() {}

    @Patch.OnExit
    public static void exit() {
        if (RideScreen.armed) {
            RideScreen.setPhase(RideScreen.Phase.MODS);
            RideScreen.pump();
        }
    }
}
