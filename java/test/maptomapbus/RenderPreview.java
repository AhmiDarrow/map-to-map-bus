package maptomapbus;

import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Offline check of the ride screen: runs the Java scene for a few simulated
 * seconds and writes one 1920x1080 frame, with the HUD in Ahmi Pixel laid out
 * as RideScreen.hud does, to a PNG. No game needed.
 *
 *   java -cp <classes> maptomapbus.RenderPreview <glyph file> <out.png> [seconds] [line] [hour]
 */
public final class RenderPreview {
    public static void main(String[] a) throws Exception {
        PixelFont font = PixelFont.load(new File(a[0]));
        double secs = a.length > 2 ? Double.parseDouble(a[2]) : 9;
        Scene s = new Scene();
        String line = a.length > 3 ? a[3] : "Megabust";
        s.liv = Scene.livery(line);
        s.bus = Scene.loadBus(new File(a.length > 5 ? a[5] : "MapToMapBus/42/media/MapToMapBus/ride"), line);
        if (s.bus == null) System.out.println("no bus sprites found");
        s.sky = Scene.skyForHour(a.length > 4 ? Double.parseDouble(a[4]) : 19.5);
        s.rng.setSeed(7);
        for (double t = 0; t < secs; t += 1 / 30.0) s.update(1 / 30.0);
        s.render();
        int sw = 1920, sh = 1080;
        BufferedImage img = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < sh; y++) for (int x = 0; x < sw; x++) img.setRGB(x, y, s.buf[(y * Scene.BH / sh) * Scene.BW + x * Scene.BW / sw]);
        PixelFont.Sink sink = (x, y, w, h, rgb, al) -> {
            for (int yy = Math.max(0, y); yy < Math.min(sh, y + h); yy++)
                for (int xx = Math.max(0, x); xx < Math.min(sw, x + w); xx++)
                    img.setRGB(xx, yy, Scene.mixRaw(img.getRGB(xx, yy) & 0xffffff, rgb, al));
        };
        int u = sh / 270, margin = 9 * u, y = margin;
        font.draw(sink, "NOW BOARDING", margin, y, u * 3 / 4, 0xa8a8a0, 1, false, true);
        y += 8 * (u * 3 / 4) + 2 * u;
        int tpx = u * 3 / 2;
        font.draw(sink, "Riding the " + line, margin, y, tpx, 0xb5241f, 1, true, true);
        y += 9 * tpx;
        font.draw(sink, "To Louisville, KY", margin, y, u, 0xe6e6df, 1, false, true);
        int barW = sw * 46 / 100, barH = 2 * u, barX = (sw - barW) / 2, barY = sh - 18 * u;
        String stage = "Packing the luggage (6214 of 9870)";
        font.draw(sink, stage, (sw - font.width(stage, u, false)) / 2, barY - 11 * u, u, 0xecece6, 1, false, true);
        sink.rect(barX, barY, barW, barH, 0x2a2a28, 0.85f);
        sink.rect(barX, barY, barW * 41 / 100, barH, 0xe2e2da, 1);
        String motto = "Fares from one dollar. Seats from none.";
        int mpx = u * 3 / 4;
        font.draw(sink, motto, (sw - font.width(motto, mpx, false)) / 2, barY + barH + 5 * u, mpx, 0x9d9d95, 1, false, true);
        ImageIO.write(img, "png", new File(a[1]));
        System.out.println("wrote " + a[1]);
    }
}
