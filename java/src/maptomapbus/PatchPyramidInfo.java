package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** After a world map image reads its bounds: put it where the map now is (see {@link Relocate}). */
@Patch(className = "zombie.worldMap.ImagePyramid", methodName = "readInfoFile")
public final class PatchPyramidInfo {
    private PatchPyramidInfo() {}

    @Patch.OnExit
    public static void exit(@Patch.This Object self) {
        Relocate.afterPyramidInfo(self);
    }
}
