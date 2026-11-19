package maptomapbus;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.BufferedInputStream;
import java.io.EOFException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;

/**
 * Keeps the explored world map when the world grid's bounds change.
 *
 * map_visited.bin stores which parts of the world map the player has seen, as
 * 2 bits per 32-tile unit, 8 units per cell, rows the width of the world grid.
 * When the grid's bounds differ from the file's (a map was added, or the grid
 * was pinned wider), the game's own conversion branch reads it as if it were
 * the old 1-byte-per-unit format, runs off the end of the file and throws
 * (WorldMapVisited.load, "newLimit < 0"), which also breaks the player's map
 * and inventory UI. Before the game reads the file, this rewrites it for the
 * current bounds, moving every explored unit to its new place, so the game
 * takes its normal path.
 */
public final class VisitedFix {
    private VisitedFix() {}

    /** OnEnter of WorldMapVisited.load(). */
    public static void beforeLoad(Object visited) {
        try {
            File file = new File((String) Game.call(Game.getStatic("zombie.ZomboidFileSystem", "instance"),
                    "getFileNameInCurrentSave", new Class<?>[] {String.class}, "map_visited.bin"));
            if (!file.isFile()) return;
            int nMinX = field(visited, "minX"), nMinY = field(visited, "minY"), nMaxX = field(visited, "maxX"), nMaxY = field(visited, "maxY");
            int worldVersion, version, oMinX, oMinY, oMaxX, oMaxY, upc;
            byte[] data;
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
                worldVersion = in.readInt();
                if (worldVersion < 234) return;            // old format: the game's own conversion handles it
                version = in.readInt();
                oMinX = in.readInt(); oMinY = in.readInt(); oMaxX = in.readInt(); oMaxY = in.readInt(); upc = in.readInt();
                if (version != 2 || upc != 8) return;
                if (oMinX == nMinX && oMinY == nMinY && oMaxX == nMaxX && oMaxY == nMaxY) return;
                int oSpan = (oMaxX - oMinX + 1) * 2, oRows = (oMaxY - oMinY + 1) * 8;
                data = new byte[oSpan * oRows];
                try {
                    in.readFully(data);
                } catch (EOFException short_) {
                    // a short file: keep what is there
                }
            }
            int oSpan = (oMaxX - oMinX + 1) * 2, oUnitsW = (oMaxX - oMinX + 1) * 8, oRows = (oMaxY - oMinY + 1) * 8;
            int nSpan = (nMaxX - nMinX + 1) * 2, nUnitsW = (nMaxX - nMinX + 1) * 8, nRows = (nMaxY - nMinY + 1) * 8;
            byte[] out = new byte[nSpan * nRows];
            int dx = (oMinX - nMinX) * 8, dy = (oMinY - nMinY) * 8, kept = 0;
            for (int uy = 0; uy < oRows; uy++) {
                int ny = uy + dy;
                if (ny < 0 || ny >= nRows) continue;
                for (int ux = 0; ux < oUnitsW; ux++) {
                    int f = (data[uy * oSpan + (ux >> 2)] >> ((ux & 3) * 2)) & 3;
                    if (f == 0) continue;
                    int nx = ux + dx;
                    if (nx < 0 || nx >= nUnitsW) continue;
                    out[ny * nSpan + (nx >> 2)] |= (byte) (f << ((nx & 3) * 2));
                    kept++;
                }
            }
            ByteBuffer header = ByteBuffer.allocate(28);
            header.putInt(worldVersion).putInt(2).putInt(nMinX).putInt(nMinY).putInt(nMaxX).putInt(nMaxY).putInt(8);
            File tmp = new File(file.getPath() + ".mtmb-tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(header.array());
                fo.write(out);
                fo.getFD().sync();   // on disk before it replaces the old file
            }
            File backup = new File(file.getPath() + ".before-resize");
            if (!backup.exists()) java.nio.file.Files.copy(file.toPath(), backup.toPath());
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Log.info(String.format("map_visited.bin resized from cells %d..%d x %d..%d to %d..%d x %d..%d, %d explored units kept",
                    oMinX, oMaxX, oMinY, oMaxY, nMinX, nMaxX, nMinY, nMaxY, kept));
        } catch (Throwable t) {
            Log.error("resizing map_visited.bin", t);
        }
    }

    private static int field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.getInt(o);
    }
}
