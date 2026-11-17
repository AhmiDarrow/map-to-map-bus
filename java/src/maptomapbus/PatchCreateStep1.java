package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** Before the world grid is built: make room for every enabled map (see {@link Bounds}). */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "CreateStep1")
public final class PatchCreateStep1 {
    private PatchCreateStep1() {}

    @Patch.OnEnter
    public static void enter() {
        Bounds.pin();
    }
}
