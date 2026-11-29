package com.personallibrary.processing.internal;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

import com.personallibrary.processing.internal.PdfTextExtractor.Glyph;
import com.personallibrary.processing.internal.PdfTextExtractor.PageGeometry;

/**
 * Finds the glyphs that draw a stretch of a page's stored text and turns them into rectangles, one per visual line.
 *
 * <p>The stored text is the glyph stream after de-hyphenation and normalisation, which only remove characters (a
 * hyphen at a line end, a soft hyphen, a control character), add white space and fold ligatures. The non-white-space
 * characters of the text are therefore a subsequence of those of the glyph stream, and a greedy match with a short
 * look-ahead pairs them. A character without a partner (rare) has no rectangle.
 *
 * <p>Rectangles are fractions (0..1) of the page crop box as displayed: the page's own rotation applied, origin at the
 * top-left corner, y growing downwards (the convention of the UI's highlight overlay).
 */
public final class GlyphAlignment {

    /** A rectangle as fractions of the displayed page. */
    public record Rect(double x, double y, double width, double height) {
    }

    /** How many glyph characters ahead a text character may find its partner (a removed hyphen is one). */
    private static final int LOOK_AHEAD = 6;
    /** Gap between two glyphs of one line, in line heights, beyond which they are drawn as separate pieces. */
    private static final double MAX_GAP = 1.5;
    private static final double PAD_TOP = 0.10;
    private static final double PAD_BOTTOM = 0.22;

    private final PageGeometry page;
    /** Per code point of the page text: the glyph that draws it, or null. */
    private final Glyph[] byCodePoint;
    private final int[] codePoints;
    private final int matched;
    private final int visible;

    private GlyphAlignment(PageGeometry page, Glyph[] byCodePoint, int[] codePoints, int matched, int visible) {
        this.page = page;
        this.byCodePoint = byCodePoint;
        this.codePoints = codePoints;
        this.matched = matched;
        this.visible = visible;
    }

    public static GlyphAlignment of(PageGeometry page) {
        int[] text = page.text().codePoints().toArray();
        List<Integer> flatChars = new ArrayList<>();
        List<Glyph> flatGlyphs = new ArrayList<>();
        for (Glyph glyph : page.glyphs()) {
            for (int cp : Normalizer.normalize(glyph.text(), Normalizer.Form.NFKC).codePoints().toArray()) {
                if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp)) {
                    flatChars.add(cp);
                    flatGlyphs.add(glyph);
                }
            }
        }
        Glyph[] by = new Glyph[text.length];
        int j = 0;
        int matched = 0;
        int visible = 0;
        for (int i = 0; i < text.length; i++) {
            int cp = text[i];
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                continue;
            }
            visible++;
            int[] folded = Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC).codePoints()
                    .toArray();
            int first = folded.length == 0 ? cp : folded[0];
            for (int k = j; k < Math.min(flatChars.size(), j + LOOK_AHEAD + 1); k++) {
                if (flatChars.get(k) == first) {
                    by[i] = flatGlyphs.get(k);
                    j = k + 1;
                    matched++;
                    break;
                }
            }
        }
        return new GlyphAlignment(page, by, text, matched, visible);
    }

    /** Share (0..1) of the page's visible characters that found their glyph; 1 for a page without visible text. */
    public double quality() {
        return visible == 0 ? 1.0 : (double) matched / visible;
    }

    /**
     * Whether the code points {@code [from, to)} are drawn by glyphs well enough to mark them: at least {@code min} of
     * their visible characters found a glyph, and the first and the last of them did. A range without visible
     * characters has nothing to mark and is reported as not usable.
     */
    public boolean usable(int from, int to, double min) {
        int first = -1;
        int last = -1;
        int visibleCount = 0;
        int matchedCount = 0;
        for (int i = Math.max(0, from); i < Math.min(to, codePoints.length); i++) {
            int cp = codePoints[i];
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                continue;
            }
            visibleCount++;
            first = first < 0 ? i : first;
            last = i;
            if (byCodePoint[i] != null) {
                matchedCount++;
            }
        }
        return visibleCount > 0 && (double) matchedCount / visibleCount >= min && byCodePoint[first] != null
                && byCodePoint[last] != null;
    }

    public int codePointCount() {
        return codePoints.length;
    }

    /**
     * The rectangles of the code points {@code [from, to)} of the page text, merged per visual line, in reading order.
     * Empty when no character of the range has a glyph.
     */
    public List<Rect> rectangles(int from, int to) {
        List<Glyph> sequence = new ArrayList<>();
        Glyph last = null;
        for (int i = Math.max(0, from); i < Math.min(to, byCodePoint.length); i++) {
            Glyph glyph = byCodePoint[i];
            if (glyph != null && glyph != last) {
                sequence.add(glyph);
                last = glyph;
            }
        }
        List<double[]> lines = new ArrayList<>(); // left, top, right, bottom
        double[] current = null;
        for (Glyph g : sequence) {
            double left = g.x();
            double right = g.x() + g.width();
            double top = g.y();
            double bottom = g.y() + g.height();
            if (current != null && (sameLine(current, left, top, bottom) || sameColumn(current, left, right, top, bottom))) {
                current[0] = Math.min(current[0], left);
                current[1] = Math.min(current[1], top);
                current[2] = Math.max(current[2], right);
                current[3] = Math.max(current[3], bottom);
            } else {
                current = new double[] {left, top, right, bottom};
                lines.add(current);
            }
        }
        List<Rect> rects = new ArrayList<>(lines.size());
        for (double[] line : lines) {
            double height = line[3] - line[1];
            double top = Math.max(0, line[1] - PAD_TOP * height);
            double bottom = Math.min(page.height(), line[3] + PAD_BOTTOM * height);
            double left = Math.max(0, line[0]);
            double right = Math.min(page.width(), line[2]);
            if (right > left && bottom > top) {
                rects.add(new Rect(round(left / page.width()), round(top / page.height()),
                        round((right - left) / page.width()), round((bottom - top) / page.height())));
            }
        }
        return rects;
    }

    /**
     * Whether a glyph continues the run: along a horizontal line (the usual case), or down a vertical one (text turned
     * against the displayed page, whose glyphs sit above each other), so that such text is a few rectangles and not one
     * per glyph.
     */
    private static boolean sameLine(double[] line, double left, double top, double bottom) {
        double height = Math.min(line[3] - line[1], bottom - top);
        double overlap = Math.min(line[3], bottom) - Math.max(line[1], top);
        if (height > 0 && overlap >= 0.5 * height) {
            double gap = left - line[2];
            double reference = Math.max(line[3] - line[1], bottom - top);
            if (gap <= MAX_GAP * reference && gap >= -reference) {
                return true;
            }
        }
        return false;
    }

    /** A run as wide as one glyph, and a glyph right below it in the same column. */
    private static boolean sameColumn(double[] run, double left, double right, double top, double bottom) {
        double width = right - left;
        double runWidth = run[2] - run[0];
        double overlap = Math.min(run[2], right) - Math.max(run[0], left);
        if (width <= 0 || runWidth > 2.5 * width || overlap < 0.8 * Math.min(width, runWidth)) {
            return false;
        }
        double gap = top - run[3];
        return gap <= MAX_GAP * width && gap >= -0.2 * (bottom - top);
    }

    private static double round(double value) {
        return Math.round(value * 1_000_000d) / 1_000_000d;
    }
}
