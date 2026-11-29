package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

import com.personallibrary.retrieval.Passage;

/**
 * Decides WHICH passages of a multi-book pool are in the result, so that one large book cannot crowd out the others: a
 * comparison across authors needs evidence from each of them. It does not decide the order: the result is in pool
 * order, which is descending score, so the rank of a passage always follows its score.
 *
 * <p>Round {@code r} (for r in 0..min-1) guarantees the r-th best <em>evidence</em> passage of every book a place, books
 * in the order of their best passage, until {@code limit} is reached. A passage is evidence only when {@code evidence}
 * accepts it (it clears the score floor): a book whose passages do not gets no guaranteed place, so it contributes
 * nothing rather than filler. The remaining places are filled in score order from the evidence passages of the pool,
 * never giving a book more than {@code max} passages in all; the result may therefore hold fewer than {@code limit}
 * passages.
 */
final class Diversifier {

    private Diversifier() {
    }

    static List<Passage> select(List<Passage> pool, int limit, int min, int max, Predicate<Passage> evidence) {
        Map<UUID, List<Passage>> byBook = new LinkedHashMap<>();
        for (Passage p : pool) {
            if (evidence.test(p)) {
                byBook.computeIfAbsent(p.bookId(), b -> new ArrayList<>()).add(p);
            }
        }
        Set<UUID> taken = new HashSet<>();
        Map<UUID, Integer> perBook = new HashMap<>();
        for (int round = 0; round < min && taken.size() < limit; round++) {
            for (List<Passage> book : byBook.values()) {
                if (taken.size() >= limit) {
                    break;
                }
                if (round < book.size()) {
                    Passage p = book.get(round);
                    taken.add(p.chunkId());
                    perBook.merge(p.bookId(), 1, Integer::sum);
                }
            }
        }
        for (Passage p : pool) {
            if (taken.size() >= limit) {
                break;
            }
            if (taken.contains(p.chunkId()) || perBook.getOrDefault(p.bookId(), 0) >= max || !evidence.test(p)) {
                continue;
            }
            taken.add(p.chunkId());
            perBook.merge(p.bookId(), 1, Integer::sum);
        }
        List<Passage> selected = new ArrayList<>();
        for (Passage p : pool) {
            if (taken.contains(p.chunkId())) {
                selected.add(p);
            }
        }
        return selected;
    }
}
