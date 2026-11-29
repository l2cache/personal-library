package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.decision.MockVendorServer.Reply;

/**
 * Deadlines and request slots against a slow vendor. The profiles are shortened (background 1.5 s, interactive 1 s in
 * total, one slot each) so the limits can be observed in seconds; the defaults are 5 min and 10 s.
 */
class DecisionDeadlineContractTest extends AbstractDecisionContractTest {

    @DynamicPropertySource
    static void shortProfiles(DynamicPropertyRegistry registry) {
        registry.add("personal-library.decision.background.total-deadline", () -> "1500ms");
        registry.add("personal-library.decision.background.initial-backoff", () -> "300ms");
        registry.add("personal-library.decision.background.max-backoff", () -> "600ms");
        registry.add("personal-library.decision.interactive.total-deadline", () -> "1s");
        registry.add("personal-library.decision.interactive.attempt-timeout", () -> "400ms");
        registry.add("personal-library.decision.interactive.initial-backoff", () -> "100ms");
        registry.add("personal-library.decision.interactive.max-backoff", () -> "200ms");
        registry.add("personal-library.decision.interactive-slots", () -> "1");
        registry.add("personal-library.vendors.typesafe.max-concurrency", () -> "1");
    }

    @Autowired
    ClassificationGateway gateway;
    @Autowired
    JdbcClient jdbc;

    @BeforeEach
    void reset() {
        TYPESAFE.requests().clear();
        TYPESAFE.respondWith(DecisionWire::typeSafeAnswers);
    }

    private void decide(String purpose, DecisionPriority priority) {
        gateway.decide(DecisionCall.of("system/ping-decision", Map.of("message", DecisionWire.MESSAGE),
                CallContext.of(purpose)).withPriority(priority));
    }

    private String errorOf(String purpose) {
        return jdbc.sql("SELECT error FROM llm_call WHERE purpose = :p").param("p", purpose).query(String.class)
                .single();
    }

    @Test
    void interactiveDeadlineIsEnforcedAcrossAttemptsAndBackoff() {
        TYPESAFE.respondWith(r -> DecisionWire.typeSafeAnswers(r).after(10_000));
        long started = System.nanoTime();

        assertThatThrownBy(() -> decide("deadline.interactive.slow", DecisionPriority.INTERACTIVE))
                .isInstanceOf(ModelException.class);

        assertThat(Duration.ofNanos(System.nanoTime() - started).toMillis()).isLessThan(2_500);
        assertThat(errorOf("deadline.interactive.slow")).startsWith("MODEL_CALL_");
    }

    @Test
    void theBackgroundDeadlineCoversAllRetriesAndTheirBackoff() {
        AtomicInteger count = new AtomicInteger();
        TYPESAFE.respondWith(r -> {
            count.incrementAndGet();
            return Reply.status(529, "{\"detail\":\"overloaded\"}");
        });
        long started = System.nanoTime();

        assertThatThrownBy(() -> decide("deadline.background.529", DecisionPriority.BACKGROUND))
                .isInstanceOf(ModelException.class);

        long elapsed = Duration.ofNanos(System.nanoTime() - started).toMillis();
        // Six retries with 300 ms to 600 ms backoff would take over 3 s; the 1.5 s deadline cuts them short.
        assertThat(elapsed).isLessThan(3_000);
        assertThat(count.get()).isBetween(2, 6);
        var row = jdbc.sql("SELECT status, response::text AS response FROM llm_call WHERE purpose = "
                + "'deadline.background.529'").query().singleRow();
        assertThat(row.get("status")).isEqualTo("ERROR");
        assertThat((String) row.get("response")).contains("overloaded").contains("attemptCount");
    }

    /**
     * The property: while a background call holds the one background slot, an interactive call is served. Measured as
     * order, not as a time bound: the vendor holds the background request until the interactive call has returned (the
     * latch), so the interactive call can only return when it did not wait for the background one, however slow the
     * machine is.
     */
    @Test
    void anInteractiveCallDoesNotQueueBehindABackgroundCall() throws Exception {
        AtomicInteger count = new AtomicInteger();
        java.util.concurrent.CountDownLatch interactiveDone = new java.util.concurrent.CountDownLatch(1);
        TYPESAFE.respondWith(r -> {
            if (count.getAndIncrement() == 0) {
                try {
                    interactiveDone.await(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return DecisionWire.typeSafeAnswers(r);
        });
        CompletableFuture<Void> background = CompletableFuture.runAsync(
                () -> decide("deadline.bg.holder", DecisionPriority.BACKGROUND));
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> count.get() > 0);

        decide("deadline.interactive.free", DecisionPriority.INTERACTIVE);

        assertThat(background.isDone()).as("the background call is still waiting for the vendor").isFalse();
        interactiveDone.countDown();
        background.get(30, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'deadline.interactive.free'")
                .query(String.class).single()).isEqualTo("SUCCEEDED");
        assertThat(jdbc.sql("SELECT status FROM llm_call WHERE purpose = 'deadline.bg.holder'")
                .query(String.class).single()).isEqualTo("SUCCEEDED");
    }

    @Test
    void slotWaitIsTimedAndEndsAsRateLimited() throws Exception {
        AtomicInteger arrived = new AtomicInteger();
        TYPESAFE.respondWith(r -> {
            arrived.incrementAndGet();
            return DecisionWire.typeSafeAnswers(r).after(10_000);
        });
        List<CompletableFuture<Void>> calls = new java.util.ArrayList<>();
        for (String purpose : List.of("deadline.slot.a", "deadline.slot.b", "deadline.slot.c")) {
            calls.add(CompletableFuture.runAsync(() -> {
                try {
                    decide(purpose, DecisionPriority.BACKGROUND);
                } catch (RuntimeException ignored) {
                    // recorded in the call log
                }
            }));
            if (calls.size() == 1) {
                // the first call holds the only slot (its request reached the vendor) before the others queue up
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> arrived.get() == 1);
            }
        }
        CompletableFuture.allOf(calls.toArray(new CompletableFuture[0])).get();

        // One slot: the first call holds it until its deadline. Of the two that queued behind it, the one that gets the
        // slot then holds it just as long, the other gives up waiting (which of the two is up to the queue).
        assertThat(errorOf("deadline.slot.a")).startsWith("MODEL_CALL_TIMEOUT");
        List<String> queued = List.of(errorOf("deadline.slot.b"), errorOf("deadline.slot.c"));
        assertThat(queued).filteredOn(e -> e.startsWith("MODEL_CALL_TIMEOUT")).hasSize(1);
        assertThat(queued).filteredOn(e -> e.startsWith("VENDOR_RATE_LIMITED")).hasSize(1);
    }
}
