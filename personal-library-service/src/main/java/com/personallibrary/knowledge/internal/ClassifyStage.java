package com.personallibrary.knowledge.internal;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import com.personallibrary.catalog.IndexingMode;
import com.personallibrary.knowledge.ClassificationReport;
import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.organization.BookTagging;
import com.personallibrary.organization.BookTagging.AssignedTag;
import com.personallibrary.organization.BookTagging.ModelTag;
import com.personallibrary.organization.CategoryService;
import com.personallibrary.organization.CategoryService.CategoryNode;
import com.personallibrary.organization.CategoryService.ModelCategory;
import com.personallibrary.organization.CategorySuggestions;
import com.personallibrary.organization.Tag;
import com.personallibrary.organization.TagMatch;
import com.personallibrary.organization.TagSource;
import com.personallibrary.organization.TagVocabulary;
import com.personallibrary.organization.TagVocabulary.VocabularyTag;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageFatalException;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageMemo;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.StageWaitingException;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.TextFolding;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import com.personallibrary.shared.SafeText;

/**
 * {@code CLASSIFY}: the model proposes tags for a book and assigns it to the owner's categories.
 *
 * <ol>
 *   <li>{@value #PROPOSE}: a generation proposes up to eight labels and a shelf. The only generation call; in
 *       {@code BATCH} mode it goes into the vendor batch ({@link #toBatchRequests}).</li>
 *   <li>{@value #CANONICAL}: a choice decision per proposal among the nearest existing tags and "none of these"; a
 *       label that folds to an existing tag needs no decision.</li>
 *   <li>{@value #BOOK_TAGS}: a yes-no decision per candidate: the whole existing vocabulary, the mapped tags and the
 *       surviving new labels. Accepted ones are assigned, the most probable first.</li>
 *   <li>{@value #BOOK_CATEGORY} and {@value #BOOK_SUBCATEGORY}: a choice among the owner's categories, then among the
 *       subcategories of the chosen one. When nothing fits and the model proposed a shelf, the owner gets a
 *       suggestion.</li>
 * </ol>
 *
 * Every answer is stored with a hash of what it was asked, so a run with unchanged inputs makes no model call. The
 * result replaces the previous model tags and categories of the book in one transaction with the completion of the
 * job; the owner's tags, categories and removals are never touched. A vendor that does not answer makes the stage
 * wait (or fail on a rejected key); nothing is guessed in its place. The decisions run online in both indexing modes.
 */
@Component
class ClassifyStage implements Stage {

    static final StageKey KEY = com.personallibrary.knowledge.ClassificationService.STAGE;
    static final String PROPOSE = "organization/propose-tags";
    static final String CANONICAL = "organization/tag-canonical";
    static final String BOOK_TAGS = "organization/book-tags";
    static final String BOOK_CATEGORY = "organization/book-category";
    static final String BOOK_SUBCATEGORY = "organization/book-subcategory";

    static final String P_PROPOSE = "PROPOSE";
    static final String P_CANONICAL = "CANONICAL";
    static final String P_APPLIES = "APPLIES";
    static final String P_CATEGORY = "CATEGORY";
    static final String P_REPORT = "REPORT";
    static final String P_OWNER_SUB = "OWNER_SUB";

    /** The option every decision of this stage offers for "none of the listed". */
    static final String NONE = "NONE_OF_THESE";

    private static final SecureRandom RANDOM = new SecureRandom();

    record Proposal(String label, String description) {
    }

    record Proposed(List<Proposal> tags, List<String> categoryPath) {
    }

    /** {@code tagId} null: no existing tag means the same; {@code p} is the confidence of the decision. */
    record Same(String label, String tagId, Double p) {
    }

    record SameMemo(List<Same> items) {
    }

    record AcceptedTag(String key, double p) {
    }

    record AppliesMemo(List<AcceptedTag> accepted, int asked) {
    }

    record CategoryMemo(String topId, String topName, Double topP, String subId, String subName, Double subP,
            UUID subCall, int asked) {
    }

    /**
     * A tag the applicability decision is asked about. The key is the folded name, not an id: a label the model
     * introduced in an earlier run is an existing tag in the next one, and the question must not change with that.
     */
    record Candidate(String key, String name, String description, boolean isNew) {
    }

    /** What the model calls of this run were: counted for the summary. */
    private static final class Run {
        int generations;
        int requests;
        final List<String> notes = new ArrayList<>();
    }

    private final BookProfiles profiles;
    private final TagVocabulary vocabulary;
    private final TagRelevance relevance;
    private final BookTagging tagging;
    private final CategoryService categories;
    private final CategorySuggestions suggestions;
    private final GenerationGateway generation;
    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final StageMemo memo;
    private final JsonMapper json;

    ClassifyStage(BookProfiles profiles, TagVocabulary vocabulary, TagRelevance relevance, BookTagging tagging,
            CategoryService categories, CategorySuggestions suggestions, GenerationGateway generation,
            ClassificationGateway classification, PromptRepository prompts, StageMemo memo, JsonMapper json) {
        this.profiles = profiles;
        this.vocabulary = vocabulary;
        this.relevance = relevance;
        this.tagging = tagging;
        this.categories = categories;
        this.suggestions = suggestions;
        this.generation = generation;
        this.classification = classification;
        this.prompts = prompts;
        this.memo = memo;
        this.json = json;
    }

    @Override
    public StageKey key() {
        return KEY;
    }

    /** The chunks carry the representative text and the section tree is behind them; the vectors are not needed. */
    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.CHUNK);
    }

    /** Runs again whenever the chunks are made again; the stored answers make that free when the profile is unchanged. */
    @Override
    public Set<StageKey> softAfter() {
        // after the embeddings too: the book is ready for questions first, and the two stages do not compete for a
        // vendor batch; a failed EMBED does not stop the classification, which needs only the text
        return Set.of(StageKey.CHUNK, StageKey.EMBED);
    }

    @Override
    public int version() {
        return ClassifyRules.STAGE_VERSION;
    }

    @Override
    public boolean enrichment() {
        return true;
    }

    /** The classification needs the text, not the embeddings; an owner decision on a batch does not hold it back. */
    @Override
    public boolean proceedsWhileOwnerDecides() {
        return true;
    }

    /**
     * A book that was skipped as "not enough to classify" (no run ever finished) is outdated as soon as something that
     * says what it is about exists: the owner added a tag or a description, or the text and the sections became
     * available. A book that was classified is not asked again by itself (the stored answers make a repeat free, and the
     * owner decides when to pay for a new one).
     */
    @Override
    public boolean outdated(BookId bookId) {
        return memo.latest(bookId, KEY, P_REPORT).isEmpty() && profiles.build(bookId).hasEvidence();
    }

    @Override
    public boolean supportsBatch() {
        return true;
    }

    // ---------------------------------------------------------------------------------------------------- batch

    /** The proposal request, when the book's profile has no stored proposal yet; the decisions are never batched. */
    @Override
    public List<BatchGateway.Work> toBatchRequests(StageContext context) {
        BookProfile profile = profiles.build(context.bookId());
        if (!profile.hasEvidence()) {
            return List.of();
        }
        String hash = proposeHash(profile);
        if (memo.find(context.bookId(), KEY, P_PROPOSE, hash).isPresent()) {
            return List.of();
        }
        return List.of(new BatchGateway.GenerationWork(P_PROPOSE + "|" + hash, proposeCall(context.bookId(), profile)));
    }

    @Override
    public void applyBatchResults(StageContext context, List<BatchGateway.Item> items) {
        BookId bookId = context.bookId();
        BookProfile profile = profiles.build(bookId);
        String hash = proposeHash(profile);
        for (BatchGateway.Item item : items) {
            context.checkActive();
            if (!item.key().equals(P_PROPOSE + "|" + hash) || item.status() != BatchGateway.ItemStatus.SUCCEEDED
                    || item.generation() == null || item.generation().structuredJson() == null) {
                continue; // not answered, invalid, or asked for another profile: the next round asks again
            }
            Proposed proposed = parse(item.generation().structuredJson());
            String stored = json.writeValueAsString(proposed);
            UUID callId = item.generation().callId();
            context.fenced(t -> {
                StageMemo.save(t, bookId, KEY, P_PROPOSE, hash, stored, callId);
                return null;
            });
        }
    }

    // ---------------------------------------------------------------------------------------------------- run

    @Override
    public StageOutcome runOnline(StageContext context) {
        BookId bookId = context.bookId();
        BookProfile profile = profiles.build(bookId);
        if (!profile.hasEvidence()) {
            return context.complete(t -> StageOutcome.skipped("Not enough to classify: the book has no description,"
                    + " contents, text or tags of the owner"));
        }
        Run run = new Run();
        BookTagging.BookTagState state = tagging.tagsOf(bookId);

        // 1. Proposals
        UUID[] proposeCall = new UUID[1];
        Proposed proposed = proposed(context, profile, run, proposeCall);

        // 2. Map the proposals onto the vocabulary (a label the owner deleted from it is not proposed again)
        Set<UUID> userTags = new LinkedHashSet<>();
        state.tags().stream().filter(t -> t.source() == TagSource.USER).forEach(t -> userTags.add(t.id()));
        Set<UUID> rejected = new LinkedHashSet<>();
        state.rejected().forEach(r -> rejected.add(r.id()));
        Set<String> deleted = vocabulary.deletedByOwner(proposed.tags().stream().map(Proposal::label).toList());
        List<Proposal> usable = proposed.tags().stream().filter(p -> !deleted.contains(Tag.normalize(p.label())))
                .toList();
        UUID[] canonicalCall = new UUID[1];
        List<Same> same = canonicalise(context, profile, usable, run, canonicalCall);

        List<ClassificationReport.ProposalOutcome> outcomes = new ArrayList<>();
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        Map<UUID, String> existingNames = new HashMap<>();
        int newLabels = 0;
        for (Proposal proposal : proposed.tags()) {
            if (deleted.contains(Tag.normalize(proposal.label()))) {
                outcomes.add(outcome(proposal, "DELETED_BY_OWNER", proposal.label()));
            }
        }
        for (int i = 0; i < usable.size(); i++) {
            Proposal proposal = usable.get(i);
            Same s = same.get(i);
            if (s.tagId() != null) {
                UUID tagId = UUID.fromString(s.tagId());
                VocabularyTag tag = vocabularyTag(tagId);
                if (tag == null) {
                    continue;
                }
                existingNames.put(tagId, tag.name());
                if (rejected.contains(tagId)) {
                    outcomes.add(outcome(proposal, "REJECTED", tag.name()));
                } else if (userTags.contains(tagId)) {
                    outcomes.add(outcome(proposal, "OWNER_HAS_IT", tag.name()));
                } else {
                    outcomes.add(outcome(proposal, "EXISTING", tag.name()));
                    candidates.putIfAbsent(Tag.normalize(tag.name()), new Candidate(Tag.normalize(tag.name()),
                            tag.name(), describe(tag.description()), false));
                }
            } else if (newLabels >= ClassifyRules.MAX_NEW_TAGS) {
                outcomes.add(outcome(proposal, "CAPPED", proposal.label()));
            } else {
                newLabels++;
                outcomes.add(outcome(proposal, "NEW", proposal.label()));
                String key = Tag.normalize(proposal.label());
                candidates.putIfAbsent(key, new Candidate(key, proposal.label(), describe(proposal.description()), true));
            }
        }

        // 3. Is each candidate a subject of the book? The candidates are the proposals and the few tags of the
        // vocabulary that are about what the book is about, not the whole vocabulary.
        Set<UUID> skip = new LinkedHashSet<>(userTags);
        skip.addAll(rejected);
        for (VocabularyTag tag : vendor(() -> relevance.select(bookId, profile, skip))) {
            candidates.putIfAbsent(Tag.normalize(tag.name()), new Candidate(Tag.normalize(tag.name()), tag.name(),
                    describe(tag.description()), false));
        }
        UUID[] appliesCall = new UUID[1];
        AppliesMemo applies = applies(context, profile, candidates, run, appliesCall);
        int room = Math.min(ClassifyRules.MAX_MODEL_TAGS,
                Math.max(0, com.personallibrary.organization.BookTagging.TAGS_MAX - userTags.size()));
        List<String> order = new ArrayList<>(candidates.keySet());
        List<AcceptedTag> chosen = applies.accepted().stream()
                .filter(a -> candidates.containsKey(a.key()))
                .sorted(tieBreak(candidates, order))
                .limit(room).toList();
        List<ModelTag> modelTags = new ArrayList<>();
        List<ClassificationReport.TagOutcome> tagOutcomes = new ArrayList<>();
        for (AcceptedTag a : chosen) {
            Candidate c = candidates.get(a.key());
            modelTags.add(new ModelTag(c.name(), a.p(), appliesCall[0], c.isNew() ? c.description() : null));
            tagOutcomes.add(new ClassificationReport.TagOutcome(c.name(), a.p(), c.isNew()));
        }

        // 4. Categories
        UUID[] categoryCall = new UUID[1];
        UUID[] subcategoryCall = new UUID[1];
        CategoryResult category = categorise(context, profile, proposed.categoryPath(), run, categoryCall,
                subcategoryCall);

        UUID aboutCall = appliesCall[0];
        ClassificationReport report = new ClassificationReport(outcomes, tagOutcomes, applies.asked(), category.report(),
                new ClassificationReport.Calls(proposeCall[0], canonicalCall[0], appliesCall[0], categoryCall[0],
                        subcategoryCall[0]));
        String summary = summary(modelTags, category, run, existingNames.size());
        String reportJson = json.writeValueAsString(report);
        return context.complete(t -> {
            // what the owner did while the models were being asked is read again inside these writes, under the
            // book's lock: removed tags, owner tags, the owner's categories
            tagging.replaceModelTags(bookId, modelTags);
            boolean applied = categories.replaceModelCategories(bookId, category.ownerCategorised() ? List.of()
                    : category.assignments());
            suggestions.replaceOpen(bookId, applied && !category.ownerCategorised() ? category.suggestions()
                    : category.ownerSuggestions(), aboutCall != null ? aboutCall : categoryCall[0]);
            StageMemo.save(t, bookId, KEY, P_REPORT, StageMemo.hash(reportJson), reportJson, null);
            return StageOutcome.done(summary);
        });
    }

    /**
     * Which accepted tags survive the limit when there are more than the book has room for: the most probable first;
     * on a tie an existing tag before a new one, then the one more relevant to the book (the order the candidates
     * were chosen in: the model's own proposals, then the vocabulary by relevance), then the name.
     */
    static Comparator<AcceptedTag> tieBreak(Map<String, Candidate> candidates, List<String> relevanceOrder) {
        return Comparator.comparingDouble(AcceptedTag::p).reversed()
                .thenComparing((AcceptedTag a) -> candidates.get(a.key()).isNew())
                .thenComparingInt(a -> relevanceOrder.indexOf(a.key()))
                .thenComparing(AcceptedTag::key);
    }

    // ---------------------------------------------------------------------------------------------- proposals

    private String proposeHash(BookProfile profile) {
        return StageMemo.hash(prompts.get(PROPOSE).sha256(), Integer.toString(ClassifyRules.MAX_PROPOSALS),
                profile.text());
    }

    private PromptCall proposeCall(BookId bookId, BookProfile profile) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(profile.text()));
        variables.put("profile", profile.text());
        variables.put("maxTags", ClassifyRules.MAX_PROPOSALS);
        return PromptCall.of(PROPOSE, variables, CallContext.of("CLASSIFY_PROPOSE").forBook(bookId.value()));
    }

    private Proposed proposed(StageContext context, BookProfile profile, Run run, UUID[] callOut) {
        BookId bookId = context.bookId();
        String hash = proposeHash(profile);
        Optional<StageMemo.Stored> stored = memo.find(bookId, KEY, P_PROPOSE, hash);
        if (stored.isPresent()) {
            callOut[0] = stored.get().callId();
            return json.readValue(stored.get().json(), Proposed.class);
        }
        if (context.mode() == IndexingMode.BATCH) {
            // A book in batch mode never asks for batchable work online on its own: the profile changed after the
            // request was made. The stage waits and the next round puts the new request into a batch.
            throw new StageWaitingException("the book changed while its tag proposal was awaited; asking again in a"
                    + " batch", null);
        }
        context.checkActive();
        GenerationResult result = vendor(() -> generation.complete(proposeCall(bookId, profile)));
        run.generations++;
        run.requests++;
        Proposed proposed = parse(result.structuredJson());
        String json = this.json.writeValueAsString(proposed);
        UUID callId = result.callId();
        context.fenced(t -> {
            StageMemo.save(t, bookId, KEY, P_PROPOSE, hash, json, callId);
            return null;
        });
        callOut[0] = callId;
        return proposed;
    }

    /** The answer of the proposal prompt, cleaned: distinct labels within the limits, at most the proposal count. */
    Proposed parse(String structuredJson) {
        JsonNode node = json.readTree(structuredJson);
        List<Proposal> tags = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode t : node.path("tags")) {
            String label = Tag.displayName(t.path("label").asString(""));
            if (label.isEmpty() || label.length() > BookTagging.TAG_MAX || !seen.add(Tag.normalize(label))
                    || tags.size() >= ClassifyRules.MAX_PROPOSALS) {
                continue;
            }
            tags.add(new Proposal(label, BookProfile.clean(t.path("description").asString(""))));
        }
        List<String> path = new ArrayList<>();
        for (JsonNode p : node.path("categoryPath")) {
            String name = TextFolding.display(p.asString(""));
            if (!name.isEmpty() && name.length() <= 100 && path.size() < 2) {
                path.add(name);
            }
        }
        if (path.size() == 2 && TextFolding.key(path.get(0)).equals(TextFolding.key(path.get(1)))) {
            path.remove(1);
        }
        return new Proposed(tags, path);
    }

    // ---------------------------------------------------------------------------------------- canonicalise

    private List<Same> canonicalise(StageContext context, BookProfile profile, List<Proposal> proposals, Run run,
            UUID[] callOut) {
        BookId bookId = context.bookId();
        Same[] result = new Same[proposals.size()];
        List<Integer> pending = new ArrayList<>();
        Map<Integer, List<VocabularyTag>> nearest = new HashMap<>();
        for (int i = 0; i < proposals.size(); i++) {
            Proposal proposal = proposals.get(i);
            Optional<VocabularyTag> exact = vocabulary.exact(proposal.label());
            if (exact.isPresent()) {
                result[i] = new Same(proposal.label(), exact.get().id().toString(), 1.0);
                continue;
            }
            List<VocabularyTag> near = vocabulary
                    .nearest(proposal.label(), ClassifyRules.MAX_CANDIDATES, ClassifyRules.MIN_SIMILARITY).stream()
                    .filter(t -> !NONE.equalsIgnoreCase(t.name())).toList();
            Optional<VocabularyTag> alike = near.stream().filter(t -> TagMatch.same(proposal.label(), t.name()))
                    .findFirst();
            if (alike.isPresent()) {
                // "domain-driven design", "Domain driven design." and "domain driven design (DDD)" are one tag
                result[i] = new Same(proposal.label(), alike.get().id().toString(), 1.0);
                continue;
            }
            if (near.isEmpty()) {
                result[i] = new Same(proposal.label(), null, null);
            } else {
                pending.add(i);
                nearest.put(i, near);
            }
        }
        if (!pending.isEmpty()) {
            StringBuilder signature = new StringBuilder();
            List<Map<String, Object>> items = new ArrayList<>();
            for (int i : pending) {
                Proposal proposal = proposals.get(i);
                List<Map<String, Object>> options = new ArrayList<>();
                signature.append(i).append(':').append(proposal.label()).append(':').append(proposal.description());
                Set<String> shownNames = new LinkedHashSet<>();
                for (VocabularyTag tag : nearest.get(i)) {
                    if (!shownNames.add(data(tag.name()).toLowerCase(Locale.ROOT))) {
                        continue; // two names that read the same once cleaned are one option
                    }
                    Map<String, Object> option = new LinkedHashMap<>();
                    option.put("key", tag.id().toString());
                    option.put("name", data(tag.name()));
                    option.put("label", data(label(tag.name(), tag.description())));
                    options.add(option);
                    signature.append(';').append(tag.id()).append('=').append(tag.name()).append('=')
                            .append(tag.description());
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("key", Integer.toString(i));
                item.put("label", data(proposal.label()));
                item.put("description", data(proposal.description()));
                item.put("candidates", options);
                items.add(item);
                signature.append('\n');
            }
            String hash = StageMemo.hash(prompts.get(CANONICAL).sha256(), profile.summary(), signature.toString());
            Optional<StageMemo.Stored> stored = memo.find(bookId, KEY, P_CANONICAL, hash);
            SameMemo answers;
            if (stored.isPresent()) {
                answers = json.readValue(stored.get().json(), SameMemo.class);
                callOut[0] = stored.get().callId();
            } else {
                context.checkActive();
                Map<String, Object> variables = new LinkedHashMap<>();
                variables.put("boundary", boundary(profile.summary() + signature));
                variables.put("summary", profile.summary());
                variables.put("proposals", items);
                DecisionOutcome outcome = vendor(() -> classification.decide(DecisionCall.of(CANONICAL, variables,
                        CallContext.of("CLASSIFY_CANONICAL").forBook(bookId.value()))));
                run.requests += outcome.callIds().size();
                List<Same> decided = new ArrayList<>();
                for (int i : pending) {
                    decided.add(sameOf(outcome, i, proposals.get(i), nearest.get(i)));
                }
                answers = new SameMemo(decided);
                String memoJson = json.writeValueAsString(answers);
                UUID callId = outcome.callId();
                context.fenced(t -> {
                    StageMemo.save(t, bookId, KEY, P_CANONICAL, hash, memoJson, callId);
                    return null;
                });
                callOut[0] = callId;
            }
            for (int k = 0; k < pending.size(); k++) {
                result[pending.get(k)] = answers.items().get(k);
            }
        }
        return List.of(result);
    }

    /** The decision's answer for one proposal: the existing tag it chose, or none (a new label). */
    private static Same sameOf(DecisionOutcome outcome, int index, Proposal proposal, List<VocabularyTag> near) {
        DecisionAnswer answer = outcome.answer("same-as", Integer.toString(index));
        if (answer instanceof DecisionAnswer.Choice choice && choice.accepted()) {
            for (VocabularyTag tag : near) {
                if (data(tag.name()).equals(choice.option())) {
                    return new Same(proposal.label(), tag.id().toString(), choice.confidence());
                }
            }
        }
        return new Same(proposal.label(), null, null);
    }

    // ------------------------------------------------------------------------------------------ applicability

    private AppliesMemo applies(StageContext context, BookProfile profile, Map<String, Candidate> candidates, Run run,
            UUID[] callOut) {
        if (candidates.isEmpty()) {
            return new AppliesMemo(List.of(), 0);
        }
        BookId bookId = context.bookId();
        List<Candidate> sorted = candidates.values().stream().sorted(Comparator.comparing(Candidate::key)).toList();
        StringBuilder signature = new StringBuilder();
        List<Map<String, Object>> items = new ArrayList<>();
        for (Candidate c : sorted) {
            signature.append(c.key()).append('=').append(c.name()).append('=').append(c.description()).append('\n');
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", c.key());
            item.put("name", data(c.name()));
            item.put("description", data(c.description()));
            items.add(item);
        }
        String hash = StageMemo.hash(prompts.get(BOOK_TAGS).sha256(), profile.compact(), signature.toString());
        Optional<StageMemo.Stored> stored = memo.find(bookId, KEY, P_APPLIES, hash);
        if (stored.isPresent()) {
            callOut[0] = stored.get().callId();
            return json.readValue(stored.get().json(), AppliesMemo.class);
        }
        context.checkActive();
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(profile.compact() + signature));
        variables.put("profile", profile.compact());
        variables.put("candidates", items);
        DecisionOutcome outcome = vendor(() -> classification.decide(DecisionCall.of(BOOK_TAGS, variables,
                CallContext.of("CLASSIFY_TAGS").forBook(bookId.value()))));
        run.requests += outcome.callIds().size();
        List<AcceptedTag> accepted = new ArrayList<>();
        for (String key : outcome.acceptedItems("applies")) {
            if (outcome.yesNo("applies", key) instanceof DecisionAnswer.YesNo yes) {
                accepted.add(new AcceptedTag(key, yes.probability()));
            }
        }
        AppliesMemo answers = new AppliesMemo(accepted, sorted.size());
        String memoJson = json.writeValueAsString(answers);
        UUID callId = outcome.callId();
        context.fenced(t -> {
            StageMemo.save(t, bookId, KEY, P_APPLIES, hash, memoJson, callId);
            return null;
        });
        callOut[0] = callId;
        return answers;
    }

    // ----------------------------------------------------------------------------------------------- category

    /** The categories of the run: what to assign, what to suggest, and how it is reported. */
    record CategoryResult(boolean ownerCategorised, List<ModelCategory> assignments,
            List<CategorySuggestions.Proposal> suggestions, List<CategorySuggestions.Proposal> ownerSuggestions,
            ClassificationReport.CategoryOutcome report) {
    }

    /** The decision about the subcategory of a top-level category the owner chose; memoised as {@value #P_OWNER_SUB}. */
    record OwnerSubMemo(String subId, String subName, Double p, UUID call) {
    }

    private CategoryResult categorise(StageContext context, BookProfile profile, List<String> path, Run run,
            UUID[] topCall, UUID[] subCall) {
        BookId bookId = context.bookId();
        CategoryService.BookCategoryState current = categories.categoriesOf(bookId);
        List<CategoryService.AssignedCategory> owned = current.categories().stream()
                .filter(c -> c.source() == TagSource.USER).toList();
        if (!owned.isEmpty()) {
            // The owner's categorisation is authoritative: the model assigns nothing. When the owner chose only a top
            // level category that has subcategories, the model may suggest one (never assign it).
            List<CategorySuggestions.Proposal> own = ownerSubSuggestion(context, profile, owned, current, run, subCall);
            List<String> ownPath = own.isEmpty() ? List.of() : List.of(own.get(0).parentName(), own.get(0).name());
            return new CategoryResult(true, List.of(), List.of(), own, new ClassificationReport.CategoryOutcome(
                    "OWNER_CATEGORISED", null, null, null, ownPath));
        }
        Set<UUID> rejected = new LinkedHashSet<>();
        current.rejected().forEach(r -> rejected.add(r.id()));
        List<CategoryNode> tree = categories.tree().stream().filter(c -> !rejected.contains(c.id())).toList();
        CategoryMemo decided = null;
        if (!tree.isEmpty()) {
            StringBuilder signature = new StringBuilder();
            for (CategoryNode top : tree) {
                signature.append(top.id()).append('=').append(top.name());
                for (CategoryNode sub : top.children()) {
                    if (!rejected.contains(sub.id())) {
                        signature.append(',').append(sub.id()).append('=').append(sub.name());
                    }
                }
                signature.append('\n');
            }
            String hash = StageMemo.hash(prompts.get(BOOK_CATEGORY).sha256(), prompts.get(BOOK_SUBCATEGORY).sha256(),
                    profile.compact(), signature.toString());
            Optional<StageMemo.Stored> stored = memo.find(bookId, KEY, P_CATEGORY, hash);
            if (stored.isPresent()) {
                decided = json.readValue(stored.get().json(), CategoryMemo.class);
                topCall[0] = stored.get().callId();
                subCall[0] = decided.subCall();
            } else {
                decided = decideCategory(context, profile, tree, rejected, run, topCall, subCall);
                String memoJson = json.writeValueAsString(decided);
                UUID callId = topCall[0];
                context.fenced(t -> {
                    StageMemo.save(t, bookId, KEY, P_CATEGORY, hash, memoJson, callId);
                    return null;
                });
            }
        }
        List<ModelCategory> assignments = new ArrayList<>();
        String topName = decided == null ? null : decided.topName();
        String subName = decided == null ? null : decided.subName();
        Double probability = null;
        if (decided != null && decided.subId() != null) {
            assignments.add(new ModelCategory(UUID.fromString(decided.subId()), decided.subP(), subCall[0]));
            probability = decided.subP();
        } else if (decided != null && decided.topId() != null) {
            assignments.add(new ModelCategory(UUID.fromString(decided.topId()), decided.topP(), topCall[0]));
            probability = decided.topP();
        }
        List<CategorySuggestions.Proposal> suggested = suggestion(path, categories.tree(), topName, subName,
                decided != null && decided.topId() != null);
        String state = tree.isEmpty() ? "NO_TAXONOMY" : assignments.isEmpty() ? "NONE" : "ASSIGNED";
        List<String> suggestionPath = suggested.isEmpty() ? List.of() : suggested.get(0).parentName() == null
                ? List.of(suggested.get(0).name()) : List.of(suggested.get(0).parentName(), suggested.get(0).name());
        return new CategoryResult(false, assignments, suggested, List.of(), new ClassificationReport.CategoryOutcome(
                state, topName, subName, probability, suggestionPath));
    }

    /**
     * The owner put the book into a top-level category that has subcategories and into none of them: the model is asked
     * which subcategory fits, and the answer is offered as a suggestion (an existing path, accepted with one click),
     * never assigned. Nothing is asked when the owner chose a subcategory, or a category without any.
     */
    private List<CategorySuggestions.Proposal> ownerSubSuggestion(StageContext context, BookProfile profile,
            List<CategoryService.AssignedCategory> owned, CategoryService.BookCategoryState current, Run run,
            UUID[] subCall) {
        Set<UUID> rejected = new LinkedHashSet<>();
        current.rejected().forEach(r -> rejected.add(r.id()));
        Set<UUID> ownedIds = new LinkedHashSet<>();
        owned.forEach(c -> ownedIds.add(c.id()));
        for (CategoryNode top : categories.tree()) {
            if (!ownedIds.contains(top.id())) {
                continue;
            }
            List<CategoryNode> subs = top.children().stream().filter(c -> !rejected.contains(c.id())).toList();
            if (subs.isEmpty() || subs.stream().anyMatch(c -> ownedIds.contains(c.id()))
                    || top.children().stream().anyMatch(c -> ownedIds.contains(c.id()))) {
                continue;
            }
            StringBuilder signature = new StringBuilder(top.id() + "=" + top.name());
            for (CategoryNode sub : subs) {
                signature.append(',').append(sub.id()).append('=').append(sub.name());
            }
            String hash = StageMemo.hash(prompts.get(BOOK_SUBCATEGORY).sha256(), profile.compact(),
                    signature.toString());
            BookId bookId = context.bookId();
            OwnerSubMemo decided;
            Optional<StageMemo.Stored> stored = memo.find(bookId, KEY, P_OWNER_SUB, hash);
            if (stored.isPresent()) {
                decided = json.readValue(stored.get().json(), OwnerSubMemo.class);
            } else {
                List<Map<String, Object>> options = new ArrayList<>();
                for (CategoryNode sub : subs) {
                    Map<String, Object> option = new LinkedHashMap<>();
                    option.put("key", sub.id().toString());
                    option.put("name", data(sub.name()));
                    option.put("label", data(sub.name()));
                    options.add(option);
                }
                context.checkActive();
                Map<String, Object> variables = new LinkedHashMap<>();
                variables.put("boundary", boundary(profile.compact() + signature));
                variables.put("profile", profile.compact());
                variables.put("category", data(top.name()));
                variables.put("subcategories", options);
                DecisionOutcome outcome = vendor(() -> classification.decide(DecisionCall.of(BOOK_SUBCATEGORY,
                        variables, CallContext.of("CLASSIFY_SUBCATEGORY").forBook(bookId.value()))));
                run.requests += outcome.callIds().size();
                decided = new OwnerSubMemo(null, null, null, outcome.callId());
                if (outcome.answer("subcategory", null) instanceof DecisionAnswer.Choice choice && choice.accepted()) {
                    CategoryNode found = subs.stream().filter(c -> data(c.name()).equals(choice.option())).findFirst()
                            .orElse(null);
                    if (found != null) {
                        decided = new OwnerSubMemo(found.id().toString(), found.name(), choice.confidence(),
                                outcome.callId());
                    }
                }
                String memoJson = json.writeValueAsString(decided);
                UUID callId = outcome.callId();
                context.fenced(t -> {
                    StageMemo.save(t, bookId, KEY, P_OWNER_SUB, hash, memoJson, callId);
                    return null;
                });
            }
            subCall[0] = decided.call();
            if (decided.subId() != null) {
                return List.of(new CategorySuggestions.Proposal(top.name(), decided.subName(), true));
            }
            return List.of();
        }
        return List.of();
    }

    private CategoryMemo decideCategory(StageContext context, BookProfile profile, List<CategoryNode> tree,
            Set<UUID> rejected, Run run, UUID[] topCall, UUID[] subCall) {
        BookId bookId = context.bookId();
        List<Map<String, Object>> options = new ArrayList<>();
        for (CategoryNode top : tree) {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("key", top.id().toString());
            option.put("name", data(top.name()));
            String subs = top.children().stream().filter(c -> !rejected.contains(c.id())).map(c -> data(c.name()))
                    .reduce((a, b) -> a + ", " + b).orElse("");
            option.put("label", subs.isEmpty() ? data(top.name()) : data(top.name()) + " (" + subs + ")");
            options.add(option);
        }
        context.checkActive();
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(profile.compact() + options));
        variables.put("profile", profile.compact());
        variables.put("categories", options);
        DecisionOutcome top = vendor(() -> classification.decide(DecisionCall.of(BOOK_CATEGORY, variables,
                CallContext.of("CLASSIFY_CATEGORY").forBook(bookId.value()))));
        run.requests += top.callIds().size();
        topCall[0] = top.callId();
        DecisionAnswer answer = top.answer("category", null);
        if (!(answer instanceof DecisionAnswer.Choice choice) || !choice.accepted()) {
            return new CategoryMemo(null, null, null, null, null, null, null, tree.size());
        }
        CategoryNode chosen = tree.stream().filter(c -> data(c.name()).equals(choice.option())).findFirst()
                .orElse(null);
        if (chosen == null) {
            return new CategoryMemo(null, null, null, null, null, null, null, tree.size());
        }
        List<CategoryNode> subs = chosen.children().stream().filter(c -> !rejected.contains(c.id())).toList();
        if (subs.isEmpty()) {
            return new CategoryMemo(chosen.id().toString(), chosen.name(), choice.confidence(), null, null, null, null,
                    tree.size());
        }
        List<Map<String, Object>> subOptions = new ArrayList<>();
        for (CategoryNode sub : subs) {
            Map<String, Object> option = new LinkedHashMap<>();
            option.put("key", sub.id().toString());
            option.put("name", data(sub.name()));
            option.put("label", data(sub.name()));
            subOptions.add(option);
        }
        context.checkActive();
        Map<String, Object> subVariables = new LinkedHashMap<>();
        subVariables.put("boundary", boundary(profile.compact() + subOptions));
        subVariables.put("profile", profile.compact());
        subVariables.put("category", data(chosen.name()));
        subVariables.put("subcategories", subOptions);
        DecisionOutcome sub = vendor(() -> classification.decide(DecisionCall.of(BOOK_SUBCATEGORY, subVariables,
                CallContext.of("CLASSIFY_SUBCATEGORY").forBook(bookId.value()))));
        run.requests += sub.callIds().size();
        subCall[0] = sub.callId();
        if (sub.answer("subcategory", null) instanceof DecisionAnswer.Choice subChoice && subChoice.accepted()) {
            CategoryNode found = subs.stream().filter(c -> data(c.name()).equals(subChoice.option())).findFirst()
                    .orElse(null);
            if (found != null) {
                return new CategoryMemo(chosen.id().toString(), chosen.name(), choice.confidence(),
                        found.id().toString(), found.name(), subChoice.confidence(), sub.callId(), tree.size());
            }
        }
        return new CategoryMemo(chosen.id().toString(), chosen.name(), choice.confidence(), null, null, null,
                sub.callId(), tree.size());
    }

    /**
     * The shelf the model proposed becomes a suggestion only when it does not exist and the decision put the book
     * nowhere that deep: nothing assigned, or only the proposed top-level category assigned and its proposed
     * subcategory missing.
     */
    static List<CategorySuggestions.Proposal> suggestion(List<String> path, List<CategoryNode> tree, String assignedTop,
            String assignedSub, boolean topAssigned) {
        if (path.isEmpty()) {
            return List.of();
        }
        String top = path.get(0);
        String sub = path.size() > 1 ? path.get(1) : null;
        CategoryNode existingTop = tree.stream().filter(c -> TextFolding.key(c.name()).equals(TextFolding.key(top)))
                .findFirst().orElse(null);
        boolean subExists = existingTop != null && sub != null && existingTop.children().stream()
                .anyMatch(c -> TextFolding.key(c.name()).equals(TextFolding.key(sub)));
        if (sub == null) {
            return existingTop != null || topAssigned ? List.of()
                    : List.of(new CategorySuggestions.Proposal(null, top));
        }
        if (subExists || assignedSub != null) {
            return List.of();
        }
        if (topAssigned && (assignedTop == null || !TextFolding.key(assignedTop).equals(TextFolding.key(top)))) {
            return List.of(); // the decision chose another shelf than the proposal: that answer stands
        }
        return List.of(new CategorySuggestions.Proposal(top, sub));
    }

    // -------------------------------------------------------------------------------------------------- helpers

    private VocabularyTag vocabularyTag(UUID id) {
        return vocabulary.byId(id).orElse(null);
    }

    private static ClassificationReport.ProposalOutcome outcome(Proposal proposal, String outcome, String tag) {
        return new ClassificationReport.ProposalOutcome(proposal.label(), proposal.description(), outcome, tag);
    }

    /**
     * Text that comes from a book or from the library (a tag name, a description, a category name) as it is put into a
     * decision request: control characters and the characters that could close a quotation or a tag are replaced, the
     * spaces collapsed, the length bounded. The request frames it as data besides.
     */
    static String data(String text) {
        if (text == null) {
            return "";
        }
        String clean = text.replaceAll("[\\p{Cntrl}]+", " ").replace('"', '\'').replace('`', '\'')
                .replace('<', '(').replace('>', ')').replaceAll("\\s+", " ").strip();
        return clean.length() > 160 ? SafeText.cut(clean, 160).strip() : clean;
    }

    private static String describe(String description) {
        return description == null ? "" : description;
    }

    private static String label(String name, String description) {
        return description == null || description.isBlank() ? name : name + " - " + description;
    }

    private static String boundary(String text) {
        while (true) {
            byte[] bytes = new byte[12];
            RANDOM.nextBytes(bytes);
            String candidate = "data-" + HexFormat.of().formatHex(bytes);
            if (text == null || !text.contains(candidate)) {
                return candidate;
            }
        }
    }

    private static String summary(List<ModelTag> tags, CategoryResult category, Run run, int existing) {
        StringBuilder text = new StringBuilder();
        if (tags.isEmpty()) {
            text.append("No tag assigned");
        } else {
            long fresh = tags.stream().filter(t -> t.description() != null).count();
            text.append(tags.size()).append(tags.size() == 1 ? " tag" : " tags").append(" assigned");
            if (fresh > 0) {
                text.append(" (").append(fresh).append(" new)");
            }
            text.append(": ").append(String.join(", ", tags.stream().limit(8).map(ModelTag::name).toList()));
        }
        ClassificationReport.CategoryOutcome c = category.report();
        text.append("; category ");
        switch (c.state()) {
            case "ASSIGNED" -> text.append(c.category()).append(c.subcategory() == null ? "" : " / " + c.subcategory());
            case "OWNER_CATEGORISED" -> text.append("left to the owner");
            case "NO_TAXONOMY" -> text.append("none (no categories yet)");
            default -> text.append("none fits");
        }
        if (!c.suggestion().isEmpty()) {
            text.append(", suggested: ").append(String.join(" / ", c.suggestion()));
        }
        if (run.requests == 0) {
            text.append("; no model call (answers reused)");
        } else {
            text.append(String.format(Locale.ROOT, "; %d model request%s (%s)", run.requests,
                    run.requests == 1 ? "" : "s",
                    (run.generations > 0 ? "1 proposal" : "proposal reused")
                            + ", " + (run.requests - run.generations) + " decision"
                            + (run.requests - run.generations == 1 ? "" : "s")));
        }
        return text.toString();
    }

    /**
     * Sorts a vendor failure into what it means: a rejected key fails the stage at once (the owner fixes it), a
     * service that is down or limiting makes the stage wait without using an attempt, anything else is an ordinary
     * failed attempt. Nothing is guessed in place of a model that did not answer.
     */
    private <T> T vendor(Supplier<T> call) {
        try {
            return call.get();
        } catch (ModelException e) {
            switch (e.code()) {
                case "VENDOR_AUTH_FAILED" -> throw new StageFatalException("A model vendor rejected the API key while"
                        + " classifying the book. Fix the key and press Retry.", e);
                case "VENDOR_RATE_LIMITED", "MODEL_VENDOR_UNAVAILABLE", "MODEL_CALL_FAILED", "MODEL_CALL_TIMEOUT" ->
                        throw new StageWaitingException("the model service is not answering (" + e.getMessage() + ")",
                                e);
                default -> throw e;
            }
        }
    }
}
