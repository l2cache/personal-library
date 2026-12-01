package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.conversation.GroundedEvidence;
import com.personallibrary.discovery.DiscoveryRun;
import com.personallibrary.discovery.DiscoveryRun.ConceptPlace;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.MatchedConcept;
import com.personallibrary.discovery.DiscoveryRun.SubjectBook;
import com.personallibrary.discovery.DiscoveryRun.SubjectBooksResult;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.PromptRepository;

import org.springframework.stereotype.Component;

/**
 * Which books to start from for a subject: the books ready for discovery ranked by how much their passages bear on it
 * (the passage search and the relevance decision) and how much they speak of the concepts it is about (the knowledge
 * graph). No generation call: the ranking and the passages are the answer.
 */
@Component
class SubjectBooksFinder {

    static final int DEFAULT_LIMIT = 8;
    static final int MAX_LIMIT = 20;
    static final int PASSAGES_PER_BOOK = 2;
    static final int PLACES_PER_BOOK = 3;
    static final int LISTED_WITHOUT_EVIDENCE = 50;
    /** The concepts whose places in the books are shown. */
    static final int PLACE_CONCEPTS = 3;

    private final DiscoveryLibrary library;
    private final Evidence evidence;
    private final Places places;
    private final DiscoveryRuns runs;
    private final GroundedEvidence grounding;
    private final PromptRepository prompts;

    SubjectBooksFinder(DiscoveryLibrary library, Evidence evidence, Places places, DiscoveryRuns runs,
            GroundedEvidence grounding, PromptRepository prompts) {
        this.library = library;
        this.evidence = evidence;
        this.places = places;
        this.runs = runs;
        this.grounding = grounding;
        this.prompts = prompts;
    }

    record Input(String subject, int limit) {
    }

    DiscoveryRun find(String subject, int limit) {
        CallContext context = CallContext.of("DISCOVERY_SUBJECT_BOOKS");
        DiscoveryLibrary.Snapshot snapshot = library.snapshot();
        List<DiscoveryNote> notes = new ArrayList<>(snapshot.notes());
        UUID id = runs.newId();
        if (snapshot.ready().isEmpty()) {
            return runs.create(id, DiscoveryRun.SUBJECT_BOOKS, subject, new Input(subject, limit),
                    new DiscoveryRuns.Stored(snapshot.coverage(), notes, new SubjectBooksResult(subject, List.of(),
                            List.of(), List.of()), null, null, null, Map.of()), context.traceId(), List::of, List.of());
        }
        Evidence.Gathered found = evidence.gather(subject, snapshot.readyIds(), context);
        notes.addAll(found.notes());
        if (found.concepts().isEmpty()) {
            notes.add(new DiscoveryNote("NO_CONCEPT_MATCH", "No concept of the knowledge graph in the ready books matches \""
                    + subject + "\", so the ranking rests on the passages alone."));
        }

        List<Evidence.BookEvidence> top = found.byBook().stream().limit(limit).toList();
        Set<UUID> ranked = top.stream().map(Evidence.BookEvidence::bookId).collect(Collectors.toSet());
        List<DiscoveryBook> without = snapshot.ready().stream()
                .filter(b -> found.of(b.id()) == null).limit(LISTED_WITHOUT_EVIDENCE).toList();
        int withoutCount = (int) snapshot.ready().stream().filter(b -> found.of(b.id()) == null).count();
        if (top.isEmpty()) {
            notes.add(new DiscoveryNote("NOTHING_ON_SUBJECT", "None of the " + snapshot.ready().size() + " books ready for"
                    + " discovery has a passage that bears on \"" + subject + "\" or speaks of a concept it is about."));
        } else if (found.byBook().size() > top.size()) {
            notes.add(new DiscoveryNote("MORE_BOOKS_THAN_SHOWN", found.byBook().size() + " books have something on the"
                    + " subject; the " + top.size() + " best are shown."));
        }
        if (!top.isEmpty() && withoutCount > 0) {
            notes.add(new DiscoveryNote("BOOKS_WITHOUT_EVIDENCE", withoutCount + " ready books have nothing on the subject."));
        }
        List<DiscoveryNote> partial = top.stream().filter(b -> snapshot.byId().get(b.bookId()).partial()).map(b -> {
            DiscoveryBook book = snapshot.byId().get(b.bookId());
            return new DiscoveryNote("BOOK_PARTLY_READ", "\"" + book.title() + "\" was read only in part (" + book.gaps()
                    + " parts unreadable, " + book.skipped() + " left unread of " + book.parts() + "): it may say more"
                    + " about the subject than shown.");
        }).toList();
        notes.addAll(partial);

        // where the matched concepts are spoken of, per book
        Map<UUID, List<ConceptPlace>> placesOf = new LinkedHashMap<>();
        for (MatchedConcept c : found.concepts().stream().limit(PLACE_CONCEPTS).toList()) {
            for (ConceptPlace p : places.of(c.id(), snapshot.byId(), PLACES_PER_BOOK, 200)) {
                List<ConceptPlace> own = placesOf.computeIfAbsent(p.book().id(), k -> new ArrayList<>());
                if (ranked.contains(p.book().id()) && own.size() < PLACES_PER_BOOK) {
                    own.add(p);
                }
            }
        }

        // the passages cited: the best of each ranked book, numbered in the order of the ranking
        List<GroundedEvidence.Passage> passages = new ArrayList<>();
        List<GroundedEvidence.Cited> cited = new ArrayList<>();
        Map<UUID, List<Integer>> ordinals = new LinkedHashMap<>();
        for (Evidence.BookEvidence b : top) {
            for (var passage : b.passages().stream().limit(PASSAGES_PER_BOOK).toList()) {
                String label = "P" + (passages.size() + 1);
                passages.add(new GroundedEvidence.Passage(label, passage));
                cited.add(new GroundedEvidence.Cited(label, subject));
                ordinals.computeIfAbsent(b.bookId(), k -> new ArrayList<>()).add(cited.size());
            }
        }

        List<SubjectBook> books = new ArrayList<>();
        for (Evidence.BookEvidence b : top) {
            books.add(new SubjectBook(snapshot.byId().get(b.bookId()), books.size() + 1, round(b.score()), b.passages().size(),
                    b.best(), b.conceptMentions(), b.conceptNames(), ordinals.getOrDefault(b.bookId(), List.of()),
                    placesOf.getOrDefault(b.bookId(), List.of())));
        }
        Map<String, Integer> versions = new LinkedHashMap<>();
        versions.put("answer/passage-relevance", prompts.get("answer/passage-relevance").version());
        return runs.create(id, DiscoveryRun.SUBJECT_BOOKS, subject, new Input(subject, limit),
                new DiscoveryRuns.Stored(snapshot.coverage(), notes, new SubjectBooksResult(subject, found.concepts(), books,
                        without), null, null, null, versions), context.traceId(), () -> cited, passages);
    }

    static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
