package maptomapbus;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * A rider's body is paused from boarding until they get where they're going:
 * the game's body update (BodyDamage.Update) is skipped for them, so wounds
 * neither bleed nor heal, infection doesn't grow, and nothing wears off.
 * Without this, a bleeding rider bleeds out on the bus. And the god mode the
 * ride uses to keep them safe would heal every wound (BodyDamage.Update calls
 * RestoreToFullHealth for a god-mode character), which a bus ride must not do.
 */
public final class BodyPause {
    private BodyPause() {}

    private static final Set<Object> paused = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    static void set(Object character, boolean on) {
        if (character == null) return;
        if (on) paused.add(character);
        else paused.remove(character);
    }

    static boolean isPaused(Object character) {
        return character != null && paused.contains(character);
    }

    /** OnEnter of BodyDamage.Update: true skips it (the owner is riding). */
    public static boolean skip(Object bodyDamage) {
        if (paused.isEmpty()) return false;
        try {
            return paused.contains(Game.method(bodyDamage.getClass(), "getParentChar", new Class<?>[0]).invoke(bodyDamage));
        } catch (Throwable t) {
            return false;
        }
    }
}
