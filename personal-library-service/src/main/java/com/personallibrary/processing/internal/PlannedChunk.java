package com.personallibrary.processing.internal;

import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;

/**
 * One chunk as the chunker cut it, before it is stored. Offsets are Unicode code points in the book text of
 * {@code textGeneration}, end exclusive. {@code charStart}..{@code charEnd} is the whole text of the chunk;
 * {@code coreStart}..{@code charEnd} is the part that belongs to this chunk alone: the text from {@code charStart} to
 * {@code coreStart} repeats the end of the chunk before it in the same section text (the overlap). The cores of all
 * chunks of a book are disjoint, so a citation or a highlight uses the core and nothing is counted twice.
 */
record PlannedChunk(int ordinal, UUID sectionId, Kind sectionKind, String sectionTitle, String headingPath,
        long charStart, long coreStart, long charEnd, String text, int tokens, int pageStart, int pageEnd,
        String labelStart, String labelEnd, String textHash) {

    int overlapChars() {
        return (int) (coreStart - charStart);
    }
}
