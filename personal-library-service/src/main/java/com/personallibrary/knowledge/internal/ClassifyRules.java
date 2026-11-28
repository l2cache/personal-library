package com.personallibrary.knowledge.internal;

/**
 * The limits of the classification of a book. They bound what one run can cost and keep the vocabulary from growing
 * without bound; the thresholds of what the model accepts are in the decision files, not here.
 */
final class ClassifyRules {

    /** Raise when the output of the stage changes: the books classified earlier are classified again. */
    static final int STAGE_VERSION = 1;

    /** Tags the generation is asked for at most; more in its answer are ignored. */
    static final int MAX_PROPOSALS = 8;
    /** New labels (tags the vocabulary does not have) one book may introduce, in the order they were proposed. */
    static final int MAX_NEW_TAGS = 3;
    /** Tags the model assigns to one book at most (the most probable first). */
    static final int MAX_MODEL_TAGS = 10;
    /** Existing tags a proposal is compared with in the "same as" decision. */
    static final int MAX_CANDIDATES = 20;
    /** Trigram similarity from which an existing tag is a candidate for a proposal. */
    static final double MIN_SIMILARITY = 0.3;
    /** Existing tags asked about at most per book (the most used first); the others are not asked. */
    static final int MAX_VOCABULARY_QUESTIONS = 1500;

    /** The estimated tokens of a book profile at most (the decision budget of the model layer). */
    static final int PROFILE_TOKENS = 24_000;
    /** The parts of the profile, in characters (an estimated token is three characters). */
    static final int DESCRIPTION_CHARS = 2_000;
    static final int OUTLINE_CHARS = 8_000;
    static final int OPENING_CHARS = 24_000;

    private ClassifyRules() {
    }

    /** A conservative estimate of the tokens of a text: the model layer's own, one token per three characters. */
    static int tokens(String text) {
        return (text.length() + 2) / 3;
    }
}
