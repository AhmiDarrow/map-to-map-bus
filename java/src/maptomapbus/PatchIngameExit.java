package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** After the game leaves a world, end a bus switchover (see {@link Switchover}). */
@Patch(className = "zombie.gameStates.IngameState", methodName = "exit")
public final class PatchIngameExit {
    private PatchIngameExit() {}

    @Patch.OnExit
    public static void exit() {
        Switchover.afterExit();
    }
}
