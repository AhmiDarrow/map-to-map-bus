package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** After a map's streets.xml is read: move the streets where the map now is (see {@link Relocate}). */
@Patch(className = "zombie.worldMap.streets.WorldMapStreets", methodName = "read")
public final class PatchStreetsRead {
    private PatchStreetsRead() {}

    @Patch.OnExit
    public static void exit(@Patch.This Object self) {
        Relocate.afterStreetsRead(self);
    }
}
