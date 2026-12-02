package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.conversation.GroundedEvidence;
import com.personallibrary.conversation.ModelSelection;
import com.personallibrary.discovery.DiscoveryRun;
import com.personallibrary.discovery.DiscoveryRun.ConceptPlace;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.MatchedConcept;
import com.personallibrary.discovery.DiscoveryRun.PrerequisiteStep;
import com.personallibrary.discovery.DiscoveryRun.PrerequisitesResult;
import com.personallibrary.knowledge.ConceptMatcher;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import com.personallibrary.shared.SafeText;

/**
 * What to understand before a difficult topic: the concepts the topic is matched to, the concepts the authors of the ready
 * books state as {@code PREREQUISITE_OF} them (and of those, up to {@value #MAX_DEPTH} levels), and, from the passages the
 * relations rest on, a short explanation of each. The list of prerequisites is the knowledge graph's; the model only
 * explains them, in strict grounding, and an explanation its passages do not support is shown marked.
 */
@Component
class PrerequisitesFinder {

    static final int MAX_DEPTH = 3;
    static final int MAX_STEPS = 20;
    static final int MAX_TARGETS = 3;
    static final int MAX_MATCHES = 6;
    static final int PASSAGES_PER_STEP = 3;
    static final int MAX_EXPLANATION_CHARS = 600;
    static final String PROMPT = "discovery/prerequisites";

    private final DiscoveryLibrary library;
    private final ConceptMatcher matcher;
    private final Evidence evidence;
    private final Places places;
    private final ScopeResolver scopes;
    private final PassageRetriever retriever;
    private final Synthesis synthesis;
    private final GroundedEvidence grounding;
    private final DiscoveryRuns runs;
    private final PromptRepository prompts;
    private final JdbcClient jdbc;

    PrerequisitesFinder(DiscoveryLibrary library, ConceptMatcher matcher, Evidence evidence, Places places,
            ScopeResolver scopes, PassageRetriever retriever, Synthesis synthesis, GroundedEvidence grounding,
            DiscoveryRuns runs, PromptRepository prompts, JdbcClient jdbc) {
        this.library = library;
        this.matcher = matcher;
        this.evidence = evidence;
        this.places = places;
        this.scopes = scopes;
        this.retriever = retriever;
        this.synthesis = synthesis;
        this.grounding = grounding;
        this.runs = runs;
        this.prompts = prompts;
        this.jdbc = jdbc;
    }

    record Input(String topic, ModelSelection model) {
    }

    /** One prerequisite as the graph has it: the nearest relation that leads to it, the books that state it, their chunks. */
    private static final class Edge {
        final UUID concept;
        final String name;
        final int depth;
        final UUID requiredFor;
        final String requiredForName;
        final Set<UUID> books = new LinkedHashSet<>();
        final Set<UUID> chunks = new LinkedHashSet<>();

        Edge(UUID concept, String name, int depth, UUID requiredFor, String requiredForName) {
            this.concept = concept;
            this.name = name;
            this.depth = depth;
            this.requiredFor = requiredFor;
            this.requiredForName = requiredForName;
        }
    }

    DiscoveryRun find(String topic, ModelSelection model) {
        CallContext context = CallContext.of("DISCOVERY_PREREQUISITES");
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        List<DiscoveryNote> notes = new ArrayList<>(snapshot.notes());
        UUID id = runs.newId();
        Input input = new Input(topic, model);
        if (snapshot.ready().isEmpty()) {
            return store(id, input, snapshot, notes, empty(topic, List.of(), "NONE", null), List.of(), List.of(), Map.of(),
                    context);
        }
        List<UUID> ready = snapshot.readyIds();
        ConceptMatcher.Matches found = matcher.match(topic, MAX_MATCHES, context);
        if (found.vectorProblem() != null) {
            notes.add(new DiscoveryNote("CONCEPTS_BY_NAME_ONLY", "Concepts near in meaning could not be searched ("
                    + found.vectorProblem() + "); only concepts whose name occurs in the topic were used."));
        }
        List<MatchedConcept> described = Evidence.describe(found.matches(), evidence.mentions(found.matches(), ready));
        List<MatchedConcept> targets = described.stream().limit(MAX_TARGETS).toList();
        if (targets.isEmpty()) {
            int concepts = jdbc.sql("SELECT count(DISTINCT m.concept_id) FROM concept_mention m WHERE m.book_id = ANY (:b)")
                    .param("b", ready.toArray(UUID[]::new)).query(Integer.class).single();
            notes.add(new DiscoveryNote("NO_CONCEPT_MATCH", "No concept of the " + snapshot.ready().size() + " ready books"
                    + " matches \"" + topic + "\" (the knowledge graph holds " + concepts + " concepts of them), so the"
                    + " graph cannot say what to understand first. \"Find a starting point\" searches the passages for the"
                    + " topic instead."));
            return store(id, input, snapshot, notes, empty(topic, List.of(), "NONE", null), List.of(), List.of(), Map.of(),
                    context);
        }

        List<Edge> edges = prerequisites(targets, ready);
        List<ConceptPlace> targetPlaces = new ArrayList<>();
        for (MatchedConcept t : targets) {
            places.of(t.id(), snapshot.byId(), 1, 3).forEach(p -> {
                if (targetPlaces.size() < 3) {
                    targetPlaces.add(p);
                }
            });
        }
        if (edges.isEmpty()) {
            notes.add(new DiscoveryNote("NO_PREREQUISITE_RELATIONS", "None of the " + snapshot.ready().size() + " ready books"
                    + " states what must be understood before " + String.join(", ", targets.stream().map(MatchedConcept::name)
                    .toList()) + ". The books that explain it are listed so that you can start there."));
            return store(id, input, snapshot, notes, new PrerequisitesResult(topic, targets, List.of(), targetPlaces, null,
                    List.of(), "NONE", "NONE", null, "NONE"), List.of(), List.of(), Map.of(), context);
        }
        if (edges.size() >= MAX_STEPS) {
            notes.add(new DiscoveryNote("PREREQUISITES_LIMITED", "The graph has more prerequisites than the " + MAX_STEPS
                    + " nearest shown."));
        }

        // the passages each prerequisite rests on
        ScopeResolution resolution = scopes.resolve(Evidence.scopeOf(ready));
        Map<Edge, List<FoundPassage>> stepPassages = new LinkedHashMap<>();
        if (resolution.usable()) {
            Map<Edge, List<UUID>> chunkIds = new LinkedHashMap<>();
            Set<UUID> all = new LinkedHashSet<>();
            for (Edge e : edges) {
                List<UUID> chunks = new ArrayList<>(e.chunks);
                UUID defining = definingChunk(e.concept, ready);
                if (defining != null && !chunks.contains(defining)) {
                    chunks.add(defining);
                }
                chunkIds.put(e, chunks.subList(0, Math.min(PASSAGES_PER_STEP, chunks.size())));
                all.addAll(chunkIds.get(e));
            }
            List<FoundPassage> read = all.isEmpty() ? List.of() : retriever.readChunks(resolution, new ArrayList<>(all));
            for (Map.Entry<Edge, List<UUID>> entry : chunkIds.entrySet()) {
                List<FoundPassage> own = new ArrayList<>();
                for (FoundPassage p : read) {
                    if (p.chunkIds().stream().anyMatch(entry.getValue()::contains) && !own.contains(p)) {
                        own.add(p);
                    }
                }
                stepPassages.put(entry.getKey(), own);
            }
        } else {
            notes.add(new DiscoveryNote("SCOPE_UNUSABLE", "The passages the relations rest on could not be read"
                    + (resolution.problem() == null ? "" : ": " + resolution.problem().message()) + "."));
        }

        // label the passages in the order of the steps
        Map<FoundPassage, String> labelOf = new LinkedHashMap<>();
        List<GroundedEvidence.Passage> passages = new ArrayList<>();
        Map<Edge, List<String>> stepLabels = new LinkedHashMap<>();
        for (Edge e : edges) {
            List<String> labels = new ArrayList<>();
            for (FoundPassage p : stepPassages.getOrDefault(e, List.of())) {
                String label = labelOf.get(p);
                if (label == null) {
                    label = "P" + (passages.size() + 1);
                    labelOf.put(p, label);
                    passages.add(new GroundedEvidence.Passage(label, p));
                }
                labels.add(label);
            }
            stepLabels.put(e, labels);
        }

        Map<String, Integer> versions = new LinkedHashMap<>();
        Map<String, JsonNode> explained = new LinkedHashMap<>();
        String overview = null;
        List<String> overviewLabels = List.of();
        String problem = null;
        String state = "NONE";
        boolean anyPassage = stepLabels.values().stream().anyMatch(l -> !l.isEmpty());
        // an order of learning exists between two or more steps, and the model is given only the steps that have passages
        boolean askOrder = stepLabels.values().stream().filter(l -> !l.isEmpty()).count() > 1;
        if (anyPassage) {
            versions.put(PROMPT, prompts.get(PROMPT).version());
            versions.put("answer/claim-support", prompts.get("answer/claim-support").version());
            Map<String, Object> variables = variables(topic, targets, edges, stepLabels, passages, snapshot, askOrder);
            Synthesis.Generated generated = synthesis.generate(PROMPT, variables, grounding.override(model, PROMPT),
                    context);
            if (generated.ok()) {
                state = "DONE";
                JsonNode root = generated.json();
                Set<String> allLabels = new LinkedHashSet<>(labelOf.values());
                if (askOrder && root.path("overview").isString() && !root.path("overview").asString().isBlank()) {
                    overview = clean(root.path("overview").asString());
                    overviewLabels = validLabels(root.path("overviewLabels"), allLabels);
                    if (overviewLabels.isEmpty()) {
                        overview = null; // an overview without a passage is not a statement the books support
                    }
                }
                for (JsonNode step : root.path("steps")) {
                    explained.putIfAbsent(step.path("id").asString(""), step);
                }
            } else {
                state = "UNAVAILABLE";
                problem = generated.problem();
                notes.add(new DiscoveryNote("SYNTHESIS_UNAVAILABLE", "The explanations could not be written ("
                        + generated.problem() + "); the prerequisites below are the graph's, without explanation."));
            }
        } else if (resolution.usable()) {
            notes.add(new DiscoveryNote("NO_PASSAGES_FOR_PREREQUISITES", "The passages the relations rest on are not in the"
                    + " books' current text, so nothing could be explained; the prerequisites are the graph's."));
        }

        // the statements, their check and their citations
        List<GroundedEvidence.Claim> claims = new ArrayList<>();
        List<GroundedEvidence.Cited> cited = new ArrayList<>();
        Map<String, List<Integer>> ordinals = new LinkedHashMap<>();
        Map<String, String> texts = new LinkedHashMap<>();
        Map<String, List<String>> usedLabels = new LinkedHashMap<>();
        if (overview != null) {
            texts.put("overview", overview);
            usedLabels.put("overview", overviewLabels);
        }
        int n = 0;
        Map<Edge, String> keys = new LinkedHashMap<>();
        for (Edge e : edges) {
            keys.put(e, "s" + (++n));
            JsonNode step = explained.get(keys.get(e));
            if (step == null) {
                continue;
            }
            List<String> labels = validLabels(step.path("labels"), new LinkedHashSet<>(stepLabels.get(e)));
            String text = clean(step.path("explanation").asString(""));
            if (!labels.isEmpty() && !text.isBlank()) {
                texts.put(keys.get(e), text);
                usedLabels.put(keys.get(e), labels);
            }
        }
        texts.forEach((key, text) -> claims.add(new GroundedEvidence.Claim(key, text, usedLabels.get(key))));
        texts.forEach((key, text) -> {
            for (String label : usedLabels.get(key)) {
                cited.add(new GroundedEvidence.Cited(label, text));
                ordinals.computeIfAbsent(key, k -> new ArrayList<>()).add(cited.size());
            }
        });
        Synthesis.Checked checked = synthesis.check(claims, passages, context);
        if (checked.note() != null) {
            notes.add(checked.note());
        }
        long unsupported = checked.support().values().stream().filter(s -> s == Synthesis.Support.UNSUPPORTED).count();
        if (unsupported > 0) {
            notes.add(new DiscoveryNote("STATEMENTS_NOT_SUPPORTED", unsupported + " explanations are not supported by the"
                    + " passages they cite and are shown marked."));
        }

        List<PrerequisiteStep> steps = new ArrayList<>();
        for (Edge e : edges) {
            String key = keys.get(e);
            List<DiscoveryBook> statedBy = e.books.stream().map(snapshot.byId()::get).filter(java.util.Objects::nonNull).toList();
            steps.add(new PrerequisiteStep(e.concept, e.name, e.depth, e.requiredForName, statedBy,
                    places.of(e.concept, snapshot.byId(), 1, 3), texts.get(key), ordinals.getOrDefault(key, List.of()),
                    supportName(checked.support().get(key), texts.containsKey(key))));
        }
        PrerequisitesResult result = new PrerequisitesResult(topic, targets, steps, targetPlaces, overview,
                ordinals.getOrDefault("overview", List.of()), supportName(checked.support().get("overview"),
                        overview != null), state, problem, overviewStatus(state, overview != null, orderNeeded(edges)));
        notes.addAll(partialNotes(steps, snapshot));
        return store(id, input, snapshot, notes, result, cited, passages, versions, context);
    }

    private DiscoveryRun store(UUID id, Input input, DiscoveryLibrary.Snapshot snapshot, List<DiscoveryNote> notes,
            PrerequisitesResult result, List<GroundedEvidence.Cited> cited, List<GroundedEvidence.Passage> passages,
            Map<String, Integer> versions, CallContext context) {
        return runs.create(id, DiscoveryRun.PREREQUISITES, input.topic(), input, new DiscoveryRuns.Stored(snapshot.coverage(),
                notes, null, result, null, null, versions), context.traceId(), () -> cited, passages);
    }

    private static PrerequisitesResult empty(String topic, List<MatchedConcept> targets, String synthesis, String problem) {
        return new PrerequisitesResult(topic, targets, List.of(), List.of(), null, List.of(), "NONE", synthesis, problem, "NONE");
    }

    private static List<DiscoveryNote> partialNotes(List<PrerequisiteStep> steps, DiscoveryLibrary.Snapshot snapshot) {
        Set<UUID> used = new LinkedHashSet<>();
        steps.forEach(s -> s.statedBy().forEach(b -> used.add(b.id())));
        return used.stream().map(snapshot.byId()::get).filter(b -> b != null && b.partial())
                .map(b -> new DiscoveryNote("BOOK_PARTLY_READ", "\"" + b.title() + "\" was read only in part (" + b.gaps()
                        + " parts unreadable, " + b.skipped() + " left unread of " + b.parts() + "): it may state more"
                        + " prerequisites than shown.")).toList();
    }

    /** An order of learning exists only between two or more prerequisites shown. */
    private static boolean orderNeeded(List<Edge> edges) {
        return edges.size() > 1;
    }

    private static String overviewStatus(String state, boolean written, boolean orderNeeded) {
        if (!"DONE".equals(state)) {
            return "NONE";
        }
        return written ? "WRITTEN" : orderNeeded ? "NOT_SUPPORTED" : "NOT_NEEDED";
    }

    private static String supportName(Synthesis.Support support, boolean hasText) {
        return !hasText ? "NONE" : support == null ? "UNCHECKED" : support.name();
    }

    private static String clean(String text) {
        String flat = text.strip().replaceAll("\\s+", " ");
        return flat.length() <= MAX_EXPLANATION_CHARS ? flat : SafeText.cut(flat, MAX_EXPLANATION_CHARS).stripTrailing() + "…";
    }

    /** The labels of the array that are among {@code allowed}, each once. */
    static List<String> validLabels(JsonNode labels, Set<String> allowed) {
        Set<String> valid = new LinkedHashSet<>();
        for (JsonNode label : labels) {
            String text = label.asString("").strip();
            if (allowed.contains(text)) {
                valid.add(text);
            }
        }
        return List.copyOf(valid);
    }

    private Map<String, Object> variables(String topic, List<MatchedConcept> targets, List<Edge> edges,
            Map<Edge, List<String>> stepLabels, List<GroundedEvidence.Passage> passages,
            DiscoveryLibrary.Snapshot snapshot, boolean askOrder) {
        List<Map<String, Object>> steps = new ArrayList<>();
        int n = 0;
        for (Edge e : edges) {
            n++;
            List<String> labels = stepLabels.get(e);
            if (labels.isEmpty()) {
                continue;
            }
            Map<String, Object> step = new LinkedHashMap<>();
            step.put("id", "s" + n);
            step.put("concept", e.name);
            step.put("requiredFor", e.requiredForName);
            step.put("statedBy", String.join("; ", e.books.stream().map(snapshot.byId()::get)
                    .filter(java.util.Objects::nonNull).map(DiscoveryBook::title).toList()));
            step.put("labels", String.join(", ", labels));
            steps.add(step);
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", "b" + com.personallibrary.shared.UuidV7.generate().toString().replace("-", "")
                .substring(20));
        variables.put("topic", topic);
        variables.put("orderNeeded", askOrder);
        variables.put("targets", targets.stream().map(t -> Map.of("name", t.name())).toList());
        variables.put("steps", steps);
        variables.put("passages", grounding.promptPassages(passages));
        return variables;
    }

    /** The prerequisites of the targets, nearest first, from the relations of the ready books. */
    private List<Edge> prerequisites(List<MatchedConcept> targets, List<UUID> ready) {
        Map<UUID, Edge> found = new LinkedHashMap<>();
        Map<UUID, String> names = new LinkedHashMap<>();
        Set<UUID> visited = new LinkedHashSet<>();
        List<UUID> frontier = new ArrayList<>();
        for (MatchedConcept t : targets) {
            visited.add(t.id());
            frontier.add(t.id());
            names.put(t.id(), t.name());
        }
        for (int depth = 1; depth <= MAX_DEPTH && !frontier.isEmpty() && found.size() < MAX_STEPS; depth++) {
            final int level = depth;
            List<UUID> next = new ArrayList<>();
            List<Object[]> rows = jdbc.sql("""
                    SELECT r.from_concept_id, f.name, r.to_concept_id, r.book_id, r.evidence_chunk_id
                    FROM concept_relation r JOIN concept f ON f.id = r.from_concept_id
                    WHERE r.type = 'PREREQUISITE_OF' AND r.to_concept_id = ANY (:frontier) AND r.book_id = ANY (:ready)
                    ORDER BY r.support DESC, f.name, r.book_id""").param("frontier", frontier.toArray(UUID[]::new))
                    .param("ready", ready.toArray(UUID[]::new)).query((rs, n) -> new Object[] {
                            rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                            rs.getObject(4, UUID.class), rs.getObject(5, UUID.class)}).list();
            for (Object[] row : rows) {
                UUID from = (UUID) row[0];
                UUID to = (UUID) row[2];
                if (visited.contains(from) && !found.containsKey(from)) {
                    continue; // a target, or a concept of an earlier level that was not kept
                }
                Edge edge = found.get(from);
                if (edge == null) {
                    if (found.size() >= MAX_STEPS) {
                        continue;
                    }
                    edge = new Edge(from, (String) row[1], level, to, names.getOrDefault(to, ""));
                    found.put(from, edge);
                    visited.add(from);
                    names.put(from, (String) row[1]);
                    next.add(from);
                }
                if (edge.depth == level && edge.requiredFor.equals(to)) {
                    edge.books.add((UUID) row[3]);
                    edge.chunks.add((UUID) row[4]);
                }
            }
            frontier = next;
        }
        return new ArrayList<>(found.values());
    }

    /** The chunk where a ready book defines or explains the concept, the first in its reading order. */
    private UUID definingChunk(UUID concept, List<UUID> ready) {
        return jdbc.sql("""
                SELECT chunk_id FROM concept_mention WHERE concept_id = :c AND book_id = ANY (:ready)
                ORDER BY CASE kind WHEN 'DEFINES' THEN 0 WHEN 'EXPLAINS' THEN 1 ELSE 2 END, book_id, char_start LIMIT 1""")
                .param("c", concept).param("ready", ready.toArray(UUID[]::new)).query(UUID.class).optional().orElse(null);
    }
}
