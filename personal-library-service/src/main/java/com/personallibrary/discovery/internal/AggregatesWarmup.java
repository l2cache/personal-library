package com.personallibrary.discovery.internal;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Computes the book aggregates of the graph views in the background once the application is up. */
@Component
class AggregatesWarmup {

    private final BookPairs pairs;
    private final DiscoveryLibrary library;

    AggregatesWarmup(BookPairs pairs, DiscoveryLibrary library) {
        this.pairs = pairs;
        this.library = library;
    }

    @EventListener(ApplicationReadyEvent.class)
    void warm() {
        pairs.warm(library::snapshot);
    }
}
