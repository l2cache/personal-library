package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Infers printed page labels from the page-number candidates read from headers and footers.
 *
 * <p>Printed numbering is a sequence of runs: within a run the label advances by one per page, so
 * {@code value - pdfPage} (the offset) is constant. The fitter groups candidates by numbering kind (arabic, lower or
 * upper roman) and offset, joins the supporting pages of a group into runs (consecutive supporting pages at most
 * {@value #MAX_GAP} pages apart, so a chapter opening without a number does not split a run) and accepts runs with at
 * least {@value #MIN_SUPPORT} supporting pages. Pages inside an accepted run get the label the run implies, including
 * the unnumbered ones inside it; pages outside every accepted run stay unlabelled, because a guess would become a
 * wrong citation. Runs of one group separated by unnumbered pages (a plate section) are bridged when the gap holds no
 * contradicting candidate. Runs that overlap a stronger run are dropped.
 */
final class PrintedPageFitter {

    static final int MIN_SUPPORT = 5;
    static final int MAX_GAP = 3;

    private PrintedPageFitter() {
    }

    /** The candidates of one page, as read from its margins (null or empty: none). */
    record PageCandidates(int pageNo, List<String> tokens) {
    }

    private enum Kind { ARABIC, ROMAN_LOWER, ROMAN_UPPER }

    private record Run(Kind kind, int offset, int start, int end, int support) {
    }

    /** @return one label per PDF page (index 0 is page 1), null where the page has none */
    static List<String> fit(List<PageCandidates> pages, int pageCount) {
        // kind -> offset -> supporting pages (ascending)
        Map<Kind, Map<Integer, List<Integer>>> groups = new TreeMap<>();
        for (PageCandidates page : pages) {
            if (page.tokens() == null) {
                continue;
            }
            Set<String> seen = new HashSet<>();
            for (String token : page.tokens()) {
                if (token == null || !seen.add(token)) {
                    continue;
                }
                parse(token, page.pageNo(), groups);
            }
        }
        // pages carrying a candidate of some group: a page in a gap with a candidate of another group contradicts a bridge
        Map<Integer, Set<String>> groupsOfPage = new HashMap<>();
        groups.forEach((kind, byOffset) -> byOffset.forEach((offset, supporting) -> supporting
                .forEach(page -> groupsOfPage.computeIfAbsent(page, p -> new HashSet<>()).add(kind + ":" + offset))));
        List<Run> runs = new ArrayList<>();
        groups.forEach((kind, byOffset) -> byOffset.forEach((offset, supporting) -> {
            List<Run> segments = new ArrayList<>();
            int start = supporting.get(0);
            int previous = start;
            int support = 1;
            for (int i = 1; i < supporting.size(); i++) {
                int page = supporting.get(i);
                if (page - previous > MAX_GAP) {
                    addRun(segments, kind, offset, start, previous, support);
                    start = page;
                    support = 0;
                }
                support++;
                previous = page;
            }
            addRun(segments, kind, offset, start, previous, support);
            runs.addAll(bridge(segments, groupsOfPage, kind + ":" + offset));
        }));
        runs.sort(Comparator.comparingInt(Run::support).reversed().thenComparingInt(Run::start)
                .thenComparing(Run::kind));

        String[] labels = new String[pageCount];
        boolean[] claimed = new boolean[pageCount + 2];
        for (Run run : runs) {
            if (overlaps(claimed, run)) {
                continue;
            }
            for (int page = run.start(); page <= run.end() && page <= pageCount; page++) {
                claimed[page] = true;
                String label = label(run.kind(), page + run.offset());
                if (label != null) {
                    labels[page - 1] = label;
                }
            }
        }
        return java.util.Arrays.asList(labels);
    }

    /**
     * Joins neighbouring runs of one group (same kind, same offset) over a gap of unnumbered pages, such as a plate
     * section, when no page of the gap carries a candidate of another group. The same offset on both sides is the
     * evidence that the numbering continues; a contradicting number in the gap means we are not sure, and then the
     * runs stay apart and the gap stays unlabelled.
     */
    private static List<Run> bridge(List<Run> segments, Map<Integer, Set<String>> groupsOfPage, String group) {
        List<Run> result = new ArrayList<>();
        for (Run run : segments) {
            Run last = result.isEmpty() ? null : result.get(result.size() - 1);
            if (last != null && uncontradicted(last.end() + 1, run.start() - 1, groupsOfPage, group)) {
                result.set(result.size() - 1,
                        new Run(last.kind(), last.offset(), last.start(), run.end(), last.support() + run.support()));
            } else {
                result.add(run);
            }
        }
        return result;
    }

    private static boolean uncontradicted(int from, int to, Map<Integer, Set<String>> groupsOfPage, String group) {
        for (int page = from; page <= to; page++) {
            Set<String> others = groupsOfPage.get(page);
            if (others != null && others.stream().anyMatch(g -> !g.equals(group))) {
                return false;
            }
        }
        return true;
    }

    private static void addRun(List<Run> runs, Kind kind, int offset, int start, int end, int support) {
        if (support >= MIN_SUPPORT) {
            runs.add(new Run(kind, offset, start, end, support));
        }
    }

    private static boolean overlaps(boolean[] claimed, Run run) {
        for (int page = run.start(); page <= run.end() && page < claimed.length; page++) {
            if (claimed[page]) {
                return true;
            }
        }
        return false;
    }

    private static void parse(String token, int pageNo, Map<Kind, Map<Integer, List<Integer>>> groups) {
        Kind kind;
        int value;
        if (token.chars().allMatch(Character::isDigit)) {
            kind = Kind.ARABIC;
            value = Integer.parseInt(token);
        } else {
            value = fromRoman(token.toUpperCase(Locale.ROOT));
            kind = token.equals(token.toLowerCase(Locale.ROOT)) ? Kind.ROMAN_LOWER : Kind.ROMAN_UPPER;
        }
        if (value < 1) {
            return;
        }
        groups.computeIfAbsent(kind, k -> new TreeMap<>()).computeIfAbsent(value - pageNo, o -> new ArrayList<>())
                .add(pageNo);
    }

    private static String label(Kind kind, int value) {
        if (value < 1) {
            return null;
        }
        return switch (kind) {
            case ARABIC -> Integer.toString(value);
            case ROMAN_LOWER -> value > 3999 ? null : toRoman(value).toLowerCase(Locale.ROOT);
            case ROMAN_UPPER -> value > 3999 ? null : toRoman(value);
        };
    }

    static String toRoman(int value) {
        int[] numbers = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] symbols = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder out = new StringBuilder();
        int rest = value;
        for (int i = 0; i < numbers.length; i++) {
            while (rest >= numbers[i]) {
                out.append(symbols[i]);
                rest -= numbers[i];
            }
        }
        return out.toString();
    }

    /** Value of an upper-case roman numeral, 0 when it is not one. */
    static int fromRoman(String roman) {
        int total = 0;
        for (int i = 0; i < roman.length(); i++) {
            int value = symbol(roman.charAt(i));
            if (value == 0) {
                return 0;
            }
            int next = i + 1 < roman.length() ? symbol(roman.charAt(i + 1)) : 0;
            total += value < next ? -value : value;
        }
        return total;
    }

    private static int symbol(char c) {
        return switch (c) {
            case 'I' -> 1;
            case 'V' -> 5;
            case 'X' -> 10;
            case 'L' -> 50;
            case 'C' -> 100;
            case 'D' -> 500;
            case 'M' -> 1000;
            default -> 0;
        };
    }
}
