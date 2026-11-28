package com.personallibrary.processing.internal;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;

import com.personallibrary.processing.SectionTree.PageBasis;

/**
 * Places the entries of a contents list (or of an outline or a heading scan) in the book: which PDF page and which
 * character each one starts at, and the range each section covers. Pure logic, no database.
 *
 * <p><b>Page of an entry</b>, first that applies: the page the entry already carries (outline, headings); the printed
 * page through the label map of the book; the printed number plus one offset fitted from headings found in the text
 * (only when the book has no usable labels); the title found at the top of a page between the pages of the entries
 * around it. An entry that none of these places stays {@link PageBasis#UNRESOLVED}. The placed pages must not go
 * backwards through the book: the longest non-decreasing run of them is kept and an entry outside it is unresolved
 * (a misread number must not drag the others with it).
 *
 * <p><b>Character</b>: the title is looked for as a heading line on its page (and, for a printed page, on the pages
 * next to it); the section starts there, otherwise at the start of the page.
 *
 * <p><b>Range</b>: a section ends where the next resolved section that is not inside it begins, but not inside the
 * contents pages when they lie after its start; the last one ends with the book. The range of a parent includes its
 * children.
 */
final class SectionMapper {

    /** An entry to place. {@code printedLabel} and {@code pdfPage} may be null; {@code level} is the raw level. */
    record Entry(String title, int level, String printedLabel, Integer pdfPage) {
    }

    /** The facts of one page; {@code top} is the normalised text of its first lines. */
    record PageFacts(int pageNo, long charStart, long charEnd, String label, String top) {
    }

    /** The text of a page, read only for the pages that need a closer look. */
    interface PageText {
        String text(int pageNo);
    }

    /** One placed entry; {@code parent} is the index of its parent in the list or -1; pages are null if unresolved. */
    record Node(int index, int parent, int depth, Entry entry, PageBasis basis, Integer pdfStart, Integer pdfEnd,
            Long charStart, Long charEnd) {
        boolean resolved() {
            return pdfStart != null;
        }
    }

    /** @param offset the fitted page offset, null when none was used */
    record Result(List<Node> nodes, Integer offset) {
        long resolvedCount() {
            return nodes.stream().filter(Node::resolved).count();
        }
    }

    static final int TOP_LINES = 8;
    private static final Pattern CHAPTER_LABEL = Pattern.compile(
            "(?i)^(chapter|part|section|appendix|book|kapitel|teil|chapitre|partie|cap[ií]tulo|capitolo|rozdzia[lł])\\s+[\\divxlcdm]{1,7}\\.?$");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,5}");

    private SectionMapper() {
    }

    // ---------------------------------------------------------------------------------------------------------------

    static String normalise(String text) {
        String folded = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(folded.length());
        folded.codePoints().filter(Character::isLetterOrDigit).forEach(out::appendCodePoint);
        return out.toString();
    }

    /** The normalised first {@value #TOP_LINES} lines of a page text. */
    static String topOf(String pageText) {
        StringBuilder top = new StringBuilder();
        int lines = 0;
        for (String line : pageText.split("\n", TOP_LINES + 1)) {
            if (lines++ >= TOP_LINES) {
                break;
            }
            top.append(normalise(line));
        }
        return top.toString();
    }

    /**
     * Where the heading with this title starts in the page text, as a code point offset into the text. A heading is
     * one to four consecutive lines whose letters and digits equal the title's; at the top of the page (the first
     * lines) the lines may continue after the title (a running page number). A short "Chapter 3" line right above the
     * heading belongs to it.
     */
    static OptionalInt findHeading(String pageText, String title, boolean topOnly) {
        String wanted = normalise(title);
        if (wanted.length() < 2 || pageText.isEmpty()) {
            return OptionalInt.empty();
        }
        List<String> lines = new ArrayList<>();
        List<Integer> starts = new ArrayList<>();
        int offset = 0;
        for (String line : pageText.split("\n", -1)) {
            lines.add(line);
            starts.add(offset);
            offset += line.codePointCount(0, line.length()) + 1;
        }
        int limit = topOnly ? Math.min(lines.size(), TOP_LINES) : lines.size();
        for (int i = 0; i < limit; i++) {
            StringBuilder accumulated = new StringBuilder();
            for (int j = i; j < Math.min(lines.size(), i + 4); j++) {
                accumulated.append(normalise(lines.get(j)));
                String text = accumulated.toString();
                boolean exact = text.equals(wanted);
                boolean trailing = i < 5 && text.startsWith(wanted) && text.length() <= wanted.length() + 8;
                if (exact || trailing) {
                    int start = starts.get(i);
                    if (i > 0 && CHAPTER_LABEL.matcher(lines.get(i - 1).strip()).matches()) {
                        start = starts.get(i - 1);
                    }
                    return OptionalInt.of(start);
                }
                if (text.length() > wanted.length() + 8) {
                    break;
                }
            }
        }
        return OptionalInt.empty();
    }

    // ---------------------------------------------------------------------------------------------------------------

    /**
     * @param pages        every page of the book in order
     * @param labelsUsable whether the printed labels of the pages can be trusted to find an entry's page
     * @param tocPages     the pages that hold the contents; a heading is never looked for there
     * @param tocFirstPage the first page of the contents, or empty
     */
    static Result map(List<Entry> entries, List<PageFacts> pages, boolean labelsUsable, PageText text,
            Set<Integer> tocPages, OptionalInt tocFirstPage) {
        int n = entries.size();
        int pageCount = pages.size();
        int[] parent = new int[n];
        int[] depth = new int[n];
        int[] stack = new int[n];
        int top = 0;
        for (int i = 0; i < n; i++) {
            int level = entries.get(i).level();
            while (top > 0 && entries.get(stack[top - 1]).level() >= level) {
                top--;
            }
            parent[i] = top == 0 ? -1 : stack[top - 1];
            depth[i] = parent[i] < 0 ? 1 : depth[parent[i]] + 1;
            stack[top++] = i;
        }

        String[] wanted = new String[n];
        for (int i = 0; i < n; i++) {
            wanted[i] = normalise(entries.get(i).title());
        }
        Map<String, List<Integer>> byLabel = new HashMap<>();
        for (PageFacts page : pages) {
            if (page.label() != null && !tocPages.contains(page.pageNo())) {
                byLabel.computeIfAbsent(normalise(page.label()), k -> new ArrayList<>()).add(page.pageNo());
            }
        }
        Integer offset = labelsUsable ? null : fitOffset(entries, wanted, pages, tocPages).orElse(null);

        Integer[] page = new Integer[n];
        PageBasis[] basis = new PageBasis[n];
        Arrays.fill(basis, PageBasis.UNRESOLVED);
        int floor = 1;
        for (int i = 0; i < n; i++) {
            Entry entry = entries.get(i);
            if (entry.pdfPage() != null) {
                if (entry.pdfPage() >= 1 && entry.pdfPage() <= pageCount) {
                    page[i] = entry.pdfPage();
                    basis[i] = PageBasis.OUTLINE;
                }
            } else if (entry.printedLabel() != null) {
                List<Integer> candidates = labelsUsable ? byLabel.get(normalise(entry.printedLabel())) : null;
                if (candidates != null && !candidates.isEmpty()) {
                    final int lowest = floor;
                    // a label can occur twice (numbering that restarts): the page that shows the title wins
                    final int index = i;
                    page[i] = candidates.stream().filter(p -> p >= lowest && wanted[index].length() >= 3
                            && pages.get(p - 1).top().contains(wanted[index])).findFirst()
                            .or(() -> candidates.stream().filter(p -> p >= lowest).findFirst())
                            .orElse(candidates.get(0));
                    basis[i] = PageBasis.LABEL;
                } else if (offset != null && NUMBER.matcher(entry.printedLabel().strip()).matches()) {
                    int p = Integer.parseInt(entry.printedLabel().strip()) + offset;
                    if (p >= 1 && p <= pageCount && !tocPages.contains(p)) {
                        page[i] = p;
                        basis[i] = PageBasis.OFFSET;
                    }
                }
            }
            if (page[i] != null) {
                floor = Math.max(floor, page[i]);
            }
        }

        // Entries without a page: the title at the top of a page between the pages of the entries around them.
        for (int i = 0; i < n; i++) {
            if (page[i] != null || wanted[i].length() < 4 || entries.get(i).pdfPage() != null) {
                continue;
            }
            int lower = 1;
            for (int k = i - 1; k >= 0; k--) {
                if (page[k] != null) {
                    lower = page[k];
                    break;
                }
            }
            int upper = pageCount;
            for (int k = i + 1; k < n; k++) {
                if (page[k] != null) {
                    upper = page[k];
                    break;
                }
            }
            for (int p = lower; p <= upper; p++) {
                if (!tocPages.contains(p) && pages.get(p - 1).top().contains(wanted[i])) {
                    page[i] = p;
                    basis[i] = PageBasis.HEADING;
                    break;
                }
            }
        }

        keepLongestNonDecreasing(page, basis);

        // Closer look at the page of each placed entry: where the heading starts, and (for printed pages) the
        // neighbouring pages when it is not on the page the number points to.
        long[] charStart = new long[n];
        int previousPage = 1;
        long previousChar = 0;
        for (int i = 0; i < n; i++) {
            if (page[i] == null) {
                continue;
            }
            int p = page[i];
            String title = entries.get(i).title();
            OptionalInt found = OptionalInt.empty();
            if (basis[i] == PageBasis.HEADING) {
                found = findHeading(text.text(p), title, true);
            } else {
                found = findHeading(text.text(p), title, false);
                if (found.isEmpty() && basis[i] != PageBasis.OUTLINE) {
                    for (int q : new int[] {p - 1, p + 1}) {
                        if (q >= Math.max(1, previousPage) && q <= pageCount && !tocPages.contains(q)) {
                            OptionalInt near = findHeading(text.text(q), title, true);
                            if (near.isPresent()) {
                                p = q;
                                found = near;
                                break;
                            }
                        }
                    }
                }
            }
            page[i] = p;
            long start = pages.get(p - 1).charStart() + (found.isPresent() ? found.getAsInt() : 0);
            if (p == previousPage) {
                start = Math.max(start, previousChar);
            }
            charStart[i] = Math.min(start, Math.max(pages.get(p - 1).charEnd(), pages.get(p - 1).charStart()));
            previousPage = p;
            previousChar = charStart[i];
        }

        long bookEnd = pages.isEmpty() ? 0 : pages.get(pageCount - 1).charEnd();
        long cap = tocFirstPage.isPresent() && tocFirstPage.getAsInt() >= 1 && tocFirstPage.getAsInt() <= pageCount
                ? pages.get(tocFirstPage.getAsInt() - 1).charStart() : Long.MAX_VALUE;
        List<Node> nodes = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            if (page[i] == null) {
                nodes.add(new Node(i, parent[i], depth[i], entries.get(i), PageBasis.UNRESOLVED, null, null, null,
                        null));
                continue;
            }
            int next = i + 1;
            while (next < n && depth[next] > depth[i]) {
                next++;
            }
            while (next < n && page[next] == null) {
                next++;
            }
            long end = next < n ? charStart[next] : bookEnd;
            if (cap > charStart[i]) {
                end = Math.min(end, cap);
            }
            end = Math.max(end, charStart[i]);
            int endPage = end > charStart[i] ? pageOf(pages, end - 1) : page[i];
            nodes.add(new Node(i, parent[i], depth[i], entries.get(i), basis[i], page[i], Math.max(endPage, page[i]),
                    charStart[i], end));
        }
        return new Result(nodes, offset);
    }

    /** The page whose range holds the character (the last page starting at or before it). */
    private static int pageOf(List<PageFacts> pages, long position) {
        int low = 0;
        int high = pages.size() - 1;
        while (low < high) {
            int mid = (low + high + 1) >>> 1;
            if (pages.get(mid).charStart() <= position) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return pages.get(low).pageNo();
    }

    /** Keeps the longest non-decreasing sequence of placed pages; every other entry becomes unresolved. */
    private static void keepLongestNonDecreasing(Integer[] page, PageBasis[] basis) {
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < page.length; i++) {
            if (page[i] != null) {
                idx.add(i);
            }
        }
        int m = idx.size();
        int[] length = new int[m];
        int[] previous = new int[m];
        int best = -1;
        for (int a = 0; a < m; a++) {
            length[a] = 1;
            previous[a] = -1;
            for (int b = 0; b < a; b++) {
                if (page[idx.get(b)] <= page[idx.get(a)] && length[b] + 1 > length[a]) {
                    length[a] = length[b] + 1;
                    previous[a] = b;
                }
            }
            if (best < 0 || length[a] > length[best]) {
                best = a;
            }
        }
        boolean[] keep = new boolean[m];
        for (int a = best; a >= 0; a = previous[a]) {
            keep[a] = true;
        }
        for (int a = 0; a < m; a++) {
            if (!keep[a]) {
                page[idx.get(a)] = null;
                basis[idx.get(a)] = PageBasis.UNRESOLVED;
            }
        }
    }

    /**
     * One page offset (PDF page minus printed number) from the entries whose title is found at the top of a page:
     * each entry votes for the offsets its title's pages imply; the offset needs at least two entries behind it and
     * at least a third of the entries that found a page.
     */
    static Optional<Integer> fitOffset(List<Entry> entries, String[] wanted, List<PageFacts> pages,
            Set<Integer> tocPages) {
        Map<Integer, Double> votes = new HashMap<>();
        Map<Integer, Integer> supporters = new HashMap<>();
        int voters = 0;
        for (int i = 0; i < entries.size(); i++) {
            String label = entries.get(i).printedLabel();
            if (label == null || !NUMBER.matcher(label.strip()).matches() || wanted[i].length() < 4) {
                continue;
            }
            int number = Integer.parseInt(label.strip());
            List<Integer> found = new ArrayList<>();
            for (PageFacts page : pages) {
                if (!tocPages.contains(page.pageNo()) && page.top().contains(wanted[i])) {
                    found.add(page.pageNo());
                }
            }
            if (found.isEmpty() || found.size() > 3) {
                continue;
            }
            voters++;
            for (int p : found) {
                votes.merge(p - number, 1.0 / found.size(), Double::sum);
                supporters.merge(p - number, 1, Integer::sum);
            }
        }
        Integer best = null;
        for (Map.Entry<Integer, Double> vote : votes.entrySet()) {
            if (best == null || vote.getValue() > votes.get(best)) {
                best = vote.getKey();
            }
        }
        if (best != null && supporters.get(best) >= 2 && supporters.get(best) * 3 >= voters) {
            return Optional.of(best);
        }
        return Optional.empty();
    }
}
