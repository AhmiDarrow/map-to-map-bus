package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** A bus arrival doesn't wait on "click to start" (see {@link Switchover}). */
@Patch(className = "zombie.gameStates.GameLoadingState", methodName = "update")
public final class PatchLoadingAutoStart {
    private PatchLoadingAutoStart() {}

    @Patch.OnEnter
    public static void enter(@Patch.This Object self) {
        RideScreen.setPhase(RideScreen.Phase.WORLD);
        Switchover.loadingUpdate(self);
    }
}
