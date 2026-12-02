package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.MatchedConcept;
import com.personallibrary.knowledge.ConceptMatcher;
import com.personallibrary.model.CallContext;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalResult;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * What the books say about a text (a subject, a question): the passages of each book that bear on it, found by the
 * passage search and judged by the relevance decision, and how much each book speaks of the concepts the text is
 * about (from the knowledge graph). The two together give each book a score between 0 and 1.
 */
@Component
class Evidence {

    /** Passages the search returns for the books together, and how many of them the relevance decision judges. */
    static final int PASSAGE_LIMIT = 40;
    static final int CANDIDATES = 120;
    /** Concepts a text is matched to. */
    static final int MAX_CONCEPTS = 8;
    /** Share of a book's score that comes from its passages; the rest comes from the concepts. */
    static final double PASSAGE_WEIGHT = 0.7;
    /** A passage that was not judged (the decision could not run) counts at most this much. */
    static final double UNJUDGED_CAP = 0.5;
    /** Mentions of a matched concept at which a book counts as fully covering it. */
    static final int FULL_COVERAGE_MENTIONS = 10;

    /**
     * What one book has on the text.
     *
     * @param passages     the passages that bear on it, the most relevant first
     * @param best         probability of the best passage, null when none was judged
     * @param conceptNames the matched concepts the book speaks of
     */
    record BookEvidence(UUID bookId, List<FoundPassage> passages, Double best, double passageScore, int conceptMentions,
            List<String> conceptNames, double conceptScore, double score) {
        boolean any() {
            return !passages.isEmpty() || conceptMentions > 0;
        }
    }

    /**
     * @param concepts       what the text is matched to, with the books and mentions of each in the used books
     * @param matches        the matched concepts with their ids
     * @param byBook         the evidence of every book that has some, best first
     * @param resolution     the scope that was searched; null when nothing was searched
     * @param relevanceApplied the relevance decision judged the passages
     * @param notes          what limited the search
     */
    record Gathered(List<MatchedConcept> concepts, List<ConceptMatcher.Match> matches, List<BookEvidence> byBook,
            ScopeResolution resolution, boolean relevanceApplied, List<DiscoveryNote> notes) {
        BookEvidence of(UUID bookId) {
            return byBook.stream().filter(b -> b.bookId().equals(bookId)).findFirst().orElse(null);
        }
    }

    private final PassageRetriever retriever;
    private final ScopeResolver scopes;
    private final ConceptMatcher matcher;
    private final JdbcClient jdbc;

    Evidence(PassageRetriever retriever, ScopeResolver scopes, ConceptMatcher matcher, JdbcClient jdbc) {
        this.retriever = retriever;
        this.scopes = scopes;
        this.matcher = matcher;
        this.jdbc = jdbc;
    }

    static RetrievalSettings settings() {
        return new RetrievalSettings(
                null,                 // version: current
                null,                 // mode: the default (hybrid)
                PASSAGE_LIMIT,        // limit: passages returned
                CANDIDATES,           // candidates: passages the search considers before the cut
                null,                 // vectorWeight: default
                null,                 // textWeight: default
                null,                 // rrfK: default
                true,                 // diversify: passages of several books, not of one
                1,                    // perBookMin
                5,                    // perBookMax
                1,                    // neighbours: the passages next to a hit are not merged in
                null,                 // maxMergedChunks: default
                false,                // includeBibliography
                false,                // includePublisherMatter
                null,                 // perBookFloor: default
                new RetrievalSettings.Relevance(true, null, null, PASSAGE_LIMIT, 0), // judge all returned passages
                false,                // rewriteQuery: the text is searched as written
                null);                // rerank: as configured
    }

    /**
     * The scope for reading chunks by id (not for searching): the books themselves, or the whole library when there are
     * more than a scope names.
     */
    static SourceScope scopeOf(List<UUID> books) {
        return books.size() <= SourceScope.MAX_BOOKS ? new SourceScope.SelectedBooks(books) : new SourceScope.Library();
    }

    /** The books in groups a scope can name; the passages of each group are searched on their own. */
    static List<List<UUID>> batches(List<UUID> books) {
        List<List<UUID>> batches = new ArrayList<>();
        for (int i = 0; i < books.size(); i += SourceScope.MAX_BOOKS) {
            batches.add(books.subList(i, Math.min(books.size(), i + SourceScope.MAX_BOOKS)));
        }
        return batches;
    }

    Gathered gather(String text, List<UUID> books, CallContext context) {
        List<DiscoveryNote> notes = new ArrayList<>();
        ConceptMatcher.Matches found = matcher.match(text, MAX_CONCEPTS, context);
        if (found.vectorProblem() != null) {
            notes.add(new DiscoveryNote("CONCEPTS_BY_NAME_ONLY", "Concepts near in meaning could not be searched ("
                    + found.vectorProblem() + "); only concepts whose name occurs in the text were used."));
        }
        Map<UUID, Map<UUID, Integer>> mentions = mentions(found.matches(), books);
        List<MatchedConcept> concepts = describe(found.matches(), mentions);

        Map<UUID, List<FoundPassage>> passages = new LinkedHashMap<>();
        // a passage's score as a share of the best score of its own search: the scores of two searches (and of a reranked
        // and an unreranked one) are not on one scale
        Map<FoundPassage, Double> share = new java.util.IdentityHashMap<>();
        boolean applied = true;
        boolean searched = false;
        ScopeResolution resolution = null;
        int notSearched = 0;
        int unjudged = 0;
        String unavailable = null;
        Set<UUID> allowed = Set.copyOf(books);
        // Each group of at most 200 ready books is searched on its own, so a book that is ready is never crowded out by
        // a book of the library that is not (or by the other groups).
        for (List<UUID> batch : batches(books)) {
            ScopeResolution own = scopes.resolve(new SourceScope.SelectedBooks(batch));
            if (resolution == null || (!resolution.usable() && own.usable())) {
                resolution = own;
            }
            if (!own.usable()) {
                notes.add(new DiscoveryNote("SCOPE_UNUSABLE", "The passages of some books could not be searched: "
                        + (own.problem() == null ? "no usable scope" : own.problem().message()) + "."));
                continue;
            }
            searched = true;
            notSearched += own.excludedCount();
            RetrievalResult result = retriever.retrieve(text, own, settings(), context);
            if (!result.relevance().applied()) {
                applied = false;
                unavailable = result.relevance().reason();
            }
            unjudged += result.relevance().unjudged();
            double best = result.passages().stream().mapToDouble(FoundPassage::score).max().orElse(0);
            for (FoundPassage p : result.passages()) {
                share.put(p, share(p.score(), best));
                if (allowed.contains(p.book().id()) && (p.relevance() == null
                        || p.relevance().status() != FoundPassage.RelevanceVerdict.Status.KEPT_ANYWAY)) {
                    passages.computeIfAbsent(p.book().id(), k -> new ArrayList<>()).add(p);
                }
            }
        }
        if (notSearched > 0) {
            notes.add(new DiscoveryNote("BOOKS_NOT_SEARCHED", notSearched + " books ready for discovery are not ready for"
                    + " questions in the active embedding space, so their passages were not searched."));
        }
        if (searched && !applied) {
            notes.add(new DiscoveryNote("RELEVANCE_UNAVAILABLE", "The relevance check of the passages could not be made"
                    + (unavailable == null ? "" : " (" + unavailable + ")") + ": passages are ranked by the search alone"
                    + " and count for less."));
        } else if (searched && unjudged > 0) {
            notes.add(new DiscoveryNote("RELEVANCE_PARTLY_UNJUDGED", unjudged + " passages could not be judged for"
                    + " relevance and count for less."));
        }
        applied = searched && applied;
        List<BookEvidence> byBook = new ArrayList<>();
        for (UUID book : books) {
            List<FoundPassage> own = new ArrayList<>(passages.getOrDefault(book, List.of()));
            Map<FoundPassage, Double> value = new LinkedHashMap<>();
            own.forEach(p -> value.put(p, passageValue(p, share.get(p))));
            own.sort(Comparator.comparingDouble((FoundPassage p) -> value.get(p)).reversed());
            List<Double> values = own.stream().map(value::get).toList();
            Double best = own.stream().map(p -> p.relevance() == null ? null : p.relevance().probability())
                    .filter(java.util.Objects::nonNull).max(Double::compare).orElse(null);
            int totalMentions = 0;
            double conceptScore = 0;
            List<String> names = new ArrayList<>();
            for (MatchedConcept c : concepts) {
                int count = mentions.getOrDefault(book, Map.of()).getOrDefault(c.id(), 0);
                if (count > 0) {
                    totalMentions += count;
                    names.add(c.name());
                    conceptScore = Math.max(conceptScore, conceptScore(c.similarity(), count));
                }
            }
            double passageScore = passageScore(values);
            BookEvidence evidence = new BookEvidence(book, own, best, passageScore, totalMentions, names, conceptScore,
                    combine(passageScore, conceptScore));
            if (evidence.any()) {
                byBook.add(evidence);
            }
        }
        byBook.sort(Comparator.comparingDouble(BookEvidence::score).reversed().thenComparing(BookEvidence::bookId));
        return new Gathered(concepts, found.matches(), byBook, resolution, applied, notes);
    }

    /** The matches that some of the books speak of, with the number of books and mentions in them. */
    static List<MatchedConcept> describe(Collection<ConceptMatcher.Match> matches, Map<UUID, Map<UUID, Integer>> mentions) {
        List<MatchedConcept> concepts = new ArrayList<>();
        for (ConceptMatcher.Match m : matches) {
            int inBooks = 0;
            int total = 0;
            for (Map<UUID, Integer> perConcept : mentions.values()) {
                Integer count = perConcept.get(m.id());
                if (count != null) {
                    inBooks++;
                    total += count;
                }
            }
            if (total > 0) {
                concepts.add(new MatchedConcept(m.id(), m.name(), m.how().name(), m.similarity(), inBooks, total));
            }
        }
        return concepts;
    }

    /** {@code score} as a share of {@code best}, 0 to 1; 0 when there is no positive best score. */
    static double share(double score, double best) {
        return best <= 0 ? 0 : Math.min(1, Math.max(0, score / best));
    }

    /** The probability that the passage bears on the text; a passage that was not judged counts at most half of its share of the best score of its search. */
    static double passageValue(FoundPassage p, double scoreShare) {
        if (p.relevance() != null && p.relevance().probability() != null
                && p.relevance().status() == FoundPassage.RelevanceVerdict.Status.RELEVANT) {
            return p.relevance().probability();
        }
        return UNJUDGED_CAP * scoreShare;
    }

    /** The best passage and, less, the next two: {@code 0.7 * best + 0.3 * mean(next two, a missing one counts 0)}. */
    static double passageScore(List<Double> valuesBestFirst) {
        if (valuesBestFirst.isEmpty()) {
            return 0;
        }
        double next = 0;
        for (int i = 1; i <= 2; i++) {
            next += i < valuesBestFirst.size() ? valuesBestFirst.get(i) : 0;
        }
        return 0.7 * valuesBestFirst.get(0) + 0.3 * (next / 2);
    }

    /** How much a book speaks of a concept: the match's similarity times how near the mentions are to full coverage. */
    static double conceptScore(double similarity, int mentions) {
        return similarity * Math.min(1.0, Math.log(1 + mentions) / Math.log(1 + FULL_COVERAGE_MENTIONS));
    }

    static double combine(double passageScore, double conceptScore) {
        return PASSAGE_WEIGHT * passageScore + (1 - PASSAGE_WEIGHT) * conceptScore;
    }

    /** Mentions of the matched concepts per book (of the given books) and concept. */
    Map<UUID, Map<UUID, Integer>> mentions(Collection<ConceptMatcher.Match> matches, Collection<UUID> books) {
        Map<UUID, Map<UUID, Integer>> counts = new LinkedHashMap<>();
        if (matches.isEmpty() || books.isEmpty()) {
            return counts;
        }
        jdbc.sql("SELECT book_id, concept_id, count(*) FROM concept_mention WHERE concept_id = ANY (:concepts) AND book_id ="
                + " ANY (:books) GROUP BY book_id, concept_id").param("concepts",
                        matches.stream().map(ConceptMatcher.Match::id).toArray(UUID[]::new))
                .param("books", books.toArray(UUID[]::new)).query((rs, n) -> {
                    counts.computeIfAbsent(rs.getObject(1, UUID.class), k -> new LinkedHashMap<>())
                            .put(rs.getObject(2, UUID.class), rs.getInt(3));
                    return null;
                }).list();
        return counts;
    }
}
