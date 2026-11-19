package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** After a map folder's cell files are listed: file them where the map now is (see {@link Relocate}). */
@Patch(className = "zombie.iso.MapFiles", methodName = "load")
public final class PatchMapFilesLoad {
    private PatchMapFilesLoad() {}

    @Patch.OnExit
    public static void exit(@Patch.This Object self) {
        Relocate.afterMapFilesLoad(self);
    }
}
