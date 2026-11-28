package com.personallibrary.catalog;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/** Logs {@link BookCatalogued}; the processing pipeline will react to the same event. */
@Component
class BookCataloguedLogger {

    private static final Logger log = LoggerFactory.getLogger(BookCataloguedLogger.class);

    @ApplicationModuleListener
    void on(BookCatalogued event) {
        log.info("Book {} is catalog-ready (indexing mode {})", event.bookId(), event.indexingMode());
    }
}
