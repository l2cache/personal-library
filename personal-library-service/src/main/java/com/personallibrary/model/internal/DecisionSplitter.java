package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;

/**
 * Cuts the questions of a decision into vendor requests that respect the vendor's limits. Questions are independent,
 * so splitting never changes an answer; each request repeats the state.
 */
final class DecisionSplitter {

    private DecisionSplitter() {
    }

    /** A conservative estimate: three characters per token. */
    static int estimateTokens(String text) {
        return text == null ? 0 : (text.length() + 2) / 3;
    }

    /**
     * The tokens of one question as the vendor counts them: its texts plus the structure around them in the request
     * (the question's keys and the quotes, colons and commas around every option). On the real books the vendor
     * reported about 314 tokens for a question of ten options where the texts alone estimate to about 280, so the
     * texts alone let a 213-question request through that the vendor then rejected as too large.
     */
    static int tokens(DecisionRenderer.RenderedQuestion q) {
        int total = estimateTokens(q.instructions()) + estimateTokens(q.whenYes()) + estimateTokens(q.whenNo())
                + QUESTION_OVERHEAD;
        for (var e : q.options().entrySet()) {
            total += estimateTokens(e.getKey()) + estimateTokens(e.getValue()) + ITEM_OVERHEAD;
        }
        for (var l : q.levels()) {
            total += estimateTokens(l.label()) + estimateTokens(l.description()) + ITEM_OVERHEAD;
        }
        return total;
    }

    private static final int QUESTION_OVERHEAD = 40;
    private static final int ITEM_OVERHEAD = 6;

    /**
     * @throws ModelException {@code DECISION_TOO_LARGE} when one question alone exceeds a limit
     */
    static List<List<DecisionRenderer.RenderedQuestion>> split(String state,
            List<DecisionRenderer.RenderedQuestion> questions, DecisionVendor.Limits limits) {
        int stateTokens = estimateTokens(state);
        List<List<DecisionRenderer.RenderedQuestion>> requests = new ArrayList<>();
        List<DecisionRenderer.RenderedQuestion> current = new ArrayList<>();
        int currentTokens = stateTokens;
        for (DecisionRenderer.RenderedQuestion q : questions) {
            int t = tokens(q);
            if (t > limits.maxQuestionTokens() || stateTokens + t > limits.maxRequestTokens()) {
                throw tooLarge("Question " + q.key() + " needs about " + t + " tokens next to a state of about "
                        + stateTokens + "; the vendor takes " + limits.maxQuestionTokens() + " per question and "
                        + limits.maxRequestTokens() + " per request");
            }
            if (!current.isEmpty() && (current.size() >= limits.maxQuestions()
                    || currentTokens + t > limits.maxRequestTokens())) {
                requests.add(current);
                current = new ArrayList<>();
                currentTokens = stateTokens;
            }
            current.add(q);
            currentTokens += t;
        }
        if (!current.isEmpty()) {
            requests.add(current);
        }
        return requests;
    }

    /** Splits a request the vendor rejected as too large into two halves; one question cannot be split. */
    static List<List<DecisionRenderer.RenderedQuestion>> halve(List<DecisionRenderer.RenderedQuestion> request) {
        if (request.size() < 2) {
            throw tooLarge("The vendor rejected a single question as too large: " + request.get(0).key());
        }
        int middle = request.size() / 2;
        return List.of(List.copyOf(request.subList(0, middle)), List.copyOf(request.subList(middle, request.size())));
    }

    static ModelException tooLarge(String message) {
        return new ModelException(HttpStatus.BAD_REQUEST, "DECISION_TOO_LARGE", message);
    }
}
