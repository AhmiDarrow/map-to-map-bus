package maptomapbus;

import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import javax.imageio.ImageIO;

/**
 * The ride screen's scene, drawn in software: the line's bus (sprites rendered
 * from its real 3D model, tools/make_ride_sprites.py) on a Kentucky road at the
 * hour of the trip. The world scrolls past in layers: a sky that dithers
 * smoothly between its colours, a burning town on the skyline, hills, dead
 * trees and power lines, wrecks and corpses with crows on the verge, and the
 * dead on the road, which the bus swerves round or ploughs through. Rain and
 * lightning on some nights; exhaust, headlights, blood on the lens.
 *
 * The art is 240 x 135 pixels drawn S times finer, so anything moving moves in
 * steps of a third of an art pixel. No game classes are used here.
 */
final class Scene {
    static final int W = 240, H = 135;
    /** Sub-pixels per art pixel: the art stays chunky, motion doesn't jump a whole art pixel. */
    static final int S = 3;
    static final int BW = W * S, BH = H * S;
    final int[] buf = new int[BW * BH];

    // ---------- liveries and times of day
    static final class Livery {
        final int body, stripe, roof, trim;
        Livery(int body, int stripe, int roof, int trim) {
            this.body = body; this.stripe = stripe; this.roof = roof; this.trim = trim;
        }
    }
    static Livery livery(String lineId) {
        switch (lineId == null ? "" : lineId) {
            case "SlowHound": return new Livery(0x8794a8, 0x34405a, 0xa9b2bf, 0x5a6577);
            case "DoxsonSprint": return new Livery(0xb77a4a, 0x5a2e1a, 0xc9a283, 0x865533);
            case "Trailwaze": return new Livery(0x6f9473, 0x28432f, 0x9cb69d, 0x4c6b50);
            case "Megabust": return new Livery(0xc4a556, 0x33355e, 0xd6c48e, 0x8d7637);
            default: {
                int h = lineId == null ? 0 : lineId.hashCode();
                int base = 0x606060 + (h & 0x3f3f3f);
                return new Livery(base, scale(base, 0.45f), scale(base, 1.2f), scale(base, 0.7f));
            }
        }
    }
    static final class Sky {
        final int[] sky; final int fogA, fog, hillFar, hillNear, tree, treeDark, grass, grass2, road, line;
        final float light; final boolean stars; final int sun;
        Sky(int[] sky, int fog, int fogA, int hillFar, int hillNear, int tree, int treeDark, int grass, int grass2,
            int road, int line, float light, boolean stars, int sun) {
            this.sky = sky; this.fog = fog; this.fogA = fogA; this.hillFar = hillFar; this.hillNear = hillNear;
            this.tree = tree; this.treeDark = treeDark; this.grass = grass; this.grass2 = grass2; this.road = road;
            this.line = line; this.light = light; this.stars = stars; this.sun = sun;
        }
    }
    static final Sky DAY = new Sky(new int[] {0x7f8c92, 0x9aa3a2, 0xb7b9ae}, 0xb8bab0, 52, 0x6f7a72, 0x5a6553,
            0x3f4d37, 0x2f3b2a, 0x5b6443, 0x4f583b, 0x4c4e50, 0xb3aa82, 0.92f, false, 0xe6dcb0);
    static final Sky DUSK = new Sky(new int[] {0x231f2c, 0x55394a, 0xa8603f}, 0x8a5e52, 48, 0x3f3442, 0x30293a,
            0x261f22, 0x1c171a, 0x352d26, 0x2c251f, 0x343135, 0x8a7a55, 0.72f, false, 0xe2733a);
    static final Sky NIGHT = new Sky(new int[] {0x06070c, 0x10131d, 0x2a2430}, 0x2c3444, 44, 0x181b26, 0x12141d,
            0x0e110d, 0x090b08, 0x151912, 0x10130d, 0x1b1c20, 0x4c473c, 0.48f, true, -1);

    /** The sky at an hour of the game clock: night, dawn, day, dusk, night. */
    static Sky skyForHour(double hour) {
        double h = ((hour % 24) + 24) % 24;
        double[] at = {0, 4.5, 6.0, 7.5, 17.5, 19.25, 21.0, 24};
        Sky[] key = {NIGHT, NIGHT, DUSK, DAY, DAY, DUSK, NIGHT, NIGHT};
        for (int i = 0; i < at.length - 1; i++) {
            if (h >= at[i] && h <= at[i + 1]) {
                double t = at[i + 1] == at[i] ? 0 : (h - at[i]) / (at[i + 1] - at[i]);
                return blend(key[i], key[i + 1], (float) t);
            }
        }
        return NIGHT;
    }

    static Sky blend(Sky a, Sky b, float t) {
        if (a == b || t <= 0) return a;
        if (t >= 1) return b;
        int[] sky = new int[3];
        for (int i = 0; i < 3; i++) sky[i] = mixRaw(a.sky[i], b.sky[i], t);
        int sun = a.sun < 0 && b.sun < 0 ? -1 : mixRaw(a.sun < 0 ? a.sky[2] : a.sun, b.sun < 0 ? b.sky[2] : b.sun, t);
        return new Sky(sky, mixRaw(a.fog, b.fog, t), Math.round(a.fogA + (b.fogA - a.fogA) * t),
                mixRaw(a.hillFar, b.hillFar, t), mixRaw(a.hillNear, b.hillNear, t), mixRaw(a.tree, b.tree, t),
                mixRaw(a.treeDark, b.treeDark, t), mixRaw(a.grass, b.grass, t), mixRaw(a.grass2, b.grass2, t),
                mixRaw(a.road, b.road, t), mixRaw(a.line, b.line, t), a.light + (b.light - a.light) * t,
                t < 0.5f ? a.stars : b.stars, sun);
    }

    // ---------- the bus: sprites of the real model, one per lean angle
    static final class BusSprites {
        int fw, fh, ax, ay;
        double[] yaws;
        int[][] frames;   // ARGB
        boolean[][] glass;   // the window panes, per frame (null: none known)
        int[] glassTop, glassBot;
        int[][] sill;   // per frame, per column: the lowest pane row (-1: no glass)
        int[] seatSill;  // per frame: the side windows' sill (the commonest); glass lower is the door

        /** Load a line's sheet and its frame list (bus.txt). Null if either is missing. */
        static BusSprites load(File sheet, File meta) {
            try {
                BusSprites b = new BusSprites();
                for (String line : Files.readAllLines(meta.toPath(), StandardCharsets.UTF_8)) {
                    String[] p = line.trim().split("\\s+");
                    if (p[0].equals("frame")) { b.fw = Integer.parseInt(p[1]); b.fh = Integer.parseInt(p[2]); }
                    if (p[0].equals("anchor")) { b.ax = Integer.parseInt(p[1]); b.ay = Integer.parseInt(p[2]); }
                    if (p[0].equals("yaws")) {
                        b.yaws = new double[p.length - 1];
                        for (int i = 1; i < p.length; i++) b.yaws[i - 1] = Double.parseDouble(p[i]);
                    }
                }
                BufferedImage img = ImageIO.read(sheet);
                b.frames = new int[b.yaws.length][];
                for (int f = 0; f < b.yaws.length; f++) {
                    b.frames[f] = img.getRGB(f * b.fw, 0, b.fw, b.fh, null, 0, b.fw);
                }
                File g = new File(sheet.getPath().replace(".png", "_glass.png"));
                if (g.isFile()) {
                    BufferedImage gi = ImageIO.read(g);
                    b.glass = new boolean[b.yaws.length][b.fw * b.fh];
                    b.glassTop = new int[b.yaws.length];
                    b.glassBot = new int[b.yaws.length];
                    b.sill = new int[b.yaws.length][b.fw];
                    b.seatSill = new int[b.yaws.length];
                    for (int f = 0; f < b.yaws.length; f++) {
                        int top = b.fh, bot = -1;
                        for (int y = 0; y < b.fh; y++) for (int x = 0; x < b.fw; x++) {
                            if ((gi.getRGB(f * b.fw + x, y) & 0xff) > 127) {
                                b.glass[f][y * b.fw + x] = true;
                                top = Math.min(top, y); bot = Math.max(bot, y);
                            }
                        }
                        // Slivers a pixel wide (the windscreen's edge seen side-on) aren't panes.
                        boolean[] m = b.glass[f], keep = new boolean[m.length];
                        for (int y = 0; y < b.fh; y++) for (int x = 0; x < b.fw; x++) {
                            int i = y * b.fw + x;
                            keep[i] = m[i] && ((x > 0 && m[i - 1]) || (x < b.fw - 1 && m[i + 1]));
                        }
                        b.glass[f] = keep;
                        b.glassTop[f] = top; b.glassBot[f] = bot;
                        for (int x = 0; x < b.fw; x++) {
                            b.sill[f][x] = -1;
                            for (int y = 0; y < b.fh; y++) if (keep[y * b.fw + x]) b.sill[f][x] = y;
                        }
                        int[] votes = new int[b.fh];
                        for (int x = 0; x < b.fw; x++) if (b.sill[f][x] >= 0) votes[b.sill[f][x]]++;
                        for (int y = 0; y < b.fh; y++) if (votes[y] > votes[b.seatSill[f]]) b.seatSill[f] = y;
                    }
                }
                return b;
            } catch (Exception e) {
                return null;
            }
        }
    }
    BusSprites bus;

    static final String[] SPRITE_LINES = {"SlowHound", "DoxsonSprint", "Megabust", "Trailwaze"};

    /** The bus sprites for a line from the ride folder; another line borrows one of ours by its name's hash. */
    static BusSprites loadBus(File rideDir, String lineId) {
        File sheet = new File(rideDir, "bus_" + lineId + ".png");
        if (!sheet.isFile()) {
            int h = lineId == null ? 0 : lineId.hashCode();
            sheet = new File(rideDir, "bus_" + SPRITE_LINES[Math.floorMod(h, SPRITE_LINES.length)] + ".png");
        }
        return BusSprites.load(sheet, new File(rideDir, "bus.txt"));
    }

    // ---------- the world
    static final int HORIZON = 76, ROAD_TOP = 96, ROAD_BOT = 125;
    static final double LANE_FAR = 109, LANE_NEAR = 120, BUS_X = 70, SPEED = 74;

    static final class Walker {
        double x, y, speed, phase, reach; int skin, cloth, pants, dir; boolean onRoad, dead, crawler; String plan;
    }
    static final class Corpse { double x, y; int skin, cloth, pants; long seed; boolean crowed; }
    static final class Gib { double x, y, vx, vy, life, max; int col, size; boolean screen; }
    static final class Drop { double x, y, y0, vy, len, life; int col; }
    static final class Wreck { double x; int colour; boolean burning, flipped; long seed; }
    static final class Crow { double x, y, vx, vy, phase; boolean flying; }
    static final class Puff { double x, y, r, life, max; boolean smoke; }

    static final int[] SKIN = {0x8a957a, 0x968f7c, 0x7a8670, 0x9e917a, 0x6f7a63, 0x8e8a76};
    static final int[] CLOTH = {0x4a4f5c, 0x5c4a3f, 0x3f4a3c, 0x6b5b4a, 0x565656, 0x5a3434, 0x3e4652, 0x7a7466};
    static final int[] PANTS = {0x2c3140, 0x3a3328, 0x26282a, 0x45403a, 0x2e3a4a};
    static final int[] CAR = {0x5a6470, 0x6e4a3a, 0x48563f, 0x7a7a74, 0x3d3f48, 0x6a5a3a};

    final Random rng = new Random();
    final List<Walker> walkers = new ArrayList<>();
    final List<Corpse> corpses = new ArrayList<>();
    final List<Gib> gibs = new ArrayList<>();
    final List<Drop> lens = new ArrayList<>();
    final List<Wreck> wrecks = new ArrayList<>();
    final List<Crow> crows = new ArrayList<>();
    final List<Puff> puffs = new ArrayList<>();
    double busX = BUS_X, busV, travelled, cycle, laneY = LANE_NEAR, laneTarget = LANE_NEAR, yaw, shake, bump, nextEvent = 2.5, seededTo;
    double lightning, nextLightning = 6, puffTimer;
    double rain = -1;   // decided on the first frame from the sky: some nights it rains
    int events;

    // ---------- the route: town, or town to country to town
    /** Set when the ride goes to another map: the road leaves town, crosses country, comes into town. */
    boolean crossMap;
    /** How far along the trip is (0..1), set by the ride screen each frame. */
    double journey;
    double rural;   // 0 town .. 1 country, now
    double[] ruralLog = new double[256];   // rural by distance, one sample per LOG_STEP of road
    int ruralCount;
    static final double LOG_STEP = 8;

    static double smooth(double a, double b, double x) {
        double t = Math.max(0, Math.min(1, (x - a) / (b - a)));
        return t * t * (3 - 2 * t);
    }

    /** Town or country at this point of the trip: out of town by 0.3, back in by 0.88. */
    static double ruralFor(double j) {
        return smooth(0.1, 0.3, j) * (1 - smooth(0.7, 0.88, j));
    }

    /**
     * Town or country for something in a layer scrolling at parallax p, at layer
     * position x: what the road was like when it came onto the screen. Things
     * already in view never change; the change scrolls in from the right.
     */
    double ruralAt(double x, double p) {
        double d = (x - W) / p;   // the distance travelled when it came into view
        int i = (int) Math.floor(d / LOG_STEP);
        if (i < 0) i = 0;
        return i < ruralCount ? ruralLog[i] : rural;
    }
    Livery liv = livery("Megabust");
    Sky sky = DUSK;
    float[] vignette;

    Scene() {
        vignette = new float[BW * BH];
        for (int y = 0; y < BH; y++) for (int x = 0; x < BW; x++) {
            double dx = (x / (double) S - W / 2.0) / (W / 2.0), dy = (y / (double) S - H / 2.0) / (H / 2.0);
            double d = Math.sqrt(dx * dx + dy * dy);
            vignette[y * BW + x] = (float) (Math.max(0, d - 0.55) * 0.9);
        }
        seedRoadside(-40, W + 260);
        seededTo = W + 260;
    }

    private void seedRoadside(double from, double to) {
        for (double x = from; x < to; x += 10 + rng.nextDouble() * 26) {
            Walker w = new Walker();
            w.x = x;
            w.y = rng.nextDouble() < 0.45 ? 88 + rng.nextDouble() * 6 : 127 + rng.nextDouble() * 7;
            w.dir = rng.nextBoolean() ? -1 : 1;
            w.speed = 2 + rng.nextDouble() * 3;
            w.phase = rng.nextDouble() * 4;
            w.skin = SKIN[rng.nextInt(SKIN.length)]; w.cloth = CLOTH[rng.nextInt(CLOTH.length)]; w.pants = PANTS[rng.nextInt(PANTS.length)];
            w.reach = 0.6 + rng.nextDouble() * 0.4;
            w.crawler = rng.nextDouble() < 0.08;
            walkers.add(w);
        }
        for (double x = from + rng.nextDouble() * 60; x < to; x += 90 + rng.nextDouble() * 120) {
            Wreck c = new Wreck();
            c.x = x; c.colour = CAR[rng.nextInt(CAR.length)]; c.burning = rng.nextDouble() < 0.35;
            c.flipped = rng.nextDouble() < 0.2; c.seed = rng.nextLong();
            wrecks.add(c);
        }
        for (double x = from + rng.nextDouble() * 40; x < to; x += 70 + rng.nextDouble() * 90) {
            Corpse c = new Corpse();
            c.x = x; c.y = 90 + rng.nextDouble() * 4; c.skin = SKIN[rng.nextInt(SKIN.length)];
            c.cloth = CLOTH[rng.nextInt(CLOTH.length)]; c.pants = PANTS[rng.nextInt(PANTS.length)]; c.seed = rng.nextLong();
            corpses.add(c);
            if (rng.nextDouble() < 0.7) {
                for (int i = 0, n = 1 + rng.nextInt(3); i < n; i++) {
                    Crow k = new Crow();
                    k.x = c.x - 3 + rng.nextDouble() * 8; k.y = c.y - 1; k.phase = rng.nextDouble() * 6;
                    crows.add(k);
                }
            }
        }
    }

    // ---------- simulation
    // ---------- a rider at the wheel (not advertised anywhere)
    /** -1 the far lane, +1 the near lane, 0 hands off; set by the ride screen from the keys. */
    volatile int steer;
    double manualUntil = -1;   // the driver takes back the wheel 10 s after the last key

    boolean manual() { return cycle < manualUntil; }

    void update(double dt) {
        int st = steer;
        if (st != 0) {
            // Up: the far lane. Down: the near one.
            manualUntil = cycle + 10;
            laneTarget = st < 0 ? LANE_FAR : LANE_NEAR;
        } else if (manualUntil > 0 && !manual()) {
            manualUntil = -1;
            laneTarget = LANE_NEAR;   // the driver drives again, back in his lane
        }
        if (rain < 0) rain = sky.light < 0.8f && rng.nextDouble() < 0.45 ? 0.5 + rng.nextDouble() * 0.5 : 0;
        travelled += dt * SPEED;
        rural = crossMap ? ruralFor(journey) : 0;
        while (ruralCount * LOG_STEP <= travelled) {
            if (ruralCount == ruralLog.length) ruralLog = java.util.Arrays.copyOf(ruralLog, ruralCount * 2);
            ruralLog[ruralCount++] = rural;
        }
        // The bus isn't pinned to the screen: it pulls ahead and drops back along
        // the road as the road scrolls by (a hit knocks it back; it catches up).
        double want = BUS_X + Math.sin(cycle * 0.31) * 16 + Math.sin(cycle * 0.83 + 1) * 5;
        busV += ((want - busX) * 1.6 - busV * 1.8) * dt;
        busX += busV * dt;
        cycle += dt;
        if (cycle > nextEvent) {
            events++;
            Walker z = new Walker();
            z.x = travelled + W + 30;
            // At the wheel, they come at you in either lane.
            z.y = manual() ? (rng.nextBoolean() ? LANE_FAR : LANE_NEAR) : laneTarget;
            z.dir = -1; z.speed = 3; z.onRoad = true; z.reach = 1;
            z.skin = SKIN[events % SKIN.length]; z.cloth = CLOTH[events % CLOTH.length]; z.pants = PANTS[events % PANTS.length];
            z.plan = events % 3 != 1 ? "hit" : "dodge";
            walkers.add(z);
            // Now and then a pair stumbles out together.
            if (events % 4 == 0) {
                Walker y = new Walker();
                y.x = z.x + 9; y.y = z.y + (z.y > (LANE_FAR + LANE_NEAR) / 2 ? -4 : 4);
                y.dir = -1; y.speed = 2.5; y.onRoad = true; y.reach = 0.8; y.plan = z.plan;
                y.skin = SKIN[(events + 2) % SKIN.length]; y.cloth = CLOTH[(events + 3) % CLOTH.length]; y.pants = PANTS[(events + 1) % PANTS.length];
                walkers.add(y);
            }
            nextEvent = cycle + 3.5 + rng.nextDouble() * 3.5;
        }
        if (travelled + W + 280 > seededTo) { seedRoadside(seededTo, seededTo + 240); seededTo += 240; }
        for (Walker z : walkers) {
            z.phase += dt * z.speed * 0.9;
            if (!z.onRoad) { z.x += z.dir * z.speed * dt * 0.5; continue; }
            z.x -= z.speed * dt;   // shambling toward the bus
            double ahead = (z.x - travelled) - (busX + 30);
            if (manual()) {
                // Whatever is in front of the bus when it gets there is hit; the rest go by.
                if (!"passed".equals(z.plan) && ahead <= 0 && ahead > -6) {
                    if (Math.abs(z.y - laneY) < 5) { splat(z); z.dead = true; } else z.plan = "passed";
                }
                continue;
            }
            if ("dodge".equals(z.plan) && ahead < 80 && ahead > -50)
                laneTarget = Math.abs(z.y - LANE_NEAR) < 4 ? LANE_FAR : LANE_NEAR;
            if ("dodge".equals(z.plan) && ahead < -50) { laneTarget = LANE_NEAR; z.plan = "passed"; }
            if ("hit".equals(z.plan) && ahead <= 0 && Math.abs(z.y - laneY) < 6) { splat(z); z.dead = true; }
        }
        walkers.removeIf(z -> z.dead || z.x - travelled < -40);
        corpses.removeIf(c -> c.x - travelled < -40);
        wrecks.removeIf(c -> c.x - travelled < -80);
        crows.removeIf(c -> c.x - travelled < -40 || c.y < -10);
        // Crows lift off as the bus comes by.
        for (Crow c : crows) {
            double sx = c.x - travelled;
            if (!c.flying && sx < busX + 70) { c.flying = true; c.vx = 6 + rng.nextDouble() * 10; c.vy = -14 - rng.nextDouble() * 8; }
            c.phase += dt * (c.flying ? 14 : 2);
            if (c.flying) { c.x += (c.vx + SPEED * 0.15) * dt; c.y += c.vy * dt; c.vy += 2 * dt; }
        }
        double dy = laneTarget - laneY;
        double turn = manual() ? 30 : 16;
        laneY += Math.max(-turn * dt, Math.min(turn * dt, dy));
        double lean = dy > 0.5 ? 0.22 : dy < -0.5 ? -0.22 : 0;
        yaw += (lean - yaw) * Math.min(1, dt * 5);
        for (Iterator<Gib> it = gibs.iterator(); it.hasNext();) {
            Gib g = it.next();
            g.x += g.vx * dt; g.y += g.vy * dt; g.vy += 120 * dt; g.life -= dt;
            if (g.life <= 0) it.remove();
        }
        for (Iterator<Drop> it = lens.iterator(); it.hasNext();) {
            Drop d = it.next();
            d.y += d.vy * dt; d.vy *= Math.max(0, 1 - dt * 1.4); d.life -= dt;
            if (d.life <= 0) it.remove();
        }
        // Exhaust from the tail pipe, smoke from the burning wrecks.
        puffTimer -= dt;
        if (puffTimer <= 0) {
            puffTimer = 0.09;
            Puff p = new Puff();
            p.x = travelled + busX - 38; p.y = laneY - 3; p.r = 1.2; p.max = p.life = 1.1;
            puffs.add(p);
        }
        for (Wreck w : wrecks) {
            if (!w.burning || rng.nextDouble() > dt * 9) continue;
            Puff p = new Puff();
            p.x = w.x + 6 + rng.nextDouble() * 6; p.y = 84; p.r = 1.5; p.max = p.life = 3 + rng.nextDouble() * 2; p.smoke = true;
            puffs.add(p);
        }
        for (Iterator<Puff> it = puffs.iterator(); it.hasNext();) {
            Puff p = it.next();
            p.life -= dt; p.r += dt * (p.smoke ? 3.5 : 4); p.y -= dt * (p.smoke ? 9 : 3); p.x += dt * (p.smoke ? 4 : -2);
            if (p.life <= 0) it.remove();
        }
        if (rain > 0 && sky.light < 0.6f) {
            nextLightning -= dt;
            if (nextLightning <= 0) { lightning = 0.35; nextLightning = 5 + rng.nextDouble() * 9; }
        }
        lightning = Math.max(0, lightning - dt);
        shake = Math.max(0, shake - dt);
        bump = Math.max(0, bump - dt);
    }

    private void splat(Walker z) {
        shake = 0.4; bump = 0.3; busV -= 14;
        double sx = busX + 32, sy = laneY - 8;
        for (int i = 0; i < 46; i++) {
            Gib g = new Gib();
            g.x = sx + rng.nextDouble() * 3; g.y = sy - rng.nextDouble() * 10;
            g.vx = 20 + rng.nextDouble() * 70; g.vy = -70 + rng.nextDouble() * 55;
            g.max = g.life = 0.5 + rng.nextDouble() * 0.7;
            boolean chunk = i < 7;
            g.col = chunk ? (i % 2 == 0 ? z.cloth : z.skin) : (rng.nextBoolean() ? 0x6e0d0b : 0x8f1612);
            g.size = chunk ? 2 : 1;
            gibs.add(g);
        }
        // Blood on the lens.
        for (int i = 0; i < 9; i++) {
            Drop d = new Drop();
            d.x = 120 + rng.nextDouble() * 110; d.y0 = d.y = 15 + rng.nextDouble() * 80; d.vy = 1.5 + rng.nextDouble() * 4;
            d.len = 1 + rng.nextDouble() * 3; d.life = 2.5 + rng.nextDouble() * 2.5; d.col = rng.nextBoolean() ? 0x6a0a08 : 0x861410;
            lens.add(d);
        }
        Corpse c = new Corpse();
        c.x = travelled + sx + 14; c.y = laneY + 1; c.skin = z.skin; c.cloth = z.cloth; c.pants = z.pants; c.seed = rng.nextLong();
        corpses.add(c);
    }

    // ---------- drawing
    void render() {
        Sky s = sky;
        float k = s.light;
        double ox = shake > 0 ? (rng.nextDouble() - 0.5) * 2.4 * shake / 0.4 : 0;
        double flash = lightning > 0 ? Math.max(0, Math.sin(lightning / 0.35 * Math.PI * 3)) * 0.6 : 0;

        drawSky(s, flash);
        skyline(s, k, ox);
        farms(s, k, ox);   // behind the far hills: they come up over the crest, never stand on a hillside
        hill(64, 8, 0.03, travelled * 0.12, s.hillFar, ox);
        hill(74, 5, 0.055, travelled * 0.3 + 40, s.hillNear, ox);
        treeline(s, ox);
        powerLines(s, k, ox);
        blendRect(0, 58, W, 30, s.fog, s.fogA / 255f);

        // The verge beyond the road.
        // Pavement in town, grass in the country.
        int pave = shade(0x5c5a54, k * 0.9f);
        float town = (float) (1 - rural);
        fill(0, 84, W, ROAD_TOP - 84, mixRaw(s.grass, pave, town * 0.8f));
        speckle(84, ROAD_TOP - 84, mixRaw(s.grass2, scale(pave, 0.8f), town * 0.8f), travelled, 90, 1.0, ox);
        for (Wreck w : wrecks) drawWreck(w, w.x - travelled + ox, k);
        for (Corpse c : corpses) if (c.y < ROAD_TOP) drawCorpse(c, c.x - travelled + ox, c.y, k);
        for (Crow c : crows) drawCrow(c, c.x - travelled + ox, k);

        roadside(s, k, ox);
        drawRoad(s, k, ox);
        for (Corpse c : corpses) if (c.y >= ROAD_TOP) drawCorpse(c, c.x - travelled + ox, c.y, k);

        List<Walker> sorted = new ArrayList<>(walkers);
        sorted.sort((a, b) -> Double.compare(a.y, b.y));
        for (Walker z : sorted) if (z.y <= laneY) drawZombie(z, z.x - travelled + ox, z.y, k);
        for (Puff p : puffs) if (!p.smoke) drawPuff(p, p.x - travelled + ox, k);
        double bounce = Math.max(0, Math.sin(cycle * 9) - 0.85) * 3 + (bump > 0 ? bump * 4 : 0);
        double sway = Math.sin(cycle * 1.3) * 0.03;
        drawBus(busX + ox, laneY - bounce, yaw + sway, k);
        if (k < 0.8f) headlights(busX + 34 + ox, laneY - 8, k);
        for (Walker z : sorted) if (z.y > laneY) drawZombie(z, z.x - travelled + ox, z.y, k);
        for (Gib g : gibs) {
            float a = (float) Math.min(1, g.life / g.max * 2);
            blendRect(g.x + ox, g.y, g.size, g.size, shade(g.col, Math.max(k, 0.6f)), a);
        }

        // The verge on this side.
        fill(0, ROAD_BOT, W, H - ROAD_BOT, mixRaw(scale(s.grass, 0.85f), scale(pave, 0.85f), town * 0.8f));
        speckle(ROAD_BOT, H - ROAD_BOT, s.grass2, travelled * 1.15, 70, 1.15, ox);
        foreground(s, k, ox);

        if (rain > 0) drawRain(s, ox);
        if (flash > 0) blendRect(0, 0, W, H, 0xdfe6ff, (float) (flash * 0.35));
        for (Drop d : lens) {   // a splat where it hit, a run dripping down from it
            float a = (float) Math.min(0.8, d.life / 1.5);
            Random r = new Random((long) (d.x * 1000));
            for (int i = 0; i < 14; i++) blendRect(Math.floor(d.x + r.nextGaussian() * 1.4), Math.floor(d.y0 + r.nextGaussian() * 1.0), 1, 1, d.col, a);
            blendRect(Math.floor(d.x), d.y0, 1, d.y - d.y0 + 1, d.col, a * 0.85f);
            blendRect(Math.floor(d.x), d.y, 1, 1, scale(d.col, 0.8f), a);
        }
        finish(k);
    }

    // ----- sky: four-by-four ordered dithering between bands, so it blends without stripes
    static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};

    private void drawSky(Sky s, double flash) {
        int top = 0, bot = HORIZON * S;
        for (int y = top; y < bot; y++) {
            double t = y / (double) bot;
            double u = t * 2;
            int a = u < 1 ? s.sky[0] : s.sky[1], b = u < 1 ? s.sky[1] : s.sky[2];
            double f = u < 1 ? u : u - 1;
            // Dither at art-pixel size (so it reads as pixel art), smooth between bands.
            int ay = y / S;
            int row = y * BW;
            // The row's two colours and where between them it is: once per row.
            double band = Math.floor(f * 4), frac = f * 4 - band;
            int lo = mixRaw(a, b, (float) (band / 4)), hi = mixRaw(a, b, (float) Math.min(1, (band + 1) / 4));
            int bayerRow = (ay & 3) * 4;
            for (int x = 0; x < BW; x++) {
                double thr = (BAYER[bayerRow + ((x / S) & 3)] + 0.5) / 16.0;
                buf[row + x] = frac > thr ? hi : lo;
            }
        }
        if (flash > 0) blendRect(0, 0, W, HORIZON, 0xb8c2e0, (float) flash);
        if (s.stars) {
            for (int i = 0; i < 70; i++) {
                double tw = 0.5 + 0.5 * Math.sin(cycle * (1 + hash(i + 3) * 3) + i);
                if (hash(i) > 0.35) blendRect(Math.floor(hash(i + 7) * W), Math.floor(hash(i + 13) * 48), 1, 1, 0xc8d0e4, (float) (0.3 + 0.6 * tw));
            }
            // The moon, low and sick-looking.
            disc(196, 18, 6, 0xd9d4b8, 1f);
            disc(198, 16, 5.4, s.sky[0], 1f);
            blendDisc(195, 18, 11, 0x9aa0a8, 0.08f);
        } else if (s.sun >= 0) {
            disc(186, 50, 6, s.sun, 1f);
            blendDisc(186, 50, 14, s.sun, 0.18f);
            blendDisc(186, 50, 24, s.sun, 0.08f);
        }
        // Clouds drifting slowly, dithered.
        for (int i = 0; i < 7; i++) {
            double cx = ((hash(i + 40) * (W + 120) - travelled * 0.03 - cycle * 1.5) % (W + 120) + W + 120) % (W + 120) - 60;
            double cy = 10 + hash(i + 41) * 38;
            int col = mixRaw(s.sky[1], s.sky[0], 0.5f);
            for (int j = 0; j < 5; j++) {
                ditherBlob(cx + j * 7 - 14, cy + Math.sin(j * 1.7 + i) * 2, 9 + hash(i * 5 + j) * 7, 3.5, col, 0.55f);
            }
        }
    }

    // ----- the burning town on the skyline
    private void skyline(Sky s, float k, double ox) {
        double off = travelled * 0.07;
        int sil = scale(s.hillFar, 0.62f);
        // The town burns: a dirty glow along the horizon, stronger after dark.
        double sink = rural * 38;   // the town drops behind the hills in the country
        float glow = ((1 - k) * 0.55f + 0.08f) * (float) (1 - rural * 0.85);
        for (int y = 0; y < 26; y++) {
            float t = 1 - y / 26f;
            blendRect(0, HORIZON - 12 - y, W, 1, 0x8a3a1e, glow * t * t);
        }
        for (int i = -2; i < 34; i++) {
            int id = i + (int) Math.floor(off / 9);
            double x = i * 9 - (off % 9) + ox * 0.3;
            if (hash(id * 3 + 1) < 0.35) continue;   // gaps in the skyline
            double h = 6 + hash(id) * 16 - sink;
            if (h < -12) continue;
            fill(x, HORIZON - 12 - h, 8, h + 12, sil);
            // Broken tops: a stepped roof, a water tower, or a jagged collapse.
            double kind = hash(id * 5 + 2);
            if (kind < 0.25) fill(x + 2, HORIZON - 14 - h, 4, 2, sil);
            else if (kind < 0.4) { fill(x + 3, HORIZON - 17 - h, 1, 5, sil); fill(x + 2, HORIZON - 18 - h, 3, 1, sil); }
            else if (kind < 0.6) for (int j = 0; j < 8; j++) fill(x + j, HORIZON - 12 - h, 1, 1 + Math.floor(hash(id * 9 + j) * 3), s.sky[2]);
            if (k >= 0.6f) for (int w = 0; w < 6; w++)   // dark empty windows by day
                if (hash(id * 13 + w) > 0.4) fill(x + 1 + (w % 2) * 4, HORIZON - 10 - h + 2 + (w / 2) * 4, 2, 2, scale(sil, 0.8f));
            // Lit windows, a few, at night.
            if (k < 0.6f) for (int w = 0; w < 4; w++) {
                if (hash(id * 7 + w) > 0.72) fill(x + 1 + (w % 2) * 4, HORIZON - 10 - h + 2 + (w / 2) * 4, 1, 1, 0xc49a52);
            }
            // Some of it is burning.
            if (hash(id * 11) > 0.82) {
                double fl = 0.5 + 0.5 * Math.sin(cycle * 7 + id) * Math.sin(cycle * 3.1 + id * 2);
                blendDisc(x + 4, HORIZON - 12 - h, 8 + fl * 3, 0xe0662a, (float) (0.22 + 0.18 * fl));
                for (int f = 0; f < 4; f++) {   // flames on the roof, and the windows below lit by fire
                    double fh = 1 + Math.abs(Math.sin(cycle * 8 + f * 1.9 + id)) * 3;
                    fill(x + 1 + f * 2, HORIZON - 12 - h - fh, 2, fh, f % 2 == 0 ? 0xf0a040 : 0xd8582a);
                }
                for (int w = 0; w < 4; w++) fill(x + 1 + (w % 2) * 4, HORIZON - 9 - h + (w / 2) * 4, 2, 2, w == (int) (cycle * 3 + id) % 4 ? 0xffc060 : 0xc0602a);
                for (int p = 0; p < 6; p++) {   // its smoke column
                    double t = ((cycle * 0.35 + p / 6.0) % 1.0);
                    ditherBlob(x + 4 + t * 10 + Math.sin(p + cycle) * 1.5, HORIZON - 14 - h - t * 34, 2 + t * 6, 1.6 + t * 4,
                            mixRaw(0x1c1a1c, s.sky[1], 0.25f), (float) (0.7 * (1 - t)));
                }
            }
        }
    }

    /** Out in the country: barns, silos, farmhouses and windmills on the far hills, behind the near ones. */
    private void farms(Sky s, float k, double ox) {
        double p = 0.12, off = travelled * p, gap = 34;
        if (rural <= 0) return;
        int col = scale(s.hillFar, 0.55f), roof = scale(s.hillFar, 0.4f);
        // Like the town sinking, the farms rise from behind the far hills as the country opens up
        // (this far back the hills scroll too slowly for much to come into view on a short ride).
        double rise = (1 - smooth(0, 0.7, rural)) * 18;
        for (int i = -2; i < W / gap + 3; i++) {
            int id = i + (int) Math.floor(off / gap);
            double lx = id * gap + hash(id + 600) * 14;
            if (hash(id + 601) > 0.75) continue;
            double x = lx - off + ox * 0.5;
            double u = (x - ox + off) * 0.03;
            double base = 64 - (Math.sin(u) * 8 + Math.sin(u * 2.3 + 1.7) * 8 * 0.45) + 3 + rise;
            double kind = hash(id + 602);
            if (kind < 0.4) {   // a barn with a gambrel roof, maybe a silo
                fill(x, base - 6, 10, 6, col);
                fill(x + 1, base - 8, 8, 2, roof);
                fill(x + 3, base - 10, 4, 2, roof);
                fill(x + 4, base - 4, 2, 4, scale(col, 0.7f));
                if (kind < 0.25) { fill(x + 11, base - 13, 3, 13, col); fill(x + 11, base - 14, 3, 1, roof); }
            } else if (kind < 0.7) {   // a farmhouse, maybe a light on
                fill(x, base - 5, 7, 5, col);
                for (int r = 0; r < 3; r++) fill(x - 1 + r, base - 6 - r, 9 - 2 * r, 1, roof);
                if (k < 0.6f && hash(id + 603) > 0.6) fill(x + 2, base - 3, 1, 1, 0xc49a52);
            } else {   // a windmill on a tower
                fill(x + 2, base - 12, 1, 12, roof);
                double a = cycle * 1.5 + id;
                for (int b = 0; b < 4; b++)
                    for (int r = 1; r < 4; r++)
                        fill(x + 2 + Math.cos(a + b * Math.PI / 2) * r, base - 12 + Math.sin(a + b * Math.PI / 2) * r, 1, 1, roof);
            }
        }
    }

    private void treeline(Sky s, double ox) {
        double off = travelled * 0.55;
        for (int i = -2; i < 30; i++) {
            int id = i + (int) Math.floor(off / 9);
            double x = i * 9 - (off % 9) + hash(id) * 5 + ox;
            // In town, houses and shops stand among the trees.
            if (hash(id + 300) < 0.5 * (1 - ruralAt(id * 9, 0.55))) { building(x, 85, id, s); continue; }
            if (hash(id + 77) < 0.6) pine(x, 85, 10 + (int) Math.floor(hash(id + 5) * 11), s);
            else deadTree(x, 85, 12 + (int) Math.floor(hash(id + 6) * 8), s, id);
        }
    }

    /** A house or a shop by the road in town: dark, boarded, some with a light on. */
    private void building(double x, int base, int id, Sky s) {
        int wall = scale(s.treeDark, 1.25f), dark = scale(s.treeDark, 0.7f);
        float k = s.light;
        if (hash(id + 301) < 0.5) {   // a house with a pitched roof
            fill(x - 4, base - 8, 9, 8, wall);
            for (int r = 0; r < 4; r++) fill(x - 5 + r, base - 9 - r, 11 - 2 * r, 1, dark);
            fill(x - 2, base - 6, 2, 2, k < 0.6f && hash(id + 302) > 0.75 ? 0xb08040 : dark);
            fill(x + 2, base - 5, 2, 5, dark);
        } else {   // a shop: flat roof, a sign, a broken front
            fill(x - 5, base - 11, 12, 11, wall);
            fill(x - 5, base - 12, 12, 1, dark);
            fill(x - 4, base - 10, 10, 2, hash(id + 303) > 0.5 ? scale(0x5a2a22, k) : scale(0x2a3a4a, k));
            fill(x - 4, base - 6, 10, 4, dark);
            if (hash(id + 304) > 0.6) fill(x - 1, base - 6, 3, 1, scale(0x2a2420, k));   // boards
        }
    }

    private void powerLines(Sky s, float k, double ox) {
        double off = travelled * 0.85, gap = 70;
        int pole = shade(0x2a2420, k), wire = shade(0x1a1816, k);
        for (int i = -1; i < 6; i++) {
            int id = i + (int) Math.floor(off / gap);
            double x = i * gap - (off % gap) + ox;
            double lean = (hash(id) - 0.5) * 3;
            for (int y = 0; y < 26; y++) fill(x + lean * y / 26.0, 86 - y, 1, 1, pole);
            fill(x + lean - 3, 61, 7, 1, pole);
            // Sagging wires to the next pole, one snapped.
            if (hash(id + 3) > 0.15) {
                double x2 = x + gap;
                for (double t = 0; t <= 1; t += 1.0 / 140) {
                    double sag = Math.sin(t * Math.PI) * 6;
                    blendRect(x + lean + (x2 - x) * t - 2, 62 + sag, 0.34, 0.34, wire, 0.9f);
                    blendRect(x + lean + (x2 - x) * t + 2, 63 + sag * 1.1, 0.34, 0.34, wire, 0.9f);
                }
            } else {
                for (double t = 0; t <= 1; t += 1.0 / 60) blendRect(x + lean + 2 + t * 3, 62 + t * 22, 0.34, 0.34, wire, 0.9f);
            }
        }
    }

    /** Things at the road's edge, moving at road speed: guard rail posts, mile markers, the odd sign. */
    private void roadside(Sky s, float k, double ox) {
        int post = shade(0x8a8678, k), dark = shade(0x3a3832, k);
        double gap = 16;
        for (int i = -1; i < W / gap + 2; i++) {
            int id = i + (int) Math.floor(travelled / gap);
            double x = i * gap - (travelled % gap) + ox;
            if (hash(id + 900) < 0.12) continue;   // a post gone
            fill(x, ROAD_TOP - 5, 1, 5, post);
            fill(x + 1, ROAD_TOP - 5, 1, 5, dark);
            if (hash(id + 901) > 0.2) fill(x, ROAD_TOP - 4, gap, 1, shade(0x9e9a8c, k * 0.9f));   // the rail, bent here and there
        }
        double sg = 260;
        for (int i = -1; i < 3; i++) {
            int id = i + (int) Math.floor(travelled / sg);
            double x = i * sg - (travelled % sg) + 120 + ox;
            drawSign(x, id, k);
        }
    }

    /**
     * A sign at the road's edge, standing on the verge (its feet on the ground
     * line just above the road): a green highway sign on two steel posts, a
     * speed limit sign, or a billboard on wooden legs. Light posts and an
     * outline so they read as signs at night too.
     */
    private void drawSign(double x, int id, float k) {
        double g = ROAD_TOP - 1;   // where the posts stand
        float kk = Math.max(k, 0.55f);
        int steel = shade(0x9a9a92, kk), steelDark = shade(0x5a5a54, kk), white = shade(0xe6e4d8, kk), ink = shade(0x141414, kk);
        double kind = hash(id + 950);
        if (kind < 0.45) {   // green highway sign: "LOUISVILLE 12 ->" as white strokes
            fill(x + 3, g - 17, 1, 17, steel); fill(x + 4, g - 17, 1, 17, steelDark);
            fill(x + 16, g - 17, 1, 17, steel); fill(x + 17, g - 17, 1, 17, steelDark);
            boolean crooked = hash(id + 953) > 0.6;   // one bolt gone: it hangs down at one end
            for (int col = 0; col < 21; col++) {
                double drop = crooked ? Math.floor(col / 7.0) : 0;
                fill(x + col, g - 27 + drop, 1, 10, col == 0 || col == 20 ? ink : shade(0x2c6a3e, kk));
                fill(x + col, g - 27 + drop, 1, 1, ink);
                fill(x + col, g - 18 + drop, 1, 1, ink);
                if (col >= 1 && col <= 19) {   // white border
                    fill(x + col, g - 26 + drop, 1, 1, white);
                    fill(x + col, g - 19 + drop, 1, 1, white);
                }
                if (col == 1 || col == 19) fill(x + col, g - 26 + drop, 1, 8, white);
                if (col >= 3 && col <= 13 && hash(id * 31 + col) > 0.25) fill(x + col, g - 24 + drop, 1, 2, white);   // the town's name
                if (col >= 3 && col <= 6 && col != 5) fill(x + col, g - 21 + drop, 1, 1, white);   // the miles
                if (col >= 13 && col <= 17) fill(x + col, g - 21 + drop, 1, 1, white);   // an arrow
                if (col == 16) fill(x + col, g - 22 + drop, 1, 3, white);
            }
            for (int b = 0; b < 4; b++)   // bullet holes
                if (hash(id * 7 + b) > 0.45) fill(x + 2 + Math.floor(hash(id * 7 + b + 1) * 17), g - 25 + Math.floor(hash(id * 7 + b + 2) * 6), 1, 1, ink);
            if (hash(id + 952) > 0.5) crowOn(x + 6, g - 28, k);
        } else if (kind < 0.7) {   // speed limit: a white plate on one post
            fill(x + 3, g - 13, 1, 13, steel); fill(x + 4, g - 13, 1, 13, steelDark);
            fill(x, g - 21, 8, 9, ink);
            fill(x + 1, g - 20, 6, 7, white);
            fill(x + 1, g - 19, 6, 1, ink);   // "SPEED LIMIT" as a dark line
            for (int d = 0; d < 2; d++) {   // "55"
                double dx = x + 1.5 + d * 3;
                fill(dx, g - 17, 2, 1, ink); fill(dx, g - 17, 1, 2, ink); fill(dx, g - 16, 2, 1, ink);
                fill(dx + 1, g - 16, 1, 2, ink); fill(dx, g - 15, 2, 1, ink);
            }
            if (hash(id + 951) > 0.5) blendRect(x + 4, g - 20, 3, 4, 0x6a0c0a, 0.75f);   // bloody handprint
        } else {   // billboard on wooden legs, its ad faded and torn
            int wood = shade(0x5a4430, kk), woodDark = shade(0x3a2c20, kk);
            for (int leg : new int[] {4, 21}) { fill(x + leg, g - 16, 2, 16, wood); fill(x + leg + 1, g - 16, 1, 16, woodDark); }
            fill(x + 2, g - 10, 22, 1, woodDark);   // a cross brace
            fill(x, g - 30, 27, 14, ink);
            int[] ad = {0xb04a2a, 0xd8b45a, 0x3a6a9a, 0x8a3a6a};
            int a1 = ad[(int) (hash(id + 954) * 4) % 4], a2 = ad[(int) (hash(id + 955) * 4) % 4];
            fill(x + 1, g - 29, 25, 12, shade(mixRaw(a1, 0xb8b4a4, 0.45f), kk));
            fill(x + 2, g - 28, 10, 10, shade(mixRaw(a2, 0xb8b4a4, 0.35f), kk));   // the picture
            for (int r = 0; r < 3; r++) fill(x + 14, g - 27 + r * 3, 10 - r * 3, 1, shade(0x2a2a2a, kk));   // its words
            fill(x + 17, g - 29, 6, 5, shade(0xc8c4b4, kk));   // a torn-off strip
            if (hash(id + 951) > 0.35)   // "HELP" sprayed across it
                for (int c = 0; c < 4; c++) { fill(x + 5 + c * 4, g - 24, 1, 4, 0x8a1410); fill(x + 5 + c * 4, g - 24, 2, 1, 0x8a1410); }
            if (hash(id + 952) > 0.4) crowOn(x + 18, g - 31, k);
        }
    }

    private void crowOn(double x, double y, float k) {
        int c = shade(0x101012, Math.max(k, 0.8f));
        fill(x, y - 1, 2, 2, c);
        fill(x + 2, y - 1, 1, 1, c);
    }

    /** The near side, closer than the road, so it rushes past fastest: fence posts and tall weeds, blurred. */
    private void foreground(Sky s, float k, double ox) {
        double f = travelled * 1.7, gap = 44;
        int wood = shade(0x2a221c, k * 0.8f), wire = shade(0x161412, k);
        for (int i = -1; i < W / gap + 2; i++) {
            int id = i + (int) Math.floor(f / gap);
            double x = i * gap - (f % gap) + ox * 1.6;
            fill(x, H - 16, 3, 16, wood);
            blendRect(x - 2, H - 16, 7, 16, wood, 0.25f);   // smeared by speed
            for (double t = 0; t < gap; t += 1.0 / S) {
                blendRect(x + t, H - 13 + Math.sin(t / gap * Math.PI) * 1.5, 1.0 / S, 0.34, wire, 0.9f);
                blendRect(x + t, H - 8 + Math.sin(t / gap * Math.PI) * 1.5, 1.0 / S, 0.34, wire, 0.9f);
            }
            for (int w = 0; w < 6; w++) {   // weeds
                double wx = x + 6 + hash(id * 7 + w) * (gap - 8), wh = 3 + hash(id * 7 + w + 1) * 6;
                fill(wx, H - wh, 1, wh, scale(s.grass2, 0.6f));
            }
        }
    }

    private void drawRoad(Sky s, float k, double ox) {
        fill(0, ROAD_TOP, W, ROAD_BOT - ROAD_TOP, s.road);
        // Asphalt grain, patched and cracked, scrolling with the road.
        for (int i = 0; i < 160; i++) {
            double x = ((hash(i + 50) * (W + 30) - travelled % (W + 30)) % (W + 30) + W + 30) % (W + 30) - 15 + ox;
            double y = ROAD_TOP + 1 + hash(i + 51) * (ROAD_BOT - ROAD_TOP - 2);
            int c = hash(i + 52) > 0.5 ? scale(s.road, 0.82f) : scale(s.road, 1.12f);
            fill(x, Math.floor(y), 2 + Math.floor(hash(i + 53) * 5), 1, c);
        }
        for (int i = 0; i < 14; i++) {   // potholes and old stains
            double x = ((hash(i + 90) * (W + 60) - travelled % (W + 60)) % (W + 60) + W + 60) % (W + 60) - 30 + ox;
            double y = ROAD_TOP + 3 + hash(i + 91) * (ROAD_BOT - ROAD_TOP - 6);
            double r = 1 + hash(i + 92) * 2.5;
            int c = hash(i + 93) > 0.6 ? mixRaw(s.road, 0x3a0806, 0.6f) : scale(s.road, 0.7f);
            fill(Math.floor(x - r), Math.floor(y), Math.ceil(r * 2), 1, c);
            fill(Math.floor(x - r * 0.6), Math.floor(y) - 1, Math.ceil(r * 1.2), 1, c);
        }
        int edge = shade(0x9a947e, k * 0.95f);
        fill(0, ROAD_TOP, W, 1, edge);
        fill(0, ROAD_BOT - 1, W, 1, edge);
        double dOff = travelled % 18;
        for (int x = -18; x < W + 18; x += 18) fill(x - dOff + ox, (ROAD_TOP + ROAD_BOT) / 2.0 - 0.5, 9, 1, s.line);
        // A long smear where something was dragged.
        double sm = ((900 - travelled % 900) % 900) - 200 + ox;
        for (int j = 0; j < 60; j++) blendRect(sm + j * 1.5, 116 + Math.sin(j * 0.3) * 1.5, 1.6, 1.2, 0x4a0a08, 0.5f * (1 - j / 60f));
    }

    private void drawBus(double x, double ground, double yawNow, float k) {
        if (bus == null) {   // no sprites: a plain bus shape
            fill(x - 32, ground - 22, 64, 18, shade(liv.body, k));
            fill(x - 30, ground - 18, 56, 6, shade(0x2c3640, k));
            fill(x - 24, ground - 4, 8, 4, 0x111111); fill(x + 14, ground - 4, 8, 4, 0x111111);
            return;
        }
        int best = 0;
        for (int i = 1; i < bus.yaws.length; i++) if (Math.abs(bus.yaws[i] - yawNow) < Math.abs(bus.yaws[best] - yawNow)) best = i;
        int[] f = bus.frames[best];
        double left = x - bus.ax, top = ground - bus.ay;
        // A shadow on the road.
        blendRect(left + 6, ground - 1.5, bus.fw - 10, 3, 0, 0.35f);
        // After dark the inside of the bus is lit: a weak bulb behind the
        // passengers, seen only through the panes (the glass mask), never on
        // the paint or the frames, and a little of it falls on the road.
        float lit = Math.max(0f, Math.min(1f, (0.78f - k) / 0.3f));
        boolean[] glass = bus.glass == null ? null : bus.glass[best];
        // Strip lights down the cabin, bright and steady; now and then they dip.
        double bulb = 0.97 + 0.03 * Math.sin(cycle * 23.0) - (Math.sin(cycle * 0.9) > 0.98 ? 0.25 : 0);
        int gTop = glass == null ? 0 : bus.glassTop[best], gBot = glass == null ? 0 : bus.glassBot[best];
        if (lit > 0 && glass != null) {
            for (int px = 0; px < bus.fw; px += 2) {
                boolean any = false;
                for (int py = gTop; py <= gBot && !any; py++) any = glass[py * bus.fw + px];
                if (any) {   // a pool of light on the road beside the bus
                    blendRect(left + px, ground - 1, 2, 3, 0xf0d898, 0.22f * lit * (float) bulb);
                    blendRect(left + px, ground + 2, 2, 3, 0xf0d898, 0.1f * lit * (float) bulb);
                }
            }
        }
        for (int py = 0; py < bus.fh; py++) {
            for (int px = 0; px < bus.fw; px++) {
                int c = f[py * bus.fw + px];
                if ((c >>> 24) < 128) continue;
                int rgb = shade(c & 0xffffff, Math.min(1f, k * 1.05f));
                if (lit > 0 && glass != null && glass[py * bus.fw + px]) {
                    double t = gBot > gTop ? (py - gTop) / (double) (gBot - gTop) : 0.5;
                    // Bright at the ceiling lights, a little warmer down by the seats.
                    int inside = mixRaw(0xfff2cc, 0xd8a868, (float) Math.min(1, t * 1.1));
                    inside = scale(inside, (float) bulb);
                    // Passengers: heads and shoulders against the light, some seats empty.
                    int seat = (int) Math.floor((px + 2) / 6.0);
                    int sx = (px + 2) % 6;
                    // The windows are only a few pixels tall, so the people are
                    // laid out by row up from the sill: seat backs on the bottom
                    // row, shoulders on the bottom two, a 2x2 head above (a tall
                    // one sits a row higher). About half the seats are empty.
                    int rb = bus.sill[best][px] - py;   // rows up from this window's own sill
                    // The door's glass goes lower than the side windows: no seat there, nobody sitting.
                    boolean door = bus.sill[best][px] > bus.seatSill[best] + 1;
                    if (rb == 0 && !door) inside = scale(inside, 0.75f);
                    if (!door && hash(seat * 31 + 7) > 0.5) {
                        int headLo = hash(seat * 13 + 1) > 0.55 ? 3 : 2;
                        boolean head = rb >= headLo && rb <= headLo + 1 && sx >= 2 && sx <= 3;
                        boolean shoulders = rb <= 1 && sx >= 1 && sx <= 4;
                        if (head || shoulders) inside = mixRaw(scale(inside, 0.4f), 0x2a2018, 0.35f);
                    }
                    // Keep a little of the glass (dirt, cracks, mesh) over it.
                    rgb = mixRaw(rgb, inside, lit * 0.93f);
                }
                fill(left + px, top + py, 1, 1, rgb);
            }
        }
    }

    private void headlights(double x0, double y, float k) {
        float strength = (0.8f - k) * 0.35f;
        for (double x = x0; x < x0 + 90 && x < W; x += 1.0 / S) {
            double t = (x - x0) / 90.0;
            double top = y - 3 - 9 * t, bot = y + 2 + 10 * t;
            blendRect(x, top, 1.0 / S, bot - top, 0xf0dfa4, strength * (float) (1 - t));
        }
        // Dust and rain in the beam.
        for (int i = 0; i < 24; i++) {
            double t = (hash(i + 300) + cycle * 0.4 * (0.5 + hash(i + 301))) % 1.0;
            double px = x0 + t * 80, py = y - 6 + hash(i + 302) * 14 - t * 4;
            blendRect(px, py, 0.67, 0.67, 0xf6ead0, strength * 2.2f * (float) (1 - t));
        }
        blendDisc(x0, y, 2, 0xfff2c8, 0.45f);
    }

    private void drawZombie(Walker z, double x, double y, float k) {
        int skin = shade(z.skin, k), cloth = shade(z.cloth, k), pants = shade(z.pants, k);
        int dark = shade(0x1b1716, k), gore = shade(0x6a0c0a, Math.max(k, 0.6f));
        blendRect(x - 3, y - 0.5, 7, 1.5, 0, 0.35f);
        if (z.crawler) {   // dragging itself along on its arms
            double p = Math.sin(z.phase * 1.4);
            fill(x - 4, y - 3, 7, 2, cloth); fill(x + 3, y - 4, 3, 3, skin);
            fill(x - 6 - p, y - 2, 3, 1, pants); fill(x + 5 + p, y - 2, 2, 1, skin);
            fill(x - 7, y - 1, 6, 1, gore);
            return;
        }
        double ph = z.phase;
        double s1 = Math.sin(ph * Math.PI), s2 = Math.sin(ph * Math.PI + Math.PI);
        int dir = z.dir == 0 ? -1 : z.dir;
        double lurch = Math.sin(ph * Math.PI * 2) * 0.5;
        // Legs: a stiff, dragging stride.
        fill(x - 1 + s1 * 1.2, y - 6, 1, 6, pants);
        fill(x + 1 + s2 * 1.2, y - 6, 1, 6 - Math.max(0, s2), pants);
        fill(x - 1 + s1 * 1.2, y - 1, 2, 1, dark);
        fill(x + 1 + s2 * 1.2, y - 1, 2, 1, dark);
        // Hunched body, torn shirt with blood down it.
        double bx = x - 2 + lurch * dir * 0.6, by = y - 12;
        fill(bx, by, 5, 6, cloth);
        fill(bx + (dir < 0 ? 0 : 4), by, 1, 6, scale(cloth, 0.75f));
        fill(bx + 2, by + 1, 1, 3, gore);
        fill(bx + 1, by + 5, 3, 1, scale(cloth, 0.8f));
        // Arms out in front, reaching.
        double ay = by + 1 + Math.sin(ph * 2) * 0.6;
        fill(bx + (dir < 0 ? -4 : 5), ay, 4 * z.reach, 1, cloth);
        fill(bx + (dir < 0 ? -5 : 5 + 4 * z.reach), ay, 1, 1, skin);
        fill(bx + (dir < 0 ? -3 : 5), ay + 2, 3 * z.reach, 1, skin);
        // Head forward and down, sunken eyes, open jaw.
        double hx = bx + (dir < 0 ? -1 : 2), hy = by - 4 + Math.abs(lurch) * 0.4;
        fill(hx, hy, 4, 4, skin);
        fill(hx, hy, 4, 1, scale(z.skin == SKIN[4] ? 0x2a2420 : 0x3a3028, k));   // hair
        fill(hx + (dir < 0 ? 0 : 3), hy + 1, 1, 1, dark);
        fill(hx + (dir < 0 ? 0 : 2), hy + 3, 2, 1, gore);
    }

    private void drawCorpse(Corpse c, double x, double y, float k) {
        Random r = new Random(c.seed);
        int pool = shade(0x480807, Math.max(k, 0.55f));
        for (int i = 0; i < 22; i++) {
            double dx = -6 + r.nextDouble() * 12, dy = -1 + r.nextDouble() * 3;
            fill(x + dx, y + dy, 1 + r.nextInt(2), 1, pool);
        }
        fill(x - 4, y - 2, 4, 2, shade(c.cloth, k));
        fill(x, y - 2, 3, 2, shade(c.pants, k));
        fill(x - 6, y - 2, 2, 2, shade(c.skin, k));
        fill(x - 7, y - 1, 2, 1, shade(c.skin, k * 0.9f));
        fill(x + 3, y - 1, 2, 1, shade(0x1c1816, k));
        fill(x - 3, y - 1, 1, 1, shade(0x8a1814, Math.max(k, 0.6f)));
    }

    private void drawCrow(Crow c, double x, float k) {
        int col = shade(0x101012, Math.max(k, 0.8f));
        if (!c.flying) {
            fill(x, c.y - 2, 2, 2, col);
            fill(x + (Math.sin(c.phase) > 0 ? 2 : -1), c.y - 2 + (Math.sin(c.phase * 1.7) > 0.6 ? 1 : 0), 1, 1, col);
            return;
        }
        double flap = Math.sin(c.phase);
        fill(x, c.y, 2, 1, col);
        fill(x - 2, c.y - (flap > 0 ? 1 : -1), 2, 1, col);
        fill(x + 2, c.y - (flap > 0 ? 1 : -1), 2, 1, col);
    }

    private void drawWreck(Wreck w, double x, float k) {
        int body = shade(w.colour, k * 0.85f), dark = shade(0x141414, k);
        double y = 91;
        blendRect(x - 1, y + 1, 24, 2, 0, 0.35f);
        if (w.flipped) {
            fill(x, y - 5, 22, 5, body);
            fill(x + 3, y - 1, 4, 2, dark); fill(x + 15, y - 1, 4, 2, dark);
            fill(x + 4, y - 7, 3, 2, dark); fill(x + 15, y - 7, 3, 2, dark);
        } else {
            fill(x, y - 6, 22, 5, body);
            fill(x + 4, y - 10, 12, 4, scale(body, 1.1f));
            fill(x + 5, y - 9, 4, 2, dark); fill(x + 11, y - 9, 4, 2, dark);   // windows gone
            fill(x + 2, y - 1, 4, 2, dark); fill(x + 16, y - 1, 4, 2, dark);
            fill(x + 8, y - 5, 3, 1, shade(0x6b4428, k));   // rust
        }
        if (w.burning) {
            double fl = 0.5 + 0.5 * Math.sin(cycle * 13 + w.seed % 7) * Math.sin(cycle * 7.3);
            blendDisc(x + 10, y - 7, 9 + fl * 3, 0xe06a2a, 0.2f + (float) fl * 0.15f);
            // It burns inside: the empty windows glow, and the flames come up
            // out of the cabin and the engine bay, rooted below the roof line.
            if (!w.flipped) {
                int glow = Math.sin(cycle * 11 + w.seed % 5) > 0 ? 0xf0a040 : 0xd8582a;
                fill(x + 5, y - 9, 4, 2, glow); fill(x + 11, y - 9, 4, 2, glow);
            }
            for (int i = 0; i < 6; i++) {
                if (hash((int) (w.seed % 997) + i) < 0.25) continue;   // gaps: tongues of fire, not a wall
                double fx = x + 2 + i * 3.2;
                boolean cabin = !w.flipped && fx >= x + 4 && fx < x + 15;
                double base = w.flipped ? y - 3 : cabin ? y - 8 : y - 4;   // inside the body
                double fh = (cabin ? 4 : 3) + Math.abs(Math.sin(cycle * 9 + i * 1.3)) * (cabin ? 4 : 3);
                fill(fx, base - fh, 2, fh, i % 2 == 0 ? 0xf0a040 : 0xe0602a);
                fill(fx, base - fh * 0.45, 2, fh * 0.45, 0xffd27a);
            }
            // The car's lower body over the flames' roots: the fire rises out of
            // it, and the car keeps its shape. Scorched where it burns.
            int scorched = scale(mixRaw(body, 0x1a1210, 0.45f), 1f);
            if (w.flipped) {
                fill(x, y - 3, 22, 3, scorched);
                fill(x + 3, y - 1, 4, 2, dark); fill(x + 15, y - 1, 4, 2, dark);
            } else {
                fill(x, y - 5, 22, 4, scorched);
                fill(x + 2, y - 1, 4, 2, dark); fill(x + 16, y - 1, 4, 2, dark);
            }
        }
        for (Puff p : puffs) if (p.smoke && Math.abs(p.x - w.x - 10) < 12) drawPuff(p, p.x - travelled, k);
    }

    private void drawPuff(Puff p, double x, float k) {
        float a = (float) (p.life / p.max) * (p.smoke ? 0.55f : 0.35f);
        int col = p.smoke ? shade(0x26221f, Math.max(k, 0.5f)) : shade(0x7a7670, k);
        ditherBlob(x, p.y, p.r, p.r * 0.8, col, a);
    }

    private void drawRain(Sky s, double ox) {
        int col = mixRaw(s.sky[2], 0xb8c4d8, 0.5f);
        int n = (int) (160 * rain);
        for (int i = 0; i < n; i++) {
            double speed = 140 + hash(i + 500) * 60;
            double x = ((hash(i + 501) * (W + 40) - cycle * 30 - travelled * 0.2) % (W + 40) + W + 40) % (W + 40) - 20 + ox;
            double y = ((hash(i + 502) * (H + 20) + cycle * speed) % (H + 20)) - 10;
            for (int j = 0; j < 4; j++) blendRect(x - j * 0.67, y + j * 1.2, 0.34, 1.2, col, 0.35f);
        }
    }

    private void finish(float k) {
        // A grim grade: a little desaturated, cold in the shadows; vignette; grain.
        for (int i = 0; i < buf.length; i++) {
            int c = buf[i];
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            int l = (r * 30 + g * 59 + b * 11) / 100;
            r = (r * 82 + l * 18) / 100; g = (g * 84 + l * 16) / 100; b = (b * 84 + l * 16) / 100 + (l < 60 ? 3 : 0);
            float v = vignette[i];
            if (v > 0) { float m = 1 - v; r = (int) (r * m); g = (int) (g * m); b = (int) (b * m); }
            buf[i] = (Math.min(255, r) << 16) | (Math.min(255, g) << 8) | Math.min(255, b);
        }
        for (int i = 0; i < 260 * S; i++) {
            int p = rng.nextInt(buf.length);
            buf[p] = rng.nextBoolean() ? scale(buf[p], 0.88f) : mixRaw(buf[p], 0xffffff, 0.05f);
        }
    }

    // ----- shapes
    private void pine(double x, int base, int h, Sky s) {
        for (int i = 0; i < h; i++) {
            double w = Math.max(1, (h - i) * 0.55 * (1 - (i % 3) * 0.12));
            fill(x - w / 2.0, base - i, w, 1, i % 3 == 0 ? s.treeDark : s.tree);
        }
        fill(x, base, 1, 2, shade(0x2a2018, s.light));
    }

    private void deadTree(double x, int base, int h, Sky s, int id) {
        int c = s.treeDark;
        fill(x, base - h, 1, h + 1, c);
        for (int b = 0; b < 4; b++) {
            double by = base - h * (0.45 + b * 0.14);
            int dir = (id + b) % 2 == 0 ? 1 : -1;
            double len = 2 + hash(id * 4 + b) * 4;
            for (int j = 0; j < len; j++) fill(x + dir * j, by - j * 0.6, 1, 1, c);
        }
    }

    private void hill(int y0, double amp, double freq, double off, int colour, double ox) {
        for (int sx = 0; sx < BW; sx++) {
            double u = (sx / (double) S - ox + off) * freq;
            double top = y0 - (Math.sin(u) * amp + Math.sin(u * 2.3 + 1.7) * amp * 0.45);
            int ty = Math.max(0, (int) Math.round(top * S));
            // Down to the verge (84): everything below is painted over anyway.
            int end = Math.min(BH, 84 * S);
            for (int yy = ty; yy < end; yy++) buf[yy * BW + sx] = colour;
        }
    }

    private void speckle(int y0, int h, int col, double scroll, int n, double par, double ox) {
        for (int i = 0; i < n; i++) {
            double gx = ((hash(i + y0) * (W + 40) - scroll % (W + 40)) % (W + 40) + W + 40) % (W + 40) - 20 + ox * par;
            double gy = y0 + Math.floor(hash(i + y0 + 3) * h);
            fill(gx, gy, 1 + Math.floor(hash(i + 7) * 2), 1, col);
            if (hash(i + 9) > 0.7) fill(gx, gy - 1, 1, 1, col);   // a tuft
        }
    }

    private void disc(double cx, double cy, double r, int c, float a) {
        for (int sy = (int) ((cy - r) * S); sy <= (cy + r) * S; sy++) {
            for (int sx = (int) ((cx - r) * S); sx <= (cx + r) * S; sx++) {
                double dx = sx / (double) S - cx, dy = sy / (double) S - cy;
                if (dx * dx + dy * dy <= r * r && sx >= 0 && sx < BW && sy >= 0 && sy < BH) {
                    buf[sy * BW + sx] = a >= 1 ? c : mixRaw(buf[sy * BW + sx], c, a);
                }
            }
        }
    }

    private void blendDisc(double cx, double cy, double r, int c, float a) {
        for (int sy = (int) ((cy - r) * S); sy <= (cy + r) * S; sy++) {
            for (int sx = (int) ((cx - r) * S); sx <= (cx + r) * S; sx++) {
                double dx = sx / (double) S - cx, dy = sy / (double) S - cy;
                double d = Math.sqrt(dx * dx + dy * dy) / r;
                if (d <= 1 && sx >= 0 && sx < BW && sy >= 0 && sy < BH) {
                    buf[sy * BW + sx] = mixRaw(buf[sy * BW + sx], c, (float) (a * (1 - d * d)));
                }
            }
        }
    }

    /** A soft blob, dithered at art-pixel size so its edge stays pixel art. */
    private void ditherBlob(double cx, double cy, double rx, double ry, int c, float a) {
        for (int ay = (int) Math.floor(cy - ry); ay <= cy + ry; ay++) {
            for (int ax = (int) Math.floor(cx - rx); ax <= cx + rx; ax++) {
                double dx = (ax + 0.5 - cx) / rx, dy = (ay + 0.5 - cy) / ry;
                double d = dx * dx + dy * dy;
                if (d > 1) continue;
                // Soft alpha held to four steps, the step chosen by an ordered dither:
                // smooth from afar, still whole art pixels up close.
                double cover = Math.min(1, (1 - d) * 1.8) * a;
                double thr = (BAYER[(ay & 3) * 4 + (ax & 3)] + 0.5) / 16.0;
                double step = Math.floor(cover * 4 + thr) / 4;
                if (step > 0) blendRect(ax, ay, 1, 1, c, (float) Math.min(1, step));
            }
        }
    }

    // ---------- buffer helpers (art-pixel coordinates, may be fractional)
    private void fill(double x, double y, double w, double h, int c) {
        int x0 = Math.max(0, (int) Math.round(x * S)), y0 = Math.max(0, (int) Math.round(y * S));
        int x1 = Math.min(BW, (int) Math.round((x + w) * S)), y1 = Math.min(BH, (int) Math.round((y + h) * S));
        for (int yy = y0; yy < y1; yy++) {
            int row = yy * BW;
            for (int xx = x0; xx < x1; xx++) buf[row + xx] = c;
        }
    }
    private void blendRect(double x, double y, double w, double h, int c, float a) {
        int x0 = Math.max(0, (int) Math.round(x * S)), y0 = Math.max(0, (int) Math.round(y * S));
        int x1 = Math.min(BW, (int) Math.round((x + w) * S)), y1 = Math.min(BH, (int) Math.round((y + h) * S));
        for (int yy = y0; yy < y1; yy++) for (int xx = x0; xx < x1; xx++) buf[yy * BW + xx] = mixRaw(buf[yy * BW + xx], c, a);
    }
    static double hash(int i) {
        double s = Math.sin(i * 127.1 + 311.7) * 43758.5453;
        return s - Math.floor(s);
    }
    static int shade(int c, float k) { return scale(c, k); }
    static int scale(int c, float k) {
        int r = Math.min(255, Math.max(0, Math.round(((c >> 16) & 255) * k)));
        int g = Math.min(255, Math.max(0, Math.round(((c >> 8) & 255) * k)));
        int b = Math.min(255, Math.max(0, Math.round((c & 255) * k)));
        return (r << 16) | (g << 8) | b;
    }
    static int mix(int a, int b, double t) { return mixRaw(a, b, (float) t); }
    static int mixRaw(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return (r << 16) | (g << 8) | bl;
    }
}
