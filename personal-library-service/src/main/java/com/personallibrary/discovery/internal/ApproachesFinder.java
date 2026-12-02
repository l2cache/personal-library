package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.AuthorUnits;
import com.personallibrary.conversation.GroundedEvidence;
import com.personallibrary.conversation.ModelSelection;
import com.personallibrary.discovery.DiscoveryRun;
import com.personallibrary.discovery.DiscoveryRun.ApproachItem;
import com.personallibrary.discovery.DiscoveryRun.ApproachSide;
import com.personallibrary.discovery.DiscoveryRun.ApproachesResult;
import com.personallibrary.discovery.DiscoveryRun.Assumption;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.MatchedConcept;
import com.personallibrary.discovery.DiscoveryRun.RejectedPair;
import com.personallibrary.discovery.DiscoveryRun.Voice;
import com.personallibrary.knowledge.KnowledgeGraph;
import com.personallibrary.knowledge.PositionStances;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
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
 * Alternative solutions and conflicting opinions of different authors on a topic.
 *
 * <p>The candidates come from the knowledge graph and the passage search, no model: the concepts the topic is about, and for
 * each concept what the authors of the ready books are recorded as stating about it ({@code concept_mention.statement},
 * the mentions that are not mere mentions), the statements of passages the search found for the topic first. Two
 * statements of two <em>voices</em> (the author units of the catalog; a book never disagrees with its own author) on the
 * same concept are a candidate pair. The stance decision ({@link PositionStances}, a choice per pair) labels each pair, and
 * only a pair labelled with the relation asked for, with the decision's confidence, is an item of the result: the pairs of
 * another stance, those the decision was not sure of and those it could not decide are listed apart and never presented as
 * the relation. The model then writes, for each confirmed pair and each of its authors, the position and the assumptions the
 * author states, from that author's passage only (strict grounding: every statement is checked against exactly the passage
 * it cites, and a statement that fails stays visible, marked).
 */
@Component
class ApproachesFinder {

    static final String PROMPT = "discovery/approaches";
    static final int STATEMENTS_PER_VOICE = 2;
    static final int MAX_VOICES_LISTED = 20;
    static final int MAX_REJECTED = 20;
    static final int MAX_ASSUMPTIONS = 3;
    static final int MAX_TEXT_CHARS = 500;
    static final int MAX_TITLE_CHARS = 120;
    static final String CONFLICTING = "CONFLICTING";
    static final String ALTERNATIVE = "ALTERNATIVE";

    private final DiscoveryLibrary library;
    private final Evidence evidence;
    private final Synthesis synthesis;
    private final GroundedEvidence grounding;
    private final DiscoveryRuns runs;
    private final PromptRepository prompts;
    private final AuthorUnits authorUnits;
    private final PositionStances stances;
    private final ScopeResolver scopes;
    private final PassageRetriever retriever;
    private final JdbcClient jdbc;

    ApproachesFinder(DiscoveryLibrary library, Evidence evidence, Synthesis synthesis, GroundedEvidence grounding,
            DiscoveryRuns runs, PromptRepository prompts, AuthorUnits authorUnits, PositionStances stances,
            ScopeResolver scopes, PassageRetriever retriever, JdbcClient jdbc) {
        this.library = library;
        this.evidence = evidence;
        this.synthesis = synthesis;
        this.grounding = grounding;
        this.runs = runs;
        this.prompts = prompts;
        this.authorUnits = authorUnits;
        this.stances = stances;
        this.scopes = scopes;
        this.retriever = retriever;
        this.jdbc = jdbc;
    }

    record Input(String topic, String relation, ModelSelection model) {
    }

    /** What an author is recorded as stating about a concept, with the place. */
    record Statement(UUID chunkId, UUID bookId, int voice, UUID conceptId, String kind, String text, int pdfPage,
            long charStart, long charEnd, long generation, boolean found) {
    }

    record Candidate(int concept, int rank, int left, int right, Statement l, Statement r) {
    }

    private record Pair(String key, Candidate candidate, MatchedConcept concept, FoundPassage leftPassage,
            FoundPassage rightPassage) {
    }

    DiscoveryRun find(String topic, String relation, ModelSelection model) {
        boolean conflicts = CONFLICTING.equals(relation);
        String kind = conflicts ? DiscoveryRun.CONFLICTS : DiscoveryRun.ALTERNATIVES;
        CallContext context = CallContext.of(conflicts ? "DISCOVERY_CONFLICTS" : "DISCOVERY_ALTERNATIVES");
        ModelOverride override = grounding.override(model, PROMPT); // a wrong selection is refused whatever the library holds
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        List<DiscoveryNote> notes = new ArrayList<>(snapshot.notes());
        UUID id = runs.newId();
        Input input = new Input(topic, relation, model);
        List<UUID> ready = snapshot.readyIds();
        List<AuthorUnits.Unit> units = authorUnits.unitsOf(ready);
        List<Voice> voices = new ArrayList<>();
        Map<UUID, Integer> voiceOf = new LinkedHashMap<>();
        for (int i = 0; i < units.size(); i++) {
            AuthorUnits.Unit unit = units.get(i);
            List<DiscoveryBook> books = unit.bookIds().stream().map(snapshot.byId()::get).filter(java.util.Objects::nonNull).toList();
            String name = unit.authorNames().isEmpty() ? (books.isEmpty() ? "?" : books.get(0).title())
                    : String.join(", ", unit.authorNames());
            voices.add(new Voice(name, books));
            unit.bookIds().forEach(b -> voiceOf.put(b, voices.size() - 1));
        }
        List<Voice> listed = voices.stream().limit(MAX_VOICES_LISTED).toList();
        if (voices.size() < 2) {
            if (!ready.isEmpty()) {
                notes.add(new DiscoveryNote("NOT_ENOUGH_AUTHORS", "Comparing approaches needs books by at least two different"
                        + " authors; the " + ready.size() + " books ready for discovery have " + voices.size() + " ("
                        + (voices.isEmpty() ? "" : voices.get(0).name()) + ")."));
            }
            return store(id, input, kind, snapshot, notes, result(topic, relation, List.of(), listed, 0, 0, List.of(),
                    List.of(), "NONE", null), List.of(), List.of(), Map.of(), context);
        }

        Evidence.Gathered found = evidence.gather(topic, ready, context);
        notes.addAll(found.notes());
        if (found.concepts().isEmpty()) {
            notes.add(new DiscoveryNote("NO_CONCEPT_MATCH", "No concept of the knowledge graph that the ready books speak of"
                    + " matches \"" + topic + "\", so there is no concept on which two authors' statements can be set side"
                    + " by side. \"Find a starting point\" searches the passages for the topic instead."));
            return store(id, input, kind, snapshot, notes, result(topic, relation, List.of(), listed, 0, 0, List.of(),
                    List.of(), "NONE", null), List.of(), List.of(), Map.of(), context);
        }
        List<MatchedConcept> concepts = found.concepts();

        List<Candidate> candidates = candidates(concepts, ready, voiceOf, found);
        int pairsFound = candidates.size();
        if (candidates.isEmpty()) {
            notes.add(new DiscoveryNote("NO_COMPARABLE_STATEMENTS", "No two authors are recorded as stating a position on the"
                    + " same concept (" + String.join(", ", concepts.stream().map(MatchedConcept::name).toList()) + "), so"
                    + " there is nothing to compare. A concept that only one author speaks of, or that books only mention in"
                    + " passing, cannot be compared."));
            return store(id, input, kind, snapshot, notes, result(topic, relation, concepts, listed, 0, 0, List.of(),
                    List.of(), "NONE", null), List.of(), List.of(), Map.of(), context);
        }
        if (candidates.size() > PositionStances.MAX_PAIRS) {
            List<Candidate> chosen = diverse(candidates, PositionStances.MAX_PAIRS);
            Set<Integer> inCandidates = new LinkedHashSet<>();
            candidates.forEach(c -> {
                inCandidates.add(c.left());
                inCandidates.add(c.right());
            });
            Set<Integer> judged = new LinkedHashSet<>();
            chosen.forEach(c -> {
                judged.add(c.left());
                judged.add(c.right());
            });
            List<String> leftOut = inCandidates.stream().filter(v -> !judged.contains(v)).map(v -> voices.get(v).name()).toList();
            notes.add(new DiscoveryNote("PAIRS_LIMITED", "Of " + candidates.size() + " pairs of statements " + chosen.size()
                    + " were judged, chosen so that every author appears before any repeats, then by the concepts nearest the"
                    + " topic." + (leftOut.isEmpty() ? "" : " Not compared for lack of room: "
                            + String.join("; ", leftOut.stream().limit(10).toList()) + (leftOut.size() > 10 ? "; ..." : "")
                            + ".")));
            candidates = chosen;
        }

        // the passages of the statements
        ScopeResolution resolution = scopes.resolve(Evidence.scopeOf(ready));
        if (!resolution.usable()) {
            notes.add(new DiscoveryNote("SCOPE_UNUSABLE", "The passages of the statements could not be read"
                    + (resolution.problem() == null ? "" : ": " + resolution.problem().message()) + "."));
            return store(id, input, kind, snapshot, notes, result(topic, relation, concepts, listed, pairsFound, 0,
                    List.of(), List.of(), "NONE", null), List.of(), List.of(), Map.of(), context);
        }
        Set<UUID> chunkIds = new LinkedHashSet<>();
        candidates.forEach(c -> {
            chunkIds.add(c.l().chunkId());
            chunkIds.add(c.r().chunkId());
        });
        List<FoundPassage> read = retriever.readChunks(resolution, new ArrayList<>(chunkIds));
        List<Pair> pairs = new ArrayList<>();
        int unreadable = 0;
        for (Candidate c : candidates) {
            FoundPassage left = passageOf(read, c.l().chunkId());
            FoundPassage right = passageOf(read, c.r().chunkId());
            if (left == null || right == null) {
                unreadable++;
                continue;
            }
            pairs.add(new Pair("k" + (pairs.size() + 1), c, concepts.get(c.concept()), left, right));
        }
        if (unreadable > 0) {
            notes.add(new DiscoveryNote("PASSAGES_NOT_READABLE", unreadable + " pairs were left out: the passage of a statement"
                    + " is not in the current text of its book or the book is not ready for questions."));
        }
        Map<String, Integer> versions = new LinkedHashMap<>();
        versions.put("answer/passage-relevance", prompts.get("answer/passage-relevance").version());
        if (pairs.isEmpty()) {
            return store(id, input, kind, snapshot, notes, result(topic, relation, concepts, listed, pairsFound, 0,
                    List.of(), List.of(), "NONE", null), List.of(), List.of(), versions, context);
        }

        // the stance of each pair
        versions.put(PositionStances.DECISION, prompts.get(PositionStances.DECISION).version());
        List<PositionStances.Verdict> verdicts = judge(topic, pairs, voices, context, notes);
        PositionStances.Stance wanted = conflicts ? PositionStances.Stance.CONFLICTING : PositionStances.Stance.ALTERNATIVE;
        List<Integer> chosen = new ArrayList<>();
        List<RejectedPair> rejected = new ArrayList<>();
        int otherStance = 0;
        for (int i = 0; i < pairs.size(); i++) {
            PositionStances.Verdict v = verdicts.get(i);
            Pair p = pairs.get(i);
            if (v.accepted() && v.stance() == wanted) {
                chosen.add(i);
                continue;
            }
            String reason = v.stance() == null ? "NOT_VERIFIED" : v.accepted() ? "OTHER_STANCE" : "NOT_SURE";
            if ("OTHER_STANCE".equals(reason) && (v.stance() == PositionStances.Stance.CONFLICTING
                    || v.stance() == PositionStances.Stance.ALTERNATIVE)) {
                otherStance++;
            }
            if (rejected.size() < MAX_REJECTED) {
                rejected.add(new RejectedPair(p.concept().name(), voices.get(p.candidate().left()).name(),
                        p.candidate().l().text(), voices.get(p.candidate().right()).name(), p.candidate().r().text(),
                        v.stance() == null ? null : v.stance().name().toLowerCase(java.util.Locale.ROOT), v.confidence(),
                        reason));
            }
        }
        chosen.sort(Comparator.comparingDouble((Integer i) -> verdicts.get(i).confidence() == null ? 0
                : verdicts.get(i).confidence()).reversed());
        if (otherStance > 0) {
            notes.add(new DiscoveryNote("PAIRS_OF_OTHER_KIND", otherStance + " judged pairs are "
                    + (conflicts ? "alternative approaches rather than conflicts" : "conflicting opinions rather than"
                            + " alternatives") + "; they are listed apart and are the answer of the other view."));
        }
        if (chosen.isEmpty()) {
            notes.add(new DiscoveryNote(conflicts ? "NO_CONFLICTS" : "NO_ALTERNATIVES", "Of " + pairs.size() + " pairs of"
                    + " statements by different authors none was confirmed as " + (conflicts ? "a conflict" : "an alternative")
                    + " with enough confidence. The pairs that were judged are listed with what they were judged to be."));
            return store(id, input, kind, snapshot, notes, result(topic, relation, concepts, listed, pairsFound, pairs.size(),
                    List.of(), rejected, "NONE", null), List.of(), List.of(), versions, context);
        }

        // the labelled passages of the chosen pairs
        List<GroundedEvidence.Passage> passages = new ArrayList<>();
        Map<FoundPassage, String> labelOf = new LinkedHashMap<>();
        Map<String, List<String>> sideLabels = new LinkedHashMap<>();
        for (int n = 0; n < chosen.size(); n++) {
            Pair p = pairs.get(chosen.get(n));
            for (int s = 0; s < 2; s++) {
                FoundPassage fp = s == 0 ? p.leftPassage() : p.rightPassage();
                String label = labelOf.get(fp);
                if (label == null) {
                    label = "P" + (passages.size() + 1);
                    labelOf.put(fp, label);
                    passages.add(new GroundedEvidence.Passage(label, fp));
                }
                sideLabels.put(sideKey(n, s), List.of(label));
            }
        }
        versions.put(PROMPT, prompts.get(PROMPT).version());
        versions.put("answer/claim-support", prompts.get("answer/claim-support").version());
        Synthesis.Generated generated = synthesis.generate(PROMPT, variables(topic, conflicts, chosen, pairs, voices,
                passages, sideLabels), override, context);
        String state = "DONE";
        String problem = null;
        Map<String, JsonNode> written = new LinkedHashMap<>();
        if (generated.ok()) {
            for (JsonNode item : generated.json().path("items")) {
                written.putIfAbsent(item.path("pair").asString("").strip(), item);
            }
        } else {
            state = "UNAVAILABLE";
            problem = generated.problem();
            notes.add(new DiscoveryNote("SYNTHESIS_UNAVAILABLE", "The positions and assumptions could not be written ("
                    + generated.problem() + "); the pairs below carry what the knowledge graph records the authors as stating."));
        }

        // the texts, their claims and citations
        List<GroundedEvidence.Claim> claims = new ArrayList<>();
        List<GroundedEvidence.Cited> cited = new ArrayList<>();
        Map<String, List<Integer>> ordinals = new LinkedHashMap<>();
        Map<String, String> texts = new LinkedHashMap<>();
        Map<String, String> titles = new LinkedHashMap<>();
        Map<String, List<String>> assumptionIds = new LinkedHashMap<>();
        for (int n = 0; n < chosen.size(); n++) {
            Pair p = pairs.get(chosen.get(n));
            JsonNode item = written.get("K" + (n + 1));
            if (item == null) {
                continue;
            }
            String title = clean(item.path("title").asString(""), MAX_TITLE_CHARS);
            if (!title.isBlank()) {
                titles.put("K" + (n + 1), title);
            }
            for (JsonNode side : item.path("sides")) {
                int s = sideIndex(side.path("author").asString("").strip(), voices.get(p.candidate().left()).name(),
                        voices.get(p.candidate().right()).name());
                if (s < 0) {
                    continue;
                }
                String key = sideKey(n, s);
                if (texts.containsKey(key + ".p") || assumptionIds.containsKey(key)) {
                    continue;
                }
                List<String> labels = PrerequisitesFinder.validLabels(side.path("labels"),
                        new LinkedHashSet<>(sideLabels.get(key)));
                if (labels.isEmpty()) {
                    continue; // a side without a passage of its own author states nothing the books support
                }
                String position = clean(side.path("position").asString(""), MAX_TEXT_CHARS);
                if (!position.isBlank()) {
                    texts.put(key + ".p", position);
                    claims.add(new GroundedEvidence.Claim(key + ".p", position, labels));
                    addCitations(key + ".p", position, labels, cited, ordinals);
                }
                List<String> ids = new ArrayList<>();
                for (JsonNode a : side.path("assumptions")) {
                    String text = clean(a.asString(""), MAX_TEXT_CHARS);
                    if (text.isBlank() || ids.size() >= MAX_ASSUMPTIONS) {
                        continue;
                    }
                    String aid = key + ".a" + (ids.size() + 1);
                    ids.add(aid);
                    texts.put(aid, text);
                    claims.add(new GroundedEvidence.Claim(aid, text, labels));
                    addCitations(aid, text, labels, cited, ordinals);
                }
                assumptionIds.put(key, ids);
            }
        }
        Synthesis.Checked checked = synthesis.check(claims, passages, context);
        if (checked.note() != null) {
            notes.add(checked.note());
        }
        long unsupported = checked.support().values().stream().filter(s -> s == Synthesis.Support.UNSUPPORTED).count();
        if (unsupported > 0) {
            notes.add(new DiscoveryNote("STATEMENTS_NOT_SUPPORTED", unsupported + " positions or assumptions are not"
                    + " supported by the passages they cite and are shown marked."));
        }

        List<ApproachItem> items = new ArrayList<>();
        Set<UUID> usedBooks = new LinkedHashSet<>();
        for (int n = 0; n < chosen.size(); n++) {
            Pair p = pairs.get(chosen.get(n));
            List<ApproachSide> sides = new ArrayList<>();
            for (int s = 0; s < 2; s++) {
                Statement st = s == 0 ? p.candidate().l() : p.candidate().r();
                String key = sideKey(n, s);
                List<Assumption> assumptions = new ArrayList<>();
                for (String aid : assumptionIds.getOrDefault(key, List.of())) {
                    assumptions.add(new Assumption(texts.get(aid), ordinals.getOrDefault(aid, List.of()),
                            supportName(checked.support().get(aid), true)));
                }
                usedBooks.add(st.bookId());
                sides.add(new ApproachSide(voices.get(st.voice()), snapshot.byId().get(st.bookId()), st.kind(), st.text(),
                        texts.get(key + ".p"), assumptions, ordinals.getOrDefault(key + ".p", List.of()),
                        supportName(checked.support().get(key + ".p"), texts.containsKey(key + ".p")),
                        KnowledgeGraph.readerPath(st.bookId(), st.pdfPage(), st.charStart(), st.charEnd(), st.generation())));
            }
            Double confidence = verdicts.get(chosen.get(n)).confidence();
            items.add(new ApproachItem(p.concept().id(), p.concept().name(), titles.get("K" + (n + 1)),
                    confidence == null ? 0 : confidence, sides));
        }
        usedBooks.stream().map(snapshot.byId()::get).filter(b -> b != null && b.partial())
                .forEach(b -> notes.add(new DiscoveryNote("BOOK_PARTLY_READ", "\"" + b.title() + "\" was read only in part ("
                        + b.gaps() + " parts unreadable, " + b.skipped() + " left unread of " + b.parts() + "): it may hold"
                        + " more positions than shown.")));
        return store(id, input, kind, snapshot, notes, result(topic, relation, concepts, listed, pairsFound, pairs.size(),
                items, rejected, state, problem), cited, passages, versions, context);
    }

    private static ApproachesResult result(String topic, String relation, List<MatchedConcept> concepts, List<Voice> voices,
            int found, int judged, List<ApproachItem> items, List<RejectedPair> rejected, String synthesis, String problem) {
        return new ApproachesResult(topic, relation, concepts, voices, found, judged, items, rejected, synthesis, problem);
    }

    private DiscoveryRun store(UUID id, Input input, String kind, DiscoveryLibrary.Snapshot snapshot, List<DiscoveryNote> notes,
            ApproachesResult result, List<GroundedEvidence.Cited> cited, List<GroundedEvidence.Passage> passages,
            Map<String, Integer> versions, CallContext context) {
        return runs.create(id, kind, input.topic(), input, new DiscoveryRuns.Stored(snapshot.coverage(), notes, null, null,
                null, result, versions), context.traceId(), () -> cited, passages);
    }

    /** The decision's verdicts; a decision that cannot be made at all gives every pair "not verified", never a stance. */
    private List<PositionStances.Verdict> judge(String topic, List<Pair> pairs, List<Voice> voices, CallContext context,
            List<DiscoveryNote> notes) {
        List<PositionStances.Pair> asked = new ArrayList<>();
        for (Pair p : pairs) {
            asked.add(new PositionStances.Pair(p.key(),
                    new PositionStances.Statement(voices.get(p.candidate().left()).name(), p.candidate().l().text(),
                            List.of(stancePassage("S1", p.leftPassage()))),
                    new PositionStances.Statement(voices.get(p.candidate().right()).name(), p.candidate().r().text(),
                            List.of(stancePassage("S2", p.rightPassage())))));
        }
        try {
            return stances.judge(topic, asked, context);
        } catch (ModelException e) {
            if (e.code() != null && e.code().startsWith("PROMPT_")) {
                throw e;
            }
            notes.add(new DiscoveryNote("STANCE_UNAVAILABLE", "The pairs could not be judged (" + e.getMessage()
                    + "), so none is presented as a conflict or an alternative."));
            return pairs.stream().map(p -> new PositionStances.Verdict(p.key(), null, null, false, e.getMessage())).toList();
        }
    }

    private static PositionStances.Passage stancePassage(String label, FoundPassage p) {
        return new PositionStances.Passage(label, p.book().title() + ", " + p.place().headingPath() + ", p. "
                + p.pdfPageStart(), p.text());
    }

    private static FoundPassage passageOf(List<FoundPassage> read, UUID chunk) {
        return read.stream().filter(p -> p.chunkIds().contains(chunk)).findFirst().orElse(null);
    }

    /**
     * At most {@code max} of the pairs (already in order of preference): first those of two voices not in the choice yet, then
     * those that bring one, then the rest, so that every voice is compared before any is compared again.
     */
    static List<Candidate> diverse(List<Candidate> sorted, int max) {
        List<Candidate> chosen = new ArrayList<>();
        Set<Integer> covered = new LinkedHashSet<>();
        // first the pairs of two voices not compared yet, then the pairs that bring one, then the rest
        for (int newVoices = 2; newVoices >= 0; newVoices--) {
            for (Candidate c : sorted) {
                int fresh = (covered.contains(c.left()) ? 0 : 1) + (covered.contains(c.right()) ? 0 : 1);
                if (chosen.size() < max && !chosen.contains(c) && (newVoices == 0 || fresh == newVoices)) {
                    chosen.add(c);
                    covered.add(c.left());
                    covered.add(c.right());
                }
            }
        }
        chosen.sort(Comparator.comparingInt(Candidate::concept).thenComparingInt(Candidate::rank)
                .thenComparingInt(Candidate::left).thenComparingInt(Candidate::right));
        return chosen;
    }

    /**
     * Pairs of statements of two voices on one concept, nearest concepts first, then the best-ranked statements. A statement
     * of a passage the search found for the topic ranks before one it did not, then definitions and explanations before
     * applications and critiques, then reading order.
     */
    private List<Candidate> candidates(List<MatchedConcept> concepts, List<UUID> ready, Map<UUID, Integer> voiceOf,
            Evidence.Gathered found) {
        Set<UUID> retrieved = new LinkedHashSet<>();
        found.byBook().forEach(b -> b.passages().forEach(p -> retrieved.addAll(p.chunkIds())));
        Map<UUID, Integer> conceptIndex = new LinkedHashMap<>();
        for (int i = 0; i < concepts.size(); i++) {
            conceptIndex.put(concepts.get(i).id(), i);
        }
        List<Statement> statements = jdbc.sql("""
                SELECT m.chunk_id, m.book_id, m.concept_id, m.kind, m.statement, m.pdf_page, m.char_start, m.char_end,
                       m.text_generation
                FROM concept_mention m JOIN chunk_set cs ON cs.book_id = m.book_id AND cs.text_generation = m.text_generation
                WHERE m.concept_id = ANY (:concepts) AND m.book_id = ANY (:books) AND m.kind <> 'MENTIONS'
                ORDER BY m.concept_id, m.book_id, m.char_start, m.id""")
                .param("concepts", conceptIndex.keySet().toArray(UUID[]::new)).param("books", ready.toArray(UUID[]::new))
                .query((rs, n) -> {
                    UUID chunk = rs.getObject(1, UUID.class);
                    UUID book = rs.getObject(2, UUID.class);
                    return new Statement(chunk, book, voiceOf.getOrDefault(book, -1), rs.getObject(3, UUID.class),
                            rs.getString(4), rs.getString(5).strip(), rs.getInt(6), rs.getLong(7), rs.getLong(8),
                            rs.getLong(9), retrieved.contains(chunk));
                }).list();
        // per concept and voice: the best statements
        Map<UUID, Map<Integer, List<Statement>>> byConcept = new LinkedHashMap<>();
        for (Statement s : statements) {
            if (s.voice() >= 0 && !s.text().isBlank()) {
                byConcept.computeIfAbsent(s.conceptId(), k -> new LinkedHashMap<>())
                        .computeIfAbsent(s.voice(), k -> new ArrayList<>()).add(s);
            }
        }
        List<Candidate> candidates = new ArrayList<>();
        byConcept.forEach((concept, byVoice) -> {
            Map<Integer, List<Statement>> best = new LinkedHashMap<>();
            byVoice.forEach((voice, list) -> best.put(voice, list.stream().sorted(Comparator
                    .comparing((Statement s) -> !s.found()).thenComparingInt(s -> Places.kindRank(s.kind()))
                    .thenComparingLong(Statement::charStart)).limit(STATEMENTS_PER_VOICE).toList()));
            List<Integer> voices = new ArrayList<>(best.keySet());
            voices.sort(Integer::compare);
            for (int a = 0; a < voices.size(); a++) {
                for (int b = a + 1; b < voices.size(); b++) {
                    List<Statement> left = best.get(voices.get(a));
                    List<Statement> right = best.get(voices.get(b));
                    for (int x = 0; x < left.size(); x++) {
                        for (int y = 0; y < right.size(); y++) {
                            candidates.add(new Candidate(conceptIndex.get(concept), x + y, voices.get(a), voices.get(b),
                                    left.get(x), right.get(y)));
                        }
                    }
                }
            }
        });
        candidates.sort(Comparator.comparingInt(Candidate::concept).thenComparingInt(Candidate::rank)
                .thenComparingInt(Candidate::left).thenComparingInt(Candidate::right));
        return candidates;
    }

    private Map<String, Object> variables(String topic, boolean conflicts, List<Integer> chosen, List<Pair> pairs,
            List<Voice> voices, List<GroundedEvidence.Passage> passages, Map<String, List<String>> sideLabels) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int n = 0; n < chosen.size(); n++) {
            Pair p = pairs.get(chosen.get(n));
            List<Map<String, Object>> sides = new ArrayList<>();
            for (int s = 0; s < 2; s++) {
                Statement st = s == 0 ? p.candidate().l() : p.candidate().r();
                List<String> labels = sideLabels.get(sideKey(n, s));
                Map<String, Object> side = new LinkedHashMap<>();
                side.put("key", "A" + (s + 1));
                side.put("author", voices.get(st.voice()).name());
                side.put("statement", clean(st.text(), MAX_TEXT_CHARS));
                side.put("passages", grounding.promptPassages(passages.stream().filter(x -> labels.contains(x.label())).toList()));
                sides.add(side);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", "K" + (n + 1));
            item.put("concept", p.concept().name());
            item.put("sides", sides);
            items.add(item);
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", "b" + com.personallibrary.shared.UuidV7.generate().toString().replace("-", "").substring(20));
        variables.put("topic", topic);
        variables.put("conflicting", conflicts);
        variables.put("pairs", items);
        return variables;
    }

    private static void addCitations(String id, String text, List<String> labels, List<GroundedEvidence.Cited> cited,
            Map<String, List<Integer>> ordinals) {
        for (String label : labels) {
            cited.add(new GroundedEvidence.Cited(label, text));
            ordinals.computeIfAbsent(id, k -> new ArrayList<>()).add(cited.size());
        }
    }

    /** The side of a pair the model's author names: its key ({@code A1}, {@code A2}) or the author's name; -1 when none. */
    private static int sideIndex(String author, String left, String right) {
        if (author.equalsIgnoreCase("A1")) {
            return 0;
        }
        if (author.equalsIgnoreCase("A2")) {
            return 1;
        }
        if (author.equalsIgnoreCase(left) && !left.equalsIgnoreCase(right)) {
            return 0;
        }
        return author.equalsIgnoreCase(right) && !left.equalsIgnoreCase(right) ? 1 : -1;
    }

    private static String sideKey(int pair, int side) {
        return "K" + (pair + 1) + "." + side;
    }

    private static String supportName(Synthesis.Support support, boolean hasText) {
        return !hasText ? "NONE" : support == null ? "UNCHECKED" : support.name();
    }

    private static String clean(String text, int max) {
        String flat = text == null ? "" : text.strip().replaceAll("\\s+", " ");
        return flat.length() <= max ? flat : SafeText.cut(flat, max).stripTrailing() + "…";
    }
}
