package maptomapbus;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * While the bus pulls away, read the files the mount will need, so they come
 * from the OS file cache instead of disk: the new maps' lot headers, chunkdata
 * and objects.lua. Read-only, on a low-priority daemon thread; the mount parses
 * them itself.
 */
public final class Prefetch {
    private Prefetch() {}

    static void start(String dirs) {
        final List<File> files = new ArrayList<>();
        try {
            for (String dir : Api.split(dirs)) {
                File folder = Game.mapFolder(dir);
                File[] list = folder == null ? null : folder.listFiles();
                if (list == null) {
                    continue;
                }
                for (File f : list) {
                    String n = f.getName();
                    if (n.endsWith(".lotheader") || n.startsWith("chunkdata_") || n.equals("objects.lua")) {
                        files.add(f);
                    }
                }
            }
        } catch (Throwable t) {
            Log.error("prefetch file list", t);
            return;
        }
        Thread t = new Thread(() -> {
            long start = System.currentTimeMillis();
            long bytes = 0;
            byte[] buf = new byte[1 << 16];
            for (File f : files) {
                if (!f.isFile()) {
                    continue;
                }
                try (InputStream in = new FileInputStream(f)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        bytes += n;
                    }
                } catch (Throwable ignored) {
                    // A file the game may be writing right now; it reads it itself later.
                }
            }
            Log.info("prefetched " + files.size() + " files, " + (bytes >> 20) + " MiB in "
                    + (System.currentTimeMillis() - start) + " ms");
        }, "MapToMapBus-prefetch");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }
}
