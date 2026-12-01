package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import com.personallibrary.catalog.AuthorUnits;
import com.personallibrary.catalog.CatalogSearch;
import com.personallibrary.conversation.AnswerReport;
import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Comparison.ItemCategory;
import com.personallibrary.conversation.Comparison.ComparedItem;
import com.personallibrary.conversation.Comparison.ItemSupport;
import com.personallibrary.conversation.GroundingMode;
import com.personallibrary.conversation.UnsupportedClaim;
import com.personallibrary.knowledge.PositionStances;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalResult;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.UuidV7;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Makes the structured answer of a {@code COMPARE} question: the passages of every author, one generation call that returns
 * JSON, the rule checks of {@link CompareResultValidator}, in strict mode the claim check of every item and one repair pass,
 * the stance decision over the proposed disagreements, and the text and the citations that follow from the result.
 *
 * <p><b>What is checked how.</b> By rule, without a model: an item cites only passages of its own author's books (others
 * are removed; an item left without one is dropped and listed), the numbers of items, proposals and characters are
 * bounded, a disagreement joins two items of two different authors. By model decision: in strict mode each item is a claim
 * about one author and goes to {@code answer/claim-support} (question {@code supported}) against exactly the text the model
 * was shown for the labels the item cites; a disagreement is judged by {@code knowledge/position-stance} against the two
 * statements and their passages, and only {@code conflicting}, chosen with the decision's confidence, stays in the
 * disagreements. In every mode an item that fails the rules is not in the result, an item that fails the claim check after
 * the repair pass stays visible as unsupported (as an unsupported sentence of prose does), and a disagreement that is not
 * accepted is listed with the reason, never silently removed and never accepted for want of a decision.
 */
@Component
public class CompareService {

    private static final Logger log = LoggerFactory.getLogger(CompareService.class);

    /** The most authors one comparison holds; the others are named as not compared. */
    public static final int MAX_AUTHORS = 6;
    /** The most passages of one author's books the model is given. */
    public static final int PASSAGES_PER_AUTHOR = 5;
    /** Passages the search returns before they are shared out: enough for the authors of a large scope to compete. */
    static final int FETCH_LIMIT = 40;
    static final int FETCH_CANDIDATES = 120;
    /** Books named in a column that has no passage. */
    static final int MAX_BOOKS_OF_EMPTY_COLUMN = 20;
    /** The retry asks for a shorter answer (the usual reason for a retry is an answer cut off at the output limit). */
    private static final int MAX_ITEMS_RETRY = 3;

    private final PassageRetriever retriever;
    private final GenerationGateway generation;
    private final ClaimSupport claims;
    private final PositionStances stances;
    private final AnswerComposer composer;
    private final PromptRepository prompts;
    private final JsonMapper json;
    private final AuthorUnits authorUnits;
    private final CatalogSearch catalog;

    CompareService(PassageRetriever retriever, GenerationGateway generation, ClaimSupport claims,
            PositionStances stances, AnswerComposer composer, PromptRepository prompts, JsonMapper json,
            AuthorUnits authorUnits, CatalogSearch catalog) {
        this.retriever = retriever;
        this.generation = generation;
        this.claims = claims;
        this.stances = stances;
        this.composer = composer;
        this.prompts = prompts;
        this.json = json;
        this.authorUnits = authorUnits;
        this.catalog = catalog;
    }

    /** One author as the comparison sees it: the key the model uses, its books and its passages. */
    public record Voice(String key, String name, List<Comparison.ComparedBook> books, List<AnswerComposer.Labelled> passages) {
        boolean hasEvidence() {
            return !passages.isEmpty();
        }
    }

    /**
     * The passages found for a comparison, shared out among the authors.
     *
     * @param retrieval the result of the search (its notes and books without evidence go into the report)
     * @param ranWith   the retrieval settings the search ran with
     * @param passages  the passages given to the model, labelled author by author
     */
    public record Gathered(RetrievalResult retrieval, RetrievalSettings ranWith, List<Voice> voices,
            List<AnswerComposer.Labelled> passages, Comparison.ComparisonCoverage coverage) {
    }

    /**
     * What the answer is made of.
     *
     * @param support the claim check of a strict answer; null otherwise
     */
    public record Made(Comparison comparison, ParsedAnswer answer, List<UnsupportedClaim> unsupported,
            AnswerReport.Support support, GenerationResult generated) {
    }

    /**
     * The authors of the scope in the order of their best passage, with the passages of each: one search over the whole
     * scope (so that authors compete for the places), at most {@value #PASSAGES_PER_AUTHOR} passages per author and at most
     * {@value #MAX_AUTHORS} authors.
     */
    public Gathered gather(String query, ScopeResolution resolution, RetrievalSettings settings, CallContext context) {
        RetrievalSettings base = settings.effective();
        RetrievalSettings ran = new RetrievalSettings(base.version(), base.mode(), FETCH_LIMIT,
                Math.max(base.candidates(), FETCH_CANDIDATES), base.vectorWeight(), base.textWeight(), base.rrfK(), true, 1,
                PASSAGES_PER_AUTHOR, base.neighbours(), base.maxMergedChunks(), base.includeBibliography(),
                base.includePublisherMatter(), base.perBookFloor(), base.relevance(), base.rewriteQuery(), base.rerank()).effective();
        RetrievalResult result = retriever.retrieve(query, resolution, ran, context);

        // the relevance filter keeps a minimum of passages that it did not judge relevant: a comparison does not rest on them
        List<FoundPassage> relevant = result.passages().stream().filter(p -> p.relevance() == null
                || p.relevance().status() != FoundPassage.RelevanceVerdict.Status.KEPT_ANYWAY).toList();
        // the author units of every book the scope consults (not only the listed ones), in the order of the scope
        List<AuthorUnits.Unit> units = authorUnits.unitsOf(resolution.bookIds());
        Map<UUID, String> unitOfBook = new HashMap<>();
        Map<String, AuthorUnits.Unit> byKey = new LinkedHashMap<>();
        for (AuthorUnits.Unit u : units) {
            byKey.put(u.key(), u);
            u.bookIds().forEach(id -> unitOfBook.put(id, u.key()));
        }

        // the passages in the order the search ranked them; an author's first passage orders the authors
        Map<String, List<FoundPassage>> found = new LinkedHashMap<>();
        for (FoundPassage p : relevant) {
            String unit = unitOfBook.get(p.book().id());
            if (unit == null) {
                log.warn("A passage of book {} is outside the books the scope consults; it is not used", p.book().id());
                continue;
            }
            List<FoundPassage> list = found.computeIfAbsent(unit, k -> new ArrayList<>());
            if (list.size() < PASSAGES_PER_AUTHOR) {
                list.add(p);
            }
        }
        List<String> withEvidence = new ArrayList<>(found.keySet());
        List<String> shown = new ArrayList<>(withEvidence.subList(0, Math.min(MAX_AUTHORS, withEvidence.size())));
        List<String> omitted = withEvidence.subList(shown.size(), withEvidence.size());
        // the units that are empty fill up the places the authors with passages leave, in the order of the scope
        List<String> empty = new ArrayList<>();
        List<String> notShown = new ArrayList<>();
        for (AuthorUnits.Unit u : units) {
            if (found.containsKey(u.key())) {
                continue;
            }
            if (shown.size() + empty.size() < MAX_AUTHORS) {
                empty.add(u.key());
            } else {
                notShown.add(u.key());
            }
        }

        // titles are needed for the books of the empty columns and for naming a unit without authors
        Set<UUID> needTitles = new LinkedHashSet<>();
        for (String key : empty) {
            byKey.get(key).bookIds().stream().limit(MAX_BOOKS_OF_EMPTY_COLUMN).forEach(needTitles::add);
        }
        Stream.concat(omitted.stream().limit(Comparison.ComparisonCoverage.LISTED_NAMES),
                        notShown.stream().limit(Comparison.ComparisonCoverage.LISTED_NAMES)).map(byKey::get).filter(u -> u.authorNames().isEmpty()).forEach(u -> needTitles.add(u.bookIds().get(0)));
        for (String key : shown) {
            AuthorUnits.Unit u = byKey.get(key);
            if (u.authorNames().isEmpty()) {
                needTitles.add(u.bookIds().get(0));
            }
        }
        Map<UUID, String> titles = new HashMap<>();
        found.values().forEach(l -> l.forEach(p -> titles.put(p.book().id(), p.book().title())));
        Set<UUID> missing = new LinkedHashSet<>(needTitles);
        missing.removeAll(titles.keySet());
        catalog.citations(missing).forEach((id, book) -> titles.put(id, book.title()));

        List<Voice> voices = new ArrayList<>();
        List<AnswerComposer.Labelled> labelled = new ArrayList<>();
        int number = 0;
        for (String key : shown) {
            AuthorUnits.Unit unit = byKey.get(key);
            List<AnswerComposer.Labelled> passages = new ArrayList<>();
            for (FoundPassage p : found.get(key)) {
                passages.add(new AnswerComposer.Labelled("P" + (labelled.size() + passages.size() + 1), p));
            }
            labelled.addAll(passages);
            voices.add(new Voice("A" + (++number), nameOf(unit, titles), booksWith(unit, found.get(key)), passages));
        }
        for (String key : empty) {
            AuthorUnits.Unit unit = byKey.get(key);
            voices.add(new Voice("A" + (++number), nameOf(unit, titles), unit.bookIds().stream()
                    .limit(MAX_BOOKS_OF_EMPTY_COLUMN).map(id -> new Comparison.ComparedBook(id, titles.get(id))).toList(),
                    List.of()));
        }
        Comparison.ComparisonCoverage coverage = new Comparison.ComparisonCoverage(resolution.bookCount(), units.size(),
                MAX_AUTHORS, PASSAGES_PER_AUTHOR, names(notShown, byKey, titles), notShown.size(),
                names(omitted, byKey, titles), omitted.size());
        return new Gathered(result, ran, List.copyOf(voices), List.copyOf(labelled), coverage);
    }

    /** The authors of the unit as the catalog names them; the title of the book for a book without authors. */
    private static String nameOf(AuthorUnits.Unit unit, Map<UUID, String> titles) {
        if (unit.authorNames().isEmpty()) {
            String title = titles.get(unit.bookIds().get(0));
            return title == null ? "?" : title;
        }
        return String.join(", ", unit.authorNames());
    }

    private static List<Comparison.ComparedBook> booksWith(AuthorUnits.Unit unit, List<FoundPassage> passages) {
        Map<UUID, String> byId = new LinkedHashMap<>();
        passages.forEach(p -> byId.putIfAbsent(p.book().id(), p.book().title()));
        return unit.bookIds().stream().filter(byId::containsKey)
                .map(id -> new Comparison.ComparedBook(id, byId.get(id))).toList();
    }

    private static List<String> names(List<String> keys, Map<String, AuthorUnits.Unit> byKey, Map<UUID, String> titles) {
        return keys.stream().limit(Comparison.ComparisonCoverage.LISTED_NAMES).map(k -> nameOf(byKey.get(k), titles)).toList();
    }

    /** The comparison of a search that found no passage of any author: nothing is generated. */
    public Made nothingFound(Gathered gathered, GroundingMode mode) {
        List<Comparison.ComparedVoice> voices = gathered.voices().stream().map(v -> emptyVoice(v)).toList();
        Comparison comparison = new Comparison(Comparison.CURRENT_VERSION, Comparison.ComparisonOutcome.NOTHING_FOUND, null, null, null,
                voices, List.of(), List.of(), List.of(), gathered.coverage(), checks(0, List.of(), 0,
                        Comparison.ComparisonCheckStatus.SKIPPED, 0, 0, false, 0, 0, null, 0, 0, 0, Comparison.ComparisonCheckStatus.SKIPPED,
                        null));
        ComparisonText.Rendered rendered = ComparisonText.render(comparison);
        ParsedAnswer answer = composer.parse(rendered.text(), Set.of(), mode);
        AnswerReport.Support support = mode == GroundingMode.STRICT_LIBRARY ? new AnswerReport.Support(
                AnswerReport.SupportStatus.SKIPPED, 0, 0, false, 0, null) : null;
        return new Made(comparison, answer, List.of(), support, null);
    }

    private static Comparison.ComparedVoice emptyVoice(Voice v) {
        return new Comparison.ComparedVoice(v.key(), v.name(), v.books(), 0, false, List.of(), List.of(), List.of(), List.of());
    }

    /**
     * The question as it is put to the model.
     *
     * @param history        the earlier turns of the conversation (the text of earlier answers has no citation markers)
     * @param answerLanguage the language directive of the answer ({@code QuestionLanguage.directive})
     * @param override       the model the owner chose for the answer; null for the default
     */
    public record Request(String question, List<Map<String, Object>> history, GroundingMode mode, String answerLanguage,
            ModelOverride override) {
    }

    /**
     * What the answer in progress offers the comparison.
     *
     * @param status  receives the phase that starts ({@code GENERATING}, {@code CHECKING}, {@code REPAIRING},
     *                {@code VERIFYING})
     * @param context the call context of a purpose
     * @param child   the call context of a purpose and the call it follows
     */
    public record Calls(Consumer<String> status, Function<String, CallContext> context,
            BiFunction<String, UUID, CallContext> child) {
    }

    /**
     * Asks the model for the comparison and checks it as described above.
     *
     * @throws ApiException {@code COMPARISON_INVALID}: the model did not return a comparison that satisfies the schema in two
     *                      tries, or both times every statement it wrote was left out for the shape of the answer (an author
     *                      that is none of the comparison, no text); the vendor's own failures pass through
     */
    public Made compare(Gathered gathered, Request request, Calls calls) {
        String question = request.question();
        List<Map<String, Object>> history = request.history();
        GroundingMode mode = request.mode();
        String answerLanguage = request.answerLanguage();
        ModelOverride override = request.override();
        Consumer<String> status = calls.status();
        Function<String, CallContext> context = calls.context();
        BiFunction<String, UUID, CallContext> childContext = calls.child();
        List<Voice> withEvidence = gathered.voices().stream().filter(Voice::hasEvidence).toList();
        Map<String, String> labelOwner = new HashMap<>();
        Map<String, AnswerComposer.Labelled> byLabel = new LinkedHashMap<>();
        for (Voice v : withEvidence) {
            v.passages().forEach(p -> {
                labelOwner.put(p.label(), v.key());
                byLabel.put(p.label(), p);
            });
        }
        String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
        List<Map<String, Object>> units = unitsForPrompt(withEvidence);
        List<Map<String, String>> absent = gathered.voices().stream().filter(v -> !v.hasEvidence())
                .map(v -> Map.of("name", v.name())).toList();
        String grounding = prompts.get(mode.promptId()).body().strip();

        status.accept("GENERATING");
        GenerationResult generated = null;
        CompareResultValidator.Validated valid = null;
        String lastProblem = null;
        int maxItems = CompareResultValidator.MAX_ITEMS_FIRST;
        int itemLimit = maxItems;
        Map<String, String> authorNames = new LinkedHashMap<>();
        withEvidence.forEach(v -> authorNames.put(v.key(), v.name()));
        for (int attempt = 0; attempt < 2 && valid == null; attempt++) {
            itemLimit = attempt > 0 ? MAX_ITEMS_RETRY : maxItems;
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("boundary", boundary);
            variables.put("question", question);
            variables.put("units", units);
            variables.put("absent", absent);
            variables.put("grounding", grounding);
            variables.put("history", history);
            variables.put("mode", mode.name());
            variables.put("answerLanguage", answerLanguage);
            variables.put("retry", attempt > 0);
            variables.put("maxItems", itemLimit);
            try {
                generated = generation.complete(new PromptCall("answer/compare", variables, override,
                        context.apply("answer.generate")).withSchemaEnums(Map.of("authors",
                                List.copyOf(authorNames.keySet()))));
            } catch (ModelException e) {
                if (!"MODEL_OUTPUT_INVALID".equals(e.code())) {
                    throw e;
                }
                lastProblem = e.truncated() ? "its answer was cut off at the output limit"
                        : "its answer did not satisfy the schema: " + e.getMessage();
                log.warn("The comparison of the model was not usable (attempt {}): {}", attempt + 1, e.getMessage());
                continue;
            }
            CompareResultValidator.Validated checked = CompareResultValidator.validate(json, generated.structuredJson(),
                    labelOwner, authorNames, itemLimit);
            if (CompareResultValidator.unusable(checked)) {
                // statements that all fail for the shape of the answer are a failed answer, not a comparison without evidence
                lastProblem = "all its statements were left out for their shape: "
                        + CompareResultValidator.structuralSummary(checked);
                log.warn("The comparison of the model has only statements that are not usable (attempt {}, call {}): {}",
                        attempt + 1, generated.callId(), lastProblem);
                generated = null;
            } else {
                valid = checked;
            }
        }
        if (valid == null) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "COMPARISON_INVALID", "The model did not return a usable "
                    + "comparison in two tries" + (lastProblem == null ? "" : " (" + lastProblem + ")")
                    + ", so no comparison was made");
        }
        UUID generationCall = generated.callId();

        // items by author and category, mutable while they are checked
        Map<String, Map<ItemCategory, List<ComparedItem>>> items = valid.items();
        List<Comparison.ComparedDroppedItem> dropped = new ArrayList<>(valid.dropped());

        // ----- the claim check (strict mode)
        AnswerReport.Support support = null;
        Comparison.ComparisonCheckStatus claimStatus = Comparison.ComparisonCheckStatus.SKIPPED;
        String claimReason = null;
        int checked = 0;
        int flaggedFirst = 0;
        boolean repaired = false;
        int uncheckedItems = 0;
        List<Map<String, Object>> checkPassages = checkPassages(withEvidence);
        if (mode == GroundingMode.STRICT_LIBRARY) {
            status.accept("CHECKING");
            List<ClaimSupport.ClaimItem> all = claimItems(items);
            ClaimSupport.ItemResult first = claims.checkItems(all, checkPassages,
                    childContext.apply("answer.support-check", generationCall));
            if (!first.ran()) {
                claimStatus = Comparison.ComparisonCheckStatus.UNAVAILABLE;
                claimReason = first.reason();
                support = new AnswerReport.Support(AnswerReport.SupportStatus.UNAVAILABLE, 0, 0, false, 0, first.reason());
            } else {
                claimStatus = Comparison.ComparisonCheckStatus.DONE;
                checked = first.checked();
                flaggedFirst = first.unsupported().size();
                Map<String, Double> doubted = new LinkedHashMap<>(first.unsupported());
                Set<String> unchecked = new LinkedHashSet<>(first.unchecked());
                String note = first.reason();
                if (!doubted.isEmpty()) {
                    status.accept("REPAIRING");
                    RepairOutcome repair = repair(question, units, items, doubted, mode, answerLanguage, override, boundary,
                            context.apply("answer.repair"), childContext, generationCall, checkPassages, dropped,
                            withEvidence);
                    if (repair.failure() == null) {
                        repaired = true;
                        doubted = repair.stillDoubted();
                        unchecked.addAll(repair.unchecked());
                    } else {
                        note = (note == null ? "" : note + "; ") + repair.failure() + "; the items are kept as first written, "
                                + "with those that were flagged";
                        claimStatus = Comparison.ComparisonCheckStatus.UNAVAILABLE;
                        claimReason = repair.failure();
                    }
                }
                mark(items, doubted, unchecked);
                uncheckedItems = unchecked.size();
                AnswerReport.SupportStatus s = claimStatus == Comparison.ComparisonCheckStatus.UNAVAILABLE
                        ? AnswerReport.SupportStatus.UNAVAILABLE : uncheckedItems > 0 ? AnswerReport.SupportStatus.PARTIAL
                        : AnswerReport.SupportStatus.CHECKED;
                support = new AnswerReport.Support(s, checked, flaggedFirst, repaired, uncheckedItems, note);
            }
        }

        // ----- the disagreements
        List<Comparison.ComparedDisagreement> accepted = new ArrayList<>();
        List<Comparison.ComparedDisagreement> rejected = new ArrayList<>();
        Comparison.ComparisonCheckStatus stanceStatus = Comparison.ComparisonCheckStatus.SKIPPED;
        String stanceReason = null;
        Map<String, ComparedItem> byId = new LinkedHashMap<>();
        Map<String, Voice> voiceByKey = new LinkedHashMap<>();
        withEvidence.forEach(v -> voiceByKey.put(v.key(), v));
        items.values().forEach(m -> m.values().forEach(l -> l.forEach(i -> byId.put(i.id(), i))));
        if (!valid.proposals().isEmpty() && withEvidence.size() >= 2) {
            status.accept("VERIFYING");
            List<PositionStances.Pair> pairs = new ArrayList<>();
            Map<String, CompareResultValidator.Proposal> pending = new LinkedHashMap<>();
            int n = 0;
            for (CompareResultValidator.Proposal p : valid.proposals()) {
                String id = "D" + (++n);
                ComparedItem left = byId.get(p.leftId());
                ComparedItem right = byId.get(p.rightId());
                if (left == null || right == null) { // an item that the repair pass removed
                    continue;
                }
                if (left.support() == ItemSupport.UNSUPPORTED || right.support() == ItemSupport.UNSUPPORTED) {
                    rejected.add(disagreement(id, p, left, right, voiceByKey, null, null,
                            Comparison.DisagreementRejectReason.SIDE_UNSUPPORTED, null));
                    continue;
                }
                pending.put(id, p);
                pairs.add(new PositionStances.Pair(id, statement(left, voiceByKey, byLabel),
                        statement(right, voiceByKey, byLabel)));
            }
            if (!pairs.isEmpty()) {
                try {
                    List<PositionStances.Verdict> verdicts = stances.judge(valid.topic() == null ? question : valid.topic(),
                            pairs, childContext.apply("answer.stance", generationCall));
                    stanceStatus = Comparison.ComparisonCheckStatus.DONE;
                    for (PositionStances.Verdict v : verdicts) {
                        CompareResultValidator.Proposal p = pending.get(v.key());
                        ComparedItem left = byId.get(p.leftId());
                        ComparedItem right = byId.get(p.rightId());
                        if (v.problem() != null) {
                            rejected.add(disagreement(v.key(), p, left, right, voiceByKey, null, null,
                                    Comparison.DisagreementRejectReason.NOT_VERIFIED, v.problem()));
                        } else if (v.conflicting()) {
                            accepted.add(disagreement(v.key(), p, left, right, voiceByKey, Comparison.DisagreementStance.CONFLICTING,
                                    v.confidence(), null, null));
                        } else {
                            rejected.add(disagreement(v.key(), p, left, right, voiceByKey,
                                    Comparison.DisagreementStance.valueOf(v.stance().name()), v.confidence(),
                                    v.stance() == PositionStances.Stance.CONFLICTING ? Comparison.DisagreementRejectReason.NOT_SURE
                                            : Comparison.DisagreementRejectReason.OTHER_STANCE, null));
                        }
                    }
                } catch (ModelException e) {
                    if (e.code() != null && e.code().startsWith("PROMPT_")) {
                        throw e; // the decision file is wrong: a bug, not an outage
                    }
                    stanceStatus = Comparison.ComparisonCheckStatus.UNAVAILABLE;
                    String why = e.code() + ": " + e.getMessage();
                    stanceReason = why;
                    pending.forEach((id, p) -> rejected.add(disagreement(id, p, byId.get(p.leftId()), byId.get(p.rightId()),
                            voiceByKey, null, null, Comparison.DisagreementRejectReason.NOT_VERIFIED, why)));
                }
            }
        }

        // ----- the comparison, its text and its citations
        List<Comparison.ComparedVoice> voices = new ArrayList<>();
        for (Voice v : gathered.voices()) {
            Map<ItemCategory, List<ComparedItem>> mine = items.get(v.key());
            voices.add(mine == null ? emptyVoice(v) : new Comparison.ComparedVoice(v.key(), v.name(), v.books(), v.passages().size(),
                    true, mine.get(ItemCategory.DEFINITION), mine.get(ItemCategory.ASSUMPTION), mine.get(ItemCategory.LIMITATION),
                    mine.get(ItemCategory.POSITION)));
        }
        // an author whose passages gave no statement that kept its citations is no more a side than one without passages
        long withStatements = voices.stream().filter(Comparison.ComparedVoice::hasItems).count();
        boolean two = withEvidence.size() >= 2;
        boolean compared = withStatements >= 2;
        Comparison.ComparisonOutcome outcome = compared ? Comparison.ComparisonOutcome.COMPARED
                : two ? Comparison.ComparisonOutcome.INCOMPLETE : Comparison.ComparisonOutcome.ONE_SIDED;
        List<UnsupportedClaim> unsupported = new ArrayList<>();
        items.values().forEach(m -> m.values().forEach(l -> l.stream().filter(i -> i.support() == ItemSupport.UNSUPPORTED)
                .forEach(i -> unsupported.add(new UnsupportedClaim(i.text(), i.labels(), i.labels().isEmpty() ? "UNCITED"
                        : "UNSUPPORTED", i.supportProbability())))));
        Comparison.ComparisonChecks checks = checks(valid.foreignRemoved(), dropped, valid.overLimit(), claimStatus, checked,
                flaggedFirst, repaired, unsupported.size(), uncheckedItems, claimReason, valid.proposals().size(),
                valid.malformedProposals(), valid.proposalsOverLimit(), stanceStatus, stanceReason);
        Comparison draft = new Comparison(Comparison.CURRENT_VERSION, outcome, valid.topic(),
                compared ? valid.relation() : null, valid.note(), voices, accepted, rejected, dropped, gathered.coverage(), checks);

        ComparisonText.Rendered rendered = ComparisonText.render(draft);
        ParsedAnswer answer = composer.parse(rendered.text(), byLabel.keySet(), mode);
        if (answer.markers().size() != rendered.markers().size()) {
            throw new IllegalStateException("The text of the comparison has " + answer.markers().size() + " markers, "
                    + rendered.markers().size() + " were written");
        }
        Comparison finished = withCitations(draft, ComparisonText.ordinals(rendered.markers()));
        return new Made(finished, answer, unsupported, support, generated);
    }

    // ----- prompt data

    private static List<Map<String, Object>> unitsForPrompt(List<Voice> voices) {
        List<Map<String, Object>> units = new ArrayList<>();
        for (Voice v : voices) {
            List<Map<String, Object>> passages = new ArrayList<>();
            for (AnswerComposer.Labelled p : v.passages()) {
                Map<String, Object> passage = new LinkedHashMap<>();
                passage.put("label", p.label());
                passage.put("title", p.passage().book().title());
                passage.put("header", AnswerComposer.header(p.passage()));
                passage.put("text", p.shownText());
                passages.add(passage);
            }
            Map<String, Object> unit = new LinkedHashMap<>();
            unit.put("key", v.key());
            unit.put("name", v.name());
            unit.put("passages", passages);
            units.add(unit);
        }
        return units;
    }

    /** The passages as the claim check gets them: exactly the text the model was shown for each label. */
    private static List<Map<String, Object>> checkPassages(List<Voice> voices) {
        List<Map<String, Object>> passages = new ArrayList<>();
        for (Voice v : voices) {
            for (AnswerComposer.Labelled p : v.passages()) {
                passages.add(Map.of("label", p.label(), "header", AnswerComposer.header(p.passage()), "text", p.shownText()));
            }
        }
        return passages;
    }

    private static List<ClaimSupport.ClaimItem> claimItems(Map<String, Map<ItemCategory, List<ComparedItem>>> items) {
        List<ClaimSupport.ClaimItem> all = new ArrayList<>();
        items.values().forEach(m -> m.values().forEach(l -> l.forEach(i -> all.add(
                new ClaimSupport.ClaimItem(i.id(), (i.term() == null ? "" : i.term() + ": ") + i.text(), i.labels())))));
        return all;
    }

    // ----- the repair pass

    /**
     * @param failure       why the repair pass could not be made or used; null when it was
     * @param stillDoubted  item id to probability for the items that stay doubted
     * @param unchecked     ids of items whose check of the repaired text gave no usable verdict
     */
    private record RepairOutcome(String failure, Map<String, Double> stillDoubted, Set<String> unchecked) {
    }

    /**
     * One call returns a revision for the flagged items (rewritten, other labels of the same author, or removed). Revised
     * items go through the rules again and, if they still cite their own author's passages, through the claim check once.
     * Items without a usable revision stay as they were and stay doubted. Nothing here fails the answer.
     */
    private RepairOutcome repair(String question, List<Map<String, Object>> units,
            Map<String, Map<ItemCategory, List<ComparedItem>>> items, Map<String, Double> doubted, GroundingMode mode,
            String answerLanguage, ModelOverride override, String boundary, CallContext repairContext,
            BiFunction<String, UUID, CallContext> childContext, UUID generationCall,
            List<Map<String, Object>> checkPassages, List<Comparison.ComparedDroppedItem> dropped, List<Voice> voices) {
        Map<String, ComparedItem> byId = new LinkedHashMap<>();
        items.values().forEach(m -> m.values().forEach(l -> l.forEach(i -> byId.put(i.id(), i))));
        List<Map<String, Object>> flagged = new ArrayList<>();
        doubted.forEach((id, probability) -> {
            ComparedItem item = byId.get(id);
            if (item != null) {
                flagged.add(Map.of("id", id, "author", CompareResultValidator.ownerOf(id), "category",
                        CompareResultValidator.categoryOf(id).name().toLowerCase(java.util.Locale.ROOT), "labels",
                        String.join(", ", item.labels()), "text", item.text(), "reason", item.labels().isEmpty()
                                ? "UNCITED" : "UNSUPPORTED"));
            }
        });
        Map<String, String> labelOwner = new HashMap<>();
        voices.forEach(v -> v.passages().forEach(p -> labelOwner.put(p.label(), v.key())));
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary);
        variables.put("question", question);
        variables.put("units", units);
        variables.put("flagged", flagged);
        variables.put("grounding", prompts.get(mode.promptId()).body().strip());
        variables.put("mode", mode.name());
        variables.put("answerLanguage", answerLanguage);
        GenerationResult result;
        try {
            result = generation.complete(new PromptCall("answer/repair-comparison", variables, override, repairContext));
        } catch (ModelException e) {
            if (e.code() != null && e.code().startsWith("PROMPT_")) {
                throw e;
            }
            log.warn("The repair of a comparison failed: {}", e.getMessage());
            return new RepairOutcome("The repair pass could not be made (" + e.code() + ")", doubted, Set.of());
        }
        record Revision(String id, boolean remove, String text, String term, boolean hasTerm, List<String> labels) {
        }
        List<Revision> revisions = new ArrayList<>();
        try {
            for (var revision : json.readTree(result.structuredJson()).path("revisions")) {
                revisions.add(new Revision(revision.path("id").asString("").strip(), revision.path("remove").asBoolean(false),
                        revision.path("text").asString("").replaceAll("\\s+", " ").strip(),
                        revision.path("term").asString("").strip(), revision.path("term").isString(),
                        CompareResultValidator.labelsOf(revision.path("labels"))));
            }
        } catch (RuntimeException e) {
            log.warn("The repair of a comparison could not be read: {}", e.getMessage());
            return new RepairOutcome("The repair pass could not be used (" + e.getClass().getSimpleName() + ")", doubted,
                    Set.of());
        }
        Map<String, Double> still = new LinkedHashMap<>(doubted);
        Map<String, ComparedItem> changed = new LinkedHashMap<>();
        for (Revision revision : revisions) {
            String id = revision.id();
            ComparedItem old = byId.get(id);
            if (old == null || !doubted.containsKey(id)) {
                continue; // only the flagged items are revised
            }
            if (revision.remove()) {
                removeItem(items, old);
                still.remove(id);
                dropped.add(new Comparison.ComparedDroppedItem(CompareResultValidator.ownerOf(id),
                        CompareResultValidator.categoryOf(id), old.text(), old.labels(),
                        Comparison.ItemDropReason.REMOVED_BY_REPAIR));
                continue;
            }
            List<String> own = new ArrayList<>();
            for (String label : revision.labels()) {
                if (CompareResultValidator.ownerOf(id).equals(labelOwner.get(label))) {
                    own.add(label);
                }
            }
            if (revision.text().isEmpty() || own.isEmpty()) {
                continue; // not a usable revision: the item stays doubted
            }
            String term = old.term() == null || !revision.hasTerm() ? old.term() : revision.term();
            ComparedItem revised = new ComparedItem(id, term == null || term.isEmpty() ? null : Texts.cut(term, 120),
                    Texts.cut(revision.text().replaceAll("\\[\\s*[Pp]\\d+(?:\\s*[,;]\\s*[Pp]\\d+)*\\s*\\]", ""),
                            CompareResultValidator.MAX_TEXT_CHARS), List.copyOf(own), List.of(), ItemSupport.NOT_CHECKED, null);
            replaceItem(items, old, revised);
            changed.put(id, revised);
        }
        Set<String> unchecked = new LinkedHashSet<>();
        if (!changed.isEmpty()) {
            List<ClaimSupport.ClaimItem> again = changed.values().stream().map(i -> new ClaimSupport.ClaimItem(i.id(),
                    (i.term() == null ? "" : i.term() + ": ") + i.text(), i.labels())).toList();
            ClaimSupport.ItemResult second;
            try {
                second = claims.checkItems(again, checkPassages, childContext.apply("answer.support-check", result.callId()));
            } catch (ModelException e) {
                if (e.code() != null && e.code().startsWith("PROMPT_")) {
                    throw e;
                }
                second = ClaimSupport.ItemResult.unavailable(e.code() + ": " + e.getMessage());
            }
            if (!second.ran()) {
                // the revised text cannot be judged: the answer keeps what it had, flagged
                changed.forEach((id, revised) -> replaceItem(items, revised, byId.get(id)));
                return new RepairOutcome("The repaired items could not be checked (" + second.reason() + ")", doubted,
                        Set.of());
            }
            changed.keySet().forEach(still::remove);
            still.putAll(second.unsupported());
            unchecked.addAll(second.unchecked());
        }
        return new RepairOutcome(null, still, unchecked);
    }

    private static void removeItem(Map<String, Map<ItemCategory, List<ComparedItem>>> items, ComparedItem item) {
        items.get(CompareResultValidator.ownerOf(item.id())).get(CompareResultValidator.categoryOf(item.id()))
                .remove(item);
    }

    private static void replaceItem(Map<String, Map<ItemCategory, List<ComparedItem>>> items, ComparedItem old, ComparedItem revised) {
        List<ComparedItem> list = items.get(CompareResultValidator.ownerOf(old.id())).get(CompareResultValidator.categoryOf(old.id()));
        int at = list.indexOf(old);
        if (at >= 0) {
            list.set(at, revised);
        }
    }

    /** Writes the verdict of the claim check on the items: doubted ones unsupported, unchecked ones not checked, the rest supported. */
    private static void mark(Map<String, Map<ItemCategory, List<ComparedItem>>> items, Map<String, Double> doubted, Set<String> unchecked) {
        items.values().forEach(m -> m.values().forEach(list -> {
            for (int i = 0; i < list.size(); i++) {
                ComparedItem item = list.get(i);
                if (doubted.containsKey(item.id())) {
                    list.set(i, item.withSupport(ItemSupport.UNSUPPORTED, doubted.get(item.id())));
                } else if (unchecked.contains(item.id())) {
                    list.set(i, item.withSupport(ItemSupport.NOT_CHECKED, null));
                } else {
                    list.set(i, item.withSupport(ItemSupport.SUPPORTED, null));
                }
            }
        }));
    }

    // ----- disagreements

    private static PositionStances.Statement statement(ComparedItem item, Map<String, Voice> voices,
            Map<String, AnswerComposer.Labelled> byLabel) {
        // the decision reads at most PositionStances.MAX_PASSAGES passages of a statement: the ones that share most words with
        // it (ties in the order the item cites them), not the first ones by label
        List<AnswerComposer.Labelled> cited = new ArrayList<>();
        for (String label : item.labels()) {
            AnswerComposer.Labelled p = byLabel.get(label);
            if (p != null && !cited.contains(p)) {
                cited.add(p);
            }
        }
        List<PositionStances.Passage> passages = new ArrayList<>();
        for (AnswerComposer.Labelled p : bestFirst(cited, AnswerComposer.Labelled::shownText,
                (item.term() == null ? "" : item.term() + " ") + item.text())) {
            passages.add(new PositionStances.Passage(p.label(), AnswerComposer.header(p.passage()), p.shownText()));
        }
        return new PositionStances.Statement(voices.get(CompareResultValidator.ownerOf(item.id())).name(),
                (item.term() == null ? "" : item.term() + ": ") + item.text(), passages);
    }

    private static final java.util.regex.Pattern NOT_WORD = java.util.regex.Pattern.compile("[^\\p{L}\\p{N}]+");

    /** The words of four letters or more, folded: what a statement and its passage can share. */
    static Set<String> words(String text) {
        Set<String> words = new LinkedHashSet<>();
        for (String w : NOT_WORD.split(com.personallibrary.shared.TextFolding.fold(text))) {
            if (w.length() >= 4) {
                words.add(w);
            }
        }
        return words;
    }

    /**
     * The passages ordered by how many words (of four letters or more) they share with the statement, the most first; passages
     * that share equally many stay in the order given.
     */
    static <T> List<T> bestFirst(List<T> passages, Function<T, String> textOf, String statement) {
        Set<String> wanted = words(statement);
        List<T> ordered = new ArrayList<>(passages);
        ordered.sort(java.util.Comparator.comparingInt((T p) -> -overlap(wanted, textOf.apply(p))));
        return ordered;
    }

    private static int overlap(Set<String> wanted, String passage) {
        Set<String> shared = words(passage);
        shared.retainAll(wanted);
        return shared.size();
    }

    private static Comparison.ComparedDisagreement disagreement(String id, CompareResultValidator.Proposal p, ComparedItem left,
            ComparedItem right, Map<String, Voice> voices, Comparison.DisagreementStance stance, Double confidence,
            Comparison.DisagreementRejectReason reason, String problem) {
        return new Comparison.ComparedDisagreement(id, p.topic(), p.summary(), side(left, voices), side(right, voices),
                stance, confidence, reason, problem);
    }

    private static Comparison.ComparedSide side(ComparedItem item, Map<String, Voice> voices) {
        String key = CompareResultValidator.ownerOf(item.id());
        return new Comparison.ComparedSide(key, voices.get(key).name(), item.id(),
                (item.term() == null ? "" : item.term() + ": ") + item.text(), List.of());
    }

    // ----- assembly

    private static Comparison.ComparisonChecks checks(int foreign, List<Comparison.ComparedDroppedItem> dropped, int overLimit,
            Comparison.ComparisonCheckStatus claimStatus, int checked, int flaggedFirst, boolean repaired, int unsupported,
            int unchecked, String claimReason, int proposed, int malformed, int proposalsOver,
            Comparison.ComparisonCheckStatus stanceStatus, String stanceReason) {
        return new Comparison.ComparisonChecks(foreign, dropped.size(), overLimit, claimStatus, checked, flaggedFirst, repaired,
                unsupported, unchecked, claimReason, proposed, malformed, proposalsOver, stanceStatus, stanceReason);
    }

    /** The comparison with the ordinals of the citations written on its items and on the sides of its disagreements. */
    private static Comparison withCitations(Comparison c, Map<String, List<Integer>> ordinals) {
        Map<String, List<Integer>> byItem = new HashMap<>(ordinals);
        List<Comparison.ComparedVoice> voices = new ArrayList<>();
        for (Comparison.ComparedVoice v : c.authors()) {
            voices.add(new Comparison.ComparedVoice(v.key(), v.name(), v.books(), v.passageCount(), v.hasEvidence(),
                    cited(v.definitions(), byItem), cited(v.assumptions(), byItem), cited(v.limitations(), byItem),
                    cited(v.positions(), byItem)));
        }
        Function<Comparison.ComparedDisagreement, Comparison.ComparedDisagreement> cite = d -> new Comparison.ComparedDisagreement(
                d.id(), d.topic(), d.summary(), side(d.left(), byItem), side(d.right(), byItem), d.stance(),
                d.confidence(), d.reason(), d.problem());
        return new Comparison(c.version(), c.outcome(), c.topic(), c.topicRelation(), c.relationNote(), voices,
                c.disagreements().stream().map(cite).toList(), c.rejectedDisagreements().stream().map(cite).toList(),
                c.droppedItems(), c.coverage(), c.checks());
    }

    private static Comparison.ComparedSide side(Comparison.ComparedSide s, Map<String, List<Integer>> byItem) {
        return new Comparison.ComparedSide(s.author(), s.authorName(), s.itemId(), s.text(), byItem.getOrDefault(s.itemId(), List.of()));
    }

    private static List<ComparedItem> cited(List<ComparedItem> items, Map<String, List<Integer>> byItem) {
        return items.stream().map(i -> i.withCitations(byItem.getOrDefault(i.id(), List.of()))).toList();
    }
}
