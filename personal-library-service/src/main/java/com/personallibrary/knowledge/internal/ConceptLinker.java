package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.UuidV7;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Concept canonicalisation: which concept of the library each concept name of a book is. A name that is the name or an
 * alias of a concept is that concept (no model). Every other name is a new concept for the library unless the decision
 * {@value #DECISION} says it is one of the {@link KnowledgeRules#SHORTLIST} concepts nearest to it in the embedding space
 * (vector of "name - description"); a name that has no concept near it is new without a question. What was decided for a
 * name of a book is kept in {@code book_concept_link} with a hash of the name and description, so a run that repeats asks
 * nothing. Names are decided in groups of {@link KnowledgeRules#MERGE_GROUP}; the concepts a group creates are among the
 * candidates of the next, so two names of one book that mean the same are found out.
 *
 * <p>Only concepts with a cosine similarity of at least {@link KnowledgeRules#SHORTLIST_FLOOR} are asked about, and the
 * decision accepts a merge at 0.75 (the decision file): a narrower, wider or merely related concept is not the same. A
 * name whose stored decision is stale (another prompt version or another text) is decided again, and an alias an earlier
 * decision made for it is removed when the new decision differs.
 */
@Component
class ConceptLinker {

    static final String DECISION = "knowledge/merge-concepts";
    private static final int VECTOR_BATCH = 64;
    private static final int VECTORS_PER_RUN = 1_000;

    /** What a book names: {@code statement} is one thing it says of the concept (the context of the question). */
    record Draft(String norm, String name, String description, String statement) {
    }

    /** What a link run did. */
    static final class Result {
        final Map<String, UUID> concepts = new LinkedHashMap<>();
        int exact;
        /** Names merged into a concept that another book has (the library's), and into one only this book has. */
        int mergedWithOthers;
        int mergedWithThisBook;
        int created;
        int unsure;
        int reused;
        int calls;
        int embedCalls;
        /** Names the model gave no usable answer for: they are not linked now and are asked again on the next run. */
        int failed;
        String problem;
    }

    private final JdbcClient jdbc;
    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway embeddings;
    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final JsonMapper json;

    ConceptLinker(JdbcClient jdbc, EmbeddingSpaces spaces, EmbeddingGateway embeddings,
            ClassificationGateway classification, PromptRepository prompts, JsonMapper json) {
        this.jdbc = jdbc;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.classification = classification;
        this.prompts = prompts;
        this.json = json;
    }

    private record Existing(UUID conceptId, String hash) {
    }

    private record Candidate(UUID id, String key, String name, String description) {
    }

    /** A draft that needs a decision or a new concept, with its vector and nearest concepts. */
    private record Pending(Draft draft, String hash, float[] vector, List<Candidate> candidates) {
    }

    Result link(StageContext context, BookId bookId, String bookTitle, String authors, List<Draft> drafts) {
        Result result = new Result();
        EmbeddingSpace space = spaces.active();
        ensureVectors(context, space, bookId, result);
        Map<String, Existing> links = new HashMap<>();
        jdbc.sql("SELECT normalized_name, concept_id, input_hash FROM book_concept_link WHERE book_id = :id")
                .param("id", bookId.value()).query((rs, n) -> {
                    links.put(rs.getString(1), new Existing(rs.getObject(2, UUID.class), rs.getString(3)));
                    return 0;
                }).list();
        String promptVersion = Integer.toString(prompts.get(DECISION).version());
        List<Pending> pending = new ArrayList<>();
        for (Draft draft : drafts) {
            String hash = StageMemo.hash("LINK", Integer.toString(KnowledgeRules.LINK_VERSION), promptVersion,
                    draft.name(), draft.description());
            Existing known = links.get(draft.norm());
            boolean stale = known != null && !known.hash().equals(hash);
            if (known != null && !stale) {
                result.concepts.put(draft.norm(), known.conceptId());
                result.reused++;
                continue;
            }
            // a name decided before under another prompt or text is decided again: an alias an earlier decision made is not
            // taken as the answer (only a concept of that very name is)
            UUID exact = exact(draft.norm(), stale);
            if (exact != null) {
                context.checkActive();
                saveLink(context, bookId, draft, exact, "EXACT", null, hash, List.of(), null);
                result.concepts.put(draft.norm(), exact);
                result.exact++;
                continue;
            }
            pending.add(new Pending(draft, hash, null, List.of()));
        }
        for (int from = 0; from < pending.size(); from += KnowledgeRules.MERGE_GROUP) {
            context.checkActive();
            decide(context, space, bookId, bookTitle, authors,
                    pending.subList(from, Math.min(pending.size(), from + KnowledgeRules.MERGE_GROUP)), result);
        }
        return result;
    }

    /** The concept that has the name, or an alias of that name (not when {@code ownNameOnly}); the oldest one. */
    private UUID exact(String norm, boolean ownNameOnly) {
        return jdbc.sql("""
                SELECT id FROM (
                    SELECT id, created_at FROM concept WHERE normalized_name = :n
                    UNION ALL
                    SELECT c.id, c.created_at FROM concept_alias a JOIN concept c ON c.id = a.concept_id
                    WHERE a.normalized_alias = :n AND NOT :ownNameOnly) m ORDER BY created_at, id LIMIT 1""")
                .param("n", norm).param("ownNameOnly", ownNameOnly).query(UUID.class).optional().orElse(null);
    }

    private void decide(StageContext context, EmbeddingSpace space, BookId bookId, String bookTitle, String authors,
            List<Pending> group, Result result) {
        EmbeddingGateway.Result vectors = StageVendor.call("linking the concepts of the book",
                () -> embeddings.embed(new EmbeddingGateway.Call(space.vendor(), space.model(), group.stream()
                        .map(p -> Concepts.vectorText(p.draft().name(), p.draft().description())).toList(),
                        EmbeddingGateway.Purpose.DOCUMENT,
                        CallContext.of("LINK_CONCEPT_VECTORS").forBook(bookId.value()))));
        result.embedCalls++;
        if (vectors.dimensions() != space.dimensions() || vectors.vectors().size() != group.size()) {
            throw new IllegalStateException("The concept vectors are not in the active embedding space ("
                    + vectors.dimensions() + " dimensions, " + space.dimensions() + " expected)");
        }
        List<Pending> asked = new ArrayList<>();
        for (int i = 0; i < group.size(); i++) {
            Pending p = group.get(i);
            float[] vector = vectors.vectors().get(i);
            asked.add(new Pending(p.draft(), p.hash(), vector, nearest(space, vector)));
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Pending p : asked) {
            if (p.candidates().isEmpty()) {
                continue;
            }
            List<Map<String, Object>> candidates = new ArrayList<>();
            for (Candidate c : p.candidates()) {
                candidates.add(Map.of("key", c.key(), "name", c.name(), "description",
                        c.description() == null ? "" : c.description()));
            }
            items.add(Map.of("key", p.draft().norm(), "name", p.draft().name(), "description", p.draft().description(),
                    "statement", p.draft().statement(), "candidates", candidates));
        }
        DecisionOutcome outcome = null;
        if (!items.isEmpty()) {
            Map<String, Object> variables = Map.of("boundary", "b" + UuidV7.generate().toString().replace("-", "")
                    .substring(20), "bookTitle", bookTitle, "authors", authors, "concepts", items);
            outcome = StageVendor.call("linking the concepts of the book", () -> classification.decide(
                    DecisionCall.of(DECISION, variables, CallContext.of("LINK_CONCEPTS").forBook(bookId.value()))));
            result.calls += Math.max(1, outcome.callIds().size());
        }
        for (Pending p : asked) {
            UUID target = null;
            String how = "NEW";
            Double confidence = null;
            UUID callId = null;
            if (!p.candidates().isEmpty()) {
                DecisionAnswer answer = outcome.answer("same-as", p.draft().norm());
                callId = outcome.callId();
                if (!(answer instanceof DecisionAnswer.Choice choice)) {
                    // the model failed or refused: that is not "not sure". The name is left out of the graph and asked
                    // about again on the next run (a concept made now would be found by name and never asked about)
                    result.failed++;
                    result.problem = answer == null ? "no answer" : answer.problem();
                    continue;
                }
                confidence = choice.confidence();
                Candidate chosen = p.candidates().stream().filter(c -> c.key().equals(choice.option())).findFirst()
                        .orElse(null);
                if (chosen != null && choice.accepted()) {
                    target = chosen.id();
                    how = "MERGED";
                } else if (chosen != null) {
                    how = "NEW_UNSURE"; // the decision leaned to a concept but was not sure enough
                }
            }
            String shortlist = json.writeValueAsString(p.candidates().stream().map(Candidate::name).toList());
            UUID concept = target != null ? target : create(context, space, p);
            saveLinkAndAlias(context, bookId, p, concept, how, confidence, shortlist, callId);
            result.concepts.put(p.draft().norm(), concept);
            switch (how) {
                case "MERGED" -> {
                    if (ofOtherBooks(bookId, concept)) {
                        result.mergedWithOthers++;
                    } else {
                        result.mergedWithThisBook++;
                    }
                }
                case "NEW_UNSURE" -> {
                    result.unsure++;
                    result.created++;
                }
                default -> result.created++;
            }
        }
    }

    /** Whether a book other than this one has the concept (it is linked to one of its names). */
    private boolean ofOtherBooks(BookId bookId, UUID concept) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM book_concept_link WHERE concept_id = :c AND book_id <> :b)")
                .param("c", concept).param("b", bookId.value()).query(Boolean.class).single();
    }

    /** The concepts nearest to the vector in the space, closest first, at most the shortlist, keyed C1, C2, ... */
    private List<Candidate> nearest(EmbeddingSpace space, float[] vector) {
        String d = Integer.toString(space.dimensions());
        List<Candidate> found = jdbc.sql("SELECT c.id, c.name, c.description, 1 - (ce.embedding::vector(" + d
                + ") <=> CAST(:q AS vector(" + d + "))) AS cos FROM concept_embedding ce JOIN concept c ON c.id ="
                + " ce.concept_id WHERE ce.space_id = :space ORDER BY ce.embedding::vector(" + d + ") <=> CAST(:q AS"
                + " vector(" + d + ")), c.id LIMIT :limit").param("q", Concepts.literal(vector))
                .param("space", space.id()).param("limit", KnowledgeRules.SHORTLIST)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getDouble(4)}).list().stream()
                .filter(r -> (Double) r[3] >= KnowledgeRules.SHORTLIST_FLOOR)
                .map(r -> new Candidate((UUID) r[0], null, (String) r[1], (String) r[2])).toList();
        List<Candidate> keyed = new ArrayList<>();
        for (int i = 0; i < found.size(); i++) {
            Candidate c = found.get(i);
            keyed.add(new Candidate(c.id(), "C" + (i + 1), c.name(), c.description()));
        }
        return keyed;
    }

    /** A concept of its own for the name; the concept that has the name already is used (the name is unique). */
    private UUID create(StageContext context, EmbeddingSpace space, Pending p) {
        return context.fenced(t -> {
            t.update("""
                    INSERT INTO concept (id, name, normalized_name, description) VALUES (?, ?, ?, ?)
                    ON CONFLICT (normalized_name) DO NOTHING""", UuidV7.generate(), p.draft().name(), p.draft().norm(),
                    p.draft().description().isBlank() ? null : p.draft().description());
            UUID id = t.queryForObject("SELECT id FROM concept WHERE normalized_name = ?", UUID.class, p.draft().norm());
            t.update("""
                    INSERT INTO concept_embedding (concept_id, space_id, text_hash, embedding)
                    VALUES (?, ?, ?, CAST(? AS vector))
                    ON CONFLICT (concept_id, space_id) DO NOTHING""", id, space.id(),
                    StageMemo.hash(Concepts.vectorText(p.draft().name(), p.draft().description())),
                    Concepts.literal(p.vector()));
            return id;
        });
    }

    private void saveLinkAndAlias(StageContext context, BookId bookId, Pending p, UUID concept, String how,
            Double confidence, String shortlist, UUID callId) {
        context.fenced(t -> {
            // an alias an earlier decision made for this name to another concept is no longer true
            List<UUID> lost = t.queryForList("""
                    DELETE FROM concept_alias WHERE normalized_alias = ? AND concept_id <> ? RETURNING concept_id""",
                    UUID.class, p.draft().norm(), concept);
            // a name is one concept: the other books that were linked to it through that alias follow the new decision
            // (their mentions too, when the name is all they have in that concept; otherwise their next run of the stage
            // writes the mentions from the links)
            for (UUID old : lost) {
                t.update("""
                        UPDATE concept_mention SET concept_id = ? WHERE concept_id = ? AND book_id IN (
                            SELECT l.book_id FROM book_concept_link l WHERE l.concept_id = ? AND l.normalized_name = ?
                              AND l.book_id <> ? AND NOT EXISTS (SELECT 1 FROM book_concept_link o
                                  WHERE o.book_id = l.book_id AND o.concept_id = l.concept_id
                                    AND o.normalized_name <> l.normalized_name))""", concept, old, old,
                        p.draft().norm(), bookId.value());
                t.update("""
                        UPDATE book_concept_link SET concept_id = ?, how = CASE WHEN EXISTS (SELECT 1 FROM concept
                            WHERE id = ? AND normalized_name = ?) THEN 'EXACT' ELSE 'MERGED' END
                        WHERE normalized_name = ? AND concept_id = ? AND book_id <> ?""", concept, concept,
                        p.draft().norm(), p.draft().norm(), old, bookId.value());
            }
            t.update("""
                    INSERT INTO concept_alias (concept_id, alias, normalized_alias)
                    SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM concept WHERE id = ? AND normalized_name = ?)
                    ON CONFLICT DO NOTHING""", concept, p.draft().name(), p.draft().norm(), concept, p.draft().norm());
            return null;
        });
        saveLink(context, bookId, p.draft(), concept, how, confidence, p.hash(), List.of(shortlist), callId);
    }

    private void saveLink(StageContext context, BookId bookId, Draft draft, UUID concept, String how,
            Double confidence, String hash, List<String> shortlist, UUID callId) {
        context.fenced(t -> t.update("""
                INSERT INTO book_concept_link (book_id, normalized_name, name, concept_id, how, confidence, input_hash,
                    shortlist, llm_call_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                ON CONFLICT (book_id, normalized_name) DO UPDATE SET name = EXCLUDED.name,
                    concept_id = EXCLUDED.concept_id, how = EXCLUDED.how, confidence = EXCLUDED.confidence,
                    input_hash = EXCLUDED.input_hash, shortlist = EXCLUDED.shortlist,
                    llm_call_id = EXCLUDED.llm_call_id, created_at = now()""", bookId.value(), draft.norm(),
                draft.name(), concept, how, confidence, hash, shortlist.isEmpty() ? "[]" : shortlist.get(0), callId));
    }

    /** Makes the vectors the concepts of the library lack in the space (a space that became active since). */
    private void ensureVectors(StageContext context, EmbeddingSpace space, BookId bookId, Result result) {
        record Missing(UUID id, String name, String description) {
        }
        List<Missing> missing = jdbc.sql("""
                SELECT c.id, c.name, c.description FROM concept c
                WHERE NOT EXISTS (SELECT 1 FROM concept_embedding e WHERE e.concept_id = c.id AND e.space_id = :space)
                ORDER BY c.created_at, c.id LIMIT :limit""").param("space", space.id())
                .param("limit", VECTORS_PER_RUN)
                .query((rs, n) -> new Missing(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))).list();
        for (int from = 0; from < missing.size(); from += VECTOR_BATCH) {
            context.checkActive();
            List<Missing> part = missing.subList(from, Math.min(missing.size(), from + VECTOR_BATCH));
            List<String> texts = part.stream().map(m -> Concepts.vectorText(m.name(), m.description())).toList();
            EmbeddingGateway.Result vectors = StageVendor.call("linking the concepts of the book",
                    () -> embeddings.embed(new EmbeddingGateway.Call(space.vendor(), space.model(), texts,
                            EmbeddingGateway.Purpose.DOCUMENT,
                            CallContext.of("LINK_CONCEPT_VECTORS").forBook(bookId.value()))));
            result.embedCalls++;
            if (vectors.dimensions() != space.dimensions() || vectors.vectors().size() != part.size()) {
                throw new IllegalStateException("The concept vectors are not in the active embedding space");
            }
            context.fenced(t -> {
                for (int i = 0; i < part.size(); i++) {
                    t.update("""
                            INSERT INTO concept_embedding (concept_id, space_id, text_hash, embedding)
                            VALUES (?, ?, ?, CAST(? AS vector)) ON CONFLICT (concept_id, space_id) DO NOTHING""",
                            part.get(i).id(), space.id(), StageMemo.hash(texts.get(i)),
                            Concepts.literal(vectors.vectors().get(i)));
                }
                return null;
            });
        }
    }

    /** Names of the concepts, for a result line. */
    static String names(List<Draft> drafts, int shown) {
        return drafts.stream().limit(shown).map(Draft::name).collect(Collectors.joining(", "));
    }
}
