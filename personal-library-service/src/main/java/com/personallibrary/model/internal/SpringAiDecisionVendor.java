package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
import com.personallibrary.model.DecisionProperties;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.TokenUsage;

/**
 * A decision vendor that is a Spring AI {@link DecisionModel}. Maps the vendor-neutral questions to Spring AI's
 * {@code YesNoQuestion} / {@code ChoiceQuestion} / {@code ScoreQuestion}, calls the model of the request's retry
 * profile under a per-vendor concurrency limit and maps the answers back. Module code above never sees these types.
 */
abstract class SpringAiDecisionVendor implements DecisionVendor {

    private final Semaphore background;
    private final Semaphore interactive;
    private final DecisionProperties properties;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    SpringAiDecisionVendor(int maxConcurrency, DecisionProperties properties) {
        this.background = new Semaphore(Math.max(1, maxConcurrency), true);
        this.interactive = new Semaphore(properties.interactiveSlots(), true);
        this.properties = properties;
    }

    /** The retry profile of {@code priority}. */
    protected final DecisionProperties.Profile profile(DecisionPriority priority) {
        return priority == DecisionPriority.INTERACTIVE ? properties.interactive() : properties.background();
    }

    /** The model with the retry profile of {@code priority}. */
    protected abstract DecisionModel model(DecisionPriority priority);

    /** Sends the prompt; the stub overrides this to script answers. */
    protected DecisionResponse invoke(Request request, DecisionPrompt prompt) {
        return model(request.priority()).call(prompt);
    }

    /** Per-request options naming the model to ask. */
    protected abstract DecisionOptions options(Request request);

    /**
     * Sends one request. The total deadline of the profile covers waiting for a slot, every attempt and every
     * backoff: the call runs on its own thread and is cancelled (interrupted) when the deadline passes. Interactive
     * calls use their own slots, so they never queue behind background retries.
     */
    @Override
    public Response call(Request request) {
        Map<String, DecisionQuestion> questions = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : request.questions()) {
            questions.put(q.vendorName(), map(q));
        }
        DecisionPrompt prompt = DecisionPrompt.builder().text(request.state()).questions(questions)
                .options(options(request)).build();
        DecisionProperties.Profile profile = profile(request.priority());
        Semaphore slots = request.priority() == DecisionPriority.INTERACTIVE ? interactive : background;
        acquire(slots, System.nanoTime() + profile.totalDeadline().toNanos(), request.priority());
        // The deadline of the request itself starts once it has a slot: attempts and backoff get the full budget.
        long deadline = System.nanoTime() + profile.totalDeadline().toNanos();
        RawExchange exchange = new RawExchange();
        DecisionResponse response;
        try {
            Future<DecisionResponse> future = executor.submit(
                    () -> ScopedValue.where(RawExchange.CURRENT, exchange).call(() -> invoke(request, prompt)));
            try {
                response = future.get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (TimeoutException e) {
                future.cancel(true);
                throw new DecisionVendorFailure(new ModelException(HttpStatus.GATEWAY_TIMEOUT, "MODEL_CALL_TIMEOUT",
                        "The " + key() + " request did not finish within " + profile.totalDeadline().toSeconds()
                                + " s (" + request.priority().name().toLowerCase() + " profile)"),
                        exchange.asResponse());
            } catch (ExecutionException e) {
                Throwable cause = e.getCause();
                Response lenient = lenient(request, exchange, cause);
                if (lenient != null) {
                    return lenient;
                }
                throw new DecisionVendorFailure(cause instanceof RuntimeException r ? r
                        : new IllegalStateException(cause), exchange.asResponse());
            } catch (InterruptedException e) {
                future.cancel(true);
                Thread.currentThread().interrupt();
                throw new DecisionVendorFailure(new ModelException(HttpStatus.SERVICE_UNAVAILABLE,
                        "MODEL_CALL_FAILED", "Interrupted while waiting for the " + key() + " answer"),
                        exchange.asResponse());
            }
        } finally {
            slots.release();
        }
        Map<String, Raw> answers = new LinkedHashMap<>();
        Map<String, Object> raw = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : request.questions()) {
            DecisionAnswer answer = response.getAnswers().get(q.vendorName());
            Raw mapped = answer == null
                    ? new RawInvalid("The vendor returned no answer to question " + q.key())
                    : map(q, answer);
            answers.put(q.vendorName(), mapped);
            raw.put(q.vendorName(), mapped);
        }
        var metadata = response.getMetadata();
        Usage usage = metadata.getUsage();
        Map<String, Object> responseBody;
        if (exchange.isEmpty()) {
            // No HTTP exchange was observed (the stub): what the adapter mapped is all there is.
            responseBody = new LinkedHashMap<>();
            responseBody.put("model", metadata.getModel());
            responseBody.put("id", metadata.getId());
            responseBody.put("usage", usageData(usage));
            responseBody.put("answers", raw);
        } else {
            responseBody = exchange.asResponse();
        }
        return new Response(answers, metadata.getModel(), tokens(usage), responseBody);
    }

    /**
     * Spring AI refuses a whole response when one answer is invalid. The response body was captured, so the valid
     * answers are recovered from it and the invalid ones are marked per question; null when this is not that case.
     */
    private Response lenient(Request request, RawExchange exchange, Throwable cause) {
        if (!(cause instanceof IllegalStateException) || cause.getMessage() == null
                || !(cause.getMessage().startsWith("the answer to question")
                        || cause.getMessage().startsWith("missing answer for question"))) {
            return null;
        }
        byte[] bytes = exchange.successBody();
        var body = bytes == null ? null : LenientDecisionParser.parse(bytes);
        if (body == null) {
            return null;
        }
        Response parsed = parseLenient(request, body);
        return parsed == null ? null : new Response(parsed.answers(), parsed.answeringModel(), parsed.usage(),
                exchange.asResponse());
    }

    /** The vendor's wire format, read leniently; null when the vendor has no such reader. */
    protected Response parseLenient(Request request, tools.jackson.databind.JsonNode body) {
        return null;
    }

    private void acquire(Semaphore slots, long deadline, DecisionPriority priority) {
        try {
            if (!slots.tryAcquire(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                throw new DecisionVendorFailure(new ModelException(HttpStatus.SERVICE_UNAVAILABLE,
                        "VENDOR_RATE_LIMITED", "No free " + key() + " request slot within "
                                + profile(priority).totalDeadline().toSeconds() + " s ("
                                + priority.name().toLowerCase() + " profile)"),
                        Map.of());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new DecisionVendorFailure(new ModelException(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_CALL_FAILED",
                    "Interrupted while waiting for a free " + key() + " request slot"), Map.of());
        }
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
                    yield wrongType(q);
                }
                yield new RawYesNo(y.getProbability());
            }
            case CHOICE -> {
                if (!(answer instanceof org.springframework.ai.decision.answer.ChoiceAnswer c)) {
                    yield wrongType(q);
                }
                yield new RawChoice(c.getValue(), c.getConfidence(), new LinkedHashMap<>(c.getProbabilities()));
            }
            case SCORE -> {
                if (!(answer instanceof org.springframework.ai.decision.answer.ScoreAnswer s)) {
                    yield wrongType(q);
                }
                yield new RawScore(s.getValue(), s.getNearestLevel(), s.getConfidence(),
                        new ArrayList<>(s.getProbabilities()));
            }
        };
    }

    private static Raw wrongType(DecisionRenderer.RenderedQuestion q) {
        return new RawInvalid("The vendor answered question " + q.key() + " with the wrong type");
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
