package com.personallibrary.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Weighted reciprocal rank fusion of the two legs of a hybrid search: a passage's score is the sum over the legs it is
 * in of {@code weight / (k + rank)}, rank counted from 1. A passage found by both legs outranks one found by a single
 * leg of the same weight. Ties keep the order in which passages were first seen (vector leg first).
 */
public final class RrfFusion {

    private RrfFusion() {
    }

    public static List<Passage> fuse(List<Passage> vectorHits, List<Passage> textHits, double vectorWeight,
            double textWeight, int k, int limit) {
        Map<UUID, Passage> byChunk = new LinkedHashMap<>();
        Map<UUID, Double> score = new LinkedHashMap<>();
        Map<UUID, Integer> vectorRank = new LinkedHashMap<>();
        Map<UUID, Integer> textRank = new LinkedHashMap<>();
        for (int i = 0; i < vectorHits.size(); i++) {
            Passage p = vectorHits.get(i);
            byChunk.putIfAbsent(p.chunkId(), p);
            score.merge(p.chunkId(), vectorWeight / (k + i + 1), Double::sum);
            vectorRank.put(p.chunkId(), i + 1);
        }
        for (int i = 0; i < textHits.size(); i++) {
            Passage p = textHits.get(i);
            byChunk.putIfAbsent(p.chunkId(), p);
            score.merge(p.chunkId(), textWeight / (k + i + 1), Double::sum);
            textRank.put(p.chunkId(), i + 1);
        }
        List<Passage> fused = new ArrayList<>();
        for (Map.Entry<UUID, Passage> e : byChunk.entrySet()) {
            Passage p = e.getValue();
            // the cosine similarity and ts_rank_cd of the legs are kept by the caller through the rank fields only;
            // the fused score replaces the leg score
            fused.add(new Passage(p.chunkId(), p.bookId(), p.sectionId(), p.sectionKind(), p.sectionTitle(),
                    p.headingPath(), p.text(), p.charStart(), p.coreStart(), p.charEnd(), p.pageStart(), p.pageEnd(),
                    p.labelStart(), p.labelEnd(), p.ordinal(), score.get(e.getKey()), vectorRank.get(e.getKey()),
                    textRank.get(e.getKey()), p.textGeneration()));
        }
        fused.sort(Comparator.comparingDouble(Passage::score).reversed());
        return fused.size() > limit ? List.copyOf(fused.subList(0, limit)) : List.copyOf(fused);
    }
}
