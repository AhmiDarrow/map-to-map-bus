package maptomapbus;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Reads map zone files with ZoneFile, no game needed: counts by kind and the time taken.
 *  java -cp <classes> maptomapbus.ZoneFileCheck "<map folder>" [...] */
public final class ZoneFileCheck {
    public static void main(String[] args) throws Exception {
        for (String folder : args) {
            for (int run = 0; run < 3; run++) {
                long t0 = System.nanoTime();
                List<ZoneFile.Rec> recs = ZoneFile.readMap(folder);
                long ms = (System.nanoTime() - t0) / 1_000_000;
                if (run < 2) { System.out.println("run " + run + ": " + recs.size() + " zones in " + ms + " ms"); continue; }
                Map<String, Integer> kinds = new TreeMap<>();
                int geo = 0, props = 0;
                for (ZoneFile.Rec r : recs) {
                    kinds.merge(r.type, 1, Integer::sum);
                    if (r.geometry != null) geo++;
                    if (r.properties != null) props++;
                }
                System.out.println(new File(folder).getName() + ": " + recs.size() + " zones in " + ms + " ms; "
                        + geo + " with geometry, " + props + " with properties");
                System.out.println("  " + kinds);
                if (!recs.isEmpty()) {
                    ZoneFile.Rec r = recs.get(0);
                    System.out.println("  first: " + r.type + " " + r.name + " " + r.x + "," + r.y + "," + r.z + " " + r.w + "x" + r.h + " " + r.properties);
                }
            }
        }
    }
}
