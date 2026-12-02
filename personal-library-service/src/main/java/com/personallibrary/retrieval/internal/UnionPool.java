package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.retrieval.Passage;

/**
 * The candidate pool of a hybrid search: the union of the vector leg's best passages and the full-text leg's best
 * passages, each once, ordered by each passage's cosine similarity to the query. The legs gather candidates and do not
 * rank them against each other: a passage only the full-text leg found takes its place by its own similarity. Ties keep
 * the order of the vector leg, then of the full-text leg. The score of every passage is its cosine similarity (a reranker
 * replaces it later), its ranks say where each leg put it.
 *
 * <p>The evaluation harness's {@code R2.union} is the reference definition; the harness's parity check (in every
 * evaluation report) compares the two pools.
 */
final class UnionPool {

    private UnionPool() {
    }

    /**
     * @param vectorHits  the vector leg in its order, scores are cosine similarities
     * @param textHits    the full-text leg in its order
     * @param similarity  cosine similarity to the query of the passages that are only in {@code textHits}; a passage
     *                    without one (its vector was removed while the search ran) is placed after all others with the lowest possible similarity, -1
     * @param size        the most passages in the pool
     * @return the passages of the pool, best first
     */
    static List<Passage> merge(List<Passage> vectorHits, List<Passage> textHits, Map<UUID, Double> similarity, int size) {
        Map<UUID, Integer> textRank = new HashMap<>();
        for (int i = 0; i < textHits.size(); i++) {
            textRank.put(textHits.get(i).chunkId(), i + 1);
        }
        Map<UUID, Passage> pool = new LinkedHashMap<>();
        for (int i = 0; i < vectorHits.size(); i++) {
            Passage p = vectorHits.get(i);
            pool.putIfAbsent(p.chunkId(), new Passage(p.chunkId(), p.bookId(), p.sectionId(), p.sectionKind(),
                    p.sectionTitle(), p.headingPath(), p.text(), p.charStart(), p.coreStart(), p.charEnd(), p.pageStart(),
                    p.pageEnd(), p.labelStart(), p.labelEnd(), p.ordinal(), p.score(), i + 1, textRank.get(p.chunkId()),
                    p.textGeneration()));
        }
        for (int i = 0; i < textHits.size(); i++) {
            Passage p = textHits.get(i);
            if (!pool.containsKey(p.chunkId())) {
                double cosine = similarity.getOrDefault(p.chunkId(), -1.0);
                pool.put(p.chunkId(), new Passage(p.chunkId(), p.bookId(), p.sectionId(), p.sectionKind(),
                        p.sectionTitle(), p.headingPath(), p.text(), p.charStart(), p.coreStart(), p.charEnd(),
                        p.pageStart(), p.pageEnd(), p.labelStart(), p.labelEnd(), p.ordinal(), cosine, null, i + 1,
                        p.textGeneration()));
            }
        }
        List<Passage> ordered = new ArrayList<>(pool.values());
        ordered.sort(Comparator.comparingDouble(Passage::score).reversed()); // stable: ties stay in leg order
        return ordered.size() > size ? new ArrayList<>(ordered.subList(0, size)) : ordered;
    }
}
