package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionPrompt;
import org.springframework.ai.decision.DecisionResponse;
import org.springframework.ai.decision.DecisionResponseMetadata;
import org.springframework.ai.decision.answer.ChoiceAnswer;
import org.springframework.ai.decision.answer.DecisionAnswer;
import org.springframework.ai.decision.answer.RefusalAnswer;
import org.springframework.ai.decision.answer.ScoreAnswer;
import org.springframework.ai.decision.answer.YesNoAnswer;
import org.springframework.ai.decision.input.TextInput;
import org.springframework.ai.decision.question.ChoiceQuestion;
import org.springframework.ai.decision.question.DecisionQuestion;
import org.springframework.ai.decision.question.ScoreLevel;
import org.springframework.ai.decision.question.ScoreQuestion;
import org.springframework.ai.decision.question.YesNoQuestion;

import com.personallibrary.model.StubDecider;

/**
 * The offline decision model: a real Spring AI {@link DecisionModel}, so the gateway's mapping, thresholds, splitting
 * and logging run unchanged in tests. Generic behaviour is lexical: the share of an option's (or level's, or
 * criterion's) words found in the state, turned into probabilities by a fixed softmax. A {@link StubDecider} can
 * script individual questions.
 */
final class StubDecisionModel implements DecisionModel {

    static final String MODEL = "stub";

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]{3,}");
    private static final double SHARPNESS = 6.0;
    private static final double YES_MIDPOINT = 0.3;

    @Override
    public DecisionResponse call(DecisionPrompt prompt) {
        return call(prompt, Map.of());
    }

    /** @param scripted verdicts by question name (the name in the prompt) that replace the lexical answer */
    DecisionResponse call(DecisionPrompt prompt, Map<String, StubDecider.Verdict> scripted) {
        String state = prompt.getInstructions() instanceof TextInput text ? text.getText()
                : String.valueOf(prompt.getInstructions());
        Set<String> stateWords = words(state);
        DecisionResponse.Builder response = DecisionResponse.builder(prompt);
        int input = DecisionSplitter.estimateTokens(state);
        for (Map.Entry<String, DecisionQuestion> e : prompt.getQuestions().entrySet()) {
            StubDecider.Verdict verdict = scripted.get(e.getKey());
            response.answer(e.getKey(), verdict != null ? scripted(e.getValue(), verdict)
                    : lexical(e.getValue(), stateWords));
            input += DecisionSplitter.estimateTokens(e.getValue().getText());
        }
        response.metadata(DecisionResponseMetadata.builder().model(MODEL).id("stub-decision")
                .usage(new DefaultUsage(input, 0, input)).build());
        return response.build();
    }

    private static DecisionAnswer scripted(DecisionQuestion question, StubDecider.Verdict verdict) {
        return switch (verdict) {
            case StubDecider.RefusalVerdict r -> RefusalAnswer.builder().reason(r.reason()).build();
            case StubDecider.YesNoVerdict y -> YesNoAnswer.builder().probability(y.probability()).build();
            case StubDecider.ChoiceVerdict c -> {
                String best = c.probabilities().entrySet().stream().max(Map.Entry.comparingByValue())
                        .map(Map.Entry::getKey).orElseThrow();
                yield ChoiceAnswer.builder().value(best).probabilities(c.probabilities())
                        .confidence(c.probabilities().get(best)).build();
            }
            case StubDecider.ScoreVerdict s -> score(s.probabilities());
        };
    }

    private static DecisionAnswer lexical(DecisionQuestion question, Set<String> stateWords) {
        if (question instanceof YesNoQuestion q) {
            Set<String> reference = words(q.getText() + " " + (q.getWhenYes() == null ? "" : q.getWhenYes()));
            double p = 1 / (1 + Math.exp(-SHARPNESS * (overlap(stateWords, reference) - YES_MIDPOINT)));
            return YesNoAnswer.builder().probability(p).build();
        }
        if (question instanceof ChoiceQuestion q) {
            List<String> names = q.getOptionNames();
            double[] scores = new double[names.size()];
            for (int i = 0; i < names.size(); i++) {
                String description = q.getOptions().get(names.get(i));
                scores[i] = overlap(stateWords, words(names.get(i) + " " + (description == null ? "" : description)));
            }
            double[] p = softmax(scores);
            Map<String, Double> probabilities = new LinkedHashMap<>();
            int best = 0;
            for (int i = 0; i < p.length; i++) {
                probabilities.put(names.get(i), p[i]);
                if (p[i] > p[best]) {
                    best = i;
                }
            }
            return ChoiceAnswer.builder().value(names.get(best)).probabilities(probabilities).confidence(p[best])
                    .build();
        }
        ScoreQuestion q = (ScoreQuestion) question;
        List<ScoreLevel> levels = q.getLevels();
        double[] scores = new double[levels.size()];
        for (int i = 0; i < levels.size(); i++) {
            String description = levels.get(i).getDescription();
            scores[i] = overlap(stateWords, words(levels.get(i).getLabel() + " "
                    + (description == null ? "" : description)));
        }
        double[] p = softmax(scores);
        List<Double> probabilities = new ArrayList<>();
        for (double v : p) {
            probabilities.add(v);
        }
        return score(probabilities);
    }

    private static DecisionAnswer score(List<Double> probabilities) {
        double value = 0;
        int best = 0;
        for (int i = 0; i < probabilities.size(); i++) {
            value += i * probabilities.get(i);
            if (probabilities.get(i) > probabilities.get(best)) {
                best = i;
            }
        }
        return ScoreAnswer.builder().value(value).probabilities(probabilities).confidence(probabilities.get(best))
                .build();
    }

    private static double[] softmax(double[] scores) {
        double[] out = new double[scores.length];
        double sum = 0;
        for (int i = 0; i < scores.length; i++) {
            out[i] = Math.exp(SHARPNESS * scores[i]);
            sum += out[i];
        }
        for (int i = 0; i < out.length; i++) {
            out[i] /= sum;
        }
        return out;
    }

    private static double overlap(Set<String> state, Set<String> reference) {
        if (reference.isEmpty()) {
            return 0;
        }
        long hits = reference.stream().filter(state::contains).count();
        return (double) hits / reference.size();
    }

    private static Set<String> words(String text) {
        Set<String> words = new HashSet<>();
        Matcher m = WORD.matcher(text.toLowerCase());
        while (m.find()) {
            words.add(m.group());
        }
        return words;
    }
}
