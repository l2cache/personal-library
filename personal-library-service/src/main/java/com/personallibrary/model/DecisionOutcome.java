package com.personallibrary.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;

/**
 * The answers of one {@link DecisionCall}, however many vendor requests it took.
 *
 * <p>Questions are addressed by the name in the decision file. A question expanded from a list ({@code for-each})
 * is addressed by the item's key as well, so callers never see the vendor's generated question names.
 */
public final class DecisionOutcome {

    private final UUID callId;
    private final List<UUID> callIds;
    private final ResolvedModel resolved;
    private final String model;
    private final int promptVersion;
    private final UUID revisionId;
    private final TokenUsage usage;
    private final long latencyMs;
    private final Map<String, DecisionAnswer> answers;
    private final Map<String, List<String>> itemKeys;

    /**
     * @param callId        the first {@code llm_call} row of the decision; null when the row could not be stored
     * @param callIds       every row, one per vendor request
     * @param resolved      requested and effective vendor and model
     * @param model         the versioned model id that answered, for example {@code jev-1.14.0}
     * @param promptVersion version of the decision file used
     * @param revisionId    stored revision of the decision file used
     * @param answers       key {@code name} or {@code name#itemKey}
     * @param itemKeys      the item keys of each expanded question, in list order
     */
    public DecisionOutcome(UUID callId, List<UUID> callIds, ResolvedModel resolved, String model, int promptVersion,
            UUID revisionId, TokenUsage usage, long latencyMs, Map<String, DecisionAnswer> answers,
            Map<String, List<String>> itemKeys) {
        this.callId = callId;
        this.callIds = List.copyOf(callIds);
        this.resolved = resolved;
        this.model = model;
        this.promptVersion = promptVersion;
        this.revisionId = revisionId;
        this.usage = usage;
        this.latencyMs = latencyMs;
        this.answers = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(answers));
        this.itemKeys = Map.copyOf(itemKeys);
    }

    public static String key(String question, String itemKey) {
        return itemKey == null ? question : question + "#" + itemKey;
    }

    public DecisionAnswer.YesNoAnswer yesNo(String question) {
        return yesNo(question, null);
    }

    public DecisionAnswer.YesNoAnswer yesNo(String question, String itemKey) {
        return typed(question, itemKey, DecisionAnswer.YesNoAnswer.class);
    }

    public DecisionAnswer.ChoiceAnswer choice(String question) {
        return choice(question, null);
    }

    public DecisionAnswer.ChoiceAnswer choice(String question, String itemKey) {
        return typed(question, itemKey, DecisionAnswer.ChoiceAnswer.class);
    }

    public DecisionAnswer.ScoreAnswer score(String question) {
        return score(question, null);
    }

    public DecisionAnswer.ScoreAnswer score(String question, String itemKey) {
        return typed(question, itemKey, DecisionAnswer.ScoreAnswer.class);
    }

    /**
     * True when the answer to the question is accepted; false when it is refused, failed or below its threshold.
     *
     * @throws ModelException {@code DECISION_QUESTION_UNKNOWN} when the decision has no such question or item key, so
     *                        a typo never reads as "nothing accepted"
     */
    public boolean accepted(String question, String itemKey) {
        return answer(question, itemKey).accepted();
    }

    /** The answer to a question as {@link DecisionAnswer}, for any type. */
    public DecisionAnswer answer(String question, String itemKey) {
        DecisionAnswer answer = answers.get(key(question, itemKey));
        if (answer == null) {
            throw unknown(question, itemKey);
        }
        return answer;
    }

    /** The question's answer is usable (not refused and not failed). */
    public boolean usable(String question, String itemKey) {
        return answer(question, itemKey).isUsable();
    }

    /**
     * The item keys of a {@code for-each} question in the order of the list; empty when the list was empty.
     *
     * @throws ModelException {@code DECISION_QUESTION_UNKNOWN} when the decision has no such {@code for-each} question
     */
    public List<String> itemKeys(String question) {
        List<String> keys = itemKeys.get(question);
        if (keys == null) {
            throw unknown(question, null);
        }
        return keys;
    }

    /** Item keys whose answer to {@code question} is accepted, in list order; unknown questions throw. */
    public List<String> acceptedItems(String question) {
        List<String> accepted = new ArrayList<>();
        for (String itemKey : itemKeys(question)) {
            if (accepted(question, itemKey)) {
                accepted.add(itemKey);
            }
        }
        return accepted;
    }

    /** Item keys of {@code question} whose answer is a confident no (yes-no with {@code reject-at}), in list order. */
    public List<String> confidentNoItems(String question) {
        List<String> no = new ArrayList<>();
        for (String itemKey : itemKeys(question)) {
            if (answer(question, itemKey) instanceof DecisionAnswer.YesNo y && y.confidentNo()) {
                no.add(itemKey);
            }
        }
        return no;
    }

    /** Answers by key that carry no usable result: refused or failed. Empty when every question was answered. */
    public Map<String, DecisionAnswer> unusableAnswers() {
        Map<String, DecisionAnswer> unusable = new LinkedHashMap<>();
        answers.forEach((k, v) -> {
            if (!v.isUsable()) {
                unusable.put(k, v);
            }
        });
        return unusable;
    }

    /** Every question has a usable answer. */
    public boolean complete() {
        return unusableAnswers().isEmpty();
    }

    /** All answers by key ({@code name} or {@code name#itemKey}), in file order. */
    public Map<String, DecisionAnswer> answers() {
        return answers;
    }

    private <T extends DecisionAnswer> T typed(String question, String itemKey, Class<T> type) {
        DecisionAnswer answer = answers.get(key(question, itemKey));
        if (answer == null) {
            throw unknown(question, itemKey);
        }
        if (!type.isInstance(answer)) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "DECISION_QUESTION_TYPE",
                    "Question " + key(question, itemKey) + " is not of the requested type");
        }
        return type.cast(answer);
    }

    private static ModelException unknown(String question, String itemKey) {
        return new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "DECISION_QUESTION_UNKNOWN",
                "The decision has no question " + key(question, itemKey));
    }

    public UUID callId() {
        return callId;
    }

    public List<UUID> callIds() {
        return callIds;
    }

    public ResolvedModel resolved() {
        return resolved;
    }

    /** The versioned model id that answered, for example {@code jev-1.14.0}. */
    public String model() {
        return model;
    }

    public int promptVersion() {
        return promptVersion;
    }

    public UUID revisionId() {
        return revisionId;
    }

    public TokenUsage usage() {
        return usage;
    }

    public long latencyMs() {
        return latencyMs;
    }
}
