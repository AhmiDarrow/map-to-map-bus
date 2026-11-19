package maptomapbus;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Offline check of the ride screen: runs the Java scene for a few simulated
 * seconds and writes one frame at a screen size, scaled as the game does
 * (smooth filtering, the art's shape kept) with the HUD from
 * {@link RideScreen#drawHud}, to a PNG. No game needed.
 *
 *   java -cp <classes> maptomapbus.RenderPreview <glyph file> <out.png> [seconds] [line] [hour] [ride dir] [WxH]
 *
 * Weather by system property: -Drain=0..1 -Dsnow=0..1 -Dcover=0..1.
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
        weather(s);
        s.rng.setSeed(7);
        for (double t = 0; t < secs; t += 1 / 30.0) s.update(1 / 30.0);
        s.render();
        int sw = 1920, sh = 1080;
        if (a.length > 6) { String[] wh = a[6].split("x"); sw = Integer.parseInt(wh[0]); sh = Integer.parseInt(wh[1]); }
        BufferedImage img = screen(s, sw, sh);
        PixelFont.Sink sink = sink(img);
        RideScreen.drawHud(font, sink, sw, sh, 1f, "NOW BOARDING", "Riding the " + line, "To Louisville, KY",
                "On the road to Louisville  42 miles to go", "Fares from one dollar. Seats from none.", 0.41f);
        ImageIO.write(img, "png", new File(a[1]));
        System.out.println("wrote " + a[1]);
    }

    static void weather(Scene s) {
        String r = System.getProperty("rain"), sn = System.getProperty("snow"), c = System.getProperty("cover");
        if (r != null) { s.rainTarget = Double.parseDouble(r); s.rain = s.rainTarget; }
        if (sn != null) { s.snowTarget = Double.parseDouble(sn); s.snow = s.snowTarget; if (r == null) { s.rainTarget = 0; s.rain = 0; } }
        if (c != null) s.snowCover = Double.parseDouble(c);
    }

    /** The scene on a screen of sw x sh, as RideScreen.drawAsTexture places it. */
    static BufferedImage screen(Scene s, int sw, int sh) {
        BufferedImage art = new BufferedImage(Scene.BW, Scene.BH, BufferedImage.TYPE_INT_RGB);
        art.setRGB(0, 0, Scene.BW, Scene.BH, s.buf, 0, Scene.BW);
        BufferedImage img = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(new java.awt.Color(0x050505));
        g.fillRect(0, 0, sw, sh);
        float fit = Math.min(sw / (float) Scene.BW, sh / (float) Scene.BH);
        float cover = Math.max(sw / (float) Scene.BW, sh / (float) Scene.BH);
        float k = Math.min(cover, fit * 1.12f);
        float dw = Scene.BW * k, dh = Scene.BH * k;
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(art, Math.round((sw - dw) / 2), Math.round((sh - dh) / 2), Math.round(dw), Math.round(dh), null);
        g.dispose();
        return img;
    }

    static PixelFont.Sink sink(BufferedImage img) {
        int sw = img.getWidth(), sh = img.getHeight();
        return (x, y, w, h, rgb, al) -> {
            for (int yy = Math.max(0, y); yy < Math.min(sh, y + h); yy++)
                for (int xx = Math.max(0, x); xx < Math.min(sw, x + w); xx++)
                    img.setRGB(xx, yy, Scene.mixRaw(img.getRGB(xx, yy) & 0xffffff, rgb, al));
        };
    }
}
