package maptomapbus;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * Ahmi Pixel (Ahmi Darrow, SIL OFL 1.1), drawn straight from its glyph source:
 * every character is a grid of '#' and '.', so text becomes rectangles in the
 * same way as the ride scene, at any whole-number pixel size, without the
 * game's fonts (which the game destroys and rebuilds while it reloads).
 *
 * Reads the plain glyphs of glyphs/ahmi-pixel.txt (Basic Latin). Composed
 * glyphs, parts and Bold redraws are skipped; other characters fall back to
 * their unaccented letter, then to '?'. Bold is drawn the font's way: each
 * pixel thickened one step to the right.
 */
final class PixelFont {
    interface Sink {
        void rect(int x, int y, int w, int h, int rgb, float a);
    }

    private static final class Glyph {
        final List<String> rows = new ArrayList<>();
        int top;      // 0, or -1 when the first row sits above the cap line ("^1")
        int width;
        int advance = -1;
    }

    static final int CAP = 7;   // cap height in font pixels
    private final HashMap<Integer, Glyph> glyphs = new HashMap<>();

    static PixelFont load(File file) throws Exception {
        PixelFont f = new PixelFont();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            Glyph cur = null;
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith("@")) {
                    cur = null;
                    String[] p = line.trim().split("\\s+");
                    if (!p[0].equals("@") || p.length < 2 || !p[1].startsWith("U+") || line.contains("=")) continue;
                    cur = new Glyph();
                    for (int i = 2; i < p.length; i++) {
                        if (p[i].equals("^1")) cur.top = -1;
                        if (p[i].startsWith("advance=")) {
                            try { cur.advance = Integer.parseInt(p[i].substring(8)); } catch (NumberFormatException ignored) { }
                        }
                    }
                    f.glyphs.put(Integer.parseInt(p[1].substring(2), 16), cur);
                } else if (cur != null && !line.isEmpty() && line.chars().allMatch(ch -> ch == '#' || ch == '.')) {
                    cur.rows.add(line);
                    cur.width = Math.max(cur.width, line.length());
                } else if (cur != null && !line.trim().isEmpty() && !line.startsWith("#")) {
                    cur = null;
                }
            }
        }
        if (!f.glyphs.containsKey((int) '?')) throw new IllegalStateException("no glyphs in " + file);
        return f;
    }

    /** Characters drawn with another's glyph (accents dropped, or '?'): text is drawn every frame. */
    private final java.util.Map<Integer, Glyph> substitutes = new java.util.concurrent.ConcurrentHashMap<>();

    private Glyph glyph(int cp) {
        Glyph g = glyphs.get(cp);
        if (g != null) return g;
        g = substitutes.get(cp);
        if (g != null) return g;
        String base = Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        if (base.isEmpty() || (g = glyphs.get(base.codePointAt(0))) == null) g = glyphs.get((int) '?');
        substitutes.put(cp, g);
        return g;
    }

    private static int advance(Glyph g, boolean bold) {
        return g.advance >= 0 ? g.advance : g.width + 1 + (bold ? 1 : 0);
    }

    /** Width in screen pixels at `px` screen pixels per font pixel. */
    int width(String s, int px, boolean bold) {
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            w += advance(glyph(cp), bold);
        }
        return Math.max(0, w - 1) * px;
    }

    /** Draw with the cap line at y (screen pixels), a 1-pixel shadow under it. */
    void draw(Sink out, String s, int x, int y, int px, int rgb, float a, boolean bold, boolean shadow) {
        if (shadow) draw(out, s, x + px, y + px, px, 0x000000, a * 0.8f, bold, false);
        int cx = x;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            Glyph g = glyph(cp);
            for (int row = 0; row < g.rows.size(); row++) {
                String line = g.rows.get(row);
                int yy = y + (row + g.top) * px;
                int run = -1;
                for (int col = 0; col <= line.length() + 1; col++) {
                    boolean ink = col < line.length() && line.charAt(col) == '#'
                            || bold && col > 0 && col - 1 < line.length() && line.charAt(col - 1) == '#';
                    if (ink && run < 0) run = col;
                    if (!ink && run >= 0) {
                        out.rect(cx + run * px, yy, (col - run) * px, px, rgb, a);
                        run = -1;
                    }
                }
            }
            cx += advance(g, bold) * px;
        }
    }
}
