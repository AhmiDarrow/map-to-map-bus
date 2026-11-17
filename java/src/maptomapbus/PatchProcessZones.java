package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/**
 * IsoWorld.init loads map_zone.bin and map_animals.bin, then calls
 * IsoMetaGrid.processZones once. Running the zone import first means the
 * imported zones are indexed with the rest.
 */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "processZones")
public final class PatchProcessZones {
    private PatchProcessZones() {}

    @Patch.OnEnter
    public static void enter(@Patch.This Object self) {
        ZoneImport.run(self);
    }
}
