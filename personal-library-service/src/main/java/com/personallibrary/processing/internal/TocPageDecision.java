package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.TocLocation.Candidate;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tie-break between ambiguous contents candidates: the decision {@value #DECISION} asks, in one request, for each
 * of at most {@value #MAX_PAGES} candidate pages whether it is a contents page and whether it continues one. The local
 * scorer stays the primary signal; this only decides when the scorer reported {@code ambiguous}.
 *
 * <p>The answer is stored with a hash of the pages' text and the decision file's revision, so a second run with the
 * same pages does not ask again. When no page is accepted (or the decision is unusable) the caller keeps the scorer's
 * best run.
 */
@Component
class TocPageDecision {

    static final String DECISION = "processing/toc-page";
    static final String PURPOSE = "TOC_PAGE";
    static final int MAX_PAGES = 6;
    static final int MAX_PAGE_CHARS = 3000;

    /** @param range the contents pages the decision chose; @param callId the decision's first {@code llm_call} row */
    record Chosen(PageRange range, UUID callId) {
    }

    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final StageResults results;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    TocPageDecision(ClassificationGateway classification, PromptRepository prompts, StageResults results,
            JdbcTemplate jdbc, JsonMapper json) {
        this.classification = classification;
        this.prompts = prompts;
        this.results = results;
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The candidate pages to ask about: the pages of the ranked runs in rank order, at most {@value #MAX_PAGES}. */
    static List<Integer> pagesToAsk(List<Candidate> ranked) {
        Set<Integer> pages = new LinkedHashSet<>();
        for (Candidate candidate : ranked) {
            for (int p = candidate.fromPage(); p <= candidate.toPage() && pages.size() < MAX_PAGES; p++) {
                pages.add(p);
            }
        }
        return List.copyOf(pages);
    }

    /**
     * Turns the accepted pages into the contents run: the accepted pages of the first-ranked candidate that has any,
     * as the consecutive run that starts at its lowest accepted page, extended to the end of the candidate when the
     * run reaches the last page that was asked about.
     */
    static Optional<PageRange> run(List<Candidate> ranked, Set<Integer> asked, Set<Integer> accepted) {
        for (Candidate candidate : ranked) {
            TreeSet<Integer> inside = new TreeSet<>();
            for (int p : accepted) {
                if (p >= candidate.fromPage() && p <= candidate.toPage()) {
                    inside.add(p);
                }
            }
            if (inside.isEmpty()) {
                continue;
            }
            int from = inside.first();
            int to = from;
            while (inside.contains(to + 1)) {
                to++;
            }
            boolean askedAll = true;
            for (int p = candidate.fromPage(); p <= candidate.toPage(); p++) {
                askedAll &= asked.contains(p);
            }
            if (!askedAll && !asked.contains(to + 1) && to + 1 <= candidate.toPage()) {
                to = candidate.toPage();
            }
            return Optional.of(new PageRange(from, to));
        }
        return Optional.empty();
    }

    /** Pages accepted as contents, plus accepted continuations that touch an accepted page (repeated to a fixpoint). */
    static Set<Integer> accepted(Set<Integer> contents, Set<Integer> continuations) {
        TreeSet<Integer> accepted = new TreeSet<>(contents);
        boolean grew = true;
        while (grew) {
            grew = false;
            for (int p : continuations) {
                if (!accepted.contains(p) && (accepted.contains(p - 1) || accepted.contains(p + 1))) {
                    accepted.add(p);
                    grew = true;
                }
            }
        }
        return accepted;
    }

    /**
     * @return the run the decision chose, empty when it accepted no page of the candidates
     * @throws com.personallibrary.model.ModelException when the decision fails (the attempt fails and is retried)
     */
    Optional<Chosen> choose(StageContext context, BookId bookId, List<Candidate> ranked) {
        List<Integer> asked = pagesToAsk(ranked);
        Map<Integer, String> texts = new TreeMap<>();
        String pageList = asked.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        jdbc.query("SELECT page_no, left(text, ?) FROM book_page_active WHERE book_id = ? AND page_no IN ("
                + pageList + ") ORDER BY page_no", rs -> {
                    texts.put(rs.getInt(1), rs.getString(2));
                }, MAX_PAGE_CHARS, bookId.value());
        List<Map<String, Object>> pages = new ArrayList<>();
        texts.forEach((no, text) -> {
            Map<String, Object> page = new LinkedHashMap<>();
            page.put("key", Integer.toString(no));
            page.put("number", no);
            page.put("text", text);
            pages.add(page);
        });
        String hash = StageResults.hash(prompts.get(DECISION).sha256(), json.writeValueAsString(pages));

        Set<Integer> accepted;
        UUID callId;
        var stored = results.find(bookId, StageKey.TOC_LOCATE, PURPOSE, hash);
        if (stored.isPresent()) {
            accepted = new TreeSet<>(json.readTree(stored.get().json()).get("accepted").valueStream()
                    .map(n -> n.asInt()).toList());
            callId = stored.get().callId();
        } else {
            context.checkActive();
            DecisionOutcome outcome = classification.decide(DecisionCall.of(DECISION,
                    Map.of("boundary", Boundary.of(json.writeValueAsString(pages)), "pages", pages),
                    CallContext.of(PURPOSE).forBook(bookId.value())));
            accepted = accepted(numbers(outcome.acceptedItems("isContents")),
                    numbers(outcome.acceptedItems("continuesContents")));
            callId = outcome.callId();
            String result = json.writeValueAsString(Map.of("accepted", accepted));
            UUID call = callId;
            context.fenced(t -> {
                StageResults.save(t, bookId, StageKey.TOC_LOCATE, PURPOSE, hash, result, call);
                return null;
            });
        }
        return run(ranked, new TreeSet<>(texts.keySet()), accepted).map(range -> new Chosen(range, callId));
    }

    private static Set<Integer> numbers(List<String> keys) {
        Set<Integer> numbers = new TreeSet<>();
        keys.forEach(k -> numbers.add(Integer.parseInt(k)));
        return numbers;
    }
}
