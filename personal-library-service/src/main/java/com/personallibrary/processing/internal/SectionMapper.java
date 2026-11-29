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
import com.personallibrary.processing.SectionTree.StartBasis;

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
 * <p><b>Character</b> (a question of its own: an entry whose page is known is placed even when its heading cannot be
 * located). The section starts, first that applies, at the line of its page that is the title (a line or up to four
 * lines that read as the title, or a line that begins with a title of eight letters or more, and is not the longer
 * title of another entry on the page: "Memory" is not "Memory systems"); at the first text line at or below the
 * destination the PDF outline gives ({@link Entry#anchor}); otherwise at the start of the page. For a printed page the
 * pages next to it are tried too, but never beyond the pages of the entries around it. Starts never decrease in
 * document order, and an entry looks for its heading after the heading of the entry before it on the same page.
 *
 * <p><b>Sections that cannot be told apart.</b> When an entry whose heading was not found starts where the next
 * section outside it starts, the earlier section would be empty. The later one yields instead: it keeps its page
 * and gets an empty range ({@link StartBasis#SHARED}) at the place where the earlier one ends, or at the start of its
 * own first subsection, so that the earlier section keeps the text, ranges stay ordered and nested, and every
 * character is still in exactly one own range.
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

    /**
     * An entry to place. {@code printedLabel} and {@code pdfPage} may be null; {@code level} is the raw level.
     * {@code anchor} is the text of the first line at or below the destination the PDF outline gives for the entry
     * (null: none), a second way to find where the entry starts on its page.
     */
    record Entry(String title, int level, String printedLabel, Integer pdfPage, String anchor) {
        /** White space in a title (line breaks of a wrapped heading) is one space: trails and citations stay clean. */
        Entry {
            title = title == null ? "" : title.replaceAll("\\s+", " ").strip();
        }

        Entry(String title, int level, String printedLabel, Integer pdfPage) {
            this(title, level, printedLabel, pdfPage, null);
        }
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
            Integer pdfEnd, Long charStart, Long charEnd, StartBasis startBasis) {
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
        StartBasis startBasis = StartBasis.NONE;
        long start;

        boolean resolved() {
            return page != null;
        }
    }

    static final int TOP_LINES = 8;
    private static final Pattern CHAPTER_LABEL = Pattern.compile(
            "(?i)^(chapter|part|section|appendix|book|kapitel|teil|chapitre|partie|cap[ií]tulo|capitolo|rozdzia[lł])\\s+[\\divxlcdm]{1,7}\\.?$");
    /** A title shorter than this is not looked for as the beginning of a line of body text. */
    private static final int MIN_PREFIX_TITLE = 8;
    /** A title with its number taken off must keep this many letters and digits to be looked for on its own. */
    private static final int MIN_BARE_TITLE = 4;
    /** A heading wrapped over at most this many text lines. */
    static final int MAX_HEADING_LINES = 6;
    /** See {@link #orderByPage}: how many bookmarks must be listed above an entry whose page is below all the others'. */
    static final int OUTLIER_SIBLINGS = 3;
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

    /** A heading search without a position floor and without rivals (see the long form). */
    static OptionalInt findHeading(String pageText, String title, boolean topOnly) {
        return findHeading(pageText, title, topOnly, 0, List.of());
    }

    /** The lines of a page text and the code point offset each one starts at. */
    private record Lines(List<String> text, List<Integer> starts) {
        static Lines of(String pageText) {
            List<String> lines = new ArrayList<>();
            List<Integer> starts = new ArrayList<>();
            int offset = 0;
            for (String line : pageText.split("\n", -1)) {
                lines.add(line);
                starts.add(offset);
                offset += line.codePointCount(0, line.length()) + 1;
            }
            return new Lines(lines, starts);
        }
    }

    /**
     * Where the heading with this title starts in the page text, as a code point offset into the text. A heading is
     * one to four consecutive lines whose letters and digits equal the title's; at the top of the page (the first
     * lines) the lines may continue after the title (a running page number). Failing that, a heading is a line that
     * begins with the title (a heading run into its text), when the title has eight letters and digits or more and no
     * longer title among {@code rivals} (the other entries of the page) also begins that line. A short "Chapter 3"
     * line right above the heading belongs to it.
     *
     * @param from   the earliest offset a heading may start at (the heading of the entry before is above it)
     * @param rivals the normalised titles of the other entries on this page
     */
    static OptionalInt findHeading(String pageText, String title, boolean topOnly, int from, List<String> rivals) {
        Found found = findDetailed(pageText, title, topOnly, from, rivals);
        return found == null ? OptionalInt.empty() : OptionalInt.of(found.offset());
    }

    /**
     * A heading position. {@code runningHeader} says that the line found is the page's running header (the title with the
     * page number beside it, "Summary 69") and no line of the page is the heading itself: the section then starts at the
     * page, not at a heading.
     */
    record Found(int offset, boolean runningHeader) {
    }

    /** {@link #findHeading} with the kind of match; null when nothing matches. */
    static Found findDetailed(String pageText, String title, boolean topOnly, int from, List<String> rivals) {
        String wanted = normalise(title);
        if (wanted.length() < 2 || pageText.isEmpty()) {
            return null;
        }
        Lines parts = Lines.of(pageText);
        Found found = findLines(parts, wanted, null, topOnly, from, rivals);
        if (found != null && !found.runningHeader()) {
            return found;
        }
        // "Chapter 3: Data Preparation" in the contents, "3" and "Data Preparation" on the page.
        Numbering numbering = Numbering.of(title);
        if (numbering != null && normalise(numbering.rest()).length() >= MIN_BARE_TITLE) {
            Found numbered = findLines(parts, normalise(numbering.rest()), numbering.number(), topOnly, from, rivals);
            if (numbered != null && !numbered.runningHeader()) {
                return numbered;
            }
            if (found == null) {
                found = numbered;
            }
        }
        return found;
    }

    /** A title that starts with a chapter word and number, or a section number; {@code number} is null for the latter. */
    record Numbering(String rest, String number) {
        private static final Pattern WORDED = Pattern.compile("(?i)^(?:chapter|part|section|appendix|book|kapitel|teil|"
                + "chapitre|partie|cap[ií]tulo|capitolo|rozdzia[lł])\\s+([\\divxlc]{1,7}|[a-z])\\s*[:.\\-–—)]?\\s+(.+)$",
                Pattern.DOTALL);
        private static final Pattern NUMBERED = Pattern.compile("^(\\d{1,3}(?:\\.\\d{1,3}){0,3})[.)]?\\s+(.+)$",
                Pattern.DOTALL);

        static Numbering of(String title) {
            String flat = title == null ? "" : title.strip();
            var worded = WORDED.matcher(flat);
            if (worded.matches()) {
                return new Numbering(worded.group(2), worded.group(1).toLowerCase(Locale.ROOT));
            }
            var numbered = NUMBERED.matcher(flat);
            if (numbered.matches()) {
                String number = numbered.group(1);
                return new Numbering(numbered.group(2), number.contains(".") ? null : number);
            }
            return null;
        }
    }

    /**
     * One to {@value #MAX_HEADING_LINES} text lines (blank lines between them do not count) whose letters and digits
     * equal {@code wanted}; see {@link #findHeading}. With {@code number} (the chapter number the contents names) a
     * line above the heading that is that bare number, or a "Chapter 3" line, belongs to the heading.
     */
    private static Found findLines(Lines parts, String wanted, String number, boolean topOnly, int from,
            List<String> rivals) {
        Found header = null;
        List<String> lines = parts.text();
        List<Integer> starts = parts.starts();
        int limit = topOnly ? Math.min(lines.size(), TOP_LINES) : lines.size();
        for (int i = 0; i < limit; i++) {
            if (starts.get(i) < from || lines.get(i).isBlank()) {
                continue;
            }
            StringBuilder accumulated = new StringBuilder();
            int used = 0;
            for (int j = i; j < lines.size() && used < MAX_HEADING_LINES; j++) {
                if (lines.get(j).isBlank()) {
                    continue;
                }
                used++;
                accumulated.append(normalise(lines.get(j)));
                String text = accumulated.toString();
                boolean exact = text.equals(wanted);
                boolean trailing = i < 5 && text.startsWith(wanted)
                        && RUNNING_NUMBER.matcher(text.substring(wanted.length())).matches();
                if (exact) {
                    return new Found(withLabel(lines, starts, i, number, from), false);
                }
                if (trailing && header == null) {
                    // the title and a number: the page's running header unless a line of its own follows
                    header = new Found(starts.get(i), true);
                }
                if (text.length() > wanted.length() + 8) {
                    break;
                }
            }
        }
        if (wanted.length() >= MIN_PREFIX_TITLE) {
            for (int i = 0; i < limit; i++) {
                if (starts.get(i) < from) {
                    continue;
                }
                String line = normalise(lines.get(i));
                if (line.startsWith(wanted) && rivals.stream().noneMatch(
                        r -> r.length() > wanted.length() && r.startsWith(wanted) && line.startsWith(r))) {
                    return new Found(withLabel(lines, starts, i, number, from), false);
                }
            }
        }
        return header;
    }

    /**
     * The start of a heading whose first line is {@code i}: the line above it when that is a short "Chapter 3" label
     * or (when the contents name the number) the bare chapter number, with blank lines between.
     */
    private static int withLabel(List<String> lines, List<Integer> starts, int i, String number, int from) {
        int k = i - 1;
        while (k >= 0 && i - k <= 3 && lines.get(k).isBlank()) {
            k--;
        }
        if (k < 0 || starts.get(k) < from) {
            return starts.get(i);
        }
        String above = lines.get(k).strip();
        boolean label = CHAPTER_LABEL.matcher(above).matches()
                || number != null && above.equalsIgnoreCase(number);
        return label ? starts.get(k) : starts.get(i);
    }

    /**
     * Where the line the PDF outline points to starts in the page text: the first line (at or after {@code from})
     * that begins with the anchor's text or that the anchor begins with.
     */
    static OptionalInt findAnchor(String pageText, String anchor, int from) {
        String wanted = normalise(anchor);
        if (wanted.length() < 3 || pageText.isEmpty()) {
            return OptionalInt.empty();
        }
        Lines parts = Lines.of(pageText);
        for (int i = 0; i < parts.text().size(); i++) {
            if (parts.starts().get(i) < from) {
                continue;
            }
            String line = normalise(parts.text().get(i));
            if (line.length() >= 3 && (line.startsWith(wanted) || wanted.startsWith(line))) {
                return OptionalInt.of(parts.starts().get(i));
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
        return map(entries, pages, labelsUsable, text, contents, directBasis, Set.of());
    }

    /**
     * @param otherContents pages of other contents candidates: no section starts on them, but they are not made a
     *                      section of their own
     */
    static Result map(List<Entry> entries, List<PageFacts> pages, boolean labelsUsable, PageText text,
            List<Run> contents, PageBasis directBasis, Set<Integer> otherContents) {
        entries = orderByPage(entries);
        int n = entries.size();
        int pageCount = pages.size();
        Set<Integer> tocPages = new java.util.HashSet<>(otherContents);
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

        // The titles of the entries on each page, so that "Memory" is not mistaken for the heading "Memory systems".
        Map<Integer, List<String>> titlesOnPage = new HashMap<>();
        for (int i = 0; i < n; i++) {
            if (page[i] != null) {
                titlesOnPage.computeIfAbsent(page[i], k -> new ArrayList<>()).add(wanted[i]);
            }
        }

        // Closer look at the page of each placed entry: where the heading starts, and (for printed pages) the
        // neighbouring pages when it is not on the page the number points to, never past the pages of the entries
        // around it, so that the starts cannot run backwards. An entry whose heading is not found keeps its page and
        // starts at the page's first character.
        long[] charStart = new long[n];
        StartBasis[] startBasis = new StartBasis[n];
        Arrays.fill(startBasis, StartBasis.NONE);
        int previousPage = 1;
        long previousChar = 0;
        int previousOffset = -1; // offset of the previous entry's heading on previousPage, -1: none found there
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
            int from = p == previousPage && previousOffset >= 0 ? previousOffset + 1 : 0;
            List<String> rivals = new ArrayList<>(titlesOnPage.getOrDefault(p, List.of()));
            rivals.remove(wanted[i]);
            OptionalInt found;
            StartBasis how = StartBasis.HEADING;
            boolean header = false;
            if (basis[i] == PageBasis.HEADING) {
                Found match = findDetailed(text.text(p), title, true, from, rivals);
                found = match == null ? OptionalInt.empty() : OptionalInt.of(match.offset());
                header = match != null && match.runningHeader();
            } else {
                Found match = findDetailed(text.text(p), title, false, from, rivals);
                found = match == null ? OptionalInt.empty() : OptionalInt.of(match.offset());
                header = match != null && match.runningHeader();
                if (found.isEmpty() && entries.get(i).anchor() != null) {
                    found = findAnchor(text.text(p), entries.get(i).anchor(), from);
                    how = StartBasis.POSITION;
                }
                if (found.isEmpty() && basis[i] != PageBasis.OUTLINE && basis[i] != PageBasis.SCAN) {
                    how = StartBasis.HEADING;
                    for (int q : new int[] {p - 1, p + 1}) {
                        if (q >= previousPage && q <= nextPage && q >= 1 && q <= pageCount
                                && !tocPages.contains(q)) {
                            OptionalInt near = findHeading(text.text(q), title, true, 0, List.of());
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
            startBasis[i] = found.isPresent() && !header ? how : StartBasis.PAGE_START;
            if (p == previousPage) {
                start = Math.max(start, previousChar);
            }
            charStart[i] = Math.min(start, Math.max(pages.get(p - 1).charEnd(), pages.get(p - 1).charStart()));
            previousOffset = found.isPresent() ? found.getAsInt() : (p == previousPage ? previousOffset : -1);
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
            item.startBasis = startBasis[i];
            items.add(item);
        }
        long bookEnd = pages.isEmpty() ? 0 : pages.get(pageCount - 1).charEnd();
        separate(items, bookEnd);
        List<String> notes = new ArrayList<>();
        addCreatedSections(items, pages, text, contents, tocPages, bookEnd, notes);
        return new Result(nodes(items, pages, bookEnd), offset, notes);
    }

    /**
     * Puts entries that carry their own PDF page (an outline) in the order of their pages: among the children of one
     * parent, a bookmark whose page lies before the page of the bookmark above it moves up (with its own subtree) to its
     * place, so that it is not dropped as a page that goes backwards ("Copyright" listed after the preface, found on
     * page 3). The sort is stable, an entry without a page keeps the position it has between its neighbours, and
     * a list that is in order is returned as it is.
     */
    static List<Entry> orderByPage(List<Entry> entries) {
        int n = entries.size();
        if (n < 2 || entries.stream().allMatch(e -> e.pdfPage() == null)) {
            return entries;
        }
        int[] parent = new int[n];
        int[] stack = new int[n];
        int top = 0;
        for (int i = 0; i < n; i++) {
            while (top > 0 && entries.get(stack[top - 1]).level() >= entries.get(i).level()) {
                top--;
            }
            parent[i] = top == 0 ? -1 : stack[top - 1];
            stack[top++] = i;
        }
        int[] end = new int[n]; // exclusive end of the subtree of i
        for (int i = n - 1; i >= 0; i--) {
            end[i] = i + 1;
            while (end[i] < n && isInside(parent, end[i], i)) {
                end[i] = end[end[i]];
            }
        }
        boolean[] changed = {false};
        List<Integer> order = new ArrayList<>(n);
        Entry[] unplaced = new Entry[n];
        sortChildren(entries, parent, end, -1, 0, n, order, changed, unplaced);
        if (!changed[0]) {
            return entries;
        }
        List<Entry> sorted = new ArrayList<>(n);
        order.forEach(i -> sorted.add(unplaced[i] != null ? unplaced[i] : entries.get(i)));
        return sorted;
    }

    private static boolean isInside(int[] parent, int child, int ancestor) {
        for (int p = child; p >= 0; p = parent[p]) {
            if (p == ancestor) {
                return true;
            }
        }
        return false;
    }

    private static int lowestPageOfOthers(List<Entry> entries, int[] end, int from, int to, int except) {
        int lowest = Integer.MAX_VALUE;
        for (int i = from; i < to; i = end[i]) {
            if (i == except) {
                continue;
            }
            for (int k = i; k < end[i]; k++) {
                Integer page = entries.get(k).pdfPage();
                if (page != null) {
                    lowest = Math.min(lowest, page);
                    break;
                }
            }
        }
        return lowest;
    }

    private static void sortChildren(List<Entry> entries, int[] parent, int[] end, int owner, int from, int to,
            List<Integer> order, boolean[] changed, Entry[] unplaced) {
        List<int[]> blocks = new ArrayList<>(); // {first index, key page}
        int previousKey = 0;
        for (int i = from; i < to; i = end[i]) {
            Integer key = null;
            for (int k = i; k < end[i] && key == null; k++) {
                key = entries.get(k).pdfPage();
            }
            Integer own = entries.get(i).pdfPage();
            if (own != null && blocks.size() >= OUTLIER_SIBLINGS && own < lowestPageOfOthers(entries, end, from, to, i)) {
                // A page before the pages of all the other bookmarks of the list, listed after at least
                // OUTLIER_SIBLINGS of them (page 1 in the middle of a chapter list), is not a misplaced bookmark
                // but a wrong one: it stays where it is, without a page, and is found like an entry that has none.
                Entry e = entries.get(i);
                unplaced[i] = new Entry(e.title(), e.level(), e.printedLabel(), null, e.anchor());
                changed[0] = true;
                key = null;
            }
            previousKey = key != null ? key : previousKey;
            blocks.add(new int[] {i, previousKey});
        }
        List<int[]> sorted = new ArrayList<>(blocks);
        sorted.sort((a, b) -> Integer.compare(a[1], b[1]));
        if (!sameOrder(sorted, blocks)) {
            changed[0] = true;
        }
        for (int[] block : sorted) {
            int i = block[0];
            order.add(i);
            sortChildren(entries, parent, end, i, i + 1, end[i], order, changed, unplaced);
        }
    }

    private static boolean sameOrder(List<int[]> a, List<int[]> b) {
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i)[0] != b.get(i)[0]) {
                return false;
            }
        }
        return true;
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

    /**
     * Gives every section that would be empty (it starts where the next section outside it starts) its text, by
     * moving the later of the two: the later section keeps its page and starts at the end of the earlier one's text
     * (the start of the next section outside it) or at the start of its own first subsection, whichever comes first;
     * its range is then empty or covers only its subsections. Items are visited last to first, so that a run of
     * sections that share a page ends up as: the first with the text, the others empty, in order.
     */
    private static void separate(List<Item> items, long bookEnd) {
        int[] next = new int[items.size()];
        int[] last = new int[items.size()]; // the last item whose next outside item is this one
        Arrays.fill(last, -1);
        for (int i = 0; i < items.size(); i++) {
            next[i] = items.get(i).resolved() ? nextOutside(items, i) : -1;
            if (next[i] >= 0) {
                last[next[i]] = i;
            }
        }
        for (int y = items.size() - 1; y >= 0; y--) {
            Item item = items.get(y);
            if (!item.resolved() || last[y] < 0 || items.get(last[y]).start < item.start) {
                continue;
            }
            long limit = next[y] >= 0 ? items.get(next[y]).start : bookEnd;
            for (int d = y + 1; d < items.size() && items.get(d).depth > item.depth; d++) {
                if (items.get(d).resolved()) {
                    limit = Math.min(limit, items.get(d).start);
                    break;
                }
            }
            if (limit > item.start) {
                item.start = limit;
                item.startBasis = StartBasis.SHARED;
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
        created.add(created(Kind.FRONT_MATTER, "Front matter", 0, PageBasis.IMPLIED, StartBasis.IMPLIED));
        for (Run run : contents) {
            if (run.from() < 1 || run.to() > pageCount) {
                continue;
            }
            long from = pages.get(run.from() - 1).charStart();
            long to = run.to() < pageCount ? pages.get(run.to()).charStart() : bookEnd;
            if (from >= to) {
                continue; // contents pages without any text (empty pages at the end): nothing to make a section of
            }
            created.add(created(Kind.CONTENTS, "Contents", from, PageBasis.IMPLIED, StartBasis.IMPLIED));
            if (to < bookEnd) {
                boolean front = to <= firstEntry;
                created.add(created(front ? Kind.FRONT_MATTER : Kind.BACK_MATTER,
                        front ? "Front matter" : "Back matter", to, PageBasis.IMPLIED, StartBasis.IMPLIED));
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
                            PageBasis.HEADING, StartBasis.HEADING));
                }
            }
        }
        created.sort(java.util.Comparator.comparingLong(i -> i.start));
        for (Item item : created) {
            // A front or back matter section that cannot be inserted has no text of its own: its text belongs to the
            // section around it. Only a headed index, bibliography or glossary that was found in the text and lost is
            // worth a note, and not when an entry of the contents starts at that very place.
            boolean headed = item.startBasis == StartBasis.HEADING;
            boolean entryHere = items.stream().anyMatch(o -> o.resolved() && o.start == item.start);
            if (!insert(items, item) && headed && !entryHere) {
                notes.add(item.entry.title() + " at character " + item.start + " was not made a section of its own");
            }
        }
        for (Item item : items) {
            if (item.kind != null && item.resolved()) {
                item.page = pageOf(pages, item.start);
            }
        }
    }

    private static Item created(Kind kind, String title, long start, PageBasis basis, StartBasis startBasis) {
        Item item = new Item();
        item.entry = new Entry(title, 1, null, null);
        item.kind = kind;
        item.depth = 1;
        item.start = start;
        item.page = 1;
        item.basis = basis;
        item.startBasis = startBasis;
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
                        null, null, StartBasis.NONE));
                continue;
            }
            int next = nextOutside(items, i);
            long end = next >= 0 ? items.get(next).start : bookEnd;
            int endPage = end > item.start ? pageOf(pages, end - 1) : item.page;
            // A section that ends up without text is a shared one, whatever way it got there.
            StartBasis startBasis = end <= item.start ? StartBasis.SHARED : item.startBasis;
            nodes.add(new Node(i, parent[i], item.depth, item.entry, item.kind, item.basis, item.page,
                    Math.max(endPage, item.page), item.start, Math.max(end, item.start), startBasis));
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
