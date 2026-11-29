package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Running headers and footers inside the text of a book: the lines at the edge of a page that carry the page's printed
 * label next to a title ("Summary 69") or alone ("69"). They are page furniture, not text of the book, and would pollute
 * passages and embeddings in the middle of a sentence when a section runs over a page break. The extracted text keeps
 * them (character offsets, the reader's highlights and the section ranges depend on it); chunk <em>text</em> leaves them
 * out while the chunk's offsets still cover them.
 *
 * <p>A line is furniture when it is one of the first two or last two non-blank lines of a page of at least four such
 * lines, and its first or last word is the page's printed label. A page without a label has none.
 */
public final class PageFurniture {

    private final SectionBoundedChunker.TextSource source;
    private final PageSpans pages;
    private final Map<Integer, List<long[]>> cache = new HashMap<>();

    PageFurniture(SectionBoundedChunker.TextSource source, PageSpans pages) {
        this.source = source;
        this.pages = pages;
    }

    /** The text {@code text} (which starts at absolute offset {@code start}) without the furniture lines. */
    String strip(long start, String text) {
        long end = start + text.codePointCount(0, text.length());
        List<long[]> remove = new ArrayList<>();
        for (PageSpans.Page page : pages.overlapping(start, end)) {
            for (long[] line : lines(page)) {
                if (line[1] > start && line[0] < end) {
                    remove.add(line);
                }
            }
        }
        if (remove.isEmpty()) {
            return text;
        }
        int[] cps = text.codePoints().toArray();
        StringBuilder out = new StringBuilder(text.length());
        long position = start;
        remove.sort((a, b) -> Long.compare(a[0], b[0]));
        for (long[] line : remove) {
            long from = Math.max(line[0], start);
            long to = Math.min(line[1], end);
            if (from > position) {
                appendRange(out, cps, (int) (position - start), (int) (from - start));
            }
            position = Math.max(position, to);
        }
        if (position < end) {
            appendRange(out, cps, (int) (position - start), cps.length);
        }
        return out.toString();
    }

    private static void appendRange(StringBuilder out, int[] cps, int from, int to) {
        for (int i = from; i < to; i++) {
            out.appendCodePoint(cps[i]);
        }
    }

    /** Absolute {@code [start, end)} of each furniture line of the page, the newline after it included. */
    private List<long[]> lines(PageSpans.Page page) {
        return cache.computeIfAbsent(page.pageNo(), n -> {
            if (page.label() == null || page.label().isBlank()) {
                return List.of();
            }
            return find(source.slice(page.charStart(), page.charEnd()), page.label(), page.charStart());
        });
    }

    /** Furniture lines of a page text; offsets are code points from {@code base}. */
    public static List<long[]> find(String pageText, String label, long base) {
        String[] lines = pageText.split("\n", -1);
        long[] starts = new long[lines.length];
        long offset = base;
        List<Integer> content = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            starts[i] = offset;
            offset += lines[i].codePointCount(0, lines[i].length()) + 1;
            if (!lines[i].isBlank()) {
                content.add(i);
            }
        }
        List<long[]> found = new ArrayList<>();
        if (content.size() < 4) {
            return found;
        }
        for (int k = 0; k < content.size(); k++) {
            if (k >= 2 && k < content.size() - 2) {
                continue;
            }
            int i = content.get(k);
            if (carriesLabel(lines[i], label)) {
                long lineEnd = starts[i] + lines[i].codePointCount(0, lines[i].length()) + 1;
                found.add(new long[] {starts[i], lineEnd});
            }
        }
        return found;
    }

    private static boolean carriesLabel(String line, String label) {
        String[] words = line.strip().split("\\s+");
        String wanted = label.strip().toLowerCase(Locale.ROOT);
        return edge(words[0], wanted) || edge(words[words.length - 1], wanted);
    }

    private static boolean edge(String word, String wanted) {
        String cleaned = word.replaceAll("^[\\p{Punct}\\u2013\\u2014]+|[\\p{Punct}\\u2013\\u2014]+$", "")
                .toLowerCase(Locale.ROOT);
        return !cleaned.isEmpty() && cleaned.equals(wanted);
    }
}
