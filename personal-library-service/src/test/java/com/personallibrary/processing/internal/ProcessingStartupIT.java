package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.TestPropertySource;

/**
 * The startup pass as the application runs it: with {@code startup-enqueue} on (the default; every other test turns it
 * off), the {@code ApplicationReadyEvent} makes {@code ProcessingStarter} queue the missing jobs of the catalog-ready
 * books on its bootstrap thread.
 */
@TestPropertySource(properties = "personal-library.processing.startup-enqueue=true")
class ProcessingStartupIT extends AbstractPipelineIT {

    @Autowired
    ConfigurableApplicationContext context;

    @Test
    void theSwitchIsOnByDefault() {
        ProcessingProperties defaults = new Binder(new MapConfigurationPropertySource(Map.of()))
                .bindOrCreate("personal-library.processing", ProcessingProperties.class);

        assertThat(defaults.startupEnqueue()).isTrue();
    }

    @Test
    void theReadyEventQueuesTheJobsOfABookThatHasNone() throws Exception {
        UUID id = upload(TestBooks.numbered("startup-" + System.nanoTime(), 8, 0));
        // a book catalogued before the pipeline existed: ready in the catalog, no jobs
        jdbc.update("DELETE FROM processing_job WHERE book_id = ?", id);
        assertThat(jobCount(id)).isZero();

        context.publishEvent(new ApplicationReadyEvent(new SpringApplication(), new String[0], context, Duration.ZERO));

        Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> jobCount(id) == registry.order().size());
        assertThat(jobStatuses(id).values()).containsOnly("PENDING");
    }
}
