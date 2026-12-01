package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.BookIndex.PlacedChunk;
import com.personallibrary.processing.BookIndex.SizedChunk;

/**
 * What the extraction reads, worked out from the chunks of the book's own text (no model, no database): runs of
 * consecutive chunks, each about {@link KnowledgeRules#PART_CHARS} characters, closed at a section boundary when the
 * part is half full, otherwise when the next chunk would not fit. A book has at most {@code maxParts}
 * ({@link KnowledgeProperties}) parts that are read; when it has more they are spread evenly over the book (the first and the last included) and the
 * others are recorded as skipped. A part with too little text is not read either.
 */
final class ExtractionPlan {

    /** Why a part is not read. */
    enum Skip { NONE, TOO_SMALL, OVER_LIMIT }

    /**
     * @param ordinal the position of the part among all the parts of the book, from 0
     * @param title   the heading of the first section in the part, or a range when the part runs over several
     */
    record Part(int ordinal, String title, String headingPath, List<PlacedChunk> chunks, int chars, Skip skip) {

        boolean read() {
            return skip == Skip.NONE;
        }

        int firstChunkOrdinal() {
            return chunks.get(0).ordinal();
        }

        int lastChunkOrdinal() {
            return chunks.get(chunks.size() - 1).ordinal();
        }
    }

    private ExtractionPlan() {
    }

    /** The plan of chunks that carry their text: the length of a chunk is that of its text. */
    static List<Part> of(List<PlacedChunk> chunks, int maxParts) {
        return ofSized(chunks.stream().map(c -> new SizedChunk(c, c.text().length())).toList(), maxParts);
    }

    /**
     * The plan from the outline of the chunks (no text) and the length of each chunk's own text in UTF-16 units, the
     * unit of {@code String.length()}: the same parts, in the same order, as {@link #of(List, int)} gives for chunks
     * with that text. A part holds the outline chunks it was given.
     */
    static List<Part> ofSized(List<SizedChunk> chunks, int maxParts) {
        List<List<SizedChunk>> runs = new ArrayList<>();
        List<SizedChunk> current = new ArrayList<>();
        int chars = 0;
        UUID section = null;
        for (SizedChunk sized : chunks) {
            PlacedChunk chunk = sized.chunk();
            int length = sized.textLength();
            boolean full = !current.isEmpty() && chars + length > KnowledgeRules.PART_CHARS;
            boolean boundary = !current.isEmpty() && !chunk.sectionId().equals(section)
                    && chars >= KnowledgeRules.PART_CHARS * KnowledgeRules.PART_CLOSE_SHARE;
            if (full || boundary) {
                runs.add(current);
                current = new ArrayList<>();
                chars = 0;
            }
            current.add(sized);
            chars += length;
            section = chunk.sectionId();
        }
        if (!current.isEmpty()) {
            runs.add(current);
        }
        List<Integer> readable = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            if (chars(runs.get(i)) >= KnowledgeRules.MIN_PART_CHARS) {
                readable.add(i);
            }
        }
        java.util.Set<Integer> chosen = new java.util.HashSet<>();
        int take = Math.min(maxParts, readable.size());
        for (int i = 0; i < take; i++) {
            // spread evenly, the first and the last part included
            int at = take == 1 ? 0 : (int) Math.round((double) i * (readable.size() - 1) / (take - 1));
            chosen.add(readable.get(at));
        }
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            List<SizedChunk> run = runs.get(i);
            Skip skip = chars(run) < KnowledgeRules.MIN_PART_CHARS ? Skip.TOO_SMALL
                    : chosen.contains(i) ? Skip.NONE : Skip.OVER_LIMIT;
            parts.add(new Part(i, title(run), run.get(0).chunk().headingPath(),
                    run.stream().map(SizedChunk::chunk).toList(), chars(run), skip));
        }
        return List.copyOf(parts);
    }

    private static int chars(List<SizedChunk> run) {
        return run.stream().mapToInt(SizedChunk::textLength).sum();
    }

    private static String title(List<SizedChunk> run) {
        String first = run.get(0).chunk().sectionTitle();
        String last = run.get(run.size() - 1).chunk().sectionTitle();
        return first.equals(last) ? first : first + " … " + last;
    }
}
