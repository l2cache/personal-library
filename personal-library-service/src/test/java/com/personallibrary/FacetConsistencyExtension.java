package com.personallibrary;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.junit.jupiter.SpringExtension;

/** Fails a test after which a catalog card disagrees with the tables its facets derive from. */
public class FacetConsistencyExtension implements AfterEachCallback {

    @Override
    public void afterEach(ExtensionContext context) {
        JdbcClient jdbc = SpringExtension.getApplicationContext(context).getBean(JdbcClient.class);
        List<UUID> violations = FacetConsistency.violations(jdbc);
        if (!violations.isEmpty()) {
            throw new AssertionError("book_card facets disagree with their sources for " + violations
                    + ": a favourite, reading status, tag or category was written without refreshing the card"
                    + " (CardFacetProjector.refresh)");
        }
    }
}
