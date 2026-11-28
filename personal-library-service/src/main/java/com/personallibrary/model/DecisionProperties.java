package com.personallibrary.model;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Behaviour of classification decisions towards the vendors ({@code personal-library.decision}).
 *
 * <p>Two retry profiles: {@code background} (indexing and other work nobody is waiting for) retries patiently,
 * {@code interactive} (a user is waiting) gives up fast. For both, {@code totalDeadline} is a hard limit on one vendor
 * request: it covers waiting for a request slot, every attempt and every backoff between attempts; when it passes the
 * request fails with {@code MODEL_CALL_TIMEOUT} (or {@code VENDOR_RATE_LIMITED} when no slot became free).
 *
 * @param background       defaults: 6 retries, 60 s per attempt, 5 min in total, backoff 1 s up to 60 s
 * @param interactive      defaults: 2 retries, 5 s per attempt, 10 s in total, backoff 0.5 s up to 2 s
 * @param interactiveSlots requests of one vendor that interactive calls may have in flight; they never wait behind
 *                         background calls, which use {@code personal-library.vendors.<vendor>.max-concurrency}
 * @param typesafe         application budgets for TypeSafe requests
 * @param openai           application budgets for OpenAI requests
 */
@ConfigurationProperties("personal-library.decision")
public record DecisionProperties(Profile background, Profile interactive,
        @DefaultValue("2") int interactiveSlots, Budget typesafe, Budget openai) {

    public DecisionProperties {
        background = Profile.BACKGROUND.over(background);
        interactive = Profile.INTERACTIVE.over(interactive);
        typesafe = new Budget(64_000, 32_000, 1_000).over(typesafe);
        openai = new Budget(200_000, 100_000, 400).over(openai);
        interactiveSlots = Math.max(1, interactiveSlots);
    }

    /** All defaults, for code that builds a vendor without Spring. */
    public static DecisionProperties defaults() {
        return new DecisionProperties(null, null, 2, null, null);
    }

    /**
     * One retry profile; unset fields take the default of the profile.
     *
     * @param attemptTimeout time one attempt may take before it is abandoned and retried
     */
    public record Profile(Integer maxRetries, Duration attemptTimeout, Duration totalDeadline,
            Duration initialBackoff, Duration maxBackoff) {

        static final Profile BACKGROUND = new Profile(6, Duration.ofSeconds(60), Duration.ofMinutes(5),
                Duration.ofSeconds(1), Duration.ofSeconds(60));
        static final Profile INTERACTIVE = new Profile(2, Duration.ofSeconds(5), Duration.ofSeconds(10),
                Duration.ofMillis(500), Duration.ofSeconds(2));

        Profile over(Profile set) {
            if (set == null) {
                return this;
            }
            return new Profile(set.maxRetries != null ? set.maxRetries : maxRetries,
                    set.attemptTimeout != null ? set.attemptTimeout : attemptTimeout,
                    set.totalDeadline != null ? set.totalDeadline : totalDeadline,
                    set.initialBackoff != null ? set.initialBackoff : initialBackoff,
                    set.maxBackoff != null ? set.maxBackoff : maxBackoff);
        }
    }

    /**
     * What the application sends in one vendor request; a decision above it is split. These are our budgets, chosen
     * to stay inside what the vendor documents, not limits reported by the vendor.
     *
     * @param maxRequestTokens  estimated tokens of the state plus all questions of one request
     * @param maxQuestionTokens estimated tokens of one question
     * @param maxQuestions      questions per request
     */
    public record Budget(Integer maxRequestTokens, Integer maxQuestionTokens, Integer maxQuestions) {

        Budget over(Budget set) {
            if (set == null) {
                return this;
            }
            return new Budget(set.maxRequestTokens != null ? set.maxRequestTokens : maxRequestTokens,
                    set.maxQuestionTokens != null ? set.maxQuestionTokens : maxQuestionTokens,
                    set.maxQuestions != null ? set.maxQuestions : maxQuestions);
        }
    }
}
