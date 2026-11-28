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

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.PageBasis;

/**
 * Places the entries of a contents list (or of an outline or a heading scan) in the book: which PDF page and which
 * character each one starts at, and the range each section covers. Pure logic, no database.
 *
 * <p><b>Page of an entry</b>, first that applies: the page the entry already carries (outline, headings); the printed
 * page through the label map of the book, or between two labelled pages of one consistent run (interpolation); the
 * printed number plus one offset fitted from headings found in the text (only when the book has no usable labels); the
 * title found at the top of a page between the pages of the entries around it. An entry that none of these places
 * stays {@link PageBasis#UNRESOLVED}. The placed pages must not go backwards through the book: the longest
 * non-decreasing run of them is kept and an entry outside it is unresolved (a misread number must not drag the others
 * with it).
 *
 * <p><b>Character</b>: the title is looked for as a heading line on its page (and, for a printed page, on the pages
 * next to it, but never beyond the pages of the entries around it); the section starts there, otherwise at the start
 * of the page. Starts never decrease in document order. An entry whose start equals the start of the next section
 * outside it would be empty and is left unresolved.
 *
 * <p><b>Coverage</b>: text no entry lists gets sections of its own, so that every character is in exactly one
 * section: front matter before the first entry, the contents pages, the text after the contents pages, and an
 * unlisted index, bibliography, references or glossary found by its heading. They are top-level sections and take
 * part in the range computation like any entry; one that would collide with an entry is left out.
 *
 * <p><b>Range</b>: a section ends where the next resolved section that is not inside it begins; the last one ends with
 * the book. Its range includes the ranges of its resolved descendants, so descendants lie inside it by construction.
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

    /**
     * One placed section; {@code parent} is the index of its parent in the list or -1; pages are null if unresolved.
     * {@code kind} is set for the sections the mapper itself creates (front matter, contents, ...) and null for
     * entries, whose kind is decided later.
     */
    record Node(int index, int parent, int depth, Entry entry, Kind kind, PageBasis basis, Integer pdfStart,
            Integer pdfEnd, Long charStart, Long charEnd) {
        boolean resolved() {
            return pdfStart != null;
        }
    }

    /**
     * @param offset the fitted page offset, null when none was used
     * @param notes  what the mapper left out and why (a created section that collided with an entry)
     */
    record Result(List<Node> nodes, Integer offset, List<String> notes) {
        /** The listed entries that were placed (the created sections are not counted). */
        long resolvedCount() {
            return nodes.stream().filter(n -> n.kind() == null && n.resolved()).count();
        }

        long entryCount() {
            return nodes.stream().filter(n -> n.kind() == null).count();
        }
    }

    /** The contents pages of the book: PDF pages from..to, inclusive. */
    record Run(int from, int to) {
    }

    /** A line of a page that names the unlisted back sections the mapper looks for. */
    private static final Map<String, Kind> BACK_HEADINGS = Map.of("Index", Kind.INDEX, "Bibliography",
            Kind.BIBLIOGRAPHY, "References", Kind.BIBLIOGRAPHY, "Glossary", Kind.GLOSSARY);

    private static final class Item {
        Entry entry;
        Kind kind;
        int depth;
        Integer page;
        PageBasis basis = PageBasis.UNRESOLVED;
        long start;

        boolean resolved() {
            return page != null;
        }
    }

    static final int TOP_LINES = 8;
    private static final Pattern CHAPTER_LABEL = Pattern.compile(
            "(?i)^(chapter|part|section|appendix|book|kapitel|teil|chapitre|partie|cap[ií]tulo|capitolo|rozdzia[lł])\\s+[\\divxlcdm]{1,7}\\.?$");
    private static final Pattern NUMBER = Pattern.compile("\\d{1,5}");
    /** What may follow a title on its line at the top of a page: the running page number, arabic or roman. */
    private static final Pattern RUNNING_NUMBER = Pattern.compile("\\d{1,5}|[ivxlcdm]{1,6}");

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
                boolean trailing = i < 5 && text.startsWith(wanted)
                        && RUNNING_NUMBER.matcher(text.substring(wanted.length())).matches();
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
     * @param contents     the pages that hold the contents; a heading is never looked for there
     * @param directBasis  the basis of an entry that carries its PDF page (outline or heading scan)
     */
    static Result map(List<Entry> entries, List<PageFacts> pages, boolean labelsUsable, PageText text,
            List<Run> contents, PageBasis directBasis) {
        int n = entries.size();
        int pageCount = pages.size();
        Set<Integer> tocPages = new java.util.HashSet<>();
        for (Run run : contents) {
            for (int p = run.from(); p <= run.to(); p++) {
                tocPages.add(p);
            }
        }
        int[] depth = new int[n];
        int[] parent = new int[n];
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
        List<int[]> gaps = labelsUsable ? interpolationGaps(pages, tocPages) : List.of();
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
                    basis[i] = directBasis;
                }
            } else if (entry.printedLabel() != null) {
                String label = entry.printedLabel().strip();
                List<Integer> candidates = labelsUsable ? byLabel.get(normalise(label)) : null;
                int between = labelsUsable && NUMBER.matcher(label).matches()
                        ? interpolated(gaps, Integer.parseInt(label), floor) : 0;
                if (candidates != null && !candidates.isEmpty()) {
                    final int lowest = floor;
                    // a label can occur twice (numbering that restarts): the page that shows the title wins
                    final int index = i;
                    page[i] = candidates.stream().filter(p -> p >= lowest && wanted[index].length() >= 3
                            && pages.get(p - 1).top().contains(wanted[index])).findFirst()
                            .or(() -> candidates.stream().filter(p -> p >= lowest).findFirst())
                            .orElse(candidates.get(0));
                    basis[i] = PageBasis.LABEL;
                } else if (between > 0) {
                    page[i] = between;
                    basis[i] = PageBasis.INTERPOLATED;
                } else if (offset != null && NUMBER.matcher(label).matches()) {
                    int p = Integer.parseInt(label) + offset;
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
        // neighbouring pages when it is not on the page the number points to, never past the pages of the entries
        // around it, so that the starts cannot run backwards.
        long[] charStart = new long[n];
        int previousPage = 1;
        long previousChar = 0;
        for (int i = 0; i < n; i++) {
            if (page[i] == null) {
                continue;
            }
            int nextPage = pageCount;
            for (int k = i + 1; k < n; k++) {
                if (page[k] != null) {
                    nextPage = page[k];
                    break;
                }
            }
            int p = page[i];
            String title = entries.get(i).title();
            OptionalInt found;
            if (basis[i] == PageBasis.HEADING) {
                found = findHeading(text.text(p), title, true);
            } else {
                found = findHeading(text.text(p), title, false);
                if (found.isEmpty() && basis[i] != PageBasis.OUTLINE && basis[i] != PageBasis.SCAN) {
                    for (int q : new int[] {p - 1, p + 1}) {
                        if (q >= previousPage && q <= nextPage && q >= 1 && q <= pageCount
                                && !tocPages.contains(q)) {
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

        List<Item> items = new ArrayList<>(n + 8);
        for (int i = 0; i < n; i++) {
            Item item = new Item();
            item.entry = entries.get(i);
            item.depth = depth[i];
            item.page = page[i];
            item.basis = basis[i];
            item.start = charStart[i];
            items.add(item);
        }
        long bookEnd = pages.isEmpty() ? 0 : pages.get(pageCount - 1).charEnd();
        dropEmpty(items, bookEnd);
        List<String> notes = new ArrayList<>();
        addCreatedSections(items, pages, text, contents, tocPages, bookEnd, notes);
        return new Result(nodes(items, pages, bookEnd), offset, notes);
    }

    /** The first resolved item outside the subtree of item {@code i}, or -1. */
    private static int nextOutside(List<Item> items, int i) {
        int j = i + 1;
        while (j < items.size() && items.get(j).depth > items.get(i).depth) {
            j++;
        }
        while (j < items.size() && !items.get(j).resolved()) {
            j++;
        }
        return j < items.size() ? j : -1;
    }

    /** Leaves unresolved every section that would be empty: it starts where the next section outside it starts. */
    private static void dropEmpty(List<Item> items, long bookEnd) {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < items.size() && !changed; i++) {
                Item item = items.get(i);
                if (!item.resolved()) {
                    continue;
                }
                int k = nextOutside(items, i);
                Item victim = null;
                if (k >= 0 && items.get(k).start <= item.start) {
                    victim = items.get(k);
                } else if (k < 0 && bookEnd <= item.start) {
                    victim = item;
                }
                if (victim != null) {
                    victim.page = null;
                    victim.basis = PageBasis.UNRESOLVED;
                    changed = true;
                }
            }
        }
    }

    private static void addCreatedSections(List<Item> items, List<PageFacts> pages, PageText text, List<Run> contents,
            Set<Integer> tocPages, long bookEnd, List<String> notes) {
        if (pages.isEmpty()) {
            return;
        }
        int pageCount = pages.size();
        long firstEntry = items.stream().filter(Item::resolved).mapToLong(i -> i.start).min().orElse(Long.MAX_VALUE);
        if (firstEntry == Long.MAX_VALUE) {
            return;
        }
        List<Item> created = new ArrayList<>();
        created.add(created(Kind.FRONT_MATTER, "Front matter", 0, PageBasis.IMPLIED));
        for (Run run : contents) {
            if (run.from() < 1 || run.to() > pageCount) {
                continue;
            }
            long from = pages.get(run.from() - 1).charStart();
            long to = run.to() < pageCount ? pages.get(run.to()).charStart() : bookEnd;
            created.add(created(Kind.CONTENTS, "Contents", from, PageBasis.IMPLIED));
            if (to < bookEnd) {
                boolean front = to <= firstEntry;
                created.add(created(front ? Kind.FRONT_MATTER : Kind.BACK_MATTER,
                        front ? "Front matter" : "Back matter", to, PageBasis.IMPLIED));
            }
        }
        // An index, bibliography, references or glossary that no entry lists, found by its heading after the last
        // top-level entry starts.
        long lastTop = items.stream().filter(i -> i.resolved() && i.depth == 1).mapToLong(i -> i.start).max()
                .orElse(firstEntry);
        Set<String> listed = new java.util.HashSet<>();
        items.stream().filter(Item::resolved).forEach(i -> listed.add(normalise(i.entry.title())));
        Set<Kind> found = new java.util.HashSet<>();
        for (PageFacts page : pages) {
            if (page.charStart() <= lastTop || tocPages.contains(page.pageNo())) {
                continue;
            }
            for (Map.Entry<String, Kind> heading : BACK_HEADINGS.entrySet()) {
                String wantedHeading = normalise(heading.getKey());
                if (found.contains(heading.getValue()) || listed.contains(wantedHeading)
                        || !page.top().contains(wantedHeading)) {
                    continue;
                }
                OptionalInt at = findHeading(text.text(page.pageNo()), heading.getKey(), true);
                if (at.isPresent()) {
                    found.add(heading.getValue());
                    created.add(created(heading.getValue(), heading.getKey(), page.charStart() + at.getAsInt(),
                            PageBasis.HEADING));
                }
            }
        }
        created.sort(java.util.Comparator.comparingLong(i -> i.start));
        for (Item item : created) {
            if (!insert(items, item) && item.start > 0) {
                notes.add(item.entry.title() + " at character " + item.start + " was not made a section of its own");
            }
        }
        for (Item item : items) {
            if (item.kind != null && item.resolved()) {
                item.page = pageOf(pages, item.start);
            }
        }
    }

    private static Item created(Kind kind, String title, long start, PageBasis basis) {
        Item item = new Item();
        item.entry = new Entry(title, 1, null, null);
        item.kind = kind;
        item.depth = 1;
        item.start = start;
        item.page = 1;
        item.basis = basis;
        return item;
    }

    /**
     * Puts a top-level section in the list where it keeps the starts in order: at a top-level boundary, with every
     * resolved item before it starting earlier and every one after it starting later. Returns false (and leaves the
     * list alone) when no such place exists, which is when an entry starts exactly there or the text lies inside a
     * section that has sections after it.
     */
    private static boolean insert(List<Item> items, Item item) {
        for (int pos = 0; pos <= items.size(); pos++) {
            if (pos < items.size() && items.get(pos).depth != 1) {
                continue;
            }
            boolean fits = true;
            for (int i = 0; i < items.size() && fits; i++) {
                Item other = items.get(i);
                if (!other.resolved()) {
                    continue;
                }
                fits = i < pos ? other.start < item.start : other.start > item.start;
            }
            if (fits) {
                items.add(pos, item);
                return true;
            }
        }
        return false;
    }

    private static List<Node> nodes(List<Item> items, List<PageFacts> pages, long bookEnd) {
        int m = items.size();
        int[] parent = new int[m];
        int[] stack = new int[m];
        int top = 0;
        for (int i = 0; i < m; i++) {
            while (top > 0 && items.get(stack[top - 1]).depth >= items.get(i).depth) {
                top--;
            }
            parent[i] = top == 0 ? -1 : stack[top - 1];
            stack[top++] = i;
        }
        List<Node> nodes = new ArrayList<>(m);
        for (int i = 0; i < m; i++) {
            Item item = items.get(i);
            if (!item.resolved()) {
                nodes.add(new Node(i, parent[i], item.depth, item.entry, item.kind, PageBasis.UNRESOLVED, null, null,
                        null, null));
                continue;
            }
            int next = nextOutside(items, i);
            long end = next >= 0 ? items.get(next).start : bookEnd;
            int endPage = end > item.start ? pageOf(pages, end - 1) : item.page;
            nodes.add(new Node(i, parent[i], item.depth, item.entry, item.kind, item.basis, item.page,
                    Math.max(endPage, item.page), item.start, end));
        }
        return nodes;
    }

    /**
     * Pairs of labelled pages with a numeric label each and no labelled page between them whose label difference
     * equals the page difference: {pageA, labelA, pageB, labelB}. A page between them is numbered by counting on
     * from the first; across an offset change (a different difference) no page is numbered.
     */
    private static List<int[]> interpolationGaps(List<PageFacts> pages, Set<Integer> tocPages) {
        List<int[]> gaps = new ArrayList<>();
        int pageA = -1;
        int labelA = 0;
        for (PageFacts page : pages) {
            if (page.label() == null || tocPages.contains(page.pageNo())
                    || !NUMBER.matcher(page.label().strip()).matches()) {
                continue;
            }
            int label = Integer.parseInt(page.label().strip());
            if (pageA > 0 && label - labelA >= 2 && page.pageNo() - pageA == label - labelA) {
                gaps.add(new int[] {pageA, labelA, page.pageNo(), label});
            }
            pageA = page.pageNo();
            labelA = label;
        }
        return gaps;
    }

    /** The page that prints this number between two labelled pages of one run, at or after the floor; 0 if none. */
    private static int interpolated(List<int[]> gaps, int number, int floor) {
        for (int[] gap : gaps) {
            if (number > gap[1] && number < gap[3]) {
                int p = gap[0] + (number - gap[1]);
                if (p >= floor) {
                    return p;
                }
            }
        }
        return 0;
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
