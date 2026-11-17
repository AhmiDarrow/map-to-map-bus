package maptomapbus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

/**
 * The ride scene from docs/ride-screen-preview.html, drawn in software into a
 * 240 x 135 colour buffer: a sprite-stacked bus on a Kentucky road that swerves
 * round zombies or runs them over. RideScreen turns the buffer into rectangles.
 * No game classes are used here, so it is safe to run while the game reloads.
 */
final class Scene {
    static final int W = 240, H = 135;
    final int[] buf = new int[W * H];

    // ---------- liveries and times of day (same values as the preview)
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
                // A line added by another mod: a faded colour from its id.
                int h = lineId == null ? 0 : lineId.hashCode();
                int base = 0x606060 + (h & 0x3f3f3f);
                return new Livery(base, darken(base, 0.45f), lighten(base, 1.2f), darken(base, 0.7f));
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
    static final Sky DAY = new Sky(new int[] {0x8f9ea6, 0xa9b4b5, 0xc3c7bd}, 0xc8ccc4, 46, 0x7d8a80, 0x66745f,
            0x4c5d43, 0x3a4934, 0x68744c, 0x5c6744, 0x55575a, 0xbfb68a, 1.0f, false, -1);
    static final Sky DUSK = new Sky(new int[] {0x2c2b3a, 0x5a4b55, 0xa17561}, 0x96786e, 41, 0x4a4550, 0x3a3940,
            0x2e3229, 0x23271f, 0x3e4330, 0x353a29, 0x38393c, 0x8f845f, 0.78f, false, 0xd98f5c);
    static final Sky NIGHT = new Sky(new int[] {0x07080c, 0x0e1118, 0x1a1f28}, 0x3c465a, 46, 0x1a1d26, 0x141720,
            0x10140f, 0x0b0e0a, 0x171b14, 0x131711, 0x1d1e21, 0x4f4a3a, 0.5f, true, -1);
    /**
     * The sky at an hour of the game clock, blended between night, dusk and
     * day: night to 4:30, dawn to 7:30, day to 17:30, dusk to 21:00, night.
     */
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

    // ---------- bus voxel model: 36 long x 12 wide x 16 tall
    static final int L = 36, WD = 12, HH = 16;
    static final int TYRE = 0, HUB = 1, UNDER = 2, BODY = 3, STRIPE = 4, TRIM = 5, ROOF = 6, RUST = 7, GRILLE = 8,
            UNIT = 9, DOOR = 10, PLY = 11, PLYDARK = 12, BAGS = 13, GLASS = 14, GLASSF = 15, LAMP = 16, SIGN = 17;
    static final List<int[]>[] BUS = buildBus();
    static final List<int[]> FRONT = new ArrayList<>();
    static {
        for (List<int[]> s : BUS) for (int[] v : s) if (v[0] >= L - 2 && v[2] >= 3 && v[2] <= 10) FRONT.add(v);
    }

    @SuppressWarnings("unchecked")
    private static List<int[]>[] buildBus() {
        List<int[]>[] slices = new List[HH];
        for (int z = 0; z < HH; z++) {
            List<int[]> s = new ArrayList<>();
            for (int x = 0; x < L; x++) for (int y = 0; y < WD; y++) {
                boolean ex = x == 0 || x == L - 1, ey = y == 0 || y == WD - 1, shell = ex || ey;
                int c = -1;
                if (z <= 2) {
                    boolean axle = (x >= 5 && x <= 9) || (x >= 26 && x <= 30);
                    if (axle && ey) c = z == 1 && (x == 7 || x == 28) ? HUB : TYRE;
                    else if (z == 2 && x > 1 && x < L - 2 && y > 0 && y < WD - 1) c = UNDER;
                } else if (z <= 5) {
                    if (shell) c = rust(x, y, z) ? RUST : (z == 3 && ex ? TRIM : BODY);
                    if (z == 3 && x == L - 1 && (y == 2 || y == WD - 3)) c = LAMP;
                    if (z <= 4 && x == L - 1 && y > 3 && y < WD - 4) c = GRILLE;
                } else if (z == 6) {
                    if (shell) c = STRIPE;
                } else if (z <= 11) {
                    if (shell) {
                        boolean pillar = ey && (x % 6 == 0 || x == L - 1);
                        boolean front = x == L - 1;
                        boolean door = ey && y == WD - 1 && x >= 30 && x <= 33 && z <= 10;
                        boolean boarded = ey && y == 0 && x > 12 && x < 18;
                        c = pillar ? TRIM : door ? DOOR : boarded ? (z % 2 == 1 ? PLY : PLYDARK) : front ? (z >= 8 ? GLASSF : BODY) : GLASS;
                        if (x == 0) c = z >= 9 ? GLASS : BODY;
                    }
                } else if (z <= 13) {
                    if (shell) c = rust(x, y, z) ? RUST : (z == 12 && x == L - 1 && y > 2 && y < WD - 3 ? SIGN : BODY);
                } else if (z == 14) {
                    if (x > 0 && x < L - 1 && y > 0 && y < WD - 1) c = ROOF;
                } else {
                    if (x >= 8 && x <= 15 && y >= 2 && y <= 9) c = BAGS;
                    if (x >= 20 && x <= 25 && y >= 3 && y <= 8) c = UNIT;
                }
                if (c >= 0) s.add(new int[] {x, y, z, c});
            }
            slices[z] = s;
        }
        return slices;
    }
    private static boolean rust(int x, int y, int z) {
        double s = Math.sin(x * 12.9898 + y * 78.233 + z * 37.719) * 43758.5453;
        return s - Math.floor(s) > 0.9;
    }

    // ---------- world
    static final class Walker {
        double x, y, speed, phase; int dir; int skin, cloth; boolean onRoad; String plan; boolean dead;
    }
    static final class Corpse { double x, y; int skin, cloth; int[][] pool; }
    static final class Drop { double x, y, vx, vy, life; }
    static final class Car { double x; int colour; boolean tilt; }
    static final int[] SKIN = {0x8f9b7f, 0x9a9481, 0x7e8c74, 0xa3967f};
    static final int[] CLOTH = {0x4a4f5c, 0x5c4a3f, 0x3f4a3c, 0x6b5b4a, 0x565656, 0x4f3b3b, 0x3e4652};
    static final double LANE_NEAR = 108, LANE_FAR = 99;
    static final int BUS_X = 92;

    final Random rng = new Random();
    final List<Walker> walkers = new ArrayList<>();
    final List<Corpse> corpses = new ArrayList<>();
    final List<Drop> drops = new ArrayList<>();
    final List<Car> cars = new ArrayList<>();
    final HashMap<int[], Boolean> bloodied = new HashMap<>();
    double travelled, cycle, laneY = LANE_NEAR, laneTarget = LANE_NEAR, yawExtra, shake, bump, nextEvent = 3, seededTo;
    int events;
    Livery liv = livery("Megabust");
    Sky sky = DUSK;
    float[] vignette;

    Scene() {
        seedRoadside(0, W + 200);
        seededTo = W + 200;
        vignette = new float[W * H];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) {
            double d = Math.hypot(x - W / 2.0, y - H / 2.0);
            double t = Math.max(0, Math.min(1, (d - 40) / 110));
            vignette[y * W + x] = (float) (t * 0.62);
        }
    }

    private void seedRoadside(double from, double to) {
        for (double x = from; x < to; x += 14 + rng.nextDouble() * 30) {
            double verge = rng.nextDouble() < 0.5 ? 88 + rng.nextDouble() * 3 : 118 + rng.nextDouble() * 10;
            Walker w = new Walker();
            w.x = x; w.y = verge; w.dir = rng.nextBoolean() ? -1 : 1; w.speed = 3 + rng.nextDouble() * 3;
            w.phase = rng.nextDouble() * 2; w.skin = SKIN[rng.nextInt(SKIN.length)]; w.cloth = CLOTH[rng.nextInt(CLOTH.length)];
            walkers.add(w);
        }
    }

    // ---------- simulation
    void update(double dt) {
        travelled += dt * 44;
        cycle += dt;
        if (cycle > nextEvent) {
            events++;
            Walker z = new Walker();
            z.x = travelled + W + 30; z.y = laneTarget; z.dir = -1; z.speed = 2.5; z.onRoad = true;
            z.skin = SKIN[events % SKIN.length]; z.cloth = CLOTH[events % CLOTH.length];
            z.plan = events % 3 != 1 ? "hit" : "dodge";
            walkers.add(z);
            nextEvent = cycle + 4.5 + rng.nextDouble() * 4;
        }
        if (travelled + W + 220 > seededTo) { seedRoadside(seededTo, seededTo + 200); seededTo += 200; }
        if (cars.isEmpty() || cars.get(cars.size() - 1).x < travelled + W + 40) {
            Car c = new Car();
            c.x = travelled + W + 120 + rng.nextDouble() * 200; c.colour = CLOTH[rng.nextInt(CLOTH.length)]; c.tilt = rng.nextBoolean();
            cars.add(c);
        }
        for (Walker z : walkers) {
            z.phase += dt * z.speed * 0.6;
            if (!z.onRoad) { z.x += z.dir * z.speed * dt * 0.4; continue; }
            double ahead = (z.x - travelled) - (BUS_X + 17);
            if ("dodge".equals(z.plan) && ahead < 70 && ahead > -40) laneTarget = laneY > (LANE_NEAR + LANE_FAR) / 2 ? LANE_FAR : LANE_NEAR;
            if ("dodge".equals(z.plan) && ahead < -40) { laneTarget = LANE_NEAR; z.plan = "passed"; }
            if ("hit".equals(z.plan) && ahead <= 0) { splat(z); z.dead = true; }
        }
        walkers.removeIf(z -> z.dead || z.x - travelled < -30);
        corpses.removeIf(c -> c.x - travelled < -30);
        cars.removeIf(c -> c.x - travelled < -60);
        double dy = laneTarget - laneY;
        laneY += Math.max(-18 * dt, Math.min(18 * dt, dy));
        double want = dy > 0.5 ? 0.12 : dy < -0.5 ? -0.12 : 0;
        yawExtra += (want - yawExtra) * Math.min(1, dt * 6);
        for (Iterator<Drop> it = drops.iterator(); it.hasNext();) {
            Drop d = it.next();
            d.x += d.vx * dt; d.y += d.vy * dt; d.vy += 140 * dt; d.life -= dt;
            if (d.life <= 0) it.remove();
        }
        shake = Math.max(0, shake - dt);
        bump = Math.max(0, bump - dt);
    }

    private void splat(Walker z) {
        shake = 0.35; bump = 0.25;
        double sx = BUS_X + 17, sy = laneY - 4;
        for (int i = 0; i < 26; i++) {
            Drop d = new Drop();
            d.x = sx; d.y = sy - rng.nextDouble() * 6; d.vx = 25 + rng.nextDouble() * 55; d.vy = -30 + rng.nextDouble() * 40;
            d.life = 0.6 + rng.nextDouble() * 0.5;
            drops.add(d);
        }
        Corpse c = new Corpse();
        c.x = travelled + sx + 6; c.y = laneY + 1; c.skin = z.skin; c.cloth = z.cloth; c.pool = new int[18][];
        for (int i = 0; i < 18; i++) c.pool[i] = new int[] {(int) Math.round(-4 + rng.nextDouble() * 9), (int) Math.round(-1 + rng.nextDouble() * 3)};
        corpses.add(c);
        for (int i = 0; i < 10; i++) bloodied.put(FRONT.get(rng.nextInt(FRONT.size())), rng.nextBoolean());
    }

    // ---------- drawing
    void render() {
        Sky s = sky;
        float k = s.light;
        int ox = shake > 0 ? (int) Math.round((rng.nextDouble() - 0.5) * 2) : 0;
        int bands = 8;
        fill(0, 60, W, 35, s.sky[2]);   // under the hills, where the last band would otherwise leave old pixels
        for (int i = 0; i < bands; i++) {
            double t = i / (double) (bands - 1);
            int c = t < 0.5 ? mix(s.sky[0], s.sky[1], t * 2) : mix(s.sky[1], s.sky[2], (t - 0.5) * 2);
            fill(0, (int) Math.floor(i * 70.0 / bands), W, (int) Math.ceil(70.0 / bands) + 1, c);
        }
        if (s.stars) for (int i = 0; i < 30; i++) if (hash(i) > 0.5) put((int) (hash(i + 7) * W), (int) (hash(i + 13) * 40), 0x9aa3b8);
        if (s.sun >= 0) { fill(190, 46, 10, 6, s.sun); fill(188, 48, 14, 3, s.sun); }
        hill(74, 7, 0.032, travelled * 0.1, s.hillFar, ox);
        hill(82, 4, 0.058, travelled * 0.28 + 40, s.hillNear, ox);
        double tOff = travelled * 0.55;
        for (int i = -2; i < 26; i++) {
            int id = i + (int) Math.floor(tOff / 10);
            tree(i * 10 - (tOff % 10) + hash(id) * 6 + ox, 87, 9 + (int) Math.floor(hash(id + 5) * 10), s);
        }
        blendRect(0, 60, W, 30, s.fog, s.fogA / 255f);

        fill(0, 87, W, 48, s.grass);
        for (int i = 0; i < 70; i++) {
            double gx = ((hash(i) * (W + 40) - travelled % (W + 40)) % (W + 40) + W + 40) % (W + 40) - 20 + ox;
            fill((int) Math.round(gx), 88 + (int) Math.floor(hash(i + 3) * 5), 2, 1, s.grass2);
            fill((int) Math.round(gx), 116 + (int) Math.floor(hash(i + 9) * 18), 1, 2, s.grass2);
        }
        fill(0, 93, W, 21, s.road);
        int crack = shade(0x2c2d2f, k);
        for (int i = 0; i < 40; i++) {
            double cx = ((hash(i + 50) * (W + 30) - travelled % (W + 30)) % (W + 30) + W + 30) % (W + 30) - 15 + ox;
            fill((int) Math.round(cx), 95 + (int) Math.floor(hash(i + 51) * 17), 3, 1, crack);
        }
        int edge = shade(0xa7a28c, k * 0.9f);
        fill(0, 93, W, 1, edge); fill(0, 113, W, 1, edge);
        double dOff = travelled % 16;
        for (int x = -16; x < W + 16; x += 16) fill((int) Math.round(x - dOff) + ox, 103, 8, 1, s.line);

        for (Car c : cars) drawCar(c.x - travelled + ox, 92, c, k);
        for (Corpse c : corpses) drawCorpse(c, c.x - travelled + ox, c.y, k);
        List<Walker> sorted = new ArrayList<>(walkers);
        sorted.sort((a, b) -> Double.compare(a.y, b.y));
        for (Walker z : sorted) if (z.y <= laneY) drawZombie(z, z.x - travelled + ox, z.y, k);

        if (k < 0.9f) headlights(BUS_X + 16 + ox, (int) laneY);
        int bounce = (Math.sin(cycle * 9) > 0.93 ? 1 : 0) + (bump > 0 ? 1 : 0);
        double sway = Math.sin(cycle * 1.2) * 0.025;
        drawBus(BUS_X + ox, laneY - bounce, -0.3 + sway + yawExtra, k);
        for (Walker z : sorted) if (z.y > laneY) drawZombie(z, z.x - travelled + ox, z.y, k);
        int blood2 = shade(0x7a1212, Math.max(k, 0.7f));
        for (Drop d : drops) put((int) Math.round(d.x) + ox, (int) Math.round(d.y), blood2);

        for (int i = 0; i < buf.length; i++) {
            float v = vignette[i];
            if (v > 0) buf[i] = scale(buf[i], 1 - v);
        }
        for (int i = 0; i < 60; i++) {
            int p = rng.nextInt(buf.length);
            buf[p] = rng.nextBoolean() ? scale(buf[p], 0.86f) : mixRaw(buf[p], 0xffffff, 0.05f);
        }
    }

    private void drawBus(double cx, double cy, double yaw, float k) {
        int[] pal = new int[18];
        pal[TYRE] = 0x121212; pal[HUB] = shade(0x8a8c8e, k); pal[UNDER] = 0x1a1a1a;
        pal[BODY] = shade(liv.body, k); pal[STRIPE] = shade(liv.stripe, k); pal[TRIM] = shade(liv.trim, k);
        pal[ROOF] = shade(liv.roof, k * 0.95f); pal[RUST] = shade(0x6b4428, k); pal[GRILLE] = shade(0x2b2b2b, k);
        pal[UNIT] = shade(0x9c9e9a, k); pal[DOOR] = shade(liv.trim, k * 0.9f); pal[PLY] = shade(0x9a7b52, k);
        pal[PLYDARK] = shade(0x7d6240, k); pal[BAGS] = shade(0x5d5243, k);
        pal[GLASS] = k < 0.7f ? 0xd8b56a : shade(0x2c3640, 1.05f); pal[GLASSF] = shade(0x36434f, k);
        pal[LAMP] = k < 0.9f ? 0xf3e6b8 : 0xd9cf9f; pal[SIGN] = shade(0xd8a43a, k);
        int blood = shade(0x5a0b0b, Math.max(k, 0.7f)), blood2 = shade(0x7a1212, Math.max(k, 0.7f));
        double cs = Math.cos(yaw), sn = Math.sin(yaw), squash = 0.55;
        for (int z = 0; z < HH; z++) {
            for (int[] v : BUS[z]) {
                double lx = v[0] - L / 2.0 + 0.5, ly = v[1] - WD / 2.0 + 0.5;
                double rx = lx * cs - ly * sn, ry = (lx * sn + ly * cs) * squash;
                Boolean b = bloodied.get(v);
                int c = b == null ? pal[v[3]] : (b ? blood2 : blood);
                fill((int) Math.round(cx + rx), (int) Math.round(cy + ry - z), 1, 2, c);
            }
        }
    }

    private void drawZombie(Walker z, double x, double y, float k) {
        int step = ((int) Math.floor(z.phase)) % 2;
        int px = (int) Math.round(x), py = (int) Math.round(y);
        blendRect(px - 2, py, 5, 1, 0, 0.35f);
        int legs = shade(0x262626, k);
        fill(px - 1, py - 3, 1, 3 - step, legs); fill(px + 1, py - 3, 1, 2 + step, legs);
        fill(px - 1, py - 7, 3, 4, shade(z.cloth, k));
        int skin = shade(z.skin, k);
        fill(px - 1, py - 10, 3, 3, skin);
        fill(px + z.dir * 2, py - 7 + step, 1, 1, skin);
        fill(px + z.dir * 2, py - 6, 1, 1, skin);
        put(px, py - 6, shade(0x5a0b0b, Math.max(k, 0.7f)));
    }

    private void drawCorpse(Corpse c, double x, double y, float k) {
        int px = (int) Math.round(x), py = (int) Math.round(y);
        int pool = shade(0x4a0909, Math.max(k, 0.65f));
        for (int[] p : c.pool) put(px + p[0], py + p[1], pool);
        fill(px - 3, py - 1, 4, 2, shade(c.cloth, k));
        fill(px + 1, py - 1, 2, 2, shade(c.skin, k));
        fill(px - 6, py, 3, 1, shade(0x262626, k));
    }

    private void drawCar(double x, int y, Car c, float k) {
        int px = (int) Math.round(x), t = c.tilt ? 1 : 0;
        blendRect(px - 1, y + 1, 22, 2, 0, 0.35f);
        fill(px, y - 5 + t, 20, 5, shade(c.colour, k));
        fill(px + 4, y - 9 + t, 11, 4, shade(c.colour, k * 1.15f));
        int glass = shade(0x26303a, k);
        fill(px + 5, y - 8 + t, 4, 2, glass); fill(px + 10, y - 8 + t, 4, 2, glass);
        fill(px + 2, y, 3, 2, 0x111111); fill(px + 15, y, 3, 2, 0x111111);
        fill(px + 7, y - 4, 2, 1, shade(0x6b4428, k));
    }

    private void tree(double x, int base, int h, Sky s) {
        for (int i = 0; i < h; i++) {
            int w = Math.max(1, (int) Math.round((h - i) * 0.5));
            fill((int) Math.round(x - w / 2.0), base - i, w, 1, i % 3 == 0 ? s.treeDark : s.tree);
        }
        fill((int) Math.round(x), base, 1, 2, shade(0x3a2c20, s.light));
    }

    private void hill(int y0, double amp, double freq, double off, int colour, int ox) {
        for (int x = 0; x < W; x++) {
            double u = (x - ox + off) * freq;
            int top = (int) Math.round(y0 - (Math.sin(u) * amp + Math.sin(u * 2.3 + 1.7) * amp * 0.45));
            fill(x, top, 1, H - top, colour);
        }
    }

    private void headlights(int x0, int y) {
        for (int x = x0; x < x0 + 64 && x < W; x++) {
            double t = (x - x0) / 64.0;
            int top = (int) Math.round(y - 6 - 7 * t), bot = (int) Math.round(y + 6 * t);
            blendRect(x, top, 1, bot - top, 0xf0e1aa, 0.09f);
        }
    }

    // ---------- buffer helpers
    private void put(int x, int y, int c) {
        if (x >= 0 && x < W && y >= 0 && y < H) buf[y * W + x] = c;
    }
    private void fill(int x, int y, int w, int h, int c) {
        int x0 = Math.max(0, x), y0 = Math.max(0, y), x1 = Math.min(W, x + w), y1 = Math.min(H, y + h);
        for (int yy = y0; yy < y1; yy++) {
            int row = yy * W;
            for (int xx = x0; xx < x1; xx++) buf[row + xx] = c;
        }
    }
    private void blendRect(int x, int y, int w, int h, int c, float a) {
        int x0 = Math.max(0, x), y0 = Math.max(0, y), x1 = Math.min(W, x + w), y1 = Math.min(H, y + h);
        for (int yy = y0; yy < y1; yy++) for (int xx = x0; xx < x1; xx++) buf[yy * W + xx] = mixRaw(buf[yy * W + xx], c, a);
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
    static int darken(int c, float k) { return scale(c, k); }
    static int lighten(int c, float k) { return scale(c, k); }
    static int mix(int a, int b, double t) { return mixRaw(a, b, (float) t); }
    static int mixRaw(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = Math.round(((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = Math.round((a & 255) * (1 - t) + (b & 255) * t);
        return (r << 16) | (g << 8) | bl;
    }
}
