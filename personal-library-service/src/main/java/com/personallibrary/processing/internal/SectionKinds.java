package com.personallibrary.processing.internal;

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
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.StageCancelledException;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.shared.BookId;

import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The kind of every section (chapter, section, part, front or back matter, appendix) by the classification decision
 * {@value #DECISION}: one decision per book, one choice question per entry, the whole entry list as its state. An
 * answer below the file's threshold, a refused or invalid one leaves the entry to {@link SectionKindHeuristic}.
 *
 * <p>The answer is stored with a hash of the entry list and the decision file's revision, so a second run with the same
 * list does not ask again.
 */
@Component
class SectionKinds {

    static final String DECISION = "processing/section-kind";
    static final String PURPOSE = "SECTION_KIND";

    /** An entry of the tree as the decision sees it. */
    record EntryInfo(String title, int depth, String page) {
    }

    /**
     * @param kinds   one per entry, null where the decision accepted no kind
     * @param callId  the decision's first row
     * @param failure why the decision could not be asked (every kind is then null), or null
     */
    record Decided(List<Kind> kinds, UUID callId, String failure) {
    }

    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final StageResults results;
    private final JsonMapper json;

    SectionKinds(ClassificationGateway classification, PromptRepository prompts, StageResults results,
            JsonMapper json) {
        this.classification = classification;
        this.prompts = prompts;
        this.results = results;
        this.json = json;
    }

    static String outline(List<EntryInfo> entries) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < entries.size(); i++) {
            EntryInfo e = entries.get(i);
            text.append(i + 1).append(". ").append("  ".repeat(e.depth() - 1)).append(e.title());
            if (e.page() != null) {
                text.append(" (p. ").append(e.page()).append(')');
            }
            text.append('\n');
        }
        return text.toString();
    }

    Decided decide(StageContext context, BookId bookId, String bookTitle, List<EntryInfo> entries) {
        String outline = outline(entries);
        String hash = StageResults.hash(prompts.get(DECISION).sha256(), bookTitle, outline);
        var stored = results.find(bookId, StageKey.SECTION_MAP, PURPOSE, hash);
        if (stored.isPresent()) {
            List<Kind> kinds = new ArrayList<>();
            for (JsonNode node : json.readTree(stored.get().json()).get("kinds")) {
                kinds.add(node.isNull() ? null : Kind.valueOf(node.asString()));
            }
            if (kinds.size() == entries.size()) {
                return new Decided(kinds, stored.get().callId(), null);
            }
        }
        context.checkActive();
        try {
            return ask(context, bookId, bookTitle, entries, outline, hash);
        } catch (StageCancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            // A vendor that fails must not lose the tree: the keyword rule decides, and the stage says so.
            List<Kind> none = new ArrayList<>();
            entries.forEach(x -> none.add(null));
            String reason = e instanceof com.personallibrary.shared.ApiException api ? api.code()
                    : e.getClass().getSimpleName();
            return new Decided(none, null, reason);
        }
    }

    private Decided ask(StageContext context, BookId bookId, String bookTitle, List<EntryInfo> entries,
            String outline, String hash) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", Integer.toString(i));
            item.put("number", i + 1);
            item.put("title", entries.get(i).title());
            item.put("level", entries.get(i).depth());
            items.add(item);
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", Boundary.of(outline));
        variables.put("title", bookTitle == null ? "" : bookTitle);
        variables.put("outline", outline);
        variables.put("entries", items);
        DecisionOutcome outcome = classification.decide(DecisionCall.of(DECISION, variables,
                CallContext.of(PURPOSE).forBook(bookId.value())));
        List<Kind> kinds = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++) {
            kinds.add(kindOf(outcome, Integer.toString(i)));
        }
        String result = json.writeValueAsString(Map.of("kinds", kinds));
        UUID callId = outcome.callId();
        context.fenced(t -> {
            StageResults.save(t, bookId, StageKey.SECTION_MAP, PURPOSE, hash, result, callId);
            return null;
        });
        return new Decided(kinds, callId, null);
    }

    private static Kind kindOf(DecisionOutcome outcome, String key) {
        DecisionAnswer answer = outcome.answer("kind", key);
        if (answer instanceof DecisionAnswer.Choice choice && choice.accepted()) {
            try {
                return Kind.valueOf(choice.option());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }
}
