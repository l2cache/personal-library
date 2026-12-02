package com.personallibrary.knowledge.internal;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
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

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Concept canonicalisation: which concept of the library each concept name of a book is. A name that is the name or an
 * alias of a concept is that concept (no model). Every other name is a new concept for the library unless the decision
 * {@value #DECISION} says it is one of the {@link KnowledgeRules#SHORTLIST} concepts nearest to it in the embedding space
 * (vector of "name - description"); a name that has no concept near it is new without a question. What was decided for a
 * name of a book is kept in {@code book_concept_link} with a hash of the name and description, so a run that repeats asks
 * nothing. Names are decided in groups of {@link KnowledgeRules#MERGE_GROUP}; the concepts a group makes are among the
 * candidates of the next, so two names of one book that mean the same are found out.
 *
 * <p>Only concepts with a cosine similarity of at least {@link KnowledgeRules#SHORTLIST_FLOOR} are asked about, and the
 * decision accepts a merge at 0.75 (the decision file): a narrower, wider or merely related concept is not the same. A
 * name whose stored decision is stale (another prompt version or another text) is decided again, and an alias an earlier
 * decision made for it is removed when the new decision differs.
 *
 * <h2>Several books at once</h2>
 * The run of a book is two steps. {@link #decide} is the slow one (embeddings, the nearest concepts, the model) and
 * <b>writes nothing</b>: it decides against the concepts of the library as they are when it looks, and the concepts it
 * would make exist only in the {@link Plan} (with ids already chosen). The other is the commit, which the caller runs in
 * one transaction under the advisory lock {@link #COMMIT_LOCK} (tried, see {@link CommitLocks}): {@link #precheck} does the
 * work that grows with the new concepts before the lock, {@link #verify} looks at what the books that committed
 * meanwhile changed, {@link #write} writes the plan. What a commit can have changed is exactly what the plan did not see:
 * <ul>
 *   <li>a concept <i>created</i> since a name was compared (its {@code created_at} is after the name's look or last check: it is
 *       taken with {@code clock_timestamp()} under the lock, so the order of the timestamps is the order of the commits).
 *       A name for which it enters the shortlist is decided again with the shortlist as it is now;</li>
 *   <li>a name or alias that is now the name: the name is that concept, without a question;</li>
 *   <li>a concept a name was merged into, or was exactly, that is gone or no longer the first one of that name.</li>
 * </ul>
 * Those names are decided again outside the lock ({@link #redecide}; only they, and the names of the book that were
 * merged into a concept of this book that changed), and the commit is tried again. A book that commits second therefore
 * finds the concepts of the book that committed first, as it would if it had run after it.
 */
@Component
class ConceptLinker {

    static final String DECISION = "knowledge/merge-concepts";
    /** The advisory lock (first key) every commit of the stage takes, so that the commits are one after the other. */
    static final int COMMIT_LOCK = 0x0E7B;
    private static final int VECTOR_BATCH = 64;
    private static final int VECTORS_PER_RUN = 1_000;

    /** What a book names: {@code statement} is one thing it says of the concept (the context of the question). */
    record Draft(String norm, String name, String description, String statement) {
    }

    /** How a name became a concept. {@code REUSED}: an earlier run decided it and the decision is still valid. */
    enum How {
        REUSED, EXACT, MERGED, NEW, NEW_UNSURE;

        boolean makesConcept() {
            return this == NEW || this == NEW_UNSURE;
        }
    }

    /**
     * What a name of the book became. {@code concept} is the concept it is; for a name that makes a concept it is the id
     * the concept will have ({@code newId}, kept when the name is decided again, so that names merged into it stay valid).
     */
    static final class Entry {
        final int index;
        final Draft draft;
        final String hash;
        /** Decided under another prompt or text: only a concept of that very name counts as exact, not an alias. */
        final boolean stale;
        /** The names are decided in groups of {@link KnowledgeRules#MERGE_GROUP}; a group sees the concepts made by earlier ones. */
        final int group;
        How how;
        UUID concept;
        UUID newId;
        Double confidence;
        String shortlist = "[]";
        UUID callId;
        float[] vector;
        List<Candidate> candidates = List.of();
        /** The concepts created after this instant (the newest the look could see) were not seen by the decision. */
        OffsetDateTime looked;
        /** The concepts created up to this instant have been compared with the name's shortlist (the look, then each check). */
        OffsetDateTime checked;

        Entry(int index, Draft draft, String hash, boolean stale, int group) {
            this.index = index;
            this.draft = draft;
            this.hash = hash;
            this.stale = stale;
            this.group = group;
        }

        private void clear() {
            how = null;
            concept = null;
            confidence = null;
            shortlist = "[]";
            callId = null;
        }
    }

    /** What a link run decided, and the counters of its result line. */
    static final class Plan {
        final EmbeddingSpace space;
        final BookId book;
        final String bookTitle;
        final String authors;
        final List<Entry> entries = new ArrayList<>();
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
        /** Commit rounds that found something the other books changed, and the names decided again because of it. */
        int rechecks;
        int redecided;
        /** How long the commit held the lock (the check and the writes of the concepts, mentions and relations), in ms. */
        long lockMillis;

        Plan(EmbeddingSpace space, BookId book, String bookTitle, String authors) {
            this.space = space;
            this.book = book;
            this.bookTitle = bookTitle;
            this.authors = authors;
        }

        /** The concept of each linked name (after the commit). */
        Map<String, UUID> concepts() {
            Map<String, UUID> concepts = new LinkedHashMap<>();
            for (Entry e : entries) {
                if (e.how != null) {
                    concepts.put(e.draft.norm(), e.concept);
                }
            }
            return concepts;
        }
    }

    private final JdbcClient jdbc;
    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway embeddings;
    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final JsonMapper json;
    private final JdbcTemplate template;
    private final ReentrantLock vectorsLock = new ReentrantLock();

    ConceptLinker(JdbcClient jdbc, JdbcTemplate template, EmbeddingSpaces spaces, EmbeddingGateway embeddings,
            ClassificationGateway classification, PromptRepository prompts, JsonMapper json) {
        this.jdbc = jdbc;
        this.template = template;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.classification = classification;
        this.prompts = prompts;
        this.json = json;
    }

    record Candidate(UUID id, String key, String name, String description, double cos) {
    }

    /** A concept some name was not compared with: created after it looked. */
    record Newer(UUID id, OffsetDateTime createdAt, float[] vector) {
    }

    // ------------------------------------------------------------------------------------------------ deciding

    /** Decides every name of the book against the library as it is now; writes nothing but missing concept vectors. */
    Plan decide(StageContext context, BookId bookId, String bookTitle, String authors, List<Draft> drafts) {
        EmbeddingSpace space = spaces.active();
        Plan plan = new Plan(space, bookId, bookTitle, authors);
        ensureVectors(context, space, bookId, plan);
        record Existing(UUID conceptId, String hash) {
        }
        Map<String, Existing> links = new HashMap<>();
        jdbc.sql("SELECT normalized_name, concept_id, input_hash FROM book_concept_link WHERE book_id = :id")
                .param("id", bookId.value()).query((rs, n) -> {
                    links.put(rs.getString(1), new Existing(rs.getObject(2, UUID.class), rs.getString(3)));
                    return 0;
                }).list();
        String promptVersion = Integer.toString(prompts.get(DECISION).version());
        List<Entry> pending = new ArrayList<>();
        int asking = 0;
        for (Draft draft : drafts) {
            String hash = StageMemo.hash("LINK", Integer.toString(KnowledgeRules.LINK_VERSION), promptVersion,
                    draft.name(), draft.description());
            Existing known = links.get(draft.norm());
            boolean stale = known != null && !known.hash().equals(hash);
            Entry e = new Entry(plan.entries.size(), draft, hash, stale, asking / KnowledgeRules.MERGE_GROUP);
            plan.entries.add(e);
            if (known != null && !stale) {
                e.how = How.REUSED;
                e.concept = known.conceptId();
                continue;
            }
            // a name decided before under another prompt or text is decided again: an alias an earlier decision made is not
            // taken as the answer (only a concept of that very name is)
            UUID exact = exact(draft.norm(), stale);
            if (exact != null) {
                e.how = How.EXACT;
                e.concept = exact;
                continue;
            }
            pending.add(e);
            asking++;
        }
        for (int from = 0; from < pending.size(); from += KnowledgeRules.MERGE_GROUP) {
            context.checkActive();
            decideGroup(context, plan, pending.subList(from, Math.min(pending.size(), from + KnowledgeRules.MERGE_GROUP)));
        }
        return plan;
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

    /** The newest creation instant of the library's concepts: everything created at or after it may be unseen. */
    private OffsetDateTime lookMarker() {
        OffsetDateTime newest = jdbc.sql("SELECT max(created_at) FROM concept").query(OffsetDateTime.class).optional()
                .orElse(null);
        return newest == null ? OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC) : newest;
    }

    /**
     * Decides a group of names of one book: their vectors (kept when they have them), the nearest concepts of the library
     * and the concepts that earlier groups of this book make, one call of the decision, and the answer for each name.
     */
    private void decideGroup(StageContext context, Plan plan, List<Entry> group) {
        List<Entry> unembedded = group.stream().filter(e -> e.vector == null).toList();
        if (!unembedded.isEmpty()) {
            EmbeddingGateway.Result vectors = StageVendor.call("linking the concepts of the book",
                    () -> embeddings.embed(new EmbeddingGateway.Call(plan.space.vendor(), plan.space.model(),
                            unembedded.stream().map(e -> Concepts.vectorText(e.draft.name(), e.draft.description()))
                                    .toList(), EmbeddingGateway.Purpose.DOCUMENT,
                            CallContext.of("LINK_CONCEPT_VECTORS").forBook(plan.book.value()))));
            plan.embedCalls++;
            if (vectors.dimensions() != plan.space.dimensions() || vectors.vectors().size() != unembedded.size()) {
                throw new IllegalStateException("The concept vectors are not in the active embedding space ("
                        + vectors.dimensions() + " dimensions, " + plan.space.dimensions() + " expected)");
            }
            for (int i = 0; i < unembedded.size(); i++) {
                unembedded.get(i).vector = vectors.vectors().get(i);
            }
        }
        int firstGroup = group.get(0).group;
        List<Entry> own = plan.entries.stream().filter(e -> e.group < firstGroup && e.how != null
                && e.how.makesConcept()).toList();
        OffsetDateTime looked = lookMarker();
        for (Entry e : group) {
            e.looked = looked;
            e.checked = looked;
            e.candidates = nearest(plan.space, e.vector, own);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Entry e : group) {
            if (e.candidates.isEmpty()) {
                continue;
            }
            List<Map<String, Object>> candidates = new ArrayList<>();
            for (Candidate c : e.candidates) {
                candidates.add(Map.of("key", c.key(), "name", c.name(), "description",
                        c.description() == null ? "" : c.description()));
            }
            items.add(Map.of("key", e.draft.norm(), "name", e.draft.name(), "description", e.draft.description(),
                    "statement", e.draft.statement(), "candidates", candidates));
        }
        DecisionOutcome outcome = null;
        if (!items.isEmpty()) {
            Map<String, Object> variables = Map.of("boundary", "b" + UuidV7.generate().toString().replace("-", "")
                    .substring(20), "bookTitle", plan.bookTitle, "authors", plan.authors, "concepts", items);
            outcome = StageVendor.call("linking the concepts of the book", () -> classification.decide(
                    DecisionCall.of(DECISION, variables, CallContext.of("LINK_CONCEPTS").forBook(plan.book.value()))));
            plan.calls += Math.max(1, outcome.callIds().size());
        }
        for (Entry e : group) {
            e.clear();
            How how = How.NEW;
            UUID target = null;
            if (!e.candidates.isEmpty()) {
                DecisionAnswer answer = outcome.answer("same-as", e.draft.norm());
                e.callId = outcome.callId();
                if (!(answer instanceof DecisionAnswer.Choice choice)) {
                    // the model failed or refused: that is not "not sure". The name is left out of the graph and asked
                    // about again on the next run (a concept made now would be found by name and never asked about)
                    plan.failed++;
                    plan.problem = answer == null ? "no answer" : answer.problem();
                    e.callId = null;
                    continue;
                }
                e.confidence = choice.confidence();
                Candidate chosen = e.candidates.stream().filter(c -> c.key().equals(choice.option())).findFirst()
                        .orElse(null);
                if (chosen != null && choice.accepted()) {
                    target = chosen.id();
                    how = How.MERGED;
                } else if (chosen != null) {
                    how = How.NEW_UNSURE; // the decision leaned to a concept but was not sure enough
                }
            }
            e.shortlist = json.writeValueAsString(e.candidates.stream().map(Candidate::name).toList());
            e.how = how;
            if (how.makesConcept()) {
                if (e.newId == null) {
                    e.newId = UuidV7.generate();
                }
                e.concept = e.newId;
            } else {
                e.concept = target;
            }
        }
    }

    /**
     * The concepts nearest to the vector, closest first, at most the shortlist, keyed C1, C2, ...: those of the library
     * in the space and those that {@code own} (names of this book that make a concept) will be.
     */
    private List<Candidate> nearest(EmbeddingSpace space, float[] vector, List<Entry> own) {
        String d = Integer.toString(space.dimensions());
        List<Candidate> found = new ArrayList<>(jdbc.sql("SELECT c.id, c.name, c.description, 1 - (ce.embedding::vector("
                + d + ") <=> CAST(:q AS vector(" + d + "))) AS cos FROM concept_embedding ce JOIN concept c ON c.id ="
                + " ce.concept_id WHERE ce.space_id = :space ORDER BY ce.embedding::vector(" + d + ") <=> CAST(:q AS"
                + " vector(" + d + ")), c.id LIMIT :limit").param("q", Concepts.literal(vector))
                .param("space", space.id()).param("limit", KnowledgeRules.SHORTLIST)
                .query((rs, n) -> new Candidate(rs.getObject(1, UUID.class), null, rs.getString(2), rs.getString(3),
                        rs.getDouble(4))).list());
        for (Entry e : own) {
            found.add(new Candidate(e.concept, null, e.draft.name(), e.draft.description(), cosine(vector, e.vector)));
        }
        return keyed(found);
    }

    /** The best of the candidates by cosine (ties: lower id), at or above the floor, at most the shortlist, keyed. */
    private static List<Candidate> keyed(List<Candidate> found) {
        List<Candidate> best = found.stream().filter(c -> c.cos() >= KnowledgeRules.SHORTLIST_FLOOR)
                .sorted(Comparator.comparingDouble(Candidate::cos).reversed().thenComparing(Candidate::id))
                .limit(KnowledgeRules.SHORTLIST).toList();
        List<Candidate> keyed = new ArrayList<>();
        for (int i = 0; i < best.size(); i++) {
            Candidate c = best.get(i);
            keyed.add(new Candidate(c.id(), "C" + (i + 1), c.name(), c.description(), c.cos()));
        }
        return keyed;
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            na += (double) a[i] * a[i];
            nb += (double) b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
    }

    // ------------------------------------------------------------------------------------------------ the commit

    /**
     * {@link #verify} without the commit lock, on a connection of its own: the work that grows with the concepts created
     * since the names were decided is done here, so that under the lock only the concepts created since this check are
     * compared. Its answer is a hint (the commit looks again); the instants it advances are only compared with.
     */
    Set<Integer> precheck(Plan plan) {
        return verify(template, plan);
    }

    /**
     * Looks, under the commit lock, at what the plan did not see, and returns the names that must be decided again (the
     * {@link Entry#index}es; empty: the plan can be written). Writes nothing. A name that stays reused takes the concept
     * its link has now (another book's decision may have moved it).
     */
    Set<Integer> verify(JdbcTemplate t, Plan plan) {
        Set<Integer> again = new TreeSet<>();
        List<Entry> checked = plan.entries.stream().filter(e -> e.how != null).toList();
        // the name now: a concept that has the name or an alias of it
        Map<String, UUID> exactNow = exactMany(t, checked.stream().filter(e -> e.how != How.REUSED).toList());
        Set<UUID> own = plan.entries.stream().filter(e -> e.how != null && e.how.makesConcept()).map(e -> e.newId)
                .collect(Collectors.toSet());
        Set<UUID> targets = checked.stream().filter(e -> e.how == How.MERGED && !own.contains(e.concept))
                .map(e -> e.concept).collect(Collectors.toSet());
        Set<UUID> alive = ids(t, targets);
        for (Entry e : checked) {
            UUID now = exactNow.get(e.draft.norm());
            switch (e.how) {
                case REUSED -> {
                }
                case EXACT -> {
                    if (!Objects.equals(now, e.concept)) {
                        again.add(e.index);
                    }
                }
                case MERGED -> {
                    if (now != null || !own.contains(e.concept) && !alive.contains(e.concept)) {
                        again.add(e.index);
                    }
                }
                default -> {
                    if (now != null) {
                        again.add(e.index);
                    }
                }
            }
        }
        // the links an earlier run made, which another book's decision may have moved or removed
        Map<String, UUID> linked = new HashMap<>();
        List<String> reused = checked.stream().filter(e -> e.how == How.REUSED).map(e -> e.draft.norm()).toList();
        if (!reused.isEmpty()) {
            t.query("SELECT normalized_name, concept_id FROM book_concept_link WHERE book_id = ? AND normalized_name"
                    + " = ANY (?)", ps -> {
                        ps.setObject(1, plan.book.value());
                        ps.setArray(2, ps.getConnection().createArrayOf("text", reused.toArray()));
                    }, rs -> {
                        linked.put(rs.getString(1), rs.getObject(2, UUID.class));
                    });
        }
        for (Entry e : checked) {
            if (e.how == How.REUSED) {
                UUID current = linked.get(e.draft.norm());
                if (current == null) {
                    again.add(e.index);
                } else {
                    e.concept = current;
                }
            }
        }
        // the concepts created since the names were compared with them (the look, or the last check)
        List<Entry> asked = checked.stream().filter(e -> e.how.makesConcept() || e.how == How.MERGED).toList();
        if (!asked.isEmpty()) {
            OffsetDateTime upTo = newestCreation(t);
            OffsetDateTime since = asked.stream().map(e -> e.checked).min(Comparator.naturalOrder()).orElseThrow();
            List<Newer> newer = newerThan(t, plan.space, since);
            for (Entry e : asked) {
                if (!again.contains(e.index) && changes(e, newer)) {
                    again.add(e.index);
                } else {
                    e.checked = upTo;
                }
            }
        }
        return again;
    }

    /** Whether one of the concepts created since the name was compared enters its shortlist. */
    static boolean changes(Entry e, List<Newer> newer) {
        List<Candidate> now = new ArrayList<>(e.candidates);
        Set<UUID> had = e.candidates.stream().map(Candidate::id).collect(Collectors.toSet());
        boolean any = false;
        for (Newer n : newer) {
            if (n.createdAt().isAfter(e.checked) && !had.contains(n.id())) {
                double cos = cosine(e.vector, n.vector());
                if (cos >= KnowledgeRules.SHORTLIST_FLOOR) {
                    now.add(new Candidate(n.id(), null, null, null, cos));
                    any = true;
                }
            }
        }
        if (!any) {
            return false;
        }
        Set<UUID> after = keyed(now).stream().map(Candidate::id).collect(Collectors.toSet());
        return !after.equals(had);
    }

    private static OffsetDateTime newestCreation(JdbcTemplate t) {
        OffsetDateTime newest = t.queryForObject("SELECT max(created_at) FROM concept", OffsetDateTime.class);
        return newest == null ? OffsetDateTime.of(1970, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC) : newest;
    }

    private List<Newer> newerThan(JdbcTemplate t, EmbeddingSpace space, OffsetDateTime since) {
        List<Newer> newer = new ArrayList<>();
        t.query("SELECT c.id, c.created_at, ce.embedding::real[] FROM concept c JOIN concept_embedding ce ON ce.concept_id"
                + " = c.id AND ce.space_id = ? WHERE c.created_at > ?", ps -> {
                    ps.setInt(1, space.id());
                    ps.setObject(2, since);
                }, rs -> {
                    newer.add(new Newer(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class),
                            floats(rs.getArray(3))));
                });
        return newer;
    }

    private static float[] floats(java.sql.Array array) throws java.sql.SQLException {
        Object[] values = (Object[]) array.getArray();
        float[] vector = new float[values.length];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = ((Number) values[i]).floatValue();
        }
        return vector;
    }

    private static Set<UUID> ids(JdbcTemplate t, Set<UUID> wanted) {
        Set<UUID> found = new HashSet<>();
        if (!wanted.isEmpty()) {
            t.query("SELECT id FROM concept WHERE id = ANY (?)", ps -> ps.setArray(1,
                    ps.getConnection().createArrayOf("uuid", wanted.toArray())), rs -> {
                        found.add(rs.getObject(1, UUID.class));
                    });
        }
        return found;
    }

    /** {@link #exact} of many names in one statement. */
    private static Map<String, UUID> exactMany(JdbcTemplate t, List<Entry> entries) {
        Map<String, UUID> found = new HashMap<>();
        if (entries.isEmpty()) {
            return found;
        }
        t.query("""
                SELECT n.norm, (SELECT id FROM (
                    SELECT id, created_at FROM concept WHERE normalized_name = n.norm
                    UNION ALL
                    SELECT c.id, c.created_at FROM concept_alias a JOIN concept c ON c.id = a.concept_id
                    WHERE a.normalized_alias = n.norm AND NOT n.own) m ORDER BY created_at, id LIMIT 1)
                FROM unnest(?::text[], ?::boolean[]) AS n(norm, own)""", ps -> {
                    ps.setArray(1, ps.getConnection().createArrayOf("text",
                            entries.stream().map(e -> e.draft.norm()).toArray()));
                    ps.setArray(2, ps.getConnection().createArrayOf("boolean",
                            entries.stream().map(e -> e.stale).toArray()));
                }, rs -> {
                    UUID id = rs.getObject(2, UUID.class);
                    if (id != null) {
                        found.put(rs.getString(1), id);
                    }
                });
        return found;
    }

    /**
     * Decides again the names {@code again} (and, in later groups, the names that depend on what changed): a name that is
     * a concept now is that concept without a question; the others get the shortlist as it is now, with the concepts the
     * earlier groups of this book make. Writes nothing.
     */
    void redecide(StageContext context, Plan plan, Set<Integer> again) {
        plan.rechecks++;
        Set<Integer> redo = new TreeSet<>(again);
        int last = plan.entries.stream().mapToInt(e -> e.group).max().orElse(0);
        // concepts this book newly makes while deciding again: names of later groups that they come near are decided again
        List<Entry> madeNow = new ArrayList<>();
        for (int g = 0; g <= last; g++) {
            int group = g;
            List<Entry> inGroup = plan.entries.stream().filter(e -> e.group == group).toList();
            for (Entry e : inGroup) {
                if (!redo.contains(e.index) && e.how != null && (e.how.makesConcept() || e.how == How.MERGED)
                        && madeNow.stream().anyMatch(m -> m.group < e.group && cosine(e.vector, m.vector)
                                >= KnowledgeRules.SHORTLIST_FLOOR && e.candidates.stream()
                                        .noneMatch(c -> c.id().equals(m.newId)))) {
                    redo.add(e.index);
                }
            }
            List<Entry> todo = inGroup.stream().filter(e -> redo.contains(e.index)).toList();
            if (todo.isEmpty()) {
                continue;
            }
            context.checkActive();
            plan.redecided += todo.size();
            List<Entry> toAsk = new ArrayList<>();
            for (Entry e : todo) {
                How before = e.how;
                UUID madeBefore = before != null && before.makesConcept() ? e.concept : null;
                UUID exact = exact(e.draft.norm(), e.stale);
                if (exact != null) {
                    e.clear();
                    e.how = How.EXACT;
                    e.concept = exact;
                } else {
                    toAsk.add(e);
                    continue;
                }
                release(plan, madeBefore, redo);
            }
            if (!toAsk.isEmpty()) {
                Map<Entry, UUID> madeBefore = new HashMap<>();
                toAsk.forEach(e -> madeBefore.put(e, e.how != null && e.how.makesConcept() ? e.concept : null));
                decideGroup(context, plan, toAsk);
                for (Entry e : toAsk) {
                    UUID before = madeBefore.get(e);
                    if (before != null && (e.how == null || !e.how.makesConcept())) {
                        release(plan, before, redo);
                    } else if (before == null && e.how != null && e.how.makesConcept()) {
                        madeNow.add(e);
                    }
                }
            }
        }
    }

    /** A concept this book was to make is not made: the names that were merged into it are decided again. */
    private static void release(Plan plan, UUID concept, Set<Integer> redo) {
        if (concept == null) {
            return;
        }
        for (Entry e : plan.entries) {
            if (e.how == How.MERGED && concept.equals(e.concept)) {
                redo.add(e.index);
            }
        }
    }

    /**
     * Writes the plan in the transaction {@code t}, which holds the commit lock and has been verified: the concepts the
     * names make, their vectors, the aliases, and the link of every name that was decided now. Sets the counters.
     */
    void write(JdbcTemplate t, Plan plan) {
        plan.exact = 0;
        plan.mergedWithOthers = 0;
        plan.mergedWithThisBook = 0;
        plan.created = 0;
        plan.unsure = 0;
        plan.reused = 0;
        Set<UUID> made = new HashSet<>();
        for (Entry e : plan.entries) {
            if (e.how == null) {
                continue;
            }
            switch (e.how) {
                case REUSED -> plan.reused++;
                case EXACT -> {
                    saveLink(t, plan.book, e, "EXACT");
                    plan.exact++;
                }
                case MERGED -> saveLinkAndAlias(t, plan.book, e);
                default -> {
                    int inserted = t.update("""
                            INSERT INTO concept (id, name, normalized_name, description, created_at)
                            VALUES (?, ?, ?, ?, clock_timestamp()) ON CONFLICT (normalized_name) DO NOTHING""",
                            e.concept, e.draft.name(), e.draft.norm(),
                            e.draft.description().isBlank() ? null : e.draft.description());
                    if (inserted == 0) {
                        // the lock and the check make this impossible; failing makes the engine run the stage again
                        throw new IllegalStateException("The concept '" + e.draft.norm() + "' exists although the"
                                + " check found none");
                    }
                    t.update("""
                            INSERT INTO concept_embedding (concept_id, space_id, text_hash, embedding)
                            VALUES (?, ?, ?, CAST(? AS vector))""", e.concept, plan.space.id(),
                            StageMemo.hash(Concepts.vectorText(e.draft.name(), e.draft.description())),
                            Concepts.literal(e.vector));
                    made.add(e.concept);
                    saveLinkAndAlias(t, plan.book, e);
                    plan.created++;
                    if (e.how == How.NEW_UNSURE) {
                        plan.unsure++;
                    }
                }
            }
        }
        for (Entry e : plan.entries) {
            if (e.how == How.MERGED) {
                if (!made.contains(e.concept) && ofOtherBooks(t, plan.book, e.concept)) {
                    plan.mergedWithOthers++;
                } else {
                    plan.mergedWithThisBook++;
                }
            }
        }
    }

    /** Whether a book other than this one has the concept (it is linked to one of its names). */
    private static boolean ofOtherBooks(JdbcTemplate t, BookId bookId, UUID concept) {
        return Boolean.TRUE.equals(t.queryForObject("SELECT EXISTS (SELECT 1 FROM book_concept_link WHERE concept_id = ?"
                + " AND book_id <> ?)", Boolean.class, concept, bookId.value()));
    }

    private static void saveLinkAndAlias(JdbcTemplate t, BookId bookId, Entry e) {
        UUID concept = e.concept;
        // an alias an earlier decision made for this name to another concept is no longer true
        List<UUID> lost = t.queryForList("""
                DELETE FROM concept_alias WHERE normalized_alias = ? AND concept_id <> ? RETURNING concept_id""",
                UUID.class, e.draft.norm(), concept);
        // a name is one concept: the other books that were linked to it through that alias follow the new decision
        // (their mentions too, when the name is all they have in that concept; otherwise their next run of the stage
        // writes the mentions from the links)
        for (UUID old : lost) {
            t.update("""
                    UPDATE concept_mention SET concept_id = ? WHERE concept_id = ? AND book_id IN (
                        SELECT l.book_id FROM book_concept_link l WHERE l.concept_id = ? AND l.normalized_name = ?
                          AND l.book_id <> ? AND NOT EXISTS (SELECT 1 FROM book_concept_link o
                              WHERE o.book_id = l.book_id AND o.concept_id = l.concept_id
                                AND o.normalized_name <> l.normalized_name))""", concept, old, old, e.draft.norm(),
                    bookId.value());
            t.update("""
                    UPDATE book_concept_link SET concept_id = ?, how = CASE WHEN EXISTS (SELECT 1 FROM concept
                        WHERE id = ? AND normalized_name = ?) THEN 'EXACT' ELSE 'MERGED' END
                    WHERE normalized_name = ? AND concept_id = ? AND book_id <> ?""", concept, concept,
                    e.draft.norm(), e.draft.norm(), old, bookId.value());
        }
        t.update("""
                INSERT INTO concept_alias (concept_id, alias, normalized_alias)
                SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM concept WHERE id = ? AND normalized_name = ?)
                ON CONFLICT DO NOTHING""", concept, e.draft.name(), e.draft.norm(), concept, e.draft.norm());
        saveLink(t, bookId, e, e.how.name());
    }

    private static void saveLink(JdbcTemplate t, BookId bookId, Entry e, String how) {
        t.update("""
                INSERT INTO book_concept_link (book_id, normalized_name, name, concept_id, how, confidence, input_hash,
                    shortlist, llm_call_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                ON CONFLICT (book_id, normalized_name) DO UPDATE SET name = EXCLUDED.name,
                    concept_id = EXCLUDED.concept_id, how = EXCLUDED.how, confidence = EXCLUDED.confidence,
                    input_hash = EXCLUDED.input_hash, shortlist = EXCLUDED.shortlist,
                    llm_call_id = EXCLUDED.llm_call_id, created_at = now()""", bookId.value(), e.draft.norm(),
                e.draft.name(), e.concept, how, e.confidence, e.hash, e.shortlist, e.callId);
    }

    // ------------------------------------------------------------------------------------------------ vectors

    /**
     * Makes the vectors the concepts of the library lack in the space (a space that became active since). One book at a
     * time: the books that wait would make the same vectors.
     */
    private void ensureVectors(StageContext context, EmbeddingSpace space, BookId bookId, Plan plan) {
        record Missing(UUID id, String name, String description) {
        }
        lockVectors(context);
        try {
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
                plan.embedCalls++;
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
        } finally {
            vectorsLock.unlock();
        }
    }

    /** Waits for the turn of making vectors; a run that is cancelled meanwhile stops waiting. */
    private void lockVectors(StageContext context) {
        try {
            while (!vectorsLock.tryLock(200, TimeUnit.MILLISECONDS)) {
                context.checkActive();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            context.checkActive();
            throw new IllegalStateException("Interrupted while waiting to make concept vectors", e);
        }
    }

    /** Names of the concepts, for a result line. */
    static String names(List<Draft> drafts, int shown) {
        return drafts.stream().limit(shown).map(Draft::name).collect(Collectors.joining(", "));
    }
}
