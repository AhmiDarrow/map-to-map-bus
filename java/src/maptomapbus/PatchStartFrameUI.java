package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** The game is inside one of its own UI frames (see {@link RideScreen}). */
@Patch(className = "zombie.core.Core", methodName = "StartFrameUI")
public final class PatchStartFrameUI {
    private PatchStartFrameUI() {}

    @Patch.OnExit
    public static void exit() {
        RideScreen.onStartFrameUI();
    }
}
