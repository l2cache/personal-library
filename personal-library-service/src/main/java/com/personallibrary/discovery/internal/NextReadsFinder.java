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
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.NextRead;
import com.personallibrary.discovery.DiscoveryRun.NextReadsResult;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.retrieval.FoundPassage;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import com.personallibrary.shared.SafeText;

/**
 * What to read next for a question: the ready books the owner has not finished, ranked by how much their passages bear on
 * the question and how much they speak of its concepts ({@link Evidence}), a little higher when a book the owner has read
 * or is reading refers to them, a little lower when much of them overlaps a book already finished. The model writes the
 * reason for each book from its passages (strict grounding); the order is never the model's.
 */
@Component
class NextReadsFinder {

    static final int DEFAULT_LIMIT = 5;
    static final int MAX_LIMIT = 10;
    static final int PASSAGES_PER_BOOK = 3;
    static final int LISTED_EXCLUDED = 50;
    /** What a book that a finished or current book refers to gains, at most. */
    static final double REFERENCE_BONUS = 0.1;
    /** The share of the score a book loses when all of it overlaps a finished book. */
    static final double OVERLAP_PENALTY = 0.5;
    /** Overlap from which the ranking says so. */
    static final double OVERLAP_CAUTION = 0.2;
    static final int MAX_REASON_CHARS = 500;
    static final String PROMPT = "discovery/next-reads";

    private final DiscoveryLibrary library;
    private final Evidence evidence;
    private final Synthesis synthesis;
    private final GroundedEvidence grounding;
    private final DiscoveryRuns runs;
    private final PromptRepository prompts;
    private final JdbcClient jdbc;

    NextReadsFinder(DiscoveryLibrary library, Evidence evidence, Synthesis synthesis, GroundedEvidence grounding,
            DiscoveryRuns runs, PromptRepository prompts, JdbcClient jdbc) {
        this.library = library;
        this.evidence = evidence;
        this.synthesis = synthesis;
        this.grounding = grounding;
        this.runs = runs;
        this.prompts = prompts;
        this.jdbc = jdbc;
    }

    record Input(String question, int limit, ModelSelection model) {
    }

    private record Ranked(Evidence.BookEvidence evidence, double score, List<String> basis, List<String> cautions) {
    }

    DiscoveryRun find(String question, int limit, ModelSelection model) {
        CallContext context = CallContext.of("DISCOVERY_NEXT_READS");
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        List<DiscoveryNote> notes = new ArrayList<>(snapshot.notes());
        UUID id = runs.newId();
        Input input = new Input(question, limit, model);
        List<DiscoveryBook> finished = snapshot.ready().stream().filter(b -> "FINISHED".equals(b.readingStatus())).toList();
        List<DiscoveryBook> candidates = snapshot.ready().stream().filter(b -> !"FINISHED".equals(b.readingStatus())).toList();
        List<DiscoveryBook> excluded = finished.stream().limit(LISTED_EXCLUDED).toList();
        if (candidates.isEmpty()) {
            if (!snapshot.ready().isEmpty()) {
                notes.add(new DiscoveryNote("ALL_FINISHED", "All " + finished.size() + " books ready for discovery are"
                        + " marked as finished, so there is nothing left to suggest."));
            }
            return store(id, input, snapshot, notes, new NextReadsResult(question, List.of(), excluded, 0, List.of(), 0, 0), List.of(),
                    List.of(), Map.of(), context);
        }
        if (!finished.isEmpty()) {
            notes.add(new DiscoveryNote("FINISHED_BOOKS_LEFT_OUT", finished.size() + " books you finished are not suggested: "
                    + String.join("; ", finished.stream().limit(5).map(DiscoveryBook::title).toList())
                    + (finished.size() > 5 ? "; ..." : "") + "."));
        }
        List<UUID> candidateIds = candidates.stream().map(DiscoveryBook::id).toList();
        Evidence.Gathered found = evidence.gather(question, candidateIds, context);
        notes.addAll(found.notes());
        if (found.concepts().isEmpty()) {
            notes.add(new DiscoveryNote("NO_CONCEPT_MATCH", "No concept of the knowledge graph matches the question, so the"
                    + " ranking rests on the passages alone."));
        }

        Map<UUID, List<DiscoveryBook>> citedBy = citedBy(candidateIds, snapshot);
        Map<UUID, Map<UUID, Double>> overlapWithFinished = overlaps(candidateIds, finished);
        List<Ranked> ranked = new ArrayList<>();
        for (Evidence.BookEvidence e : found.byBook()) {
            DiscoveryBook book = snapshot.byId().get(e.bookId());
            List<String> basis = new ArrayList<>();
            List<String> cautions = new ArrayList<>();
            if (!e.passages().isEmpty()) {
                basis.add(e.passages().size() + " passages bear on the question" + (e.best() == null ? ""
                        : " (the best judged " + Math.round(e.best() * 100) + "% relevant)"));
            }
            if (e.conceptMentions() > 0) {
                basis.add("speaks of " + String.join(", ", e.conceptNames()) + " (" + e.conceptMentions() + " mentions)");
            }
            double bonus = 0;
            for (DiscoveryBook citing : citedBy.getOrDefault(e.bookId(), List.of())) {
                basis.add("cited by \"" + citing.title() + "\"");
                if ("FINISHED".equals(citing.readingStatus()) || "READING".equals(citing.readingStatus())) {
                    bonus = REFERENCE_BONUS;
                }
            }
            if ("WANT_TO_READ".equals(book.readingStatus())) {
                basis.add("on your want-to-read list");
            } else if ("READING".equals(book.readingStatus())) {
                basis.add("you are reading it");
            } else if ("ABANDONED".equals(book.readingStatus())) {
                cautions.add("you abandoned this book");
            }
            double overlap = 0;
            for (Map.Entry<UUID, Double> o : overlapWithFinished.getOrDefault(e.bookId(), Map.of()).entrySet()) {
                overlap = Math.max(overlap, o.getValue());
                if (o.getValue() >= OVERLAP_CAUTION) {
                    cautions.add(Math.round(o.getValue() * 100) + "% of it overlaps \"" + snapshot.byId().get(o.getKey()).title()
                            + "\", which you finished");
                }
            }
            if (book.partial()) {
                cautions.add("read only in part for the knowledge graph (" + book.gaps() + " parts unreadable, "
                        + book.skipped() + " left unread of " + book.parts() + ")");
            }
            double score = Math.min(1.0, (e.score() + (e.any() ? bonus : 0)) * (1 - OVERLAP_PENALTY * overlap));
            ranked.add(new Ranked(e, SubjectBooksFinder.round(score), basis, cautions));
        }
        ranked.sort(java.util.Comparator.comparingDouble(Ranked::score).reversed());
        List<Ranked> top = ranked.stream().limit(limit).toList();
        Set<UUID> withEvidence = new LinkedHashSet<>();
        found.byBook().forEach(e -> withEvidence.add(e.bookId()));
        List<DiscoveryBook> allWithoutEvidence = candidates.stream().filter(b -> !withEvidence.contains(b.id())).toList();
        List<DiscoveryBook> withoutEvidence = allWithoutEvidence.stream().limit(LISTED_EXCLUDED).toList();
        int notShown = ranked.size() - top.size();
        if (!withoutEvidence.isEmpty() && !top.isEmpty()) {
            int total = allWithoutEvidence.size();
            notes.add(new DiscoveryNote("BOOKS_WITHOUT_EVIDENCE", total + " unfinished books are not listed because no"
                    + " passage of them bears on the question and none speaks of a concept it is about: "
                    + String.join("; ", withoutEvidence.stream().limit(5).map(DiscoveryBook::title).toList())
                    + (total > 5 ? "; ..." : "") + "."));
        }
        if (notShown > 0) {
            notes.add(new DiscoveryNote("MORE_BOOKS_THAN_SHOWN", notShown + " more unfinished books bear on the question"
                    + " and rank below the " + limit + " shown."));
        }
        if (top.isEmpty()) {
            notes.add(new DiscoveryNote("NOTHING_RELEVANT", "None of the " + candidates.size() + " unfinished books ready for"
                    + " discovery has a passage that bears on the question or speaks of a concept it is about."));
        }

        // the passages the reasons rest on, labelled book by book
        List<GroundedEvidence.Passage> passages = new ArrayList<>();
        Map<UUID, List<String>> labelsOf = new LinkedHashMap<>();
        for (Ranked r : top) {
            for (FoundPassage p : r.evidence().passages().stream().limit(PASSAGES_PER_BOOK).toList()) {
                String label = "P" + (passages.size() + 1);
                passages.add(new GroundedEvidence.Passage(label, p));
                labelsOf.computeIfAbsent(r.evidence().bookId(), k -> new ArrayList<>()).add(label);
            }
        }
        Map<String, Integer> versions = new LinkedHashMap<>();
        versions.put("answer/passage-relevance", prompts.get("answer/passage-relevance").version());
        Map<String, JsonNode> reasons = new LinkedHashMap<>();
        boolean synthesisFailed = false;
        if (!passages.isEmpty()) {
            versions.put(PROMPT, prompts.get(PROMPT).version());
            versions.put("answer/claim-support", prompts.get("answer/claim-support").version());
            Synthesis.Generated generated = synthesis.generate(PROMPT, variables(question, top, passages, labelsOf),
                    grounding.override(model, PROMPT), context);
            if (generated.ok()) {
                for (JsonNode read : generated.json().path("reads")) {
                    reasons.putIfAbsent(read.path("book").asString(""), read);
                }
            } else {
                synthesisFailed = true;
                notes.add(new DiscoveryNote("SYNTHESIS_UNAVAILABLE", "The reasons could not be written ("
                        + generated.problem() + "); the books below are ranked without them."));
            }
        }

        List<GroundedEvidence.Claim> claims = new ArrayList<>();
        List<GroundedEvidence.Cited> cited = new ArrayList<>();
        Map<UUID, List<Integer>> ordinals = new LinkedHashMap<>();
        Map<UUID, String> texts = new LinkedHashMap<>();
        for (int i = 0; i < top.size(); i++) {
            UUID book = top.get(i).evidence().bookId();
            JsonNode read = reasons.get("B" + (i + 1));
            if (read == null) {
                continue;
            }
            List<String> labels = PrerequisitesFinder.validLabels(read.path("labels"),
                    new LinkedHashSet<>(labelsOf.getOrDefault(book, List.of())));
            String text = read.path("reason").asString("").strip().replaceAll("\\s+", " ");
            if (text.length() > MAX_REASON_CHARS) {
                text = SafeText.cut(text, MAX_REASON_CHARS).stripTrailing() + "…";
            }
            if (labels.isEmpty() || text.isBlank()) {
                continue;
            }
            texts.put(book, text);
            claims.add(new GroundedEvidence.Claim(book.toString(), text, labels));
            for (String label : labels) {
                cited.add(new GroundedEvidence.Cited(label, text));
                ordinals.computeIfAbsent(book, k -> new ArrayList<>()).add(cited.size());
            }
        }
        Synthesis.Checked checked = synthesis.check(claims, passages, context);
        if (checked.note() != null) {
            notes.add(checked.note());
        }
        long unsupported = checked.support().values().stream().filter(s -> s == Synthesis.Support.UNSUPPORTED).count();
        if (unsupported > 0) {
            notes.add(new DiscoveryNote("STATEMENTS_NOT_SUPPORTED", unsupported + " reasons are not supported by the passages"
                    + " they cite and are shown marked."));
        }

        List<NextRead> reads = new ArrayList<>();
        for (Ranked r : top) {
            UUID book = r.evidence().bookId();
            Synthesis.Support support = checked.support().get(book.toString());
            String status = texts.containsKey(book) ? "WRITTEN" : r.evidence().passages().isEmpty() ? "NO_PASSAGE"
                    : synthesisFailed ? "SYNTHESIS_UNAVAILABLE" : "NOT_WRITTEN";
            reads.add(new NextRead(snapshot.byId().get(book), reads.size() + 1, r.score(), texts.get(book), r.basis(),
                    r.cautions(), ordinals.getOrDefault(book, List.of()), !texts.containsKey(book) ? "NONE"
                            : support == null ? "UNCHECKED" : support.name(), status));
        }
        long noPassage = reads.stream().filter(r -> "NO_PASSAGE".equals(r.reasonStatus())).count();
        if (noPassage > 0) {
            notes.add(new DiscoveryNote("READS_WITHOUT_PASSAGE", noPassage + " of the books listed have no reason: no passage"
                    + " of them bears on the question, they are listed because they speak of a concept it is about."));
        }
        return store(id, input, snapshot, notes, new NextReadsResult(question, reads, excluded, candidates.size(), withoutEvidence, allWithoutEvidence.size(), notShown), cited,
                passages, versions, context);
    }

    private DiscoveryRun store(UUID id, Input input, DiscoveryLibrary.Snapshot snapshot, List<DiscoveryNote> notes,
            NextReadsResult result, List<GroundedEvidence.Cited> cited, List<GroundedEvidence.Passage> passages,
            Map<String, Integer> versions, CallContext context) {
        return runs.create(id, DiscoveryRun.NEXT_READS, input.question(), input, new DiscoveryRuns.Stored(snapshot.coverage(),
                notes, null, null, result, null, versions), context.traceId(), () -> cited, passages);
    }

    private Map<String, Object> variables(String question, List<Ranked> top, List<GroundedEvidence.Passage> passages,
            Map<UUID, List<String>> labelsOf) {
        List<Map<String, Object>> books = new ArrayList<>();
        for (int i = 0; i < top.size(); i++) {
            UUID book = top.get(i).evidence().bookId();
            List<String> labels = labelsOf.getOrDefault(book, List.of());
            if (labels.isEmpty()) {
                continue;
            }
            List<GroundedEvidence.Passage> own = passages.stream().filter(p -> labels.contains(p.label())).toList();
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("key", "B" + (i + 1));
            entry.put("title", own.get(0).passage().book().title());
            entry.put("passages", grounding.promptPassages(own));
            books.add(entry);
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", "b" + com.personallibrary.shared.UuidV7.generate().toString().replace("-", "").substring(20));
        variables.put("question", question);
        variables.put("books", books);
        return variables;
    }

    /** For each candidate, the ready books that refer to it (the reference was resolved to it). */
    private Map<UUID, List<DiscoveryBook>> citedBy(List<UUID> candidates, DiscoveryLibrary.Snapshot snapshot) {
        Map<UUID, List<DiscoveryBook>> cited = new LinkedHashMap<>();
        jdbc.sql("SELECT DISTINCT resolved_book_id, citing_book_id FROM work_reference WHERE resolved_book_id = ANY (:c)"
                + " AND citing_book_id = ANY (:ready) ORDER BY resolved_book_id, citing_book_id")
                .param("c", candidates.toArray(UUID[]::new)).param("ready", snapshot.readyIds().toArray(UUID[]::new))
                .query((rs, n) -> {
                    DiscoveryBook citing = snapshot.byId().get(rs.getObject(2, UUID.class));
                    if (citing != null) {
                        cited.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(citing);
                    }
                    return null;
                }).list();
        return cited;
    }

    /** For each candidate, the overlap score with each finished book it overlaps (0 to 1). */
    private Map<UUID, Map<UUID, Double>> overlaps(List<UUID> candidates, List<DiscoveryBook> finished) {
        Map<UUID, Map<UUID, Double>> overlaps = new LinkedHashMap<>();
        if (finished.isEmpty()) {
            return overlaps;
        }
        Set<UUID> done = new LinkedHashSet<>();
        finished.forEach(b -> done.add(b.id()));
        jdbc.sql("SELECT book_a, book_b, score FROM book_overlap WHERE (book_a = ANY (:c) AND book_b = ANY (:f)) OR (book_b ="
                + " ANY (:c) AND book_a = ANY (:f))").param("c", candidates.toArray(UUID[]::new))
                .param("f", done.toArray(UUID[]::new)).query((rs, n) -> {
                    UUID a = rs.getObject(1, UUID.class);
                    UUID b = rs.getObject(2, UUID.class);
                    UUID candidate = done.contains(a) ? b : a;
                    UUID other = done.contains(a) ? a : b;
                    overlaps.computeIfAbsent(candidate, k -> new LinkedHashMap<>()).put(other, rs.getDouble(3));
                    return null;
                }).list();
        return overlaps;
    }

}
