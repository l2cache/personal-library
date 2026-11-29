package com.personallibrary.knowledge.internal;

/** The limits of the summaries of a book: what one call is given and what the stage may cost. */
final class SummaryRules {

    /** Raise when the output of the stage changes: the books summarised earlier are summarised again. */
    static final int STAGE_VERSION = 1;

    /** A leaf section with less text than this (characters) is not summarised on its own; the chapter above has it. */
    static final int MIN_LEAF_CHARS = 2000;
    /** Characters of chunk text one call is given; a longer section is sampled evenly and the row says how much. */
    static final int LEAF_INPUT_CHARS = 24_000;
    /** Characters of the chapter's own text (sections in between, small leaves) in a chapter call. */
    static final int CHAPTER_OWN_CHARS = 8_000;
    /** Characters of one summary shown to a chapter call, and of all of them together. */
    static final int PART_CHARS = 1_500;
    static final int PARTS_TOTAL_CHARS = 40_000;
    /** The same for the book call. */
    static final int BOOK_PART_CHARS = 1_200;
    static final int BOOK_PARTS_TOTAL_CHARS = 50_000;

    /** Words the summary asks for at most. */
    static final int LEAF_WORDS = 180;
    static final int CHAPTER_WORDS = 260;
    static final int BOOK_WORDS = 350;

    /** Longest summary stored (characters), whatever the model wrote. */
    static final int MAX_SUMMARY_CHARS = 4_000;
    /** Chunks a summary names as its support at most. */
    static final int MAX_SUPPORTS = 12;
    /** Calls one unit gets when the model gives no usable summary; after them the unit is a gap. */
    static final int MAX_ATTEMPTS = 2;
    /** Titles of gaps the result line of a run names. */
    static final int GAP_TITLES_SHOWN = 5;
    /** Chunks one part of a chapter or book contributes to its support. */
    static final int SUPPORTS_PER_PART = 2;

    private SummaryRules() {
    }
}
