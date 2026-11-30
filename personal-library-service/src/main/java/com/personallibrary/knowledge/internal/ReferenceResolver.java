package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Which book of the library a work that an author refers to is. The candidates are found without a model: books of the
 * library (not the citing one) whose title is trigram-similar to the title of the reference, or contains it or is
 * contained in it, the best {@link KnowledgeRules#REFERENCE_CANDIDATES} by title and authors. Without a candidate the work
 * is not in the library ({@code NONE}, no question). With candidates the decision {@value #DECISION} chooses one of them
 * or {@code NONE}; a choice below the threshold, a refusal or an invalid answer leaves the reference {@code UNDECIDED}.
 *
 * <p>What was asked is kept as {@code candidates_hash} (the reference, its candidates and the decision file's version), so
 * a reference is asked again only when a book that could be the work has arrived or has gone. A new book therefore makes
 * {@link #decideOthers} ask about the unresolved references of the other books that could name it.
 */
@Component
class ReferenceResolver {

    static final String DECISION = "knowledge/resolve-reference";

    /** A reference as stored. */
    record Reference(UUID id, UUID citingBookId, String title, List<String> authors, Integer year, String rawText,
            String candidatesHash) {
    }

    private record Candidate(UUID bookId, String key, String title, String authors) {
    }

    /** What a resolution did. */
    static final class Result {
        int calls;
        int resolved;
        int none;
        int undecided;
        int unchanged;
        /** References the model gave no usable answer for: they keep what they had and are asked again next run. */
        int failed;
        String problem;
    }

    private final JdbcClient jdbc;
    private final ClassificationGateway classification;
    private final PromptRepository prompts;

    ReferenceResolver(JdbcClient jdbc, ClassificationGateway classification, PromptRepository prompts) {
        this.jdbc = jdbc;
        this.classification = classification;
        this.prompts = prompts;
    }

    /** The references of a book that are asked about again now (their candidates are not those they were asked with). */
    Result decideBook(StageContext context, BookId bookId, String bookTitle, String authors) {
        return decide(context, bookId, bookTitle, authors, references("citing_book_id = :book", bookId.value()));
    }

    /**
     * The unresolved references of the other books, asked about again when {@code newBook} is now among their candidates
     * (a citing book is loaded for its title and authors).
     */
    Result decideOthers(StageContext context, BookId newBook) {
        Result total = new Result();
        List<Reference> open = references("citing_book_id <> :book AND resolved_book_id IS NULL", newBook.value());
        Map<UUID, List<Reference>> byBook = new LinkedHashMap<>();
        open.forEach(r -> byBook.computeIfAbsent(r.citingBookId(), k -> new ArrayList<>()).add(r));
        for (Map.Entry<UUID, List<Reference>> citing : byBook.entrySet()) {
            // only references that the new book could name are looked at, the others cost nothing here
            List<Reference> affected = citing.getValue().stream()
                    .filter(r -> candidates(r.citingBookId(), r.title(), r.authors()).stream()
                            .anyMatch(c -> c.bookId().equals(newBook.value()))).toList();
            if (affected.isEmpty()) {
                continue;
            }
            String[] head = jdbc.sql("""
                    SELECT c.title, array_to_string(c.authors, ', ') FROM book_card c WHERE c.book_id = :id""")
                    .param("id", citing.getKey()).query((rs, n) -> new String[] {rs.getString(1), rs.getString(2)})
                    .optional().orElse(null);
            if (head == null) {
                continue;
            }
            Result part = decide(context, new BookId(citing.getKey()), head[0], head[1].isBlank() ? "unknown" : head[1],
                    affected);
            total.calls += part.calls;
            total.resolved += part.resolved;
            total.none += part.none;
            total.undecided += part.undecided;
            total.unchanged += part.unchanged;
            total.failed += part.failed;
            if (part.problem != null) {
                total.problem = part.problem;
            }
        }
        return total;
    }

    private List<Reference> references(String where, UUID book) {
        return jdbc.sql("SELECT id, citing_book_id, title, authors, year, raw_text, candidates_hash FROM work_reference"
                + " WHERE " + where + " ORDER BY citing_book_id, created_at, id").param("book", book)
                .query((rs, n) -> new Reference(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), List.of((String[]) rs.getArray(4).getArray()),
                        (Integer) rs.getObject(5), rs.getString(6), rs.getString(7))).list();
    }

    private Result decide(StageContext context, BookId bookId, String bookTitle, String authors,
            List<Reference> references) {
        Result result = new Result();
        String promptVersion = Integer.toString(prompts.get(DECISION).version());
        List<Reference> asking = new ArrayList<>();
        Map<UUID, List<Candidate>> candidatesOf = new LinkedHashMap<>();
        for (Reference r : references) {
            List<Candidate> candidates = candidates(r.citingBookId(), r.title(), r.authors());
            String hash = hash(promptVersion, r, candidates);
            if (hash.equals(r.candidatesHash())) {
                result.unchanged++;
            } else if (candidates.isEmpty()) {
                context.fenced(t -> t.update("""
                        UPDATE work_reference SET resolution = 'NONE', resolved_book_id = NULL, confidence = NULL,
                            candidates_hash = ?, llm_call_id = NULL WHERE id = ?""", hash, r.id()));
                result.none++;
            } else {
                asking.add(r);
                candidatesOf.put(r.id(), candidates);
            }
        }
        for (int from = 0; from < asking.size(); from += KnowledgeRules.REFERENCE_GROUP) {
            context.checkActive();
            List<Reference> group = asking.subList(from, Math.min(asking.size(),
                    from + KnowledgeRules.REFERENCE_GROUP));
            List<Map<String, Object>> items = new ArrayList<>();
            for (Reference r : group) {
                List<Map<String, Object>> candidates = new ArrayList<>();
                for (Candidate c : candidatesOf.get(r.id())) {
                    candidates.add(Map.of("key", c.key(), "name", c.title(), "description", c.authors()));
                }
                items.add(Map.of("key", r.id().toString(), "raw", r.rawText(), "title", r.title(), "givenAuthors",
                        r.authors().isEmpty() ? "not given" : String.join(", ", r.authors()), "year",
                        r.year() == null ? "not given" : r.year().toString(), "candidates", candidates));
            }
            Map<String, Object> variables = Map.of("boundary", "b" + UuidV7.generate().toString().replace("-", "")
                    .substring(20), "bookTitle", bookTitle, "authors", authors, "references", items);
            DecisionOutcome outcome = StageVendor.call("resolving the works the book refers to",
                    () -> classification.decide(DecisionCall.of(DECISION, variables,
                            CallContext.of("RESOLVE_REFERENCES").forBook(bookId.value()))));
            result.calls += Math.max(1, outcome.callIds().size());
            for (Reference r : group) {
                List<Candidate> candidates = candidatesOf.get(r.id());
                String hash = hash(promptVersion, r, candidates);
                DecisionAnswer answer = outcome.answer("which-book", r.id().toString());
                if (!(answer instanceof DecisionAnswer.Choice)) {
                    // the model failed or refused: not remembered (the hash stays), so the next run asks again
                    result.failed++;
                    result.problem = answer == null ? "no answer" : answer.problem();
                    continue;
                }
                UUID book = null;
                String resolution = "UNDECIDED";
                Double confidence = null;
                if (answer instanceof DecisionAnswer.Choice choice) {
                    confidence = choice.confidence();
                    Candidate chosen = candidates.stream().filter(c -> c.key().equals(choice.option())).findFirst()
                            .orElse(null);
                    if (chosen != null && choice.accepted()) {
                        book = chosen.bookId();
                        resolution = "RESOLVED";
                    } else if (chosen == null && choice.accepted() || choice.abstained()) {
                        resolution = "NONE";
                    }
                }
                UUID resolved = book;
                String how = resolution;
                Double sure = confidence;
                UUID callId = outcome.callId();
                context.fenced(t -> t.update("""
                        UPDATE work_reference SET resolution = ?, resolved_book_id = ?, confidence = ?,
                            candidates_hash = ?, llm_call_id = ? WHERE id = ?""", how, resolved, sure, hash, callId,
                        r.id()));
                switch (resolution) {
                    case "RESOLVED" -> result.resolved++;
                    case "NONE" -> result.none++;
                    default -> result.undecided++;
                }
            }
        }
        return result;
    }

    private static String hash(String promptVersion, Reference r, List<Candidate> candidates) {
        return StageMemo.hash("REFERENCE", Integer.toString(KnowledgeRules.LINK_VERSION), promptVersion, r.title(),
                String.join(",", r.authors()), String.valueOf(r.year()), r.rawText(), String.join(",",
                        candidates.stream().map(c -> c.bookId().toString()).toList()));
    }

    /** The owned books the work may be, best first, keyed B1, B2, ... Never the citing book. */
    private List<Candidate> candidates(UUID citing, String title, List<String> authors) {
        String folded = Concepts.normalize(title);
        if (folded.isEmpty()) {
            return List.of();
        }
        List<Object[]> found = jdbc.sql("""
                SELECT book_id, title, array_to_string(authors, ', '), score FROM (
                    SELECT book_id, title, authors, title_score + 0.3 * similarity(authors_search, :a) AS score,
                           title_score
                    FROM (
                        SELECT c.book_id, c.title, c.authors, c.authors_search,
                               greatest(similarity(t.s, :t),
                                        CASE WHEN length(:t) >= 6 AND strpos(t.s, :t) > 0 THEN 0.9
                                             WHEN length(t.s) >= 6 AND strpos(:t, t.s) > 0 THEN 0.9
                                             ELSE 0 END) AS title_score
                        FROM book_card c
                        CROSS JOIN LATERAL (SELECT btrim(regexp_replace(c.title_search, '[^[:alnum:]+#]+', ' ', 'g')) AS s) t
                        WHERE c.book_id <> :self) x) s
                WHERE title_score >= :floor ORDER BY score DESC, book_id LIMIT :limit""")
                .param("t", folded).param("a", String.join(" ", authors).toLowerCase(java.util.Locale.ROOT))
                .param("self", citing).param("floor", KnowledgeRules.TITLE_FLOOR)
                .param("limit", KnowledgeRules.REFERENCE_CANDIDATES)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)}).list();
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            Object[] row = found.get(i);
            String names = (String) row[2];
            candidates.add(new Candidate((UUID) row[0], "B" + (i + 1), (String) row[1],
                    names == null || names.isBlank() ? "author unknown" : names));
        }
        return candidates;
    }
}
