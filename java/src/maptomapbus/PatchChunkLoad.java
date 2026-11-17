package maptomapbus;

import me.zed_0xff.zombie_buddy.Patch;

/**
 * The chunk streamer holds LiveMount.CHUNK_LOCK while it loads a chunk, so the
 * mount's commit never runs half way through one (see {@link LiveMount}).
 */
@Patch(className = "zombie.iso.WorldStreamer", methodName = "DoChunkAlways")
public final class PatchChunkLoad {
    private PatchChunkLoad() {}

    @Patch.OnEnter
    public static void enter() {
        LiveMount.CHUNK_LOCK.lock();
    }

    @Patch.OnExit(onThrowable = Throwable.class)
    public static void exit() {
        LiveMount.CHUNK_LOCK.unlock();
    }
}
