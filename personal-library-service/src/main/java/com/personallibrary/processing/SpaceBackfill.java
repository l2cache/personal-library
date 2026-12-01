package com.personallibrary.processing;

/**
 * Something other than the chunks of the books that has vectors per embedding space and must have them in a space
 * before the space can become active (the concepts of the knowledge graph). The embedding switch asks every
 * implementation for its progress and lets it embed what is missing, and swaps the spaces only when all are complete.
 */
public interface SpaceBackfill {

    /** @param done items that have a vector in the space; @param total items that need one */
    record Progress(long done, long total) {

        public boolean complete() {
            return done >= total;
        }
    }

    /** Short name for the settings page, for example {@code concepts}. */
    String name();

    /** How many items have their vector in the space. */
    Progress progress(EmbeddingSpace target);

    /**
     * Embeds one batch of the missing vectors in the space (a few requests at most) and returns the progress after it.
     *
     * @throws RuntimeException when the vendor does not answer; the switch records the reason and tries again later
     */
    Progress advance(EmbeddingSpace target);
}
