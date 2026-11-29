package com.personallibrary.processing;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The sections of a book: the chapters and sections its table of contents lists (or, failing that, its PDF outline,
 * its headings, or fixed-size blocks of pages), as a tree in document order, plus explicit sections for the text no
 * entry lists (front matter, the contents pages, an unlisted index or bibliography, back matter).
 *
 * <p>{@link #sections()} is flat and in pre-order: a parent comes before its children and {@code ordinal} counts from
 * 0. A section's character range includes the ranges of the sections below it; {@link #ownRanges} gives the parts that
 * belong to the section itself. A section whose start could not be placed in the book ({@link PageBasis#UNRESOLVED})
 * has no page and no character range: the gap is explicit, nothing is guessed. For ranges, the children of a resolved
 * section are its nearest resolved descendants, so an unresolved section in between changes nothing.
 *
 * <p>Invariants of a tree the service stores: the resolved starts do not decrease in pre-order; a resolved section
 * lies inside its nearest resolved ancestor; no resolved section is empty unless its {@link StartBasis} is
 * {@link StartBasis#SHARED}; and every character of the book is in the own ranges of exactly one section, so chunking
 * along the tree covers the text once.
 *
 * @param source          which strategy built the tree
 * @param textGeneration  the generation of the extracted text ({@code book_text.generation}) the offsets refer to
 * @param extractorVersion the version of the extractor that made that text
 */
public record SectionTree(Source source, long textGeneration, String extractorVersion, List<Section> sections) {

    public SectionTree {
        sections = List.copyOf(sections);
    }

    public enum Source { TOC, OUTLINE, HEADINGS, SYNTHETIC }

    /**
     * What a section is. A decision or a keyword rule picks one for every listed entry; the service itself creates
     * {@code FRONT_MATTER}, {@code CONTENTS}, {@code BACK_MATTER} (never {@code PUBLISHER_MATTER}: that needs a title) and, by heading, {@code INDEX},
     * {@code BIBLIOGRAPHY} and {@code GLOSSARY} for text no entry lists.
     */
    public enum Kind {
        FRONT_MATTER, CONTENTS, PART, CHAPTER, SECTION, APPENDIX, BIBLIOGRAPHY, INDEX, GLOSSARY, BACK_MATTER,
        /**
         * Publisher and author boilerplate that is no evidence for an answer: copyright and credits, title pages,
         * dedications, advertisements ("Other books you may enjoy"), about the author or reviewers. Chunked and
         * embedded like other text, but never returned by a search unless the owner asks for it.
         */
        PUBLISHER_MATTER
    }

    /** How the page of a section was found. */
    public enum PageBasis {
        /** The printed page of the entry, mapped through the page labels of the book. */
        LABEL,
        /** The printed page lies between two labelled pages of one consistent run (24 and 26 give 25). */
        INTERPOLATED,
        /** The printed page of the entry plus the single offset fitted from headings found in the text. */
        OFFSET,
        /** The destination of the PDF outline entry. */
        OUTLINE,
        /** A heading recognised by its font size. */
        SCAN,
        /** The title of the entry found at the top of a page (no usable page number). */
        HEADING,
        /** A section the service derived from its neighbours: front matter, the contents pages, back matter. */
        IMPLIED,
        /** A fixed block of pages (the fallback that gives every book some boundaries). */
        SYNTHETIC,
        /** The start could not be placed: no page, no range. */
        UNRESOLVED
    }

    /**
     * How the first character of a section was found. The page is known on its own ({@link PageBasis}); the character
     * is a second question, so a section whose page the outline gave but whose heading could not be located is still
     * placed.
     */
    public enum StartBasis {
        /** The title was found as a line of the page and the section starts at that line. */
        HEADING,
        /** The start is the first text line at or below the destination the PDF outline gives for the entry. */
        POSITION,
        /** The heading was not found on the page: the section starts at the first character of its page. */
        PAGE_START,
        /**
         * The section could not be told apart from an earlier one on the same page: it keeps its page, the earlier
         * section keeps the text, and its own range is empty, at the place where the earlier one ends (or where its
         * first subsection starts).
         */
        SHARED,
        /** A section the service derived (front matter, contents, back matter, a headed index or bibliography). */
        IMPLIED,
        /** Unresolved: no start. */
        NONE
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
     * @param startBasis     how the first character was found; {@link StartBasis#NONE} when unresolved
     */
    public record Section(UUID id, UUID parentId, int ordinal, int level, Kind kind, KindBasis kindBasis, String title,
            String printedPageLabel, Integer pdfPageStart, Integer pdfPageEnd, Long charStart, Long charEnd,
            PageBasis pageBasis, StartBasis startBasis) {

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
     * The nearest resolved descendants of a resolved section: its children, with every unresolved child replaced by
     * the resolved sections below it. Their ranges lie inside the section's range and do not overlap.
     */
    public List<Section> rangeChildren(Section section) {
        List<Section> result = new ArrayList<>();
        collect(section.id(), result);
        return result;
    }

    private void collect(UUID parentId, List<Section> into) {
        for (Section child : children(parentId)) {
            if (child.resolved()) {
                into.add(child);
            } else {
                collect(child.id(), into);
            }
        }
    }

    /**
     * The text that belongs to this section itself: its range minus the ranges of its range children, in order. A
     * leaf has its whole range; a chapter that opens with text before its first subsection has that text here. Empty
     * for an unresolved section. Chunking along the tree reads these ranges, so every character of the book is
     * chunked exactly once.
     */
    public List<CharRange> ownRanges(Section section) {
        if (!section.resolved()) {
            return List.of();
        }
        List<CharRange> result = new ArrayList<>();
        long position = section.charStart();
        for (Section child : rangeChildren(section)) {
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
