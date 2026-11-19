package maptomapbus;

import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Offline check of the ride screen's motion: writes frames of the scene at
 * 30 fps (the scene's own 720x405) as numbered PNGs, to be strung together.
 *
 *   java -cp <classes> maptomapbus.ClipPreview <out dir> <seconds> [line] [hour] [skip] [ride dir] [cross] [steer]
 *
 * With "cross", the clip is a whole ride between maps: town, country, town.
 * Weather by system property (-Drain, -Dsnow, -Dcover, as RenderPreview);
 * -Dfps=60 for frames at 60 a second, as the game shows them; -Dmaul=true
 * to pass the rare roadside attack.
 */
public final class ClipPreview {
    public static void main(String[] a) throws Exception {
        File out = new File(a[0]);
        out.mkdirs();
        double secs = Double.parseDouble(a[1]);
        String line = a.length > 2 ? a[2] : "Megabust";
        Scene s = new Scene();
        s.liv = Scene.livery(line);
        s.sky = Scene.skyForHour(a.length > 3 ? Double.parseDouble(a[3]) : 19.5);
        s.bus = Scene.loadBus(new File(a.length > 5 ? a[5] : "MapToMapBus/42/media/MapToMapBus/ride"), line);
        RenderPreview.weather(s);
        if (Boolean.getBoolean("maul")) Scene.MAUL_CHANCE = 1;   // -Dmaul=true: this clip passes one
        s.rng.setSeed(11);
        int fps = Integer.getInteger("fps", 30);
        s.crossMap = a.length > 6 && a[6].equals("cross");
        double skip = a.length > 4 ? Double.parseDouble(a[4]) : 2;
        for (double t = 0; t < skip; t += 1 / 30.0) s.update(1 / 30.0);
        BufferedImage img = new BufferedImage(Scene.BW, Scene.BH, BufferedImage.TYPE_INT_RGB);
        int n = (int) Math.round(secs * fps);
        for (int i = 0; i < n; i++) {
            s.journey = (double) i / n;
            if (a.length > 7 && a[7].equals("steer")) {
                // Someone at the wheel from 4 s to 12 s: weaving up and down the road.
                double t = i / (double) fps;
                s.steer = t > 4 && t < 12 ? (Math.sin(t * 1.7) > 0.3 ? 1 : Math.sin(t * 1.7) < -0.3 ? -1 : 0) : 0;
            }
            s.update(1.0 / fps);
            s.render();
            img.setRGB(0, 0, Scene.BW, Scene.BH, s.buf, 0, Scene.BW);
            ImageIO.write(img, "png", new File(out, String.format("f%04d.png", i)));
        }
        System.out.println("wrote " + n + " frames to " + out);
    }
}
