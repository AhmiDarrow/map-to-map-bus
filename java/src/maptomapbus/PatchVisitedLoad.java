package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Before the explored world map loads: fit it to the current grid (see {@link VisitedFix}). */
@Patch(className = "zombie.worldMap.WorldMapVisited", methodName = "load")
public final class PatchVisitedLoad {
    private PatchVisitedLoad() {}

    @Patch.OnEnter
    public static void enter(@Patch.This Object self) {
        VisitedFix.beforeLoad(self);
    }
}
