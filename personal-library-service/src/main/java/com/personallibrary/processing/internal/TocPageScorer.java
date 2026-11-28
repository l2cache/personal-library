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

    private static final Pattern HEADING = Pattern.compile(
            "^\\W*(table\\s+of\\s+contents|contents|inhalt(sverzeichnis)?|sommaire|table\\s+des\\s+mati[eè]res|"
                    + "[ií]ndice|indice|sum[aá]rio|tabla\\s+de\\s+contenido|contenido|inhoud(sopgave)?|"
                    + "spis\\s+tre[sś]ci|obsah|innehåll|innhold|sisällys|оглавление|содержание|目次|目录|內容|목차)\\W*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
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
        List<Double> scores = new ArrayList<>();
        List<Double> shares = new ArrayList<>();
        for (Page page : pages) {
            double[] s = pageScore(page.text());
            scores.add(s[0]);
            shares.add(s[1]);
        }
        List<Candidate> runs = new ArrayList<>();
        boolean[] used = new boolean[pages.size()];
        for (int seed = 0; seed < pages.size(); seed++) {
            if (used[seed] || scores.get(seed) < SEED_SCORE) {
                continue;
            }
            int from = seed;
            int to = seed;
            while (from > 0 && !used[from - 1] && adjacent(pages, from - 1, from) && shares.get(from - 1) >= CONTINUATION_SCORE
                    && to - from + 1 < MAX_RUN_PAGES) {
                from--;
            }
            while (to + 1 < pages.size() && adjacent(pages, to, to + 1) && shares.get(to + 1) >= CONTINUATION_SCORE
                    && to - from + 1 < MAX_RUN_PAGES) {
                to++;
            }
            double best = 0;
            for (int i = from; i <= to; i++) {
                used[i] = true;
                best = Math.max(best, scores.get(i));
            }
            runs.add(new Candidate(pages.get(from).pageNo(), pages.get(to).pageNo(), round(best)));
        }
        runs.sort(Comparator.comparingDouble(Candidate::score).reversed().thenComparingInt(Candidate::fromPage));
        boolean ambiguous = !runs.isEmpty() && (runs.get(0).score() < DECISIVE_SCORE
                || (runs.size() > 1 && runs.get(0).score() - runs.get(1).score() < MARGIN));
        return new Result(List.copyOf(runs), ambiguous);
    }

    private static boolean adjacent(List<Page> pages, int a, int b) {
        return pages.get(b).pageNo() - pages.get(a).pageNo() == 1;
    }

    /** {score, line share} of a page. */
    static double[] pageScore(String text) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\n")) {
            String stripped = line.strip();
            if (!stripped.isEmpty()) {
                lines.add(stripped);
            }
        }
        if (lines.size() < MIN_LINES) {
            boolean heading = hasHeading(lines);
            return new double[] {heading ? 0.2 : 0, 0};
        }
        long entries = lines.stream().filter(l -> ENTRY.matcher(l).matches()).count();
        long leaders = lines.stream().filter(l -> LEADERS.matcher(l).find()).count();
        double share = entries / (double) lines.size();
        double leaderShare = leaders / (double) lines.size();
        double score = 0.45 * (hasHeading(lines) ? 1 : 0) + 0.45 * share + 0.10 * Math.min(1.0, leaderShare);
        return new double[] {score, 0.45 * share + 0.10 * Math.min(1.0, leaderShare)};
    }

    private static boolean hasHeading(List<String> lines) {
        for (int i = 0; i < Math.min(HEADING_LINES, lines.size()); i++) {
            if (HEADING.matcher(lines.get(i).toLowerCase(Locale.ROOT)).matches()) {
                return true;
            }
        }
        return false;
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
