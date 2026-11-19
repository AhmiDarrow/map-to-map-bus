package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** After a world map's edges are set: edges framing a moved map's old spot follow it (see {@link Relocate#boundsShift}). */
@Patch(className = "zombie.worldMap.WorldMap", methodName = "setBoundsInSquares")
public final class PatchWorldMapBounds {
    private PatchWorldMapBounds() {}

    @Patch.OnExit
    public static void exit(@Patch.This Object self) {
        Relocate.afterSetBounds(self);
    }
}
