package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Decides the reading order of the glyphs of one page.
 *
 * <p>The page is cut recursively (XY-cut): a vertical cut where a strip of at least 8 pt (or a glyph height) is free of
 * glyphs over the whole height of the region (a column gutter, the gap before a sidebar; a strip beside fewer than 3 % of the glyphs or a group narrower than 40 pt, such as list markers, is not a column), and, when no such strip
 * exists, a horizontal cut where a band clearly higher than the usual space between two lines (at least 1.5 times, and 1.2 times a glyph) is free (a full-width heading above columns).
 * Vertical cuts are tried first, so a plain two-column page becomes two regions in one step. Regions are read left to
 * right, bands top to bottom. The header and footer margins are separate regions, first and last.
 *
 * <p>A region that cannot be cut but whose lines are broken by wide internal gaps (a table, ragged columns) is
 * "unsure": it keeps the order in which the PDF drew it, which is what the author's tool emitted, instead of a
 * geometric sort that would interleave the cells. Everything else is sorted by line, then by x.
 */
final class PageLayout {

    /** A glyph's bounding box in page coordinates measured from the top left, after rotation. */
    record Box(float x0, float x1, float top, float bottom) {
        float height() {
            return bottom - top;
        }

        float centerY() {
            return (top + bottom) / 2;
        }
    }

    /** The glyphs of one region, as indexes into the input, in reading order. {@code streamOrder}: unsure region. */
    record Region(List<Integer> members, boolean streamOrder) {
    }

    private static final float MIN_GUTTER = 8f;
    private static final int MIN_SIDE = 6;
    /** A column narrower than this is a list marker or a margin note, not a column. */
    private static final float MIN_COLUMN_WIDTH = 40f;
    private static final double MIN_SIDE_SHARE = 0.03;
    private static final double RAGGED_SHARE = 0.30;
    private static final int RAGGED_MIN_LINES = 4;

    private final List<Box> boxes;
    private final boolean[] blank;

    private PageLayout(List<Box> boxes, boolean[] blank) {
        this.boxes = boxes;
        this.blank = blank;
    }

    /**
     * @param boxes      one box per glyph, in the order the PDF drew them
     * @param blank      true for glyphs that are whitespace (they take no part in the cuts and join the region that
     *                   contains them)
     * @param pageHeight height of the page, for the margin bands
     * @param margin     fraction of the page height that counts as header and as footer
     * @return the regions in reading order; every non-blank glyph is in exactly one
     */
    static List<Region> order(List<Box> boxes, boolean[] blank, float pageHeight, double margin) {
        PageLayout layout = new PageLayout(boxes, blank);
        List<Integer> header = new ArrayList<>();
        List<Integer> body = new ArrayList<>();
        List<Integer> footer = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) {
            if (blank[i]) {
                continue;
            }
            float y = boxes.get(i).centerY();
            (y <= pageHeight * margin ? header : y >= pageHeight * (1 - margin) ? footer : body).add(i);
        }
        List<Region> regions = new ArrayList<>();
        if (!header.isEmpty()) {
            regions.add(new Region(header, false));
        }
        layout.cut(body, regions);
        if (!footer.isEmpty()) {
            regions.add(new Region(footer, false));
        }
        return layout.withBlanks(regions);
    }

    /** Adds each blank glyph to the region whose extent contains its centre; a blank in no region is dropped. */
    private List<Region> withBlanks(List<Region> regions) {
        List<float[]> extents = new ArrayList<>();
        for (Region region : regions) {
            float x0 = Float.MAX_VALUE, x1 = -Float.MAX_VALUE, top = Float.MAX_VALUE, bottom = -Float.MAX_VALUE;
            for (int i : region.members()) {
                Box b = boxes.get(i);
                x0 = Math.min(x0, b.x0());
                x1 = Math.max(x1, b.x1());
                top = Math.min(top, b.top());
                bottom = Math.max(bottom, b.bottom());
            }
            extents.add(new float[] {x0, x1, top, bottom});
        }
        List<List<Integer>> extra = new ArrayList<>();
        regions.forEach(r -> extra.add(new ArrayList<>()));
        for (int i = 0; i < boxes.size(); i++) {
            if (!blank[i]) {
                continue;
            }
            Box b = boxes.get(i);
            float cx = (b.x0() + b.x1()) / 2;
            float cy = b.centerY();
            for (int r = 0; r < regions.size(); r++) {
                float[] e = extents.get(r);
                if (cx >= e[0] && cx <= e[1] && cy >= e[2] && cy <= e[3]) {
                    extra.get(r).add(i);
                    break;
                }
            }
        }
        List<Region> result = new ArrayList<>();
        for (int r = 0; r < regions.size(); r++) {
            List<Integer> members = new ArrayList<>(regions.get(r).members());
            members.addAll(extra.get(r));
            result.add(new Region(members, regions.get(r).streamOrder()));
        }
        return result;
    }

    private void cut(List<Integer> ids, List<Region> out) {
        if (ids.isEmpty()) {
            return;
        }
        float median = medianHeight(ids);
        List<List<Integer>> columns = verticalCut(ids, Math.max(MIN_GUTTER, median));
        if (columns.size() > 1) {
            columns.forEach(column -> cut(column, out));
            return;
        }
        List<List<Integer>> bands = horizontalCut(ids, Math.max(Math.max(4f, 1.2f * median), 1.5f * medianLineGap(ids)));
        if (bands.size() > 1) {
            bands.forEach(band -> cut(band, out));
            return;
        }
        out.add(new Region(ids, isRagged(ids, Math.max(MIN_GUTTER, median))));
    }

    /** Groups of glyphs separated by free vertical strips of at least {@code gutter}, left to right. */
    private List<List<Integer>> verticalCut(List<Integer> ids, float gutter) {
        List<Integer> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator.comparingDouble(i -> boxes.get(i).x0()));
        List<List<Integer>> groups = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        float reach = -Float.MAX_VALUE;
        for (int i : sorted) {
            Box b = boxes.get(i);
            if (!current.isEmpty() && b.x0() - reach >= gutter) {
                groups.add(current);
                current = new ArrayList<>();
            }
            current.add(i);
            reach = Math.max(reach, b.x1());
        }
        groups.add(current);
        return mergeSmall(groups, ids.size());
    }

    /** Groups of glyphs separated by free horizontal bands of at least {@code gap}, top to bottom. */
    private List<List<Integer>> horizontalCut(List<Integer> ids, float gap) {
        List<Integer> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator.comparingDouble(i -> boxes.get(i).top()));
        List<List<Integer>> groups = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        float reach = -Float.MAX_VALUE;
        for (int i : sorted) {
            Box b = boxes.get(i);
            if (!current.isEmpty() && b.top() - reach >= gap) {
                groups.add(current);
                current = new ArrayList<>();
            }
            current.add(i);
            reach = Math.max(reach, b.bottom());
        }
        groups.add(current);
        return groups;
    }

    private float width(List<Integer> group) {
        float x0 = Float.MAX_VALUE;
        float x1 = -Float.MAX_VALUE;
        for (int i : group) {
            x0 = Math.min(x0, boxes.get(i).x0());
            x1 = Math.max(x1, boxes.get(i).x1());
        }
        return x1 - x0;
    }

    /** A strip next to a handful of stray glyphs is not a column: tiny groups are folded into their neighbour. */
    private List<List<Integer>> mergeSmall(List<List<Integer>> groups, int total) {
        int min = Math.max(MIN_SIDE, (int) Math.ceil(total * MIN_SIDE_SHARE));
        List<List<Integer>> result = new ArrayList<>(groups);
        boolean merged = true;
        while (merged && result.size() > 1) {
            merged = false;
            for (int g = 0; g < result.size(); g++) {
                if (result.get(g).size() < min || width(result.get(g)) < MIN_COLUMN_WIDTH) {
                    int into = g > 0 ? g - 1 : g + 1;
                    result.get(into).addAll(result.get(g));
                    result.remove(g);
                    merged = true;
                    break;
                }
            }
        }
        return result;
    }

    /** Whether the region's lines are broken by wide gaps that no free strip explains (table or ragged columns). */
    private boolean isRagged(List<Integer> ids, float wideGap) {
        List<Integer> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator.comparingDouble(i -> boxes.get(i).centerY()));
        int lines = 0;
        int ragged = 0;
        List<Integer> line = new ArrayList<>();
        float lineY = 0;
        for (int i : sorted) {
            float y = boxes.get(i).centerY();
            if (!line.isEmpty() && Math.abs(y - lineY) > Math.max(2f, 0.5f * boxes.get(i).height())) {
                lines++;
                ragged += hasWideGap(line, wideGap) ? 1 : 0;
                line.clear();
            }
            if (line.isEmpty()) {
                lineY = y;
            }
            line.add(i);
        }
        if (!line.isEmpty()) {
            lines++;
            ragged += hasWideGap(line, wideGap) ? 1 : 0;
        }
        return lines >= RAGGED_MIN_LINES && ragged >= RAGGED_SHARE * lines;
    }

    private boolean hasWideGap(List<Integer> line, float wideGap) {
        List<Integer> sorted = new ArrayList<>(line);
        sorted.sort(Comparator.comparingDouble(i -> boxes.get(i).x0()));
        float reach = boxes.get(sorted.get(0)).x1();
        for (int k = 1; k < sorted.size(); k++) {
            Box b = boxes.get(sorted.get(k));
            if (b.x0() - reach >= wideGap) {
                return true;
            }
            reach = Math.max(reach, b.x1());
        }
        return false;
    }

    /**
     * The usual white space between two consecutive lines of the region; a band gap must clearly exceed it, or every
     * line would become a band.
     */
    private float medianLineGap(List<Integer> ids) {
        List<Integer> sorted = new ArrayList<>(ids);
        sorted.sort(Comparator.comparingDouble(i -> boxes.get(i).centerY()));
        List<float[]> lines = new ArrayList<>(); // {centre, top, bottom}
        for (int i : sorted) {
            Box b = boxes.get(i);
            float[] last = lines.isEmpty() ? null : lines.get(lines.size() - 1);
            if (last != null && Math.abs(b.centerY() - last[0]) <= Math.max(2f, 0.5f * b.height())) {
                last[1] = Math.min(last[1], b.top());
                last[2] = Math.max(last[2], b.bottom());
            } else {
                lines.add(new float[] {b.centerY(), b.top(), b.bottom()});
            }
        }
        List<Float> gaps = new ArrayList<>();
        for (int k = 1; k < lines.size(); k++) {
            gaps.add(Math.max(0f, lines.get(k)[1] - lines.get(k - 1)[2]));
        }
        if (gaps.isEmpty()) {
            return 0f;
        }
        java.util.Collections.sort(gaps);
        return gaps.get(gaps.size() / 2);
    }

    private float medianHeight(List<Integer> ids) {
        float[] heights = new float[ids.size()];
        for (int k = 0; k < heights.length; k++) {
            heights[k] = boxes.get(ids.get(k)).height();
        }
        java.util.Arrays.sort(heights);
        return heights[heights.length / 2];
    }
}
