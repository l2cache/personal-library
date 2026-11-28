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

    private final JobEngine engine;
    private final IndexingProgress catalog;

    ProcessingStarter(JobEngine engine, IndexingProgress catalog) {
        this.engine = engine;
        this.catalog = catalog;
    }

    @ApplicationModuleListener
    void on(BookCatalogued event) {
        engine.enqueue(event.bookId(), event.indexingMode());
    }

    @EventListener(ApplicationReadyEvent.class)
    void onStartup() {
        Thread.ofPlatform().name("processing-bootstrap").daemon().start(this::enqueueAll);
    }

    /** Creates the missing jobs of every catalog-ready book. Returns how many books were visited. */
    int enqueueAll() {
        int visited = 0;
        try {
            for (var book : catalog.catalogReadyBooks()) {
                try {
                    engine.enqueue(book.bookId(), book.indexingMode());
                    visited++;
                } catch (RuntimeException e) {
                    log.warn("Processing of book {} could not be queued: {}", book.bookId(), e.toString());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Processing of the existing books could not be queued: {}", e.toString());
        }
        return visited;
    }
}
