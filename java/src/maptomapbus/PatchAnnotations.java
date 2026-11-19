package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** While the world map runs each map folder's worldmap-annotations.lua: note whose labels are added, then move moved maps' labels (see {@link Relocate}). */
@Patch(className = "zombie.worldMap.symbols.WorldMapSymbolsV2", methodName = "initDefaultAnnotations")
public final class PatchAnnotations {
    private PatchAnnotations() {}

    @Patch.OnEnter
    public static void enter(@Patch.This Object self) {
        Relocate.beforeAnnotations(self);
    }

    @Patch.OnExit(onThrowable = Throwable.class)
    public static void exit() {
        Relocate.afterAnnotations();
    }
}
