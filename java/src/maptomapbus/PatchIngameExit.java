package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/**
 * When the game leaves a world (quit to the menu, mid-ride or not), drop the
 * ride screen and any mount in progress, so nothing carries into the main menu
 * or the next save.
 */
@Patch(className = "zombie.gameStates.IngameState", methodName = "exit")
public final class PatchIngameExit {
    private PatchIngameExit() {}

    @Patch.OnEnter
    public static void enter() {
        RideScreen.reset();
        LiveMount.reset();
        Relocate.atWorldExit();
    }
}
