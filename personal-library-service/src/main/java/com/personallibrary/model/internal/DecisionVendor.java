package com.personallibrary.model.internal;

import java.util.List;
import java.util.Map;

import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.TokenUsage;

/** Adapter of one vendor for the classification role. One call is one vendor request. */
interface DecisionVendor {

    /**
     * What one vendor request can carry.
     *
     * @param maxQuestions      questions per request
     * @param maxRequestTokens  estimated tokens of state plus all questions
     * @param maxQuestionTokens estimated tokens of one question's own text
     */
    record Limits(int maxQuestions, int maxRequestTokens, int maxQuestionTokens) {
    }

    /** @param questions the questions of this request; their {@code vendorName} is the key of the answers */
    record Request(String decisionId, String model, String state, List<DecisionRenderer.RenderedQuestion> questions,
            DecisionPriority priority) {
    }

    /** A vendor's answer to one question, before thresholds. */
    sealed interface Raw {
    }

    record RawYesNo(double probability) implements Raw {
    }

    /** @param confidence null when the vendor reports none */
    record RawChoice(String value, Double confidence, Map<String, Double> probabilities) implements Raw {
    }

    /** @param nearestLevel level with the highest probability, counted from 0 */
    record RawScore(double value, int nearestLevel, Double confidence, List<Double> probabilities) implements Raw {
    }

    record RawRefusal(String reason) implements Raw {
    }

    /** The vendor's answer to this question is missing or of the wrong type; the other answers are unaffected. */
    record RawInvalid(String reason) implements Raw {
    }

    /**
     * @param answers        by the question's {@code vendorName}
     * @param answeringModel the versioned model id the vendor reports
     * @param raw            the vendor response as far as the client exposes it, stored in the call log
     */
    record Response(Map<String, Raw> answers, String answeringModel, TokenUsage usage, Map<String, Object> raw) {
    }

    String key();

    Limits limits();

    Response call(Request request);
}
