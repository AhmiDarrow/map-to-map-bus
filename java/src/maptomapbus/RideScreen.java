package maptomapbus;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.concurrent.locks.LockSupport;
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
 *
 * The scene is stepped, drawn and turned into texture bytes on its own thread
 * (see {@link #startProducer}), one frame for each frame the game draws: the
 * game's thread only hands over the newest finished frame and the HUD. While
 * the game stalls (it is loading the destination), the scene thread waits too,
 * leaving the CPU to the load, and picks up where the clock says on the next
 * frame.
 */
public final class RideScreen {
    private RideScreen() {}

    public static volatile boolean armed;
    private static volatile Scene scene;

    // ---------- timings
    static final int FADE_IN_MS = 700, FADE_OUT_MS = 1000, HUD_DELAY_MS = 250, HUD_FADE_MS = 550;

    private static PixelFont font;
    private static volatile String lineName = "", motto = "", from = "", dest = "", stop = "";
    private static volatile long startMs;
    private static long fadeOutStartMs, lastPaintNs;
    private static volatile double startHour, tripHours;
    /** The ride's length in miles (set by Api.rideMiles after rideBegin); 0 shows no distance. */
    static volatile double tripMiles;

    static void miles(double m) {
        tripMiles = Math.max(0, m);
    }
    /** On a server: the sky follows the game clock rather than time-lapsing the trip. */
    private static volatile boolean liveClock;
    /** Read on the game thread (the game's objects aren't for other threads), handed to the scene thread. */
    private static volatile double gameHour = -1, gameRain = -1, gameSnow, gameCover;
    private static long lastWeatherMs;
    private static Method timeOfDay;
    private static long minMs = 30000;
    private static volatile boolean endRequested, failed;
    private static float shown;          // progress drawn, eased toward the target

    /** The game's hour now (0..24); fallback if it can't tell. */
    static double liveHour(double fallback) {
        try {
            Object gt = Game.callStatic("zombie.GameTime", "getInstance", new Class<?>[0]);
            if (timeOfDay == null) timeOfDay = gt.getClass().getMethod("getTimeOfDay");
            return ((Number) timeOfDay.invoke(gt)).doubleValue();
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static Method precip, isSnow, snowStrength;

    /**
     * The weather outside now, into gameRain, gameSnow (how hard it falls,
     * 0..1) and gameCover (snow on the ground, 0..1). Left alone if the game
     * can't tell: the scene's own roll of the dice stands.
     */
    static void readWeather() {
        try {
            Object cm = Game.callStatic("zombie.iso.weather.ClimateManager", "getInstance", new Class<?>[0]);
            if (precip == null) {
                precip = cm.getClass().getMethod("getPrecipitationIntensity");
                isSnow = cm.getClass().getMethod("getPrecipitationIsSnow");
            }
            float p = ((Number) precip.invoke(cm)).floatValue();
            boolean snowing = (Boolean) isSnow.invoke(cm);
            double fall = p < 0.05f ? 0 : Math.min(1, 0.4 + p * 0.6);
            gameRain = snowing ? 0 : fall;
            gameSnow = snowing ? fall : 0;
            double cover = 0;
            try {
                if (snowStrength == null) snowStrength = cm.getClass().getMethod("getSnowStrength");
                cover = ((Number) snowStrength.invoke(cm)).doubleValue();
            } catch (Throwable ignored) { }
            gameCover = Math.max(0, Math.min(1, Math.max(cover, snowing ? fall * 0.6 : 0)));
        } catch (Throwable t) {
            // keep what we had
        }
    }

    /** Start the ride screen. Its words are passed in now, in the player's language. */
    static void begin(String lineId, String line, String lineMotto, String fromName, String destName, String stopName,
                      double hour, double trip, double minSeconds) {
        try {
            if (font == null) font = PixelFont.load(Game.modFile("media/MapToMapBus/AhmiPixel/ahmi-pixel.txt"));
        } catch (Throwable t) {
            Log.error("loading Ahmi Pixel; the ride screen shows no text", t);
        }
        stopProducer();
        Scene sc = new Scene();
        sc.liv = Scene.livery(lineId);
        try {
            sc.bus = Scene.loadBus(Game.modFile("media/MapToMapBus/ride/bus.txt").getParentFile(), lineId);
            if (sc.bus == null) Log.info("ride screen: no bus sprites for " + lineId + "; drawing a plain bus");
        } catch (Throwable t) {
            Log.error("loading the ride screen's bus sprites", t);
        }
        // On a server the clock doesn't move for a ride: the sky shows the game's
        // own time as it goes by. In single player the trip's hours time-lapse.
        liveClock = Game.isMultiplayer();
        gameHour = liveClock ? liveHour(hour) : -1;
        sc.sky = Scene.skyForHour(liveClock ? gameHour : hour);
        // The weather is the game's own (rain or snow as hard as it is outside), not a roll of the dice.
        gameRain = -1; gameSnow = 0; gameCover = 0;
        readWeather();
        sc.rainTarget = gameRain;
        if (gameRain >= 0) sc.rain = gameRain;
        sc.snowTarget = gameSnow;
        sc.snow = gameSnow;
        sc.snowCover = gameCover;
        lastWeatherMs = System.currentTimeMillis();
        lineName = nz(line); motto = nz(lineMotto); from = nz(fromName); dest = nz(destName); stop = nz(stopName);
        startHour = hour;
        tripHours = Math.max(0, trip);
        tripMiles = 0;   // until Api.rideMiles says
        minMs = (long) (Math.max(0, minSeconds) * 1000);
        endRequested = false;
        note = null;
        held = false;
        failed = false;
        startMs = System.currentTimeMillis();
        lastPaintNs = 0;
        fadeOutStartMs = 0;
        shown = 0;
        hasFrame = false;
        fallbackPace = null;
        synchronized (poolLock) {
            ready = -1;
            shownSeq = readySeq;
            java.util.Arrays.fill(busy, 0);
        }
        scene = sc;
        uiDirect(true);
        armed = true;
        Log.info("ride screen up: " + lineName + " to " + dest);
    }

    /** The rider's keys: -1 up, +1 down, 0 none. */
    static void steer(int dir) {
        Scene sc = scene;
        if (sc != null) sc.steer = Integer.signum(dir);
    }

    /** A line shown in place of the trip's stage, e.g. while the stop is made safe on arrival. */
    static volatile String note;

    static void note(String text) {
        note = text == null || text.isEmpty() ? null : text;
    }

    /** Waiting at the stop for passengers (true), or pulling away (false): the trip's time starts then. */
    static volatile boolean held;

    static void hold(boolean on) {
        // Pulling away: the trip's time starts now; the screen is long since faded in.
        if (held && !on) startMs = System.currentTimeMillis() - FADE_IN_MS - HUD_DELAY_MS - HUD_FADE_MS;
        held = on;
        Scene sc = scene;
        if (sc != null) sc.parked = on;
    }

    /** The ride is over: fade once it has lasted its minimum, or at once when it failed. */
    static void end(boolean rideFailed) {
        if (!armed) return;
        failed = rideFailed;
        endRequested = true;
        if (rideFailed && fadeOutStartMs == 0) fadeOutStartMs = System.currentTimeMillis();
    }

    // ---------- the game's offscreen UI layer
    //
    // With "render UI offscreen" on (the default), the game draws its UI into
    // a texture only some frames a second (uiRenderFPS, e.g. 20) and lays that
    // texture over every frame. Painted from EndFrameUI, the ride screen would
    // land in that layer: it would move at the UI's rate, and where it is
    // translucent (the text's backing) the layer is see-through, so the world
    // flickers through. While the screen is up the UI is drawn straight to the
    // screen instead; the player's setting comes back when it goes down.

    private static Boolean savedUiFbo;

    private static void uiDirect(boolean on) {
        try {
            java.lang.reflect.Field f = Game.cls("zombie.ui.UIManager").getField("useUiFbo");
            if (on) {
                if (savedUiFbo == null) savedUiFbo = f.getBoolean(null);
                f.setBoolean(null, false);
            } else if (savedUiFbo != null) {
                f.setBoolean(null, savedUiFbo);
                savedUiFbo = null;
            }
        } catch (Throwable t) {
            Log.error("ride screen: switching the offscreen UI layer " + (on ? "off" : "back"), t);
        }
    }

    /** The screen is gone: stop the scene thread, give the UI its layer back. */
    private static void down() {
        armed = false;
        stopProducer();
        uiDirect(false);
    }

    /** True while any of the screen is still drawn. */
    static boolean up() {
        return armed;
    }

    /** The world is ending (quit to menu): drop the screen without a trace. */
    public static void reset() {
        down();
        scene = null;
    }

    /** The ride goes to another map: the road runs out of town, across country, into town. */
    static void crossMap(boolean yes) {
        Scene sc = scene;
        if (sc != null) sc.crossMap = yes;
    }

    /** How far along the trip the screen shows: by time, never ahead of the mount. */
    static float travel() {
        long elapsed = System.currentTimeMillis() - startMs;
        if (held) return 0f;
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
            down();
            Log.error("ride screen stopped", t);
        }
    }

    // ---------- the scene thread
    //
    // The game's thread asks for a frame each time it draws one (requestNs) and
    // shows the newest frame finished. The scene thread steps the scene by the
    // time between those asks (eased, so a jittery frame time doesn't make the
    // road judder), draws it, and writes it straight into a texture buffer. The
    // buffers are a small pool: one being written, the newest finished one, and
    // those still queued for upload on the render thread, which are never
    // touched until uploaded.

    private static final Object poolLock = new Object();
    private static final int POOL = 4;
    private static ByteBuffer[] pool;
    private static IntBuffer[] poolInts;
    private static final int[] busy = new int[POOL];
    private static int ready = -1;
    private static long readySeq, shownSeq;
    private static volatile long requestNs;
    private static volatile Thread producer;
    private static volatile int producerGen;
    /** True once a frame has gone to the texture: until then nothing is drawn. */
    private static boolean hasFrame;

    /** Pacing: the eased step, and scene time still owed after a long frame. */
    static final class Pacer {
        double smoothDt = 1 / 60.0, owed;
        long last;

        /** The step for a frame asked for at ns. */
        double next(long ns) {
            if (last == 0) { last = ns; return 1 / 60.0; }
            double raw = Math.min(0.1, Math.max(0, (ns - last) / 1e9));   // a long stall: carry on, don't leap
            last = ns;
            owed += raw;
            smoothDt += (raw - smoothDt) * 0.1;
            double dt = Math.min(owed, Math.max(smoothDt, 1 / 240.0) * (owed > 0.1 ? 1.5 : 1.0));
            owed -= dt;
            if (owed > 0.25) owed = 0.25;
            return dt;
        }
    }

    private static void stopProducer() {
        producerGen++;
        Thread t = producer;
        producer = null;
        if (t != null) { retired = t; LockSupport.unpark(t); }
    }

    /** The last scene thread stopped: the game thread steps a scene only once it has finished. */
    private static volatile Thread retired;

    private static boolean sceneFree() {
        Thread r = retired;
        return r == null || !r.isAlive();
    }

    /** The scene thread's body: a class, not a lambda, so it reads plainly in a stack trace. */
    private static final class Producer implements Runnable {
        final Scene sc;
        final int gen;

        Producer(Scene sc, int gen) { this.sc = sc; this.gen = gen; }

        @Override
        public void run() {
            Pacer pace = new Pacer();
            long done = 0;
            try {
                while (gen == producerGen && armed) {
                    long req = requestNs;
                    if (req == done) {   // wait for the game's next frame
                        LockSupport.parkNanos(50_000_000L);
                        continue;
                    }
                    done = req;
                    step(sc, pace.next(req));
                    publish(sc.buf, gen);
                }
            } catch (Throwable e) {
                Log.error("ride screen scene thread; drawing on the game thread instead", e);
                deadFor = sc;
                if (gen == producerGen) producer = null;
            }
        }
    }

    private static void startProducer(Scene sc) {
        try {
            Thread t = new Thread(new Producer(sc, ++producerGen), "MapToMapBus ride scene");
            t.setDaemon(true);
            producer = t;
            t.start();
        } catch (Throwable e) {
            producer = null;
            Log.error("starting the ride screen's scene thread", e);
        }
    }

    /** One step of the scene: its clock, sky and weather, then move and draw. */
    private static void step(Scene sc, double dt) {
        float t = travel();
        sc.journey = t;
        double h = liveClock ? (gameHour >= 0 ? gameHour : startHour)
                : startHour + tripHours * t;   // live on a server; the trip's hours, time-lapsed, alone
        sc.sky = Scene.skyForHour(h);
        sc.rainTarget = gameRain;
        sc.snowTarget = gameSnow;
        sc.snowCover = gameCover;
        sc.update(dt);
        sc.render();
    }

    /** Turn a finished frame into texture bytes in a free buffer, and make it the newest (if still this ride's). */
    private static void publish(int[] src, int gen) {
        int w;
        synchronized (poolLock) {
            w = -1;
            for (int i = 0; i < POOL; i++) if (i != ready && busy[i] == 0) { w = i; break; }
            if (w < 0) return;   // all in use: this frame is dropped, the next one comes soon
            busy[w] = -1;        // being written
        }
        IntBuffer ib = poolInts[w];
        // RGBA bytes: as a native int that's A<<24|B<<16|G<<8|R on little-endian, R<<24|G<<16|B<<8|A on big.
        boolean little = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN;
        int[] row = new int[Scene.BW];
        for (int y = 0; y < Scene.BH; y++) {
            int at = y * Scene.BW;
            for (int x = 0; x < Scene.BW; x++) {
                int c = src[at + x];
                row[x] = little ? 0xFF000000 | (c & 0xFF) << 16 | (c & 0xFF00) | (c >>> 16 & 0xFF)
                        : (c & 0xFFFFFF) << 8 | 0xFF;
            }
            ib.position(y * texHW);
            ib.put(row, 0, Scene.BW);
        }
        synchronized (poolLock) {
            busy[w] = 0;
            if (gen != producerGen) return;   // a stopped thread's last frame: not shown
            ready = w;
            readySeq++;
        }
    }

    /** Upload of one pool buffer on the render thread; frees the buffer after. */
    private static final class Upload implements Runnable {
        final Object tex;
        final int idx;

        Upload(Object tex, int idx) { this.tex = tex; this.idx = idx; }

        @Override
        public void run() {
            try {
                ByteBuffer data = pool[idx];
                data.position(0).limit(data.capacity());
                setData.invoke(tex, data);
            } catch (Throwable t) {
                texFailed = true;
            } finally {
                synchronized (poolLock) { if (busy[idx] > 0) busy[idx]--; }
            }
        }
    }

    // ---------- drawing

    private static Method renderi, getScreenWidth, getScreenHeight;
    private static Object spriteRenderer, core;
    // The frame as one texture, uploaded on the render thread and drawn with one
    // call (smooth filtering for a soft, TV-like scale-up).
    private static Object frameTex;
    private static Method renderTex, setData, queueOnRender;
    private static int texHW, texHH;
    private static volatile boolean texFailed;

    private static void rect(int x, int y, int w, int h, int rgb, float a) {
        try {
            renderi.invoke(spriteRenderer, null, x, y, w, h,
                    ((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, a, null);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    static float smoothstep(float t) {
        t = Math.max(0f, Math.min(1f, t));
        return t * t * (3 - 2 * t);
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
        long ns = System.nanoTime();
        float frameDt = lastPaintNs == 0 ? 1 / 60f : Math.min(0.1f, (ns - lastPaintNs) / 1e9f);
        lastPaintNs = ns;

        // Fades: the scene eases in over the game, the words a moment after it;
        // at the end the words go first, then the scene eases out onto the world.
        float alpha = smoothstep((now - startMs) / (float) FADE_IN_MS);
        float hudA = smoothstep((now - startMs - HUD_DELAY_MS) / (float) HUD_FADE_MS);
        if (endRequested && fadeOutStartMs == 0 && !held && now - startMs >= minMs) fadeOutStartMs = now;
        if (fadeOutStartMs > 0) {
            float out = (now - fadeOutStartMs) / (float) FADE_OUT_MS;
            alpha = Math.min(alpha, smoothstep(1f - out));
            hudA = Math.min(hudA, smoothstep(1f - out * 1.8f));
            if (out >= 1f) {
                down();
                Log.info("ride screen down after " + (now - startMs) / 1000 + " s" + (failed ? " (ride failed)" : ""));
                return;
            }
        }
        if (now - startMs > 20 * 60 * 1000) {
            down();
            Log.info("ride screen gave up after 20 minutes");
            return;
        }
        Scene sc = scene;
        if (sc == null) return;

        // The game clock and weather, read here on the game thread for the scene thread.
        if (liveClock) gameHour = liveHour(startHour);
        if (now - lastWeatherMs > 3000) {   // a server's weather changes as you ride
            lastWeatherMs = now;
            readWeather();
        }

        if (!texFailed) {
            try {
                drawAsTexture(sc, ns, sw, sh, alpha);
                shown += (travel() - shown) * (1 - (float) Math.exp(-frameDt * 9));
                hud(RideScreen::rect, sw, sh, hudA);
                return;
            } catch (Throwable t) {
                texFailed = true;
                stopProducer();
                Log.error("ride screen texture; drawing it in rectangles instead", t);
            }
        }
        // Fallback: step here, draw runs of one colour as rectangles. An upload can fail on the
        // render thread, which leaves the scene thread running: stop it before stepping here.
        if (producer != null) stopProducer();
        if (!sceneFree()) return;   // the scene thread is finishing its last step
        if (fallbackPace == null) fallbackPace = new Pacer();
        step(sc, fallbackPace.next(ns));
        int[] b = sc.buf;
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
        shown += (travel() - shown) * (1 - (float) Math.exp(-frameDt * 9));
        hud(RideScreen::rect, sw, sh, hudA);
    }

    private static Pacer fallbackPace;

    private static void drawAsTexture(Scene sc, long ns, int sw, int sh, float alpha) throws Exception {
        if (frameTex == null) {
            Class<?> texCls = Game.cls("zombie.core.textures.Texture");
            // flags 0: smooth filtering both ways.
            Object tex = texCls.getConstructor(int.class, int.class, int.class).newInstance(Scene.BW, Scene.BH, 0);
            texHW = (Integer) texCls.getMethod("getWidthHW").invoke(tex);
            texHH = (Integer) texCls.getMethod("getHeightHW").invoke(tex);
            setData = texCls.getMethod("setData", ByteBuffer.class);
            renderTex = spriteRenderer.getClass().getMethod("render", texCls, float.class, float.class, float.class,
                    float.class, float.class, float.class, float.class, float.class, Consumer.class);
            queueOnRender = Game.cls("zombie.core.opengl.RenderThread").getMethod("queueInvokeOnRenderContext", Runnable.class);
            pool = new ByteBuffer[POOL];
            poolInts = new IntBuffer[POOL];
            for (int i = 0; i < POOL; i++) {
                pool[i] = ByteBuffer.allocateDirect(texHW * texHH * 4).order(ByteOrder.nativeOrder());
                poolInts[i] = pool[i].asIntBuffer();
            }
            frameTex = tex;
            Log.info("ride screen: " + Scene.BW + "x" + Scene.BH + " frame in a " + texHW + "x" + texHH + " texture");
        }
        if (producer == null && deadFor != sc && sceneFree()) startProducer(sc);
        // Ask for the next frame, then take the newest finished one.
        requestNs = ns;
        Thread wake = producer;
        if (wake != null) LockSupport.unpark(wake);
        else if (sceneFree()) {   // no scene thread: step and draw here
            if (fallbackPace == null) fallbackPace = new Pacer();
            step(sc, fallbackPace.next(ns));
            publish(sc.buf, producerGen);
        }
        int idx = -1;
        synchronized (poolLock) {
            if (ready >= 0 && readySeq != shownSeq) {
                idx = ready;
                busy[idx]++;
                shownSeq = readySeq;
            }
        }
        if (idx >= 0) {
            queueOnRender.invoke(null, new Upload(frameTex, idx));
            hasFrame = true;
        }
        if (!hasFrame) return;   // the first frame is a moment away
        // Fill the screen keeping the art's shape: crop a little on 16:10 or 4:3,
        // and past that, bars (ultrawide) rather than cutting off the road.
        float fit = Math.min(sw / (float) Scene.BW, sh / (float) Scene.BH);
        float cover = Math.max(sw / (float) Scene.BW, sh / (float) Scene.BH);
        float k = Math.min(cover, fit * 1.12f);
        float dw = Scene.BW * k, dh = Scene.BH * k;
        if (dw < sw - 1 || dh < sh - 1) rect(0, 0, sw, sh, 0x050505, alpha);
        renderTex.invoke(spriteRenderer, frameTex, (sw - dw) / 2f, (sh - dh) / 2f, dw, dh, 1f, 1f, 1f, alpha, null);
    }

    /** The scene whose thread died: for the rest of that ride the game thread draws it itself. */
    private static volatile Scene deadFor;

    // The screen's words, in the player's language (IG_UI.json, set from Lua by
    // Api.rideWords); %1 and %2 are filled in. English until then.
    static volatile String[] words = {
        "NOW BOARDING", "Riding the %1", "To %1", "Boarding at %1", "On the road to %1", "Pulling into %1",
        "The bus turned back", "%1 h %2 min to go", "%1 miles to go",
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

    /** The last fill of each word: the HUD asks for the same text every frame. */
    private static final java.util.Map<Integer, Object[]> wordMemo = new java.util.concurrent.ConcurrentHashMap<>();

    static String word(int i, Object... args) {
        String s = words[i];
        Object[] memo = wordMemo.get(i);
        if (memo != null && memo[0] == s && java.util.Arrays.equals((Object[]) memo[1], args)) return (String) memo[2];
        String filled = fill(s, args);
        wordMemo.put(i, new Object[] {s, args.clone(), filled});
        return filled;
    }

    private static String fill(String s, Object[] args) {
        // The game's getText hands strings back with Java format markers ("%1$s"),
        // the English defaults here use plain "%1": fill both.
        for (int k = 0; k < args.length && k < ARG.length; k++) {
            s = ARG[k].matcher(s).replaceAll(java.util.regex.Matcher.quoteReplacement(String.valueOf(args[k])));
        }
        return s;
    }

    private static void hud(PixelFont.Sink sink, int sw, int sh, float a) {
        if (font == null || a <= 0) return;
        drawHud(font, sink, sw, sh, a, word(W_NOW), word(W_RIDING, lineName), word(W_TO, dest), stageText(), motto,
                Math.min(1f, shown));
    }

    /**
     * The HUD, laid out for a screen of sw x sh: the line and destination top
     * left, the trip's stage, the progress bar and the line's motto at the
     * bottom. Text sizes are whole multiples of the font's pixels, never under
     * two screen pixels a font pixel, so it stays legible at 720p. A stepped
     * dark backing under each block keeps light text readable on a day sky.
     * Shared with the offline previews (java/test).
     */
    static void drawHud(PixelFont font, PixelFont.Sink sink, int sw, int sh, float a, String kicker, String title,
                        String to, String stage, String motto, float progress) {
        int u = Math.max(1, sh / 270);               // 4 at 1080p, 2 at 720p
        int body = Math.max(2, u);
        int small = Math.max(2, Math.round(u * 0.75f));
        int big = Math.max(3, u * 3 / 2);
        int margin = Math.max(12, 9 * u);

        // Top left: kicker, the line in bold, the destination.
        int y0 = margin, y = y0;
        int kY = y;
        y += 8 * small + 2 * u;
        int tY = y;
        y += 9 * big;
        int dY = y;
        int blockW = Math.max(font.width(kicker, small, false),
                Math.max(font.width(title, big, true), font.width(to, body, false)));
        int blockH = dY + PixelFont.CAP * body - y0;
        scrim(sink, margin, y0, blockW, blockH, u, a);
        font.draw(sink, kicker, margin, kY, small, 0xb0b0a8, a, false, true);
        font.draw(sink, title, margin, tY, big, 0xc42a22, a, true, true);
        font.draw(sink, to, margin, dY, body, 0xeeeee8, a, false, true);

        // Bottom: the stage, the bar, the motto.
        int barW = Math.max(sw * 46 / 100, Math.min(sw - 2 * margin, font.width(stage, body, false)));
        int barH = Math.max(3, u * 2);
        int barX = (sw - barW) / 2;
        int mottoH = motto.isEmpty() ? 0 : 5 * u + PixelFont.CAP * small;
        int barY = sh - Math.max(margin, 9 * u) - mottoH - barH;
        int stageY = barY - 4 * u - PixelFont.CAP * body;
        int sw0 = font.width(stage, body, false);
        int mw = font.width(motto, small, false);
        int bw = Math.max(barW, Math.max(sw0, mw));
        scrim(sink, (sw - bw) / 2, stageY, bw, barY + barH + mottoH - stageY, u, a);
        font.draw(sink, stage, (sw - sw0) / 2, stageY, body, 0xf0f0ea, a, false, true);
        // The bar: a dark frame, the track, the fill with a bright leading edge.
        int edge = Math.max(1, u / 2);
        sink.rect(barX - edge, barY - edge, barW + 2 * edge, barH + 2 * edge, 0x000000, a * 0.7f);
        sink.rect(barX, barY, barW, barH, 0x34342f, a * 0.9f);
        int fill = Math.round(barW * Math.max(0f, Math.min(1f, progress)));
        if (fill > 0) {
            sink.rect(barX, barY, fill, barH, 0xd8d8cf, a);
            sink.rect(barX, barY, fill, Math.max(1, barH / 3), 0xf4f4ee, a);   // a lit top edge
            int head = Math.min(fill, Math.max(1, u));
            sink.rect(barX + fill - head, barY, head, barH, 0xffffff, a);
        }
        if (!motto.isEmpty()) font.draw(sink, motto, (sw - mw) / 2, barY + barH + 5 * u, small, 0xa4a49c, a, false, true);
    }

    /** A dark backing behind a block of text, its edge stepped like the art (centre about 50% dark). */
    private static void scrim(PixelFont.Sink sink, int x, int y, int w, int h, int u, float a) {
        if (w <= 0 || h <= 0) return;
        int pad = 4 * u, step = Math.max(1, u * 2);
        for (int i = 3; i >= 0; i--) {
            int g = pad + i * step - 2 * step;
            sink.rect(x - g, y - g, w + 2 * g, h + 2 * g, 0x000000, a * 0.16f);
        }
    }

    static String stageText() {
        if (failed) return word(W_BACK);
        // The note (the stop being made safe) only once the ride's time is up and
        // the screen is held for it; until then the usual stages and time to go.
        String n = note;
        if (n != null && (held || System.currentTimeMillis() - startMs >= minMs)) return n;
        float t = travel();
        if (t < 0.08f) return word(W_BOARDING, from);
        if (t >= 0.97f) return word(W_PULLING, stop);
        if (!endRequested) return word(W_ROAD, dest);
        // Miles to go, not hours: on a server the clock doesn't move for a ride.
        if (tripMiles <= 0) return word(W_ROAD, dest);
        long left = Math.max(1, Math.round(tripMiles * (1 - t)));
        return word(W_ROAD, dest) + "  " + word(W_LEFT_M, left);
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
