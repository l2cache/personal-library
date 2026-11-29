package com.personallibrary.retrieval.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.Passage;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Grows hits into coherent passages: a hit takes up to {@code n} chunks on each side that belong to the same section,
 * follow it without a gap (the next chunk's core starts where the previous chunk ends) and are of an allowed kind. A
 * chunk belongs to one passage only: the best-ranked hit claims it first. Hits whose windows meet are one passage, and
 * passages that end up next to each other are joined while the result stays within {@code maxChunks}.
 */
@Component
class NeighbourExpander {

    /** A passage made of adjacent chunks. {@code best} is the highest-ranked hit; {@code rank} its 0-based position. */
    record Group(List<Passage> chunks, Passage best, int rank, int hits) {
        Passage first() {
            return chunks.get(0);
        }

        Passage last() {
            return chunks.get(chunks.size() - 1);
        }
    }

    private static final String COLUMNS = """
            id, book_id, section_id, section_kind, section_title, heading_path, text, char_start, core_start, char_end,
            page_start, page_end, label_start, label_end, ordinal""";

    private final JdbcClient jdbc;

    NeighbourExpander(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** @param hits in rank order, best first */
    List<Group> expand(List<Passage> hits, int n, int maxChunks, Set<Kind> kinds) {
        Map<UUID, Map<Integer, Passage>> rows = n > 0 ? neighbours(hits, n) : Map.of();
        Set<UUID> hitIds = new HashSet<>();
        hits.forEach(h -> hitIds.add(h.chunkId()));
        Map<UUID, Map<Integer, Passage>> all = new HashMap<>();
        rows.forEach((book, byOrdinal) -> all.computeIfAbsent(book, b -> new HashMap<>()).putAll(byOrdinal));
        hits.forEach(h -> all.computeIfAbsent(h.bookId(), b -> new HashMap<>()).put(h.ordinal(), h));

        record Mutable(List<Passage> chunks, Passage best, int rank, int[] hitCount) {
        }
        List<Mutable> groups = new ArrayList<>();
        Map<UUID, Map<Integer, Mutable>> owner = new HashMap<>();
        for (int rank = 0; rank < hits.size(); rank++) {
            Passage hit = hits.get(rank);
            Map<Integer, Mutable> bookOwner = owner.computeIfAbsent(hit.bookId(), b -> new HashMap<>());
            if (bookOwner.containsKey(hit.ordinal())) {
                continue; // claimed as a neighbour of a better hit (counted there)
            }
            Mutable group = new Mutable(new ArrayList<>(List.of(hit)), hit, rank, new int[] {1});
            groups.add(group);
            bookOwner.put(hit.ordinal(), group);
            for (int direction : new int[] {-1, 1}) {
                Passage edge = hit;
                int remaining = n; // a hit that is absorbed brings its own window with it
                while (remaining > 0 && group.chunks().size() < maxChunks) {
                    Passage next = all.get(hit.bookId()).get(edge.ordinal() + direction);
                    if (next == null || bookOwner.containsKey(next.ordinal()) || !adjacent(edge, next, direction)
                            || !kinds.contains(next.sectionKind())) {
                        break;
                    }
                    if (direction < 0) {
                        group.chunks().add(0, next);
                    } else {
                        group.chunks().add(next);
                    }
                    bookOwner.put(next.ordinal(), group);
                    remaining--;
                    if (hitIds.contains(next.chunkId())) {
                        group.hitCount()[0]++;
                        remaining = n;
                    }
                    edge = next;
                }
            }
        }
        List<Group> result = new ArrayList<>();
        for (Mutable m : groups) {
            result.add(new Group(m.chunks(), m.best(), m.rank(), m.hitCount()[0]));
        }
        return n > 0 ? join(result, maxChunks) : result;
    }

    /** {@code next} directly follows {@code edge} (direction 1) or directly precedes it (-1) in the same section. */
    private static boolean adjacent(Passage edge, Passage next, int direction) {
        if (!edge.sectionId().equals(next.sectionId())) {
            return false;
        }
        return direction > 0 ? next.coreStart() == edge.charEnd() : edge.coreStart() == next.charEnd();
    }

    /** Joins groups that lie next to each other, best rank first, while they stay within {@code maxChunks}. */
    static List<Group> join(List<Group> groups, int maxChunks) {
        List<Group> byPosition = new ArrayList<>(groups);
        byPosition.sort(Comparator.comparing((Group g) -> g.first().bookId()).thenComparingInt(g -> g.first().ordinal()));
        List<Group> joined = new ArrayList<>();
        for (Group g : byPosition) {
            Group last = joined.isEmpty() ? null : joined.get(joined.size() - 1);
            if (last != null && last.first().bookId().equals(g.first().bookId())
                    && last.last().sectionId().equals(g.first().sectionId())
                    && g.first().coreStart() == last.last().charEnd()
                    && last.chunks().size() + g.chunks().size() <= maxChunks) {
                List<Passage> chunks = new ArrayList<>(last.chunks());
                chunks.addAll(g.chunks());
                boolean lastBetter = last.rank() <= g.rank();
                joined.set(joined.size() - 1, new Group(chunks, lastBetter ? last.best() : g.best(),
                        Math.min(last.rank(), g.rank()), last.hits() + g.hits()));
            } else {
                joined.add(g);
            }
        }
        joined.sort(Comparator.comparingInt(Group::rank));
        return joined;
    }

    private Map<UUID, Map<Integer, Passage>> neighbours(List<Passage> hits, int n) {
        Map<UUID, int[]> windows = new HashMap<>();
        for (Passage h : hits) {
            int[] w = windows.computeIfAbsent(h.bookId(), b -> new int[] {Integer.MAX_VALUE, Integer.MIN_VALUE});
            w[0] = Math.min(w[0], h.ordinal() - n);
            w[1] = Math.max(w[1], h.ordinal() + n);
        }
        Map<UUID, Map<Integer, Passage>> rows = new HashMap<>();
        windows.forEach((book, w) -> {
            // a book whose hits are far apart would fetch the chunks between them as well; fetch each hit's window
            Set<Integer> wanted = new HashSet<>();
            for (Passage h : hits) {
                if (h.bookId().equals(book)) {
                    for (int o = h.ordinal() - n; o <= h.ordinal() + n; o++) {
                        wanted.add(o);
                    }
                }
            }
            jdbc.sql("SELECT " + COLUMNS + " FROM chunk WHERE book_id = :book AND ordinal = ANY (CAST(:ordinals AS int[]))")
                    .param("book", book).param("ordinals", "{" + String.join(",", wanted.stream().map(String::valueOf)
                            .toList()) + "}")
                    .query((rs, i) -> new Passage(rs.getObject("id", UUID.class), rs.getObject("book_id", UUID.class),
                            rs.getObject("section_id", UUID.class), Kind.valueOf(rs.getString("section_kind")),
                            rs.getString("section_title"), rs.getString("heading_path"), rs.getString("text"),
                            rs.getLong("char_start"), rs.getLong("core_start"), rs.getLong("char_end"),
                            rs.getInt("page_start"), rs.getInt("page_end"), rs.getString("label_start"),
                            rs.getString("label_end"), rs.getInt("ordinal"), 0, null, null))
                    .list().forEach(p -> rows.computeIfAbsent(book, b -> new HashMap<>()).put(p.ordinal(), p));
        });
        return rows;
    }
}
