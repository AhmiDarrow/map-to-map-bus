package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Paint the ride screen over every frame the game finishes while a ride is on. */
@Patch(className = "zombie.core.Core", methodName = "EndFrameUI")
public final class PatchEndFrameUI {
    private PatchEndFrameUI() {}

    @Patch.OnEnter
    public static void enter() {
        RideScreen.onEndFrameUI();
    }

    @Patch.OnExit
    public static void exit() {
        RideScreen.onEndFrameUIExit();
    }
}
