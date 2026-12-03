package maptomapbus;

/** Checks the live import filter without running the game. */
public final class ZoneBoundsCheck {
    public static void main(String[] args) {
        ZoneImport.ImportBounds mounted = ZoneImport.ImportBounds.fromCells(238, 256, 242, 260);
        require(mounted.intersects(61_440, 66_000, 61_460, 66_100), "zone in a relocated cell should stay");
        require(!mounted.intersects(65_940, 66_000, 65_960, 66_100), "zone beyond the mounted map should be skipped");
        ZoneImport.ImportBounds bounds = new ZoneImport.ImportBounds(100, 100, 300, 300);
        ZoneFile.Rec zone = new ZoneFile.Rec();
        zone.x = 280;
        zone.y = 180;
        zone.w = 40;
        zone.h = 40;
        require(bounds.intersects(zone), "rectangle crossing the edge should stay");
        zone.x = 310;
        require(!bounds.intersects(zone), "rectangle wholly outside should be skipped");
        zone.geometry = "polyline";
        zone.points = new int[] { 307, 150, 320, 200 };
        require(!bounds.intersects(zone), "off-grid centreline should be skipped");
        zone.lineWidth = 16.0;
        require(bounds.intersects(zone), "wide line reaching the edge should stay");
        zone.lineWidth = null;
        zone.points = new int[] { 90, 180, 350, 180 };
        require(bounds.intersects(zone), "line crossing the grid should stay");
        System.out.println("Zone bounds checks passed");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
