package com.personallibrary.conversation;

/**
 * What a citation cannot say. A missing detail is stated, never invented. The first five come from the retrieval of the
 * passage ({@code FoundPassage.Gap}), the last from the book's {@code ExcerptPolicy}.
 */
public enum CitationGap {
    /** The book shows no printed page number there; only the PDF page is known. */
    NO_PRINTED_PAGE,
    /** No edition is recorded for the book. */
    NO_EDITION,
    NO_AUTHOR,
    /** The passage is not in a chapter (front matter, glossary, back matter or a synthetic section). */
    NO_CHAPTER,
    /** The section tree was not available, so what kind of part of the book this is stays unknown. */
    SECTION_KINDS_UNKNOWN,
    /** The book's excerpt policy does not permit quoting it. */
    EXCERPT_NOT_PERMITTED;

    public static CitationGap of(com.personallibrary.retrieval.FoundPassage.Gap gap) {
        return switch (gap) {
            case NO_PRINTED_PAGE -> NO_PRINTED_PAGE;
            case NO_EDITION -> NO_EDITION;
            case NO_AUTHOR -> NO_AUTHOR;
            case NO_CHAPTER -> NO_CHAPTER;
            case SECTION_KINDS_UNKNOWN -> SECTION_KINDS_UNKNOWN;
        };
    }
}
