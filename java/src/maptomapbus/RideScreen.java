package maptomapbus;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * The ride screen: from boarding to arrival, the scene (see {@link Scene}) and
 * the ride's text in Ahmi Pixel cover the whole screen, with a progress bar
 * that follows the real reload.
 *
 * Two ways onto the screen:
 * - overlay: at the end of every frame the game draws (Core.EndFrameUI), the
 *   ride screen is painted on top, opaque. This covers the last moments in
 *   the game, the game's fades and its whole loading screen.
 * - own frames: while IngameState.exit() reloads every mod the game draws no
 *   frames, so hooks that run once per Lua or script file present a frame of
 *   their own (StartFrame, StartFrameUI, draw, EndFrameUI), at most every 33 ms,
 *   exactly as the game's own fades do from inside long work.
 * Everything runs on the game thread and only records draw commands; the
 * render thread draws them. Nothing here touches Lua, the game's fonts or its
 * translations, all of which are rebuilt during the reload.
 */
public final class RideScreen {
    private RideScreen() {}

    public enum Phase { BOARDING, SAVING, MODS, WORLD, ARRIVING }

    public static volatile boolean armed;
    private static volatile boolean inGameFrame, drawingOwn;
    private static Scene scene;
    private static PixelFont font, fontBold;
    private static String lineName = "", motto = "", from = "", dest = "", stop = "";
    private static long startMs, lastFrameMs, lastUpdateNs, fadeOutStartMs;
    static volatile Phase phase = Phase.BOARDING;
    private static int luaTotal = 1, cellTotal = 1;
    private static double startHour, tripHours;
    private static long minMs = 30000;
    private static volatile boolean endRequested;
    /** A live mount carries this ride: progress is the map's cells parsed. */
    static volatile boolean mounting;
    public static final AtomicInteger cellsLoaded = new AtomicInteger();
    private static float shown;         // progress drawn, eased toward the target

    // ---------- arming (from Lua, in the game, before the ride)

    /** Start the ride screen. Strings are copied now: Lua and translations are reloaded mid-ride. */
    static void begin(String lineId, String line, String lineMotto, String fromName, String destName, String stopName,
                      double hour, double trip, double minSeconds, String newMapList) {
        startHour = hour;
        tripHours = Math.max(0, trip);
        minMs = (long) (Math.max(0, minSeconds) * 1000);
        endRequested = false;
        mounting = false;
        try {
            if (font == null) {
                File dir = Game.modFile("media/MapToMapBus/AhmiPixel/ahmi-pixel.txt");
                font = PixelFont.load(dir);
                fontBold = font;
            }
        } catch (Throwable t) {
            Log.error("loading Ahmi Pixel; the ride screen shows no text", t);
        }
        scene = new Scene();
        scene.liv = Scene.livery(lineId);
        scene.sky = Scene.skyForHour(hour);
        lineName = nz(line); motto = nz(lineMotto); from = nz(fromName); dest = nz(destName); stop = nz(stopName);
        try {
            luaTotal = Math.max(1, ((List<?>) Game.getStatic("zombie.Lua.LuaManager", "loaded")).size());
        } catch (Throwable t) {
            luaTotal = 2000;
        }
        cellTotal = Math.max(1, countCells(newMapList));
        cellsLoaded.set(0);
        startMs = System.currentTimeMillis();
        lastUpdateNs = System.nanoTime();
        fadeOutStartMs = 0;
        shown = 0;
        phase = Phase.BOARDING;
        armed = true;
        Log.info("ride screen up: " + lineName + " to " + dest + " (" + luaTotal + " Lua files, " + cellTotal + " map cells to load)");
    }

    /** The rider is in the game again: fade the screen out. */
    static void end() {
        if (armed) {
            phase = Phase.ARRIVING;
            endRequested = true;   // fades once the ride has lasted its minimum
        }
    }

    /** How far along the trip the screen shows: by time, never ahead of the real loading. */
    static float travel() {
        long elapsed = System.currentTimeMillis() - startMs;
        float byTime = minMs <= 0 ? 1f : Math.min(1f, elapsed / (float) minMs);
        return endRequested ? byTime : Math.min(byTime, progress());
    }

    private static int countCells(String mapList) {
        Set<String> cells = new HashSet<>();
        for (String dir : Api.split(mapList)) {
            try {
                File f = Game.mapFolder(dir);
                String[] names = f == null ? null : f.list();
                if (names == null) continue;
                for (String n : names) if (n.endsWith(".lotheader")) cells.add(n);
            } catch (Throwable ignored) {
                // a folder we can't list just doesn't count
            }
        }
        return cells.size();
    }

    // ---------- hooks

    public static void onStartFrameUI() { inGameFrame = true; }

    /** OnEnter of Core.EndFrameUI: paint over the game's frame. */
    public static void onEndFrameUI() {
        if (armed && !drawingOwn) {
            try {
                paint(1f);
            } catch (Throwable t) {
                fail(t);
            }
        }
    }

    public static void onEndFrameUIExit() { if (!drawingOwn) inGameFrame = false; }

    /** Called once per Lua or script file during the reload: present a frame of our own. */
    public static void pump() {
        if (!armed || inGameFrame || drawingOwn) return;
        long now = System.currentTimeMillis();
        if (now - lastFrameMs < 33) return;
        lastFrameMs = now;
        drawingOwn = true;
        Object core = null;
        boolean fbo = false;
        try {
            Field useFbo = Game.cls("zombie.ui.UIManager").getField("useUiFbo");
            fbo = useFbo.getBoolean(null);
            useFbo.setBoolean(null, false);
            core = Game.callStatic("zombie.core.Core", "getInstance", new Class<?>[0]);
            Game.call(core, "StartFrame", new Class<?>[0]);
            Game.call(core, "EndFrame", new Class<?>[0]);
            if ((Boolean) Game.call(core, "StartFrameUI", new Class<?>[0])) {
                paint(1f);
            }
            Game.call(core, "EndFrameUI", new Class<?>[0]);
        } catch (Throwable t) {
            fail(t);
        } finally {
            try { Game.cls("zombie.ui.UIManager").getField("useUiFbo").setBoolean(null, fbo); } catch (Throwable ignored) { }
            drawingOwn = false;
            inGameFrame = false;
        }
    }

    public static void setPhase(Phase p) {
        if (armed && p.ordinal() > phase.ordinal()) phase = p;
    }

    private static void fail(Throwable t) {
        armed = false;
        Log.error("ride screen stopped", t);
    }

    // ---------- drawing

    private static Method renderi;
    private static Object spriteRenderer;

    private static void rect(int x, int y, int w, int h, int rgb, float a) {
        try {
            renderi.invoke(spriteRenderer, null, x, y, w, h,
                    ((rgb >> 16) & 255) / 255f, ((rgb >> 8) & 255) / 255f, (rgb & 255) / 255f, a, null);
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private static void paint(float ignored) throws Exception {
        if (renderi == null) {
            spriteRenderer = Game.getStatic("zombie.core.SpriteRenderer", "instance");
            Class<?> tex = Game.cls("zombie.core.textures.Texture");
            renderi = spriteRenderer.getClass().getMethod("renderi", tex, int.class, int.class, int.class, int.class,
                    float.class, float.class, float.class, float.class, Consumer.class);
        }
        Object core = Game.callStatic("zombie.core.Core", "getInstance", new Class<?>[0]);
        int sw = (Integer) Game.call(core, "getScreenWidth", new Class<?>[0]);
        int sh = (Integer) Game.call(core, "getScreenHeight", new Class<?>[0]);
        long now = System.currentTimeMillis();
        float alpha = 1f;
        if (now - startMs < 600) alpha = (now - startMs) / 600f;
        if (endRequested && fadeOutStartMs == 0 && now - startMs >= minMs) fadeOutStartMs = now;
        if (fadeOutStartMs > 0) {
            alpha = 1f - (now - fadeOutStartMs) / 900f;
            if (alpha <= 0) { armed = false; Log.info("ride screen down after " + (now - startMs) / 1000 + " s"); return; }
        }
        if (now - startMs > 20 * 60 * 1000) { armed = false; Log.info("ride screen gave up after 20 minutes"); return; }

        long ns = System.nanoTime();
        double dt = Math.min(0.1, (ns - lastUpdateNs) / 1e9);
        lastUpdateNs = ns;
        scene.sky = Scene.skyForHour(startHour + tripHours * travel());   // the trip's hours, time-lapsed
        scene.update(dt);
        scene.render();

        // Scene: each 240x135 pixel becomes a block of screen pixels; runs of one colour are one rectangle.
        int[] b = scene.buf;
        for (int y = 0; y < Scene.H; y++) {
            int py0 = y * sh / Scene.H, py1 = (y + 1) * sh / Scene.H;
            int row = y * Scene.W, x = 0;
            while (x < Scene.W) {
                int c = b[row + x], run = x + 1;
                while (run < Scene.W && b[row + run] == c) run++;
                int px0 = x * sw / Scene.W, px1 = run * sw / Scene.W;
                rect(px0, py0, px1 - px0, py1 - py0, c, alpha);
                x = run;
            }
        }
        hud(sw, sh, alpha);
    }

    private static void hud(int sw, int sh, float a) {
        if (font == null) return;
        int u = Math.max(1, sh / 270);           // 4 at 1080p
        int margin = 9 * u;
        PixelFont.Sink sink = RideScreen::rect;
        int y = margin;
        font.draw(sink, "NOW BOARDING", margin, y, Math.max(1, u * 3 / 4), 0xa8a8a0, a, false, true);
        y += 8 * Math.max(1, u * 3 / 4) + 2 * u;
        int tpx = Math.max(2, u * 3 / 2);
        fontBold.draw(sink, "Riding the " + lineName, margin, y, tpx, 0xb5241f, a, true, true);
        y += 9 * tpx;
        font.draw(sink, "To " + dest, margin, y, u, 0xe6e6df, a, false, true);

        float target = travel();
        shown += (target - shown) * 0.15f;
        int barW = sw * 46 / 100, barH = Math.max(2, u * 2);
        int barX = (sw - barW) / 2, barY = sh - 18 * u;
        String stage = stageText();
        int spx = u;
        font.draw(sink, stage, (sw - font.width(stage, spx, false)) / 2, barY - 11 * u, spx, 0xecece6, a, false, true);
        rect(barX, barY, barW, barH, 0x2a2a28, a * 0.85f);
        rect(barX, barY, Math.round(barW * Math.min(1f, shown)), barH, 0xe2e2da, a);
        int mpx = Math.max(1, u * 3 / 4);
        font.draw(sink, motto, (sw - font.width(motto, mpx, false)) / 2, barY + barH + 5 * u, mpx, 0x9d9d95, a, false, true);
    }

    static float progress() {
        if (mounting && phase != Phase.ARRIVING) return 0.05f + 0.9f * LiveMount.progress();
        switch (phase) {
            case BOARDING: return Math.min(0.04f, (System.currentTimeMillis() - startMs) / 25000f);
            case SAVING: return 0.06f;
            case MODS: {
                float f = 0;
                try { f = ((List<?>) Game.getStatic("zombie.Lua.LuaManager", "loaded")).size() / (float) luaTotal; } catch (Throwable ignored) { }
                return 0.08f + 0.52f * Math.min(1f, f);
            }
            case WORLD: return 0.60f + 0.36f * Math.min(1f, cellsLoaded.get() / (float) cellTotal);
            default: return 1f;
        }
    }

    static String stageText() {
        if (mounting && phase != Phase.ARRIVING) {
            return travel() < 0.08f ? "Boarding at " + from : "On the road to " + dest;
        }
        switch (phase) {
            case BOARDING: return "Boarding at " + from;
            case SAVING: return "Leaving " + from;
            case MODS: {
                int n = 0;
                try { n = ((List<?>) Game.getStatic("zombie.Lua.LuaManager", "loaded")).size(); } catch (Throwable ignored) { }
                return "Packing the luggage (" + Math.min(n, luaTotal) + " of " + luaTotal + ")";
            }
            case WORLD: return cellsLoaded.get() >= cellTotal ? "Pulling into " + stop : "On the road to " + dest;
            default: {
                // Loaded: the bus is still driving until the ride has lasted its minimum.
                float t = travel();
                if (t >= 0.97f) return "Pulling into " + stop;
                double left = tripHours * (1 - t);
                int h = (int) left, m = (int) Math.round((left - h) * 60);
                if (m == 60) { h++; m = 0; }
                return "On the road to " + dest + "  " + (h > 0 ? h + " h " : "") + m + " min to go";
            }
        }
    }

    private static String nz(String s) { return s == null ? "" : s; }
}
