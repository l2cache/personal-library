package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.retrieval.Passage;

/**
 * Picks the passages of a multi-book result so that one large book cannot crowd out the others: a comparison across
 * authors needs evidence from each of them.
 *
 * <p>The pool is in descending score order. Round {@code r} (for r in 0..min-1) takes the r-th best passage of every
 * book, books in the order of their best passage, until {@code limit} is reached; the remaining places are filled in
 * score order, never giving a book more than {@code max} passages in all. The result is in selection order: first the
 * best passage of each book, then the second best of each, then the rest by score.
 */
final class Diversifier {

    private Diversifier() {
    }

    static List<Passage> select(List<Passage> pool, int limit, int min, int max) {
        Map<UUID, List<Passage>> byBook = new LinkedHashMap<>();
        for (Passage p : pool) {
            byBook.computeIfAbsent(p.bookId(), b -> new ArrayList<>()).add(p);
        }
        List<Passage> selected = new ArrayList<>();
        Set<UUID> taken = new HashSet<>();
        Map<UUID, Integer> perBook = new HashMap<>();
        for (int round = 0; round < min && selected.size() < limit; round++) {
            for (List<Passage> book : byBook.values()) {
                if (selected.size() >= limit) {
                    break;
                }
                if (round < book.size()) {
                    Passage p = book.get(round);
                    selected.add(p);
                    taken.add(p.chunkId());
                    perBook.merge(p.bookId(), 1, Integer::sum);
                }
            }
        }
        for (Passage p : pool) {
            if (selected.size() >= limit) {
                break;
            }
            if (taken.contains(p.chunkId()) || perBook.getOrDefault(p.bookId(), 0) >= max) {
                continue;
            }
            selected.add(p);
            taken.add(p.chunkId());
            perBook.merge(p.bookId(), 1, Integer::sum);
        }
        return selected;
    }
}
