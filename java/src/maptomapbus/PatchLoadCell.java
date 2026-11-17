package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Counts map cells loaded (8 loader threads) for the ride screen's progress bar. */
@Patch(className = "zombie.iso.IsoMetaGrid$MetaGridLoaderThread", methodName = "loadCell")
public final class PatchLoadCell {
    private PatchLoadCell() {}

    @Patch.OnExit
    public static void exit(@Patch.AllArguments Object[] args) {
        // loadCell(x, y) loads one cell; loadCell(mapFiles, x, y) is its per-map helper.
        if (RideScreen.armed && args != null && args.length == 2) {
            RideScreen.cellsLoaded.incrementAndGet();
        }
    }
}
