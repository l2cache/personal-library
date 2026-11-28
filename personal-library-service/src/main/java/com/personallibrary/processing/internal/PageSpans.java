package com.personallibrary.processing.internal;

import java.util.List;

/** The pages of a book by character offset: which PDF page holds a character and what that page's label is. */
final class PageSpans {

    /** One page: {@code charStart} inclusive, {@code charEnd} exclusive (the newline after the page is not in it). */
    record Page(int pageNo, long charStart, long charEnd, String label) {
    }

    private final List<Page> pages;

    PageSpans(List<Page> pages) {
        this.pages = List.copyOf(pages);
    }

    /** The page of the character at {@code offset}; the newline between two pages belongs to the earlier one. */
    int pageAt(long offset) {
        int low = 0;
        int high = pages.size() - 1;
        int found = 0;
        while (low <= high) {
            int middle = (low + high) >>> 1;
            if (pages.get(middle).charStart() <= offset) {
                found = middle;
                low = middle + 1;
            } else {
                high = middle - 1;
            }
        }
        return pages.isEmpty() ? 1 : pages.get(found).pageNo();
    }

    /** The pages whose text overlaps the range {@code [start, end)}. */
    List<Page> overlapping(long start, long end) {
        List<Page> found = new java.util.ArrayList<>();
        for (Page page : pages) {
            if (page.charEnd() >= start && page.charStart() < end) {
                found.add(page);
            }
        }
        return found;
    }

    String labelOf(int pageNo) {
        for (Page page : pages) {
            if (page.pageNo() == pageNo) {
                return page.label();
            }
        }
        return null;
    }
}
