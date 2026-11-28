package com.personallibrary.processing;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The sections of a book: the chapters and sections its table of contents lists (or, failing that, its PDF outline,
 * its headings, or fixed-size blocks of pages), as a tree in document order.
 *
 * <p>{@link #sections()} is flat and in pre-order: a parent comes before its children and {@code ordinal} counts from
 * 0. A section's character range includes the ranges of its children; {@link #ownRanges} gives the parts that belong to
 * the section itself. A section whose start could not be placed in the book ({@link PageBasis#UNRESOLVED}) has no
 * page and no character range: the gap is explicit, nothing is guessed.
 *
 * @param source which strategy built the tree
 */
public record SectionTree(Source source, List<Section> sections) {

    public SectionTree {
        sections = List.copyOf(sections);
    }

    public enum Source { TOC, OUTLINE, HEADINGS, SYNTHETIC }

    public enum Kind { CHAPTER, SECTION, PART, FRONT_MATTER, BACK_MATTER, APPENDIX }

    /** How the page of a section was found. */
    public enum PageBasis {
        /** The printed page of the entry, mapped through the page labels of the book. */
        LABEL,
        /** The printed page of the entry plus the single offset fitted from headings found in the text. */
        OFFSET,
        /** The destination of the PDF outline entry. */
        OUTLINE,
        /** The title of the entry found at the top of a page (no usable page number). */
        HEADING,
        /** A fixed block of pages (the fallback that gives every book some boundaries). */
        SYNTHETIC,
        /** The start could not be placed: no page, no range. */
        UNRESOLVED
    }

    /** How the kind was chosen: by the classification decision, by the keyword/level rule, or not at all. */
    public enum KindBasis { DECISION, HEURISTIC, DEFAULT }

    /** A range of the book text in Unicode code points, {@code end} exclusive. */
    public record CharRange(long start, long end) {
        public long length() {
            return end - start;
        }
    }

    /**
     * @param parentId       null for a top-level section
     * @param level          depth in the tree, 1 for top level
     * @param printedPageLabel the page the entry names as printed (from the contents), or the label of its first page
     *                       for an outline or heading; null when the book shows none
     * @param pdfPageStart   1-based PDF page where the section starts; null when unresolved
     * @param pdfPageEnd     1-based PDF page of its last character; it may equal the start page of the next section
     * @param charStart      offset of the first character in the book text; null when unresolved
     * @param charEnd        exclusive end offset, including the children; null when unresolved
     */
    public record Section(UUID id, UUID parentId, int ordinal, int level, Kind kind, KindBasis kindBasis, String title,
            String printedPageLabel, Integer pdfPageStart, Integer pdfPageEnd, Long charStart, Long charEnd,
            PageBasis pageBasis) {

        public boolean resolved() {
            return charStart != null;
        }
    }

    public List<Section> children(UUID parentId) {
        return sections.stream().filter(s -> parentId.equals(s.parentId())).toList();
    }

    public boolean isLeaf(Section section) {
        return sections.stream().noneMatch(s -> section.id().equals(s.parentId()));
    }

    /**
     * The text that belongs to this section itself: its range minus the ranges of its resolved children, in order. A
     * leaf has its whole range; a chapter that opens with text before its first subsection has that text here. Empty
     * for an unresolved section. Chunking along the tree reads these ranges, so every character of a resolved section
     * is chunked exactly once.
     */
    public List<CharRange> ownRanges(Section section) {
        if (!section.resolved()) {
            return List.of();
        }
        List<CharRange> result = new ArrayList<>();
        long position = section.charStart();
        for (Section child : children(section.id())) {
            if (!child.resolved()) {
                continue;
            }
            if (child.charStart() > position) {
                result.add(new CharRange(position, child.charStart()));
            }
            position = Math.max(position, child.charEnd());
        }
        if (section.charEnd() > position) {
            result.add(new CharRange(position, section.charEnd()));
        }
        return result;
    }
}
