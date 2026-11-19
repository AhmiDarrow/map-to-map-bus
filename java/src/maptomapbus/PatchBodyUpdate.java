package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/** A rider's body update is skipped from boarding to arrival (see {@link BodyPause}). */
@Patch(className = "zombie.characters.BodyDamage.BodyDamage", methodName = "Update")
public final class PatchBodyUpdate {
    private PatchBodyUpdate() {}

    @Patch.OnEnter(skipOn = true)
    public static boolean enter(@Patch.This Object self) {
        return BodyPause.skip(self);
    }
}
