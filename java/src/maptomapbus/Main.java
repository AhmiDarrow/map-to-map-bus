package maptomapbus;

import me.zed_0xff.zombie_buddy.Exposer;

/**
 * ZombieBuddy calls this when the mod's jar loads. Patches in this package
 * (classes marked @Patch) are applied by ZombieBuddy's own scan; this only
 * makes {@link Api} callable from Lua as the global table MapToMapBusJava.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        try {
            Exposer.exposeClass(Api.class, "MapToMapBusJava");
            Log.info("Java side loaded; Lua sees MapToMapBusJava");
        } catch (Throwable t) {
            Log.error("could not expose MapToMapBusJava to Lua", t);
        }
    }
}
