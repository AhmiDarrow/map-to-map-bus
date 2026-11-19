package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Before world map data indexes its cells: number them where the map now is (see {@link Relocate}). */
@Patch(className = "zombie.worldMap.WorldMapData", methodName = "onLoaded")
public final class PatchWorldMapLoaded {
    private PatchWorldMapLoaded() {}

    @Patch.OnEnter
    public static void enter(@Patch.This Object self) {
        Relocate.beforeWorldMapLoaded(self);
    }
}
