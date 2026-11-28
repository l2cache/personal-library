package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.personallibrary.processing.TocLocation.Candidate;

/**
 * Finds the pages of a table of contents by looking at their text.
 *
 * <p>A page scores in 0..1 from three signals: a contents heading in its first lines ("Contents", "Table of
 * contents", "Inhalt", "Sommaire", ... weight 0.45), the share of its lines that end in a page reference after a title
 * (0.45) and the share of lines with dot leaders (0.10). A page seeds a run at {@value #SEED_SCORE}; neighbouring
 * pages join when their line share alone is at least {@value #CONTINUATION_SCORE} (a contents list usually goes on
 * without repeating the heading). The score of a run is the score of its best page. An index page (entries ending in
 * numbers, no heading, no leaders) stays below the seed threshold on its own.
 *
 * <p>The result is ambiguous when the best run scores below {@value #DECISIVE_SCORE} or the second best run is within
 * {@value #MARGIN} of it; the best run is still reported first.
 */
final class TocPageScorer {

    static final double SEED_SCORE = 0.45;
    static final double CONTINUATION_SCORE = 0.30;
    static final double DECISIVE_SCORE = 0.60;
    static final double MARGIN = 0.10;
    /** Longest run reported; a longer list of pages is cut off here. */
    static final int MAX_RUN_PAGES = 15;
    /** Pages scanned at the front and at the back of the book. */
    static final int WINDOW = 40;

    private static final int HEADING_LINES = 6;
    private static final int MIN_LINES = 5;

    /**
     * Headings of a contents page, one entry per language. English accepts the qualified forms ("Brief Contents",
     * "Detailed Contents", "Contents in Brief", ...); the others are plain titles. Matching is case-insensitive and
     * the heading must be alone on its line.
     */
    static final List<String> HEADING_TITLES = List.of(
            "(?:(?:brief|detailed|short|full|analytical|abridged|expanded|summary)\\s+)?(?:table\\s+of\\s+)?contents",
            "contents\\s+in\\s+(?:brief|detail|outline|summary)",
            "inhalt(?:sverzeichnis|s[uü]bersicht)?", "table\\s+des\\s+mati[eè]res", "sommaire",
            "[ií]ndice(?:\\s+general)?", "indice(?:\\s+generale)?", "sum[aá]rio", "tabla\\s+de\\s+contenidos?",
            "contenido", "inhoud(?:sopgave)?", "spis\\s+tre[sś]ci", "obsah", "inneh[aå]ll", "innhold", "sisällys",
            "оглавление", "содержание", "зміст", "зміст\\s+книги", "目次", "目录", "內容", "목차");

    private static final Pattern HEADING = Pattern.compile(
            "^\\W*(?:" + String.join("|", HEADING_TITLES) + ")\\W*$", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    /** Leading section number of an entry: {@code 1}, {@code 1.2}, {@code 2.3.1}. */
    private static final Pattern NUMBERING = Pattern.compile("^(?:chapter\\s+|part\\s+)?(\\d+(?:\\.\\d+)*)\\.?\\s");
    /** A page without a heading seeds a run when this share of its lines are entries (and there are enough). */
    static final double HEADINGLESS_SHARE = 0.6;
    static final int HEADINGLESS_MIN_ENTRIES = 8;
    /** A title, then (leaders or whitespace), then a page reference: arabic up to 4 digits or a roman numeral. A number
     * after a comma is an index entry, not a contents entry. */
    private static final Pattern ENTRY = Pattern.compile(
            "^(?!.*,\\s*\\d{1,4}\\s*$).{3,}?[\\s.…·]+(\\d{1,4}|[ivxlcdm]{1,7}|[IVXLCDM]{1,7})\\s*$");
    private static final Pattern LEADERS = Pattern.compile("(\\.\\s?){3,}|…|(·\\s?){3,}");

    private TocPageScorer() {
    }

    /** The text of one PDF page. */
    record Page(int pageNo, String text) {
    }

    /**
     * @param ranked    candidate runs, best first (empty: nothing looks like a contents page)
     * @param ambiguous the scorer was not decisive
     */
    record Result(List<Candidate> ranked, boolean ambiguous) {
        Candidate best() {
            return ranked.isEmpty() ? null : ranked.get(0);
        }
    }

    /**
     * @param pages      the pages to look at, ascending by number; pages that are not consecutive never join a run
     */
    static Result score(List<Page> pages) {
        List<PageScore> scores = new ArrayList<>();
        for (Page page : pages) {
            scores.add(pageScore(page.text()));
        }
        List<Candidate> runs = new ArrayList<>();
        boolean[] used = new boolean[pages.size()];
        for (int seed = 0; seed < pages.size(); seed++) {
            if (used[seed] || !seeds(scores.get(seed))) {
                continue;
            }
            int from = seed;
            int to = seed;
            while (from > 0 && !used[from - 1] && adjacent(pages, from - 1, from)
                    && scores.get(from - 1).lineShare() >= CONTINUATION_SCORE && to - from + 1 < MAX_RUN_PAGES) {
                from--;
            }
            while (to + 1 < pages.size() && adjacent(pages, to, to + 1)
                    && scores.get(to + 1).lineShare() >= CONTINUATION_SCORE && to - from + 1 < MAX_RUN_PAGES) {
                to++;
            }
            double best = 0;
            int entries = 0;
            int depth = 1;
            for (int i = from; i <= to; i++) {
                used[i] = true;
                best = Math.max(best, scores.get(i).score());
                entries += scores.get(i).entries();
                depth = Math.max(depth, scores.get(i).depth());
            }
            runs.add(new Candidate(pages.get(from).pageNo(), pages.get(to).pageNo(), round(best), entries, depth));
        }
        runs.sort(Comparator.comparingDouble(Candidate::score).reversed().thenComparingInt(Candidate::fromPage));
        boolean ambiguous = !runs.isEmpty() && (runs.get(0).score() < DECISIVE_SCORE
                || (runs.size() > 1 && runs.get(0).score() - runs.get(1).score() < MARGIN));
        // A brief contents and a detailed one: the detailed one lists more entries or goes deeper. Among the runs that
        // are contents pages at all, prefer the one that is more detailed than every other, and call the choice
        // clear-cut only when it lists at least twice as many entries as each of them.
        List<Candidate> qualified = runs.stream().filter(c -> c.score() >= DECISIVE_SCORE - MARGIN).toList();
        if (qualified.size() > 1) {
            Candidate detailed = qualified.stream().max(Comparator.comparingInt(Candidate::entries)
                    .thenComparingDouble(Candidate::score)).orElseThrow();
            List<Candidate> others = qualified.stream().filter(c -> c != detailed).toList();
            if (others.stream().allMatch(o -> moreDetailed(detailed, o))) {
                runs.remove(detailed);
                runs.add(0, detailed);
                boolean clear = detailed.score() >= DECISIVE_SCORE
                        && others.stream().allMatch(o -> detailed.entries() >= 2 * o.entries()
                                && detailed.depth() >= o.depth());
                ambiguous = !clear;
            }
        }
        return new Result(List.copyOf(runs), ambiguous);
    }

    private static boolean moreDetailed(Candidate detailed, Candidate other) {
        return detailed.entries() * 2 > other.entries() * 3 && detailed.depth() >= other.depth()
                || detailed.depth() > other.depth() && detailed.entries() >= other.entries();
    }

    private static boolean seeds(PageScore page) {
        return page.score() >= SEED_SCORE
                || (page.entries() >= HEADINGLESS_MIN_ENTRIES && page.entryShare() >= HEADINGLESS_SHARE);
    }

    private static boolean adjacent(List<Page> pages, int a, int b) {
        return pages.get(b).pageNo() - pages.get(a).pageNo() == 1;
    }

    /**
     * What one page contributes: {@code score} (0..1), {@code lineShare} (the part of the score that does not come from
     * the heading), {@code entryShare} (share of non-empty lines that are entries), the number of entry lines and the
     * deepest numbering level among them.
     */
    record PageScore(double score, double lineShare, double entryShare, int entries, int depth) {
    }

    static PageScore pageScore(String text) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            String stripped = line.strip();
            if (!stripped.isEmpty()) {
                lines.add(stripped);
            }
        }
        if (lines.size() < MIN_LINES) {
            return new PageScore(hasHeading(lines) ? 0.2 : 0, 0, 0, 0, 1);
        }
        int entries = 0;
        int depth = 1;
        int leaders = 0;
        for (String line : lines) {
            if (ENTRY.matcher(line).matches()) {
                entries++;
                var numbering = NUMBERING.matcher(line);
                if (numbering.find()) {
                    depth = Math.max(depth, numbering.group(1).split("\\.").length);
                }
            }
            if (LEADERS.matcher(line).find()) {
                leaders++;
            }
        }
        double share = entries / (double) lines.size();
        double leaderShare = leaders / (double) lines.size();
        double lineShare = 0.45 * share + 0.10 * Math.min(1.0, leaderShare);
        return new PageScore(0.45 * (hasHeading(lines) ? 1 : 0) + lineShare, lineShare, share, entries, depth);
    }

    private static boolean hasHeading(List<String> lines) {
        for (int i = 0; i < Math.min(HEADING_LINES, lines.size()); i++) {
            if (HEADING.matcher(lines.get(i)).matches()) {
                return true;
            }
        }
        return false;
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
