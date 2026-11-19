package maptomapbus;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Makes sure every game class this mod patches is patched.
 *
 * ZombieBuddy (2.3.4) registers our patches after the game has already loaded
 * some of their classes, and of those it re-patches only the first it finds;
 * the rest keep running unpatched. So once the patches are registered (Lua's
 * OnGameBoot, and again as a world loads), this asks the JVM to re-patch our
 * targets that are already loaded. ZombieBuddy's own transformer is still
 * installed and does the patching; a class that was already patched comes out
 * the same. Each class is done once.
 */
public final class PatchFix {
    private PatchFix() {}

    static final Class<?>[] PATCHES = {
        PatchChunkLoad.class, PatchCreateStep1.class, PatchEndFrameUI.class, PatchIngameExit.class,
        PatchMapFilesLoad.class, PatchProcessZones.class, PatchPyramidInfo.class, PatchStreetsRead.class,
        PatchVisitedLoad.class, PatchWorldMapLoaded.class, PatchWorldMapBounds.class, PatchAnnotations.class, PatchLuaFile.class, PatchBodyUpdate.class,
    };

    private static final Set<String> done = new HashSet<>();

    public static synchronized void run() {
        try {
            Class<?> loader = Class.forName("me.zed_0xff.zombie_buddy.Loader");
            Field f = loader.getDeclaredField("g_instrumentation");
            f.setAccessible(true);
            Instrumentation inst = (Instrumentation) f.get(null);
            if (inst == null || !inst.isRetransformClassesSupported()) return;
            // The annotation is read by name, so this class isn't taken for patch code itself.
            @SuppressWarnings("unchecked")
            Class<? extends java.lang.annotation.Annotation> patchAnn =
                    (Class<? extends java.lang.annotation.Annotation>) Class.forName("me.zed_0xff.zombie_buddy." + "Patch");
            java.lang.reflect.Method classNameOf = patchAnn.getMethod("className");
            Set<String> targets = new HashSet<>();
            for (Class<?> p : PATCHES) {
                Object a = p.getAnnotation(patchAnn);
                String cn = a == null ? null : (String) classNameOf.invoke(a);
                if (cn != null && !done.contains(cn)) targets.add(cn);
            }
            if (targets.isEmpty()) return;
            List<String> names = new ArrayList<>();
            for (Class<?> c : inst.getAllLoadedClasses()) {
                if (!targets.contains(c.getName()) || !inst.isModifiableClass(c)) continue;
                try {
                    inst.retransformClasses(c);
                    done.add(c.getName());
                    names.add(c.getSimpleName());
                } catch (Throwable t) {
                    Log.error("re-patching " + c.getName(), t);
                }
            }
            if (!names.isEmpty()) Log.info("made sure these game classes are patched: " + String.join(", ", names));
        } catch (Throwable t) {
            Log.error("re-patching game classes", t);
        }
    }
}
