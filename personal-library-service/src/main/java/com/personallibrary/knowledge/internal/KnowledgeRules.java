package com.personallibrary.knowledge.internal;

/** The limits of the knowledge stages: what a call is given, what a book may cost, how near is near. */
final class KnowledgeRules {

    /** Raise when what EXTRACT_KNOWLEDGE writes changes: the books read earlier are read again. */
    static final int EXTRACT_VERSION = 1;
    /** Part of the hash of the stored decisions of LINK_KNOWLEDGE (concepts and references); raise to ask them all again. */
    static final int LINK_VERSION = 1;
    /**
     * The version of the LINK_KNOWLEDGE stage: raise when what it writes changes, so the books linked earlier are linked
     * again (the stored answers whose input did not change are reused). 2: a stricter merge decision (prompt version 2,
     * accept-at 0.75, similarity floor {@link #SHORTLIST_FLOOR}); a name that an earlier version merged as an alias is
     * decided again.
     */
    static final int LINK_STAGE_VERSION = 2;
    /** Raise when what OVERLAP writes changes. */
    static final int OVERLAP_VERSION = 2;

    // ----------------------------------------------------------------------------------------------- extraction

    /** Characters of chunk text one extraction call is given (a part of the book is about this long). */
    static final int PART_CHARS = 14_000;
    /** A part is closed at a section boundary once it holds this share of {@link #PART_CHARS}. */
    static final double PART_CLOSE_SHARE = 0.5;
    /** A part with less text than this is not read on its own (characters). */
    static final int MIN_PART_CHARS = 600;
    /**
     * The reason recorded for a part left unread because the book has more parts than {@code
     * personal-library.knowledge.max-parts} ({@link KnowledgeProperties}); the others are spread evenly over the book. It
     * names no number, so a stored reason stays true when the limit changes.
     */
    static final String OVER_LIMIT_REASON = "Over the limit of parts read in a book; the parts that are read are"
            + " spread evenly over the book";
    /** What the reason of every over-limit part starts with (also the reason an earlier version wrote, with a number). */
    static final String OVER_LIMIT_PREFIX = "Over the limit of ";
    /** Calls one part gets when the model gives no usable answer; after them the part is a gap. */
    static final int MAX_ATTEMPTS = 2;
    /** Titles of gaps the result line names. */
    static final int GAP_TITLES_SHOWN = 5;

    /** What the prompt asks for and what is kept of the answer, per part. */
    static final int MAX_CONCEPTS_PER_PART = 14;
    static final int MAX_MENTIONS_PER_CONCEPT = 3;
    static final int MAX_RELATIONS_PER_PART = 14;
    static final int MAX_REFERENCES_PER_PART = 15;
    static final int NAME_CHARS = 100;
    static final int DESCRIPTION_CHARS = 400;
    static final int STATEMENT_CHARS = 500;
    static final int QUOTE_CHARS = 300;

    // ---------------------------------------------------------------------------------------------- linking

    /** Concepts of one book that are linked at most (the ones with the most mentions); the rest are not in the graph. */
    static final int MAX_BOOK_CONCEPTS = 250;
    /** Existing concepts offered as the other options of a merge decision. */
    static final int SHORTLIST = 20;
    /**
     * Cosine similarity (of "name - description" vectors) below which an existing concept is not asked about: a concept
     * that is not even near in meaning is never the same concept, so the question is not put.
     */
    static final double SHORTLIST_FLOOR = 0.5;
    /** New concepts decided in one call (the concepts made by one group are candidates of the next). */
    static final int MERGE_GROUP = 10;
    /** Owned books offered as the options of a reference decision, and references decided in one call. */
    static final int REFERENCE_CANDIDATES = 5;
    static final int REFERENCE_GROUP = 15;
    /** Trigram similarity of two titles from which a book is a candidate of a reference. */
    static final double TITLE_FLOOR = 0.3;
    /** Works a book may reference at most in the graph. */
    static final int MAX_BOOK_REFERENCES = 300;
    static final int MENTIONS_PER_REFERENCE = 20;

    // ------------------------------------------------------------------------------------------------ overlap

    /** Chunks of the book that are compared with the other books (spread evenly over its own text). */
    static final int MAX_ANCHORS = 300;
    /** Nearest chunks of another book that are looked at per anchor. */
    static final int MATCHES_PER_ANCHOR = 2;
    /** Cosine similarity from which two chunks are a candidate pair. */
    static final double MATCH_SIMILARITY = 0.75;
    /** Section pairs per pair of books that go to the decision, best first. */
    static final int MAX_CONFIRMED_PAIRS = 12;
    /** Section pairs decided in one call. */
    static final int OVERLAP_GROUP = 6;
    /** Characters of each passage the overlap decision is given. */
    static final int PASSAGE_CHARS = 1_500;
    /** Concepts offered as the topic of a pair. */
    static final int TOPIC_CANDIDATES = 8;
    /** Matching chunk pairs kept as the sample of a section pair. */
    static final int SAMPLE_PAIRS = 3;

    private KnowledgeRules() {
    }
}
