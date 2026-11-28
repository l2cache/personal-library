package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.decision.DecisionOptions;
import org.springframework.ai.decision.DecisionModel;
import org.springframework.ai.decision.DecisionPrompt;
import org.springframework.ai.decision.DecisionResponse;
import org.springframework.ai.decision.answer.DecisionAnswer;
import org.springframework.ai.decision.answer.RefusalAnswer;
import org.springframework.ai.decision.question.ChoiceQuestion;
import org.springframework.ai.decision.question.DecisionQuestion;
import org.springframework.ai.decision.question.ScoreLevel;
import org.springframework.ai.decision.question.ScoreQuestion;
import org.springframework.ai.decision.question.YesNoQuestion;
import org.springframework.http.HttpStatus;

import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.TokenUsage;

/**
 * A decision vendor that is a Spring AI {@link DecisionModel}. Maps the vendor-neutral questions to Spring AI's
 * {@code YesNoQuestion} / {@code ChoiceQuestion} / {@code ScoreQuestion}, calls the model of the request's retry
 * profile under a per-vendor concurrency limit and maps the answers back. Module code above never sees these types.
 */
abstract class SpringAiDecisionVendor implements DecisionVendor {

    private final Semaphore limiter;

    SpringAiDecisionVendor(int maxConcurrency) {
        this.limiter = new Semaphore(Math.max(1, maxConcurrency), true);
    }

    /** The model with the retry profile of {@code priority}. */
    protected abstract DecisionModel model(DecisionPriority priority);

    /** Sends the prompt; the stub overrides this to script answers. */
    protected DecisionResponse invoke(Request request, DecisionPrompt prompt) {
        return model(request.priority()).call(prompt);
    }

    /** Per-request options naming the model to ask. */
    protected abstract DecisionOptions options(Request request);

    @Override
    public Response call(Request request) {
        Map<String, DecisionQuestion> questions = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : request.questions()) {
            questions.put(q.vendorName(), map(q));
        }
        DecisionPrompt prompt = DecisionPrompt.builder().text(request.state()).questions(questions)
                .options(options(request)).build();
        DecisionResponse response;
        try {
            limiter.acquire();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_CALL_FAILED",
                    "Interrupted while waiting for a free " + key() + " request slot");
        }
        try {
            response = invoke(request, prompt);
        } finally {
            limiter.release();
        }
        Map<String, Raw> answers = new LinkedHashMap<>();
        Map<String, Object> raw = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : request.questions()) {
            DecisionAnswer answer = response.getAnswers().get(q.vendorName());
            if (answer == null) {
                throw new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                        "The vendor returned no answer to question " + q.key());
            }
            Raw mapped = map(q, answer);
            answers.put(q.vendorName(), mapped);
            raw.put(q.vendorName(), mapped);
        }
        var metadata = response.getMetadata();
        Usage usage = metadata.getUsage();
        Map<String, Object> responseBody = new LinkedHashMap<>();
        responseBody.put("model", metadata.getModel());
        responseBody.put("id", metadata.getId());
        responseBody.put("usage", usageData(usage));
        responseBody.put("answers", raw);
        return new Response(answers, metadata.getModel(), tokens(usage), responseBody);
    }

    private static DecisionQuestion map(DecisionRenderer.RenderedQuestion q) {
        return switch (q.type()) {
            case YES_NO -> YesNoQuestion.builder().text(q.instructions()).whenYes(q.whenYes()).whenNo(q.whenNo())
                    .build();
            case CHOICE -> ChoiceQuestion.builder().text(q.instructions()).options(q.options()).build();
            case SCORE -> {
                List<ScoreLevel> levels = q.levels().stream()
                        .map(l -> ScoreLevel.builder().label(l.label())
                                .description(l.description().isEmpty() ? null : l.description()).build())
                        .toList();
                yield ScoreQuestion.builder().text(q.instructions()).levels(levels).build();
            }
        };
    }

    private static Raw map(DecisionRenderer.RenderedQuestion q, DecisionAnswer answer) {
        if (answer instanceof RefusalAnswer r) {
            return new RawRefusal(r.getReason());
        }
        return switch (q.type()) {
            case YES_NO -> {
                if (!(answer instanceof org.springframework.ai.decision.answer.YesNoAnswer y)) {
                    throw wrongType(q);
                }
                yield new RawYesNo(y.getProbability());
            }
            case CHOICE -> {
                if (!(answer instanceof org.springframework.ai.decision.answer.ChoiceAnswer c)) {
                    throw wrongType(q);
                }
                yield new RawChoice(c.getValue(), c.getConfidence(), new LinkedHashMap<>(c.getProbabilities()));
            }
            case SCORE -> {
                if (!(answer instanceof org.springframework.ai.decision.answer.ScoreAnswer s)) {
                    throw wrongType(q);
                }
                yield new RawScore(s.getValue(), s.getNearestLevel(), s.getConfidence(),
                        new ArrayList<>(s.getProbabilities()));
            }
        };
    }

    private static ModelException wrongType(DecisionRenderer.RenderedQuestion q) {
        return new ModelException(HttpStatus.BAD_GATEWAY, "MODEL_OUTPUT_INVALID",
                "The vendor answered question " + q.key() + " with the wrong type");
    }

    private static TokenUsage tokens(Usage usage) {
        if (usage == null) {
            return TokenUsage.NONE;
        }
        return new TokenUsage(usage.getPromptTokens(), usage.getCompletionTokens(), toInt(usage.getCacheReadInputTokens()),
                toInt(usage.getCacheWriteInputTokens()), null);
    }

    private static Map<String, Object> usageData(Usage usage) {
        Map<String, Object> data = new LinkedHashMap<>();
        if (usage != null) {
            data.put("inputTokens", usage.getPromptTokens());
            data.put("outputTokens", usage.getCompletionTokens());
            data.put("cacheReadTokens", usage.getCacheReadInputTokens());
            data.put("cacheWriteTokens", usage.getCacheWriteInputTokens());
        }
        return data;
    }

    private static Integer toInt(Long value) {
        return value == null ? null : Math.toIntExact(value);
    }
}
