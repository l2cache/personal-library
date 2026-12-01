package com.personallibrary.processing.internal;

import com.personallibrary.catalog.BookCatalogued;
import com.personallibrary.catalog.IndexingProgress;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * Starts processing: for every {@link BookCatalogued} event, and once after startup for every catalog-ready book.
 * The startup pass covers books catalogued before the pipeline existed, a crash between the commit of the upload and
 * the delivery of the event, and stages added to the application since a book was processed. Both paths only create
 * the jobs that are missing, so they can overlap safely.
 */
@Component
class ProcessingStarter {

    private static final Logger log = LoggerFactory.getLogger(ProcessingStarter.class);

    private final ProcessingProperties properties;
    private final JobEngine engine;
    private final IndexingProgress catalog;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;
    private final com.personallibrary.processing.EmbeddingSpaces spaces;
    private final EmbeddingStates states;
    private final EmbeddingSwitch embeddingSwitch;
    private final org.springframework.transaction.support.TransactionTemplate transaction;

    ProcessingStarter(JobEngine engine, IndexingProgress catalog, org.springframework.jdbc.core.JdbcTemplate jdbc,
            com.personallibrary.processing.EmbeddingSpaces spaces, EmbeddingStates states, EmbeddingSwitch embeddingSwitch,
            org.springframework.transaction.PlatformTransactionManager transactionManager,
            ProcessingProperties properties) {
        this.properties = properties;
        this.engine = engine;
        this.catalog = catalog;
        this.jdbc = jdbc;
        this.spaces = spaces;
        this.states = states;
        this.embeddingSwitch = embeddingSwitch;
        this.transaction = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
    }

    /**
     * The readiness a book shows is the one in the ACTIVE embedding space. After the active space changed (a key was
     * added, the model was switched) a book that is ready in the old space is not ready in the new one: the card says
     * so before its additional indexing ({@code EmbedStage.outdated}) has run.
     */
    void reconcileReadiness(com.personallibrary.shared.BookId bookId) {
        transaction.executeWithoutResult(status -> {
            boolean chunked = Boolean.TRUE.equals(jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM chunk_set WHERE book_id = ?)", Boolean.class, bookId.value()));
            if (chunked) {
                spaces.active(); // registers the active space before the counts are made
                states.refresh(jdbc, bookId);
            }
        });
    }

    @ApplicationModuleListener
    void on(BookCatalogued event) {
        engine.enqueue(event.bookId(), event.indexingMode());
    }

    @EventListener(ApplicationReadyEvent.class)
    void onStartup() {
        if (!properties.startupEnqueue()) {
            log.info("Startup queueing of the existing books is switched off");
            return;
        }
        Thread.ofPlatform().name("processing-bootstrap").daemon().start(this::enqueueAll);
    }

    /** Creates the missing jobs of every catalog-ready book. Returns how many books were visited. */
    int enqueueAll() {
        int visited = 0;
        try {
            for (var book : catalog.catalogReadyBooks()) {
                try {
                    reconcileReadiness(book.bookId());
                    engine.enqueue(book.bookId(), book.indexingMode());
                    visited++;
                } catch (RuntimeException e) {
                    log.warn("Processing of book {} could not be queued: {}", book.bookId(), e.toString());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Processing of the existing books could not be queued: {}", e.toString());
        }
        embeddingSwitch.advance(true, true); // a switch the owner started before the restart goes on (or is finished)
        return visited;
    }
}
