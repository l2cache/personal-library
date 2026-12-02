package com.personallibrary.processing.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.CharRange;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.shared.SafeText;

/**
 * Cuts a book into chunks along its section tree. Pure logic: the tree, the text and the page layout come in, the
 * planned chunks go out.
 *
 * <ul>
 *   <li>The text of a section is its {@link SectionTree#ownRanges own ranges}, so every character of the book is in
 *       exactly one section and is cut once. A chunk lies inside one own range and so never crosses a section
 *       boundary, not even into a subsection of its own chapter. {@link Kind#CONTENTS} and {@link Kind#INDEX} are
 *       not chunked (their text is a list of titles and page numbers, not something to answer from); every other
 *       kind is, and the chunk records its kind.</li>
 *   <li>Within an own range the cores of the chunks tile it exactly: the first starts where the range starts, each
 *       starts where the one before ends, the last ends where the range ends. Boundaries are at paragraph ends (a
 *       blank line) or sentence ends; a sentence longer than the maximum is cut at words. A text that is only
 *       whitespace has no chunk.</li>
 *   <li>A chunk after the first in its range repeats the end of the one before it (whole sentences, about
 *       {@code overlapFraction} of the target) in front of its core; see {@link PlannedChunk}.</li>
 * </ul>
 */
final class SectionBoundedChunker {

    /** Raise when the cutting rules change: it is part of the fingerprint that decides whether chunks are rebuilt. */
    static final int VERSION = 2;

    private static final String SEPARATOR = " › ";
    private static final int MAX_TITLE = 120;

    /** The text of the book between two offsets (code points, end exclusive). */
    @FunctionalInterface
    interface TextSource {
        String slice(long start, long end);
    }

    /**
     * @param chunks   in document order
     * @param skipped  how many sections were left out, by reason (kind not indexed, no text of its own)
     */
    record Plan(List<PlannedChunk> chunks, Map<String, Integer> skipped) {
        long tokens() {
            return chunks.stream().mapToLong(PlannedChunk::tokens).sum();
        }
    }

    private SectionBoundedChunker() {
    }

    /** A sentence or paragraph in the text of one own range: code point offsets inside it. */
    private record Unit(int start, int end, int tokens, boolean paragraphStart) {
    }

    static Plan plan(SectionTree tree, TextSource source, PageSpans pages, IndexingProperties config) {
        Map<UUID, Section> byId = new HashMap<>();
        tree.sections().forEach(s -> byId.put(s.id(), s));
        Map<String, Integer> skipped = new java.util.TreeMap<>();
        List<PlannedChunk> chunks = new ArrayList<>();
        PageFurniture furniture = new PageFurniture(source, pages);
        for (Section section : tree.sections()) {
            if (!section.resolved()) {
                continue;
            }
            if (section.kind() == Kind.CONTENTS || section.kind() == Kind.INDEX) {
                skipped.merge("not indexed: " + section.kind().name().toLowerCase(java.util.Locale.ROOT), 1,
                        Integer::sum);
                continue;
            }
            List<CharRange> ranges = tree.ownRanges(section);
            if (ranges.isEmpty()) {
                skipped.merge("no text of its own", 1, Integer::sum);
                continue;
            }
            String path = headingPath(section, byId);
            for (CharRange range : ranges) {
                cut(section, path, range, source, pages, furniture, config, chunks);
            }
        }
        chunks.sort(Comparator.comparingLong(PlannedChunk::coreStart));
        List<PlannedChunk> numbered = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            PlannedChunk c = chunks.get(i);
            numbered.add(new PlannedChunk(i, c.sectionId(), c.sectionKind(), c.sectionTitle(), c.headingPath(),
                    c.charStart(), c.coreStart(), c.charEnd(), c.text(), c.tokens(), c.pageStart(), c.pageEnd(),
                    c.labelStart(), c.labelEnd(), c.textHash()));
        }
        return new Plan(numbered, skipped);
    }

    static String headingPath(Section section, Map<UUID, Section> byId) {
        List<String> titles = new ArrayList<>();
        for (Section s = section; s != null; s = s.parentId() == null ? null : byId.get(s.parentId())) {
            String title = s.title().replaceAll("\\s+", " ").strip();
            titles.add(0, title.length() > MAX_TITLE ? SafeText.cut(title, MAX_TITLE) + "..." : title);
        }
        return String.join(SEPARATOR, titles);
    }

    private static void cut(Section section, String path, CharRange range, TextSource source, PageSpans pages,
            PageFurniture furniture, IndexingProperties config, List<PlannedChunk> into) {
        String text = source.slice(range.start(), range.end());
        int[] cps = text.codePoints().toArray();
        if (blank(cps, 0, cps.length)) {
            return;
        }
        List<Unit> units = units(cps, config);
        // groups of units: [from, to) per chunk core
        List<int[]> groups = new ArrayList<>();
        int from = 0;
        int tokens = 0;
        for (int i = 0; i < units.size(); i++) {
            Unit unit = units.get(i);
            if (i > from) {
                boolean overTarget = tokens + unit.tokens() > config.chunkTargetTokens();
                boolean paragraphBreak = unit.paragraphStart() && tokens >= config.chunkTargetTokens() * 0.8;
                boolean tooSmall = tokens < config.chunkMinTokens() && tokens + unit.tokens() <= config.chunkMaxTokens();
                if ((overTarget && !tooSmall) || paragraphBreak) {
                    groups.add(new int[] {from, i});
                    from = i;
                    tokens = 0;
                }
            }
            tokens += unit.tokens();
        }
        groups.add(new int[] {from, units.size()});
        // a short last core joins the one before it when the two fit
        if (groups.size() > 1) {
            int[] last = groups.get(groups.size() - 1);
            int[] before = groups.get(groups.size() - 2);
            int lastTokens = tokensOf(units, last);
            if (lastTokens < config.chunkMinTokens() && lastTokens + tokensOf(units, before) <= config.chunkMaxTokens()) {
                groups.remove(groups.size() - 1);
                before[1] = last[1];
            }
        }
        for (int g = 0; g < groups.size(); g++) {
            int[] group = groups.get(g);
            int coreStart = units.get(group[0]).start();
            int coreEnd = group[1] == units.size() ? cps.length : units.get(group[1]).start();
            int coreTokens = tokensOf(units, group);
            // overlap: whole units of the previous core, newest first, while the chunk stays within the maximum
            int textStart = coreStart;
            if (g > 0) {
                int[] previous = groups.get(g - 1);
                int overlap = 0;
                for (int u = group[0] - 1; u >= previous[0]; u--) {
                    int t = units.get(u).tokens();
                    if (overlap >= config.overlapTokens() || coreTokens + overlap + t > config.chunkMaxTokens()) {
                        break;
                    }
                    overlap += t;
                    textStart = units.get(u).start();
                }
            }
            String chunkText = furniture.strip(range.start() + textStart,
                    new String(cps, textStart, coreEnd - textStart));
            if (blank(cps, coreStart, coreEnd) || chunkText.isBlank()) {
                continue;
            }
            int lastContent = coreEnd - 1;
            while (lastContent > coreStart && Character.isWhitespace(cps[lastContent])) {
                lastContent--;
            }
            long base = range.start();
            int pageStart = pages.pageAt(base + coreStart);
            int pageEnd = pages.pageAt(base + lastContent);
            into.add(new PlannedChunk(0, section.id(), section.kind(), section.title(), path, base + textStart,
                    base + coreStart, base + coreEnd, chunkText, TokenEstimator.estimate(chunkText), pageStart, pageEnd,
                    pages.labelOf(pageStart), pages.labelOf(pageEnd), hash(chunkText)));
        }
    }

    private static int tokensOf(List<Unit> units, int[] group) {
        int total = 0;
        for (int i = group[0]; i < group[1]; i++) {
            total += units.get(i).tokens();
        }
        return total;
    }

    private static boolean blank(int[] cps, int from, int to) {
        for (int i = from; i < to; i++) {
            if (!Character.isWhitespace(cps[i]) && !Character.isISOControl(cps[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Sentences and paragraphs of a text. A boundary follows a blank line (a paragraph), or sentence-final punctuation
     * (with closing quotes or brackets) and whitespace when an upper-case letter, a digit or an opening quote or
     * bracket comes next. A unit longer than the maximum is cut at whitespace into pieces of about the target size.
     */
    private static List<Unit> units(int[] cps, IndexingProperties config) {
        java.util.TreeMap<Integer, Integer> bounds = new java.util.TreeMap<>(); // offset -> paragraph ? 1 : 0
        bounds.put(0, 1);
        int n = cps.length;
        int i = 0;
        while (i < n) {
            if (isFullStop(cps[i])) {
                // a sentence of a script that writes no space after it ends here
                int j = i + 1;
                while (j < n && isCloser(cps[j])) {
                    j++;
                }
                if (j < n && !Character.isWhitespace(cps[j])) {
                    bounds.putIfAbsent(j, 0);
                }
                i = j;
                continue;
            }
            if (!Character.isWhitespace(cps[i])) {
                i++;
                continue;
            }
            int runStart = i;
            int newlines = 0;
            while (i < n && Character.isWhitespace(cps[i])) {
                if (cps[i] == '\n') {
                    newlines++;
                }
                i++;
            }
            if (i >= n || runStart == 0) {
                continue;
            }
            if (newlines >= 2) {
                bounds.put(i, 1);
            } else if (endsSentence(cps, runStart) && (startsSentence(cps[i]) || endsFullStop(cps, runStart))) {
                bounds.putIfAbsent(i, 0);
            }
        }
        List<int[]> list = new ArrayList<>();
        bounds.forEach((k, v) -> list.add(new int[] {k, v}));
        List<Unit> units = new ArrayList<>();
        for (int b = 0; b < list.size(); b++) {
            int start = list.get(b)[0];
            int end = b + 1 < list.size() ? list.get(b + 1)[0] : n;
            int tokens = TokenEstimator.estimate(new String(cps, start, end - start));
            if (tokens <= config.chunkMaxTokens()) {
                units.add(new Unit(start, end, tokens, list.get(b)[1] == 1));
            } else {
                splitAtWords(cps, start, end, config, units, list.get(b)[1] == 1);
            }
        }
        return units;
    }

    /** Sentence-final marks of scripts that put no space after a sentence (CJK, Devanagari danda, Arabic). */
    private static boolean isFullStop(int cp) {
        return cp == '。' || cp == '！' || cp == '？' || cp == '｡' || cp == '।'
                || cp == '॥' || cp == '۔' || cp == '؟' || cp == '።' || cp == '။';
    }

    private static boolean isCloser(int cp) {
        return cp == '」' || cp == '』' || cp == '）' || cp == '】' || cp == '"' || cp == '\''
                || cp == ')' || cp == ']' || cp == '”' || cp == '’';
    }

    private static boolean endsFullStop(int[] cps, int runStart) {
        int i = runStart - 1;
        while (i >= 0 && isCloser(cps[i])) {
            i--;
        }
        return i >= 0 && isFullStop(cps[i]);
    }

    private static boolean endsSentence(int[] cps, int runStart) {
        int i = runStart - 1;
        while (i >= 0 && (cps[i] == '"' || cps[i] == '\'' || cps[i] == ')' || cps[i] == ']' || cps[i] == '”'
                || cps[i] == '’')) {
            i--;
        }
        return i >= 0 && (cps[i] == '.' || cps[i] == '!' || cps[i] == '?' || cps[i] == '…' || isFullStop(cps[i]));
    }

    private static boolean startsSentence(int cp) {
        return Character.isUpperCase(cp) || Character.isDigit(cp) || cp == '"' || cp == '(' || cp == '“'
                || cp == '\'' || cp == '[';
    }

    /**
     * Cuts an over-long unit into pieces of about the target size at word boundaries ({@link BreakIterator}, which
     * also knows the words of scripts written without spaces); a "word" that alone is longer than the target (a dot
     * leader, a symbol run, a Chinese sentence the iterator keeps whole) is cut by estimated tokens. Every piece is
     * therefore within the maximum, whatever the script.
     */
    private static void splitAtWords(int[] cps, int start, int end, IndexingProperties config, List<Unit> units,
            boolean paragraphStart) {
        String text = new String(cps, start, end - start);
        BreakIterator words = BreakIterator.getWordInstance(java.util.Locale.ROOT);
        words.setText(text);
        List<Integer> cuts = new ArrayList<>(); // code point offsets (relative to start) of segment ends
        int prevIndex = 0;
        int prevCp = 0;
        for (int b = words.next(); b != BreakIterator.DONE; b = words.next()) {
            int from = prevCp;
            int to = prevCp + text.codePointCount(prevIndex, b);
            prevIndex = b;
            prevCp = to;
            int at = from;
            while (at < to) {
                int stop = hardEnd(cps, start + at, start + to, config.chunkTargetTokens()) - start;
                cuts.add(stop);
                at = stop;
            }
        }
        int tokens = 0;
        int pieceFrom = start;
        boolean first = true;
        for (int c = 0; c < cuts.size(); c++) {
            int segStart = c == 0 ? start : start + cuts.get(c - 1);
            int segEnd = start + cuts.get(c);
            int segTokens = TokenEstimator.estimate(new String(cps, segStart, segEnd - segStart));
            if (tokens > 0 && tokens + segTokens > config.chunkTargetTokens()) {
                units.add(new Unit(pieceFrom, segStart, tokens, first && paragraphStart));
                first = false;
                pieceFrom = segStart;
                tokens = 0;
            }
            tokens += segTokens;
        }
        if (pieceFrom < end) {
            units.add(new Unit(pieceFrom, end, tokens, first && paragraphStart));
        }
    }

    /** The largest end in (from, end] whose text is within {@code limit} estimated tokens; at least one code point. */
    private static int hardEnd(int[] cps, int from, int end, int limit) {
        if (TokenEstimator.estimate(new String(cps, from, end - from)) <= limit) {
            return end;
        }
        int low = from + 1;
        int high = end;
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (TokenEstimator.estimate(new String(cps, from, middle - from)) <= limit) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return low;
    }

    static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Counts per kind, for the stage summary. */
    static Map<Kind, Integer> perKind(List<PlannedChunk> chunks) {
        Map<Kind, Integer> counts = new EnumMap<>(Kind.class);
        chunks.forEach(c -> counts.merge(c.sectionKind(), 1, Integer::sum));
        return counts;
    }
}
