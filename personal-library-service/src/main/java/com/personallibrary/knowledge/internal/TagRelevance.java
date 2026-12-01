package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.organization.Tag;
import com.personallibrary.organization.TagMatch;
import com.personallibrary.organization.TagVocabulary;
import com.personallibrary.organization.TagVocabulary.VocabularyTag;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.shared.BookId;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Which tags of the existing vocabulary are worth asking about for one book. Asking about every tag of a library of
 * thousands, with the whole profile repeated in each request, costs most of the money the classification spends and
 * grows with every tag the owner adds. Two signals choose the few that matter, taken in turn:
 *
 * <ul>
 *   <li><b>names</b>: a tag whose name (all its words, or most of them for a long name) occurs in the title, the
 *       description, the contents or the tags the owner gave;</li>
 *   <li><b>meaning</b>: the tags whose vector (of "name - description", made once and kept in {@code tag_embedding}) is
 *       closest, by cosine, to the mean vector of the book's chunks in the active embedding space. Only for a book
 *       that is ready for questions in the space; otherwise the names alone decide.</li>
 * </ul>
 *
 * The proposals of the model and the tags they map onto are asked about whatever their relevance. The number of tags
 * chosen here is {@code personal-library.classify.relevant-tags} (default {@value ClassifyRules#DEFAULT_RELEVANT_TAGS}).
 * The choice depends only on the book and on the tags themselves, so a tag added elsewhere that is not close to the
 * book leaves the question, and so the stored answer, unchanged.
 */
@Component
class TagRelevance {

    private static final Logger log = LoggerFactory.getLogger(TagRelevance.class);

    private final TagVocabulary vocabulary;
    private final EmbeddingSpaces spaces;
    private final BookIndex index;
    private final EmbeddingGateway embeddings;
    private final JdbcClient jdbc;
    private final int relevant;

    TagRelevance(TagVocabulary vocabulary, EmbeddingSpaces spaces, BookIndex index, EmbeddingGateway embeddings,
            JdbcClient jdbc,
            @Value("${personal-library.classify.relevant-tags:" + ClassifyRules.DEFAULT_RELEVANT_TAGS + "}") int relevant) {
        this.vocabulary = vocabulary;
        this.spaces = spaces;
        this.index = index;
        this.embeddings = embeddings;
        this.jdbc = jdbc;
        this.relevant = Math.max(0, relevant);
    }

    int relevantTags() {
        return relevant;
    }

    /**
     * The tags of the vocabulary to ask about, most relevant first (names and meaning alternately), at most
     * {@link #relevantTags()}; none of {@code exclude} (the tags the owner has or removed on the book).
     */
    List<VocabularyTag> select(BookId bookId, BookProfile profile, Set<UUID> exclude) {
        if (relevant == 0) {
            return List.of();
        }
        List<VocabularyTag> all = vocabulary.all(ClassifyRules.MAX_VOCABULARY_QUESTIONS).stream()
                .filter(t -> !exclude.contains(t.id())).toList();
        if (all.isEmpty()) {
            return List.of();
        }
        List<VocabularyTag> byName = byName(all, profile);
        List<UUID> byMeaning = byMeaning(bookId, all);
        Map<UUID, VocabularyTag> byId = all.stream().collect(Collectors.toMap(VocabularyTag::id, t -> t, (a, b) -> a,
                LinkedHashMap::new));
        Map<UUID, VocabularyTag> chosen = new LinkedHashMap<>();
        int i = 0;
        int j = 0;
        while (chosen.size() < relevant && (i < byName.size() || j < byMeaning.size())) {
            if (i < byName.size()) {
                chosen.putIfAbsent(byName.get(i).id(), byName.get(i));
                i++;
            }
            if (chosen.size() < relevant && j < byMeaning.size()) {
                VocabularyTag tag = byId.get(byMeaning.get(j));
                if (tag != null) {
                    chosen.putIfAbsent(tag.id(), tag);
                }
                j++;
            }
        }
        return List.copyOf(chosen.values());
    }

    // ------------------------------------------------------------------------------------------------- names

    /** Tags whose words occur in the book's evidence, the better match and the more used tag first. */
    private static List<VocabularyTag> byName(List<VocabularyTag> all, BookProfile profile) {
        String evidence = profile.evidenceWords();
        record Scored(VocabularyTag tag, double score) {
        }
        List<Scored> scored = new ArrayList<>();
        for (VocabularyTag tag : all) {
            double score = nameScore(evidence, tag.name());
            if (score > 0) {
                scored.add(new Scored(tag, score));
            }
        }
        scored.sort(Comparator.comparingDouble(Scored::score).reversed()
                .thenComparing(Comparator.comparingLong((Scored s) -> s.tag().bookCount()).reversed())
                .thenComparing(s -> Tag.normalize(s.tag().name())));
        return scored.stream().map(Scored::tag).toList();
    }

    /** 1 when the whole name occurs; for a name of several words the share of them that do, if at least half. */
    static double nameScore(String evidenceWords, String name) {
        double best = 0;
        for (String key : TagMatch.keys(name)) {
            String words = " " + key.replaceAll("[^\\p{L}\\p{N}+#]+", " ").strip() + " ";
            if (words.strip().isEmpty()) {
                continue;
            }
            if (evidenceWords.contains(words)) {
                best = 1;
                continue;
            }
            String[] parts = words.strip().split(" ");
            if (parts.length < 2) {
                continue;
            }
            long hits = java.util.Arrays.stream(parts).filter(w -> w.length() >= 3 && evidenceWords.contains(" " + w + " "))
                    .count();
            if (hits * 2 >= parts.length) {
                best = Math.max(best, 0.8 * hits / parts.length);
            }
        }
        return best;
    }

    // ----------------------------------------------------------------------------------------------- meaning

    /** The ids of the tags closest in meaning to the book, closest first; empty when the book has no vectors. */
    private List<UUID> byMeaning(BookId bookId, List<VocabularyTag> all) {
        EmbeddingSpace space = spaces.active();
        Optional<float[]> mean = index.meanVector(bookId, space);
        if (mean.isEmpty()) {
            return List.of();
        }
        ensureVectors(space, all);
        StringBuilder vector = new StringBuilder("[");
        float[] values = mean.get();
        for (int k = 0; k < values.length; k++) {
            vector.append(k == 0 ? "" : ",").append(values[k]);
        }
        vector.append(']');
        String ids = all.stream().map(t -> t.id().toString()).collect(Collectors.joining(",", "{", "}"));
        return jdbc.sql("SELECT te.tag_id, 1 - (te.embedding::vector(" + space.dimensions() + ") <=> CAST(:q AS vector("
                + space.dimensions() + "))) AS cos FROM tag_embedding te WHERE te.space_id = :space"
                + " AND te.tag_id = ANY (CAST(:ids AS uuid[])) AND 1 - (te.embedding::vector(" + space.dimensions()
                + ") <=> CAST(:q AS vector(" + space.dimensions() + "))) >= :floor"
                + " ORDER BY cos DESC, te.tag_id LIMIT :limit")
                .param("q", vector.toString()).param("space", space.id()).param("ids", ids)
                .param("floor", ClassifyRules.MIN_TAG_MEANING).param("limit", relevant).query((rs, n) -> rs.getObject(1, UUID.class)).list();
    }

    /** Makes (once, per text) the vectors the tags of the vocabulary lack in the space. */
    private void ensureVectors(EmbeddingSpace space, List<VocabularyTag> all) {
        Map<UUID, String> have = new HashMap<>();
        jdbc.sql("SELECT tag_id, text_hash FROM tag_embedding WHERE space_id = :space").param("space", space.id())
                .query((rs, n) -> {
                    have.put(rs.getObject(1, UUID.class), rs.getString(2));
                    return null;
                }).list();
        List<VocabularyTag> missing = new ArrayList<>();
        Map<UUID, String> texts = new HashMap<>();
        for (VocabularyTag tag : all) {
            String text = text(tag);
            texts.put(tag.id(), text);
            if (!StageMemo.hash(text).equals(have.get(tag.id()))) {
                missing.add(tag);
            }
        }
        for (int from = 0; from < missing.size(); from += ClassifyRules.TAG_VECTOR_BATCH) {
            List<VocabularyTag> part = missing.subList(from,
                    Math.min(missing.size(), from + ClassifyRules.TAG_VECTOR_BATCH));
            EmbeddingGateway.Result result = embeddings.embed(new EmbeddingGateway.Call(space.vendor(), space.model(),
                    part.stream().map(t -> texts.get(t.id())).toList(), EmbeddingGateway.Purpose.DOCUMENT,
                    CallContext.of("CLASSIFY_TAG_VECTORS")));
            if (result.dimensions() != space.dimensions() || result.vectors().size() != part.size()) {
                log.warn("The tag vectors are not in the active space ({} dimensions, {} expected); skipped",
                        result.dimensions(), space.dimensions());
                return;
            }
            for (int k = 0; k < part.size(); k++) {
                StringBuilder vector = new StringBuilder("[");
                float[] values = result.vectors().get(k);
                for (int m = 0; m < values.length; m++) {
                    vector.append(m == 0 ? "" : ",").append(values[m]);
                }
                vector.append(']');
                jdbc.sql("""
                        INSERT INTO tag_embedding (tag_id, space_id, text_hash, embedding)
                        VALUES (:tag, :space, :hash, CAST(:v AS vector))
                        ON CONFLICT (tag_id, space_id) DO UPDATE SET text_hash = EXCLUDED.text_hash,
                            embedding = EXCLUDED.embedding, created_at = now()""")
                        .param("tag", part.get(k).id()).param("space", space.id())
                        .param("hash", StageMemo.hash(texts.get(part.get(k).id()))).param("v", vector.toString())
                        .update();
            }
        }
    }

    private static String text(VocabularyTag tag) {
        return tag.description() == null || tag.description().isBlank() ? tag.name()
                : tag.name() + " - " + tag.description();
    }
}
