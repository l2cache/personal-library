package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.List;

/** An inclusive range of PDF pages (1-based), for example the pages holding the table of contents. */
public record PageRange(int from, int to) {

    public PageRange {
        if (from < 1 || to < from) {
            throw new IllegalArgumentException("Invalid page range " + from + "-" + to);
        }
    }

    /**
     * Parses {@code "5-8, 12"} into ranges (a single number is a one-page range). The empty text is no range.
     *
     * @throws IllegalArgumentException when a part is not a number or a range of the form {@code a-b} with a &lt;= b
     */
    public static List<PageRange> parse(String text) {
        List<PageRange> ranges = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return ranges;
        }
        for (String part : text.split(",")) {
            String p = part.strip();
            if (p.isEmpty()) {
                continue;
            }
            try {
                int dash = p.indexOf('-');
                if (dash < 0) {
                    int page = Integer.parseInt(p);
                    ranges.add(new PageRange(page, page));
                } else {
                    ranges.add(new PageRange(Integer.parseInt(p.substring(0, dash).strip()),
                            Integer.parseInt(p.substring(dash + 1).strip())));
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("'" + p + "' is not a page or a page range");
            }
        }
        return ranges;
    }

    /** The stored form: {@code "5-8,12-12"} is written {@code "5-8,12"}; null for no ranges. */
    public static String format(List<PageRange> ranges) {
        if (ranges.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (PageRange range : ranges) {
            parts.add(range.from == range.to ? Integer.toString(range.from) : range.from + "-" + range.to);
        }
        return String.join(",", parts);
    }
}
