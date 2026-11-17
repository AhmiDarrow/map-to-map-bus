package maptomapbus;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * While the bus fades out, read the files the reload will need, so they come
 * from the OS file cache instead of disk: the new maps' lot headers and
 * chunkdata, and this save's metagrid and zone files. Read-only, on a
 * low-priority daemon thread; the game parses them itself later.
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
            Object fs = Game.getStatic("zombie.ZomboidFileSystem", "instance");
            String zone = (String) Game.call(fs, "getFileNameInCurrentSave", new Class<?>[] {String.class}, "map_zone.bin");
            File save = new File(zone).getParentFile();
            for (String n : new String[] {"map_zone.bin", "map_animals.bin", "map_meta.bin", "map_t.bin"}) {
                files.add(new File(save, n));
            }
            File[] meta = new File(save, "metagrid").listFiles();
            if (meta != null) {
                for (File f : meta) {
                    files.add(f);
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
