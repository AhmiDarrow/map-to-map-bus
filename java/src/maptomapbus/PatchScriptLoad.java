package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Once per script file loaded during the reload: keep the ride screen moving. */
@Patch(className = "zombie.scripting.ScriptManager", methodName = "LoadFile")
public final class PatchScriptLoad {
    private PatchScriptLoad() {}

    @Patch.OnExit
    public static void exit() {
        if (RideScreen.armed) {
            RideScreen.pump();
        }
    }
}
