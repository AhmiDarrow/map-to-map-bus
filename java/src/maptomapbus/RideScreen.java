package maptomapbus;

import java.io.File;
import java.lang.reflect.Method;
import java.util.function.Consumer;

/**
 * The ride screen: from boarding to arrival, the scene (see {@link Scene}) and
 * the ride's text in Ahmi Pixel cover the whole screen, with a progress bar.
 *
 * It is painted, opaque, at the end of every frame the game draws
 * (Core.EndFrameUI), so the game keeps running behind it: the map is mounted
 * on other threads and the commit is short (see {@link LiveMount}). The screen
 * stays up at least the ride's minimum length; the bar follows travel time but
 * never runs ahead of the mount. A failed ride fades at once. Lua asks
 * {@link #up()} so the rider stays protected until the screen is gone.
 * Everything runs on the game thread and only records draw commands.
 */
public final class RideScreen {
    private RideScreen() {}

    public static volatile boolean armed;
    private static Scene scene;
    private static PixelFont font;
    private static String lineName = "", motto = "", from = "", dest = "", stop = "";
    private static long startMs, lastUpdateNs, fadeOutStartMs;
    private static double startHour, tripHours;
    private static long minMs = 30000;
    private static volatile boolean endRequested, failed;
    private static float shown;          // progress drawn, eased toward the target
    private static Method renderi, getScreenWidth, getScreenHeight;
    private static Object spriteRenderer, core;
    // The frame as one texture: filled here, uploaded on the render thread,
    // drawn with one call (smooth filtering for a soft, TV-like scale-up).
    // Three buffers in turn, so the one being uploaded is never the one filled.
    private static Object frameTex;
    private static Method renderTex, setData, queueOnRender;
    private static java.nio.ByteBuffer[] frames;
    private static int frameIdx, texHW, texHH;
    private static boolean texFailed;

    /** Start the ride screen. Its words are passed in now, in the player's language. */
    static void begin(String lineId, String line, String lineMotto, String fromName, String destName, String stopName,
                      double hour, double trip, double minSeconds) {
        try {
            if (font == null) font = PixelFont.load(Game.modFile("media/MapToMapBus/AhmiPixel/ahmi-pixel.txt"));
        } catch (Throwable t) {
            Log.error("loading Ahmi Pixel; the ride screen shows no text", t);
        }
        scene = new Scene();
        scene.liv = Scene.livery(lineId);
        try {
            scene.bus = Scene.loadBus(Game.modFile("media/MapToMapBus/ride/bus.txt").getParentFile(), lineId);
            if (scene.bus == null) Log.info("ride screen: no bus sprites for " + lineId + "; drawing a plain bus");
        } catch (Throwable t) {
            Log.error("loading the ride screen's bus sprites", t);
        }
        scene.sky = Scene.skyForHour(hour);
        lineName = nz(line); motto = nz(lineMotto); from = nz(fromName); dest = nz(destName); stop = nz(stopName);
        startHour = hour;
        tripHours = Math.max(0, trip);
        minMs = (long) (Math.max(0, minSeconds) * 1000);
        endRequested = false;
        note = null;
        failed = false;
        startMs = System.currentTimeMillis();
        lastUpdateNs = System.nanoTime();
        fadeOutStartMs = 0;
        shown = 0;
        armed = true;
        Log.info("ride screen up: " + lineName + " to " + dest);
    }

    /** The ride is over: fade once it has lasted its minimum, or at once when it failed. */
    /** The rider's keys: -1 up, +1 down, 0 none. */
    static void steer(int dir) {
        if (scene != null) scene.steer = Integer.signum(dir);
    }

    /** A line shown in place of the trip's stage, e.g. while the stop is made safe on arrival. */
    static volatile String note;

    static void note(String text) {
        note = text == null || text.isEmpty() ? null : text;
    }

    static void end(boolean rideFailed) {
        if (!armed) return;
        failed = rideFailed;
        endRequested = true;
        if (rideFailed && fadeOutStartMs == 0) fadeOutStartMs = System.currentTimeMillis();
    }

    /** True while any of the screen is still drawn. */
    static boolean up() {
        return armed;
    }

    /** The world is ending (quit to menu): drop the screen without a trace. */
    public static void reset() {
        armed = false;
        scene = null;
    }

    /** The ride goes to another map: the road runs out of town, across country, into town. */
    static void crossMap(boolean yes) {
        if (scene != null) scene.crossMap = yes;
    }

    /** How far along the trip the screen shows: by time, never ahead of the mount. */
    static float travel() {
        long elapsed = System.currentTimeMillis() - startMs;
        float byTime = minMs <= 0 ? 1f : Math.min(1f, elapsed / (float) minMs);
        if (endRequested) return byTime;
        return Math.min(byTime, 0.05f + 0.9f * LiveMount.progress());
    }

    // ---------- hook

    /** OnEnter of Core.EndFrameUI: paint over the frame the game just drew. */
    public static void onEndFrameUI() {
        if (!armed) return;
        try {
            paint();
        } catch (Throwable t) {
            armed = false;
            Log.error("ride screen stopped", t);
        }
    }

    // ---------- drawing

    private static void rect(int x, int y, int w, int h, int rgb, float a) {
        try {
            renderi.invoke(spriteRenderer, null, x, y, w, h,
                    ((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, a, null);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static void paint() throws Exception {
        if (renderi == null) {
            spriteRenderer = Game.getStatic("zombie.core.SpriteRenderer", "instance");
            renderi = spriteRenderer.getClass().getMethod("renderi", Game.cls("zombie.core.textures.Texture"), int.class,
                    int.class, int.class, int.class, float.class, float.class, float.class, float.class, Consumer.class);
            core = Game.callStatic("zombie.core.Core", "getInstance", new Class<?>[0]);
            getScreenWidth = core.getClass().getMethod("getScreenWidth");
            getScreenHeight = core.getClass().getMethod("getScreenHeight");
        }
        int sw = (Integer) getScreenWidth.invoke(core);
        int sh = (Integer) getScreenHeight.invoke(core);
        long now = System.currentTimeMillis();
        float alpha = 1f;
        if (now - startMs < 600) alpha = (now - startMs) / 600f;
        if (endRequested && fadeOutStartMs == 0 && now - startMs >= minMs) fadeOutStartMs = now;
        if (fadeOutStartMs > 0) {
            alpha = Math.min(alpha, 1f - (now - fadeOutStartMs) / 900f);
            if (alpha <= 0) {
                armed = false;
                Log.info("ride screen down after " + (now - startMs) / 1000 + " s" + (failed ? " (ride failed)" : ""));
                return;
            }
        }
        if (now - startMs > 20 * 60 * 1000) { armed = false; Log.info("ride screen gave up after 20 minutes"); return; }

        // The scene moves at most 60 times a second; a faster screen shows the
        // last frame again (the art is 240 x 135, 60 is as smooth as it gets).
        long ns = System.nanoTime();
        boolean fresh = ns - lastUpdateNs >= 16_000_000L || lastUpdateNs == 0;
        if (fresh) {
            double dt = Math.min(0.1, (ns - lastUpdateNs) / 1e9);
            lastUpdateNs = ns;
            scene.journey = travel();
            scene.sky = Scene.skyForHour(startHour + tripHours * travel());   // the trip's hours, time-lapsed
            scene.update(dt);
            scene.render();
        }

        if (!texFailed) {
            try {
                drawAsTexture(sw, sh, alpha, fresh || frameTex == null);
                hud(sw, sh, alpha);
                return;
            } catch (Throwable t) {
                texFailed = true;
                Log.error("ride screen texture; drawing it in rectangles instead", t);
            }
        }
        // Fallback: runs of one colour as rectangles.
        int[] b = scene.buf;
        for (int y = 0; y < Scene.BH; y++) {
            int py0 = y * sh / Scene.BH, py1 = (y + 1) * sh / Scene.BH;
            int row = y * Scene.BW, x = 0;
            while (x < Scene.BW) {
                int c = b[row + x], run = x + 1;
                while (run < Scene.BW && b[row + run] == c) run++;
                int px0 = x * sw / Scene.BW, px1 = run * sw / Scene.BW;
                rect(px0, py0, px1 - px0, py1 - py0, c, alpha);
                x = run;
            }
        }
        hud(sw, sh, alpha);
    }

    private static java.nio.IntBuffer[] frameInts;
    private static int[] rowPixels;

    private static void drawAsTexture(int sw, int sh, float alpha, boolean upload) throws Exception {
        if (frameTex == null) {
            Class<?> texCls = Game.cls("zombie.core.textures.Texture");
            // flags 0: smooth filtering both ways.
            frameTex = texCls.getConstructor(int.class, int.class, int.class).newInstance(Scene.BW, Scene.BH, 0);
            texHW = (Integer) texCls.getMethod("getWidthHW").invoke(frameTex);
            texHH = (Integer) texCls.getMethod("getHeightHW").invoke(frameTex);
            setData = texCls.getMethod("setData", java.nio.ByteBuffer.class);
            renderTex = spriteRenderer.getClass().getMethod("render", texCls, float.class, float.class, float.class,
                    float.class, float.class, float.class, float.class, float.class, Consumer.class);
            queueOnRender = Game.cls("zombie.core.opengl.RenderThread").getMethod("queueInvokeOnRenderContext", Runnable.class);
            frames = new java.nio.ByteBuffer[3];
            frameInts = new java.nio.IntBuffer[3];
            for (int i = 0; i < 3; i++) {
                frames[i] = java.nio.ByteBuffer.allocateDirect(texHW * texHH * 4).order(java.nio.ByteOrder.nativeOrder());
                frameInts[i] = frames[i].asIntBuffer();
            }
            rowPixels = new int[Scene.BW];
            Log.info("ride screen: " + Scene.BW + "x" + Scene.BH + " frame in a " + texHW + "x" + texHH + " texture");
        }
        final Object tex = frameTex;
        if (upload) {
            java.nio.ByteBuffer fb = frames[frameIdx];
            java.nio.IntBuffer ib = frameInts[frameIdx];
            frameIdx = (frameIdx + 1) % frames.length;
            // RGBA bytes: as a native int that's A<<24|B<<16|G<<8|R on little-endian, R<<24|G<<16|B<<8|A on big.
            boolean little = java.nio.ByteOrder.nativeOrder() == java.nio.ByteOrder.LITTLE_ENDIAN;
            int[] b = scene.buf, row = rowPixels;
            for (int y = 0; y < Scene.BH; y++) {
                int at = y * Scene.BW;
                for (int x = 0; x < Scene.BW; x++) {
                    int c = b[at + x];
                    row[x] = little ? 0xFF000000 | (c & 0xFF) << 16 | (c & 0xFF00) | (c >>> 16 & 0xFF)
                            : (c & 0xFFFFFF) << 8 | 0xFF;
                }
                ib.position(y * texHW);
                ib.put(row, 0, Scene.BW);
            }
            final java.nio.ByteBuffer data = fb;
            queueOnRender.invoke(null, (Runnable) () -> {
                try {
                    data.position(0).limit(texHW * texHH * 4);
                    setData.invoke(tex, data);
                } catch (Throwable t) {
                    texFailed = true;
                }
            });
        }
        renderTex.invoke(spriteRenderer, tex, 0f, 0f, (float) sw, (float) sh, 1f, 1f, 1f, alpha, null);
    }

    // The screen's words, in the player's language (IG_UI.json, set from Lua by
    // Api.rideWords); %1 and %2 are filled in. English until then.
    static volatile String[] words = {
        "NOW BOARDING", "Riding the %1", "To %1", "Boarding at %1", "On the road to %1", "Pulling into %1",
        "The bus turned back", "%1 h %2 min to go", "%1 min to go",
    };
    static final int W_NOW = 0, W_RIDING = 1, W_TO = 2, W_BOARDING = 3, W_ROAD = 4, W_PULLING = 5, W_BACK = 6,
            W_LEFT_H = 7, W_LEFT_M = 8;

    static void setWords(String[] w) {
        if (w == null || w.length != words.length) return;
        String[] next = words.clone();
        for (int i = 0; i < w.length; i++) if (w[i] != null && !w[i].isEmpty()) next[i] = w[i];
        words = next;
    }

    private static final java.util.regex.Pattern[] ARG = {
        java.util.regex.Pattern.compile("%1(\\$[sdf])?"), java.util.regex.Pattern.compile("%2(\\$[sdf])?"),
    };

    private static String word(int i, Object... args) {
        String s = words[i];
        // The game's getText hands strings back with Java format markers ("%1$s"),
        // the English defaults here use plain "%1": fill both.
        for (int k = 0; k < args.length && k < ARG.length; k++) {
            s = ARG[k].matcher(s).replaceAll(java.util.regex.Matcher.quoteReplacement(String.valueOf(args[k])));
        }
        return s;
    }

    private static void hud(int sw, int sh, float a) {
        if (font == null) return;
        int u = Math.max(1, sh / 270);           // 4 at 1080p
        int margin = 9 * u;
        PixelFont.Sink sink = RideScreen::rect;
        int y = margin;
        int kpx = Math.max(1, u * 3 / 4);
        font.draw(sink, word(W_NOW), margin, y, kpx, 0xa8a8a0, a, false, true);
        y += 8 * kpx + 2 * u;
        int tpx = Math.max(2, u * 3 / 2);
        font.draw(sink, word(W_RIDING, lineName), margin, y, tpx, 0xb5241f, a, true, true);
        y += 9 * tpx;
        font.draw(sink, word(W_TO, dest), margin, y, u, 0xe6e6df, a, false, true);

        shown += (travel() - shown) * 0.15f;
        int barW = sw * 46 / 100, barH = Math.max(2, u * 2);
        int barX = (sw - barW) / 2, barY = sh - 18 * u;
        String stage = stageText();
        font.draw(sink, stage, (sw - font.width(stage, u, false)) / 2, barY - 11 * u, u, 0xecece6, a, false, true);
        rect(barX, barY, barW, barH, 0x2a2a28, a * 0.85f);
        rect(barX, barY, Math.round(barW * Math.min(1f, shown)), barH, 0xe2e2da, a);
        font.draw(sink, motto, (sw - font.width(motto, kpx, false)) / 2, barY + barH + 5 * u, kpx, 0x9d9d95, a, false, true);
    }

    static String stageText() {
        if (failed) return word(W_BACK);
        // The note (the stop being made safe) only once the ride's time is up and
        // the screen is held for it; until then the usual stages and time to go.
        if (note != null && System.currentTimeMillis() - startMs >= minMs) return note;
        float t = travel();
        if (t < 0.08f) return word(W_BOARDING, from);
        if (t >= 0.97f) return word(W_PULLING, stop);
        if (!endRequested) return word(W_ROAD, dest);
        double left = tripHours * (1 - t);
        int h = (int) left, m = (int) Math.round((left - h) * 60);
        if (m == 60) { h++; m = 0; }
        return word(W_ROAD, dest) + "  " + (h > 0 ? word(W_LEFT_H, h, m) : word(W_LEFT_M, m));
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
