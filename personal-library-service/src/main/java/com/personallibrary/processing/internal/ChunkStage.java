package com.personallibrary.processing.internal;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.shared.BookId;

import org.springframework.stereotype.Component;

/**
 * {@code CHUNK}: cuts the text of a book into chunks along its section tree ({@link SectionBoundedChunker}) and
 * makes them the book's chunks in one transaction (see {@link Chunks#replace}). It runs after {@code SECTION_MAP} and
 * again whenever that stage finishes again, so the chunks always belong to the tree and the text generation that are
 * current; chunks whose text did not change keep their id and their embeddings, which is why running it again costs
 * no embedding request.
 *
 * <p>No chunk is visible to a reader half-built: the replacement is one transaction. A book whose chunks changed is
 * not ready for questions again until {@code EMBED} has embedded the new ones (readiness is "every chunk is
 * embedded"), so a search never sees a partial book.
 */
@Component
class ChunkStage implements Stage {

    private final Sections sections;
    private final BookTexts texts;
    private final IndexingProperties properties;
    private final EmbeddingSpaces spaces;
    private final EmbeddingStates states;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    ChunkStage(Sections sections, BookTexts texts, IndexingProperties properties, EmbeddingSpaces spaces,
            EmbeddingStates states, org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.sections = sections;
        this.texts = texts;
        this.properties = properties;
        this.spaces = spaces;
        this.states = states;
    }

    @Override
    public StageKey key() {
        return StageKey.CHUNK;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.SECTION_MAP);
    }

    /** Also run again when the section tree is rebuilt (the chunks are bound to it). */
    @Override
    public Set<StageKey> softAfter() {
        return Set.of(StageKey.SECTION_MAP);
    }

    @Override
    public boolean requiresTextLayer() {
        return true;
    }

    /** The chunking settings changed since the chunks of the book were cut: they are cut again. */
    @Override
    public boolean outdated(BookId bookId) {
        Chunks.SetInfo info = Chunks.find(jdbc, bookId);
        return info != null && !info.fingerprint().equals(properties.chunkingFingerprint());
    }

    @Override
    public StageOutcome runOnline(StageContext context) {
        BookId bookId = context.bookId();
        context.checkActive();
        Instant builtAt = sections.builtAt(bookId).orElseThrow(
                () -> new IllegalStateException("The book has no section tree yet"));
        SectionTree tree = sections.find(bookId).orElseThrow(
                () -> new IllegalStateException("The section tree does not belong to the current text"));
        if (!builtAt.equals(sections.builtAt(bookId).orElse(null))) {
            throw new IllegalStateException("The section tree changed while it was read");
        }
        PageSpans pages = texts.pages(bookId);
        context.checkActive();
        SectionBoundedChunker.Plan plan = SectionBoundedChunker.plan(tree, texts.source(bookId), pages, properties);
        context.checkActive();
        EmbeddingSpace space = spaces.active();
        String fingerprint = properties.chunkingFingerprint();

        return context.complete(t -> {
            Long generation = t.query("SELECT generation FROM book_text WHERE book_id = ? FOR SHARE",
                    rs -> rs.next() ? rs.getLong(1) : null, bookId.value());
            Timestamp current = t.query("SELECT built_at FROM section_tree WHERE book_id = ? FOR SHARE",
                    rs -> rs.next() ? rs.getTimestamp(1) : null, bookId.value());
            if (generation == null || generation != tree.textGeneration() || current == null
                    || !current.toInstant().equals(builtAt)) {
                throw new IllegalStateException("The text or the section tree of book " + bookId
                        + " changed while it was chunked");
            }
            Chunks.SetInfo before = Chunks.find(t, bookId);
            Chunks.Replacement replacement = Chunks.replace(t, bookId, generation, builtAt, fingerprint,
                    plan.chunks());
            states.refresh(t, bookId, space);
            return StageOutcome.done(summary(plan, replacement, before));
        });
    }

    private static String summary(SectionBoundedChunker.Plan plan, Chunks.Replacement replacement,
            Chunks.SetInfo before) {
        StringBuilder text = new StringBuilder();
        text.append(String.format(Locale.ROOT, "%,d chunks, about %,d tokens", plan.chunks().size(), plan.tokens()));
        Map<com.personallibrary.processing.SectionTree.Kind, Integer> kinds = SectionBoundedChunker
                .perKind(plan.chunks());
        long special = kinds.entrySet().stream().filter(e -> e.getKey() != SectionTree.Kind.CHAPTER
                && e.getKey() != SectionTree.Kind.SECTION && e.getKey() != SectionTree.Kind.PART
                && e.getKey() != SectionTree.Kind.APPENDIX).mapToInt(Map.Entry::getValue).sum();
        if (special > 0) {
            text.append(" (").append(special).append(" in front, back and reference matter)");
        }
        if (before != null) {
            text.append(String.format(Locale.ROOT, "; %,d kept, %,d new, %,d removed", replacement.reused(),
                    replacement.added(), replacement.removed()));
        }
        if (!plan.skipped().isEmpty()) {
            text.append("; left out: ").append(plan.skipped().entrySet().stream()
                    .map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", ")));
        }
        return text.toString();
    }
}
