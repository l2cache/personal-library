package com.personallibrary.retrieval.internal;

import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.retrieval.PassageSearch;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;

/** Test access to the package-private search with a chosen exact-scan limit. */
public final class JdbcPassageSearchFactory {

    private final JdbcClient jdbc;
    private final EmbeddingSpaces spaces;
    private final EmbeddingGateway embeddings;
    private final PlatformTransactionManager transactions;
    private final long exactLimit;

    public JdbcPassageSearchFactory(JdbcClient jdbc, EmbeddingSpaces spaces, EmbeddingGateway embeddings,
            PlatformTransactionManager transactions, long exactLimit) {
        this.jdbc = jdbc;
        this.spaces = spaces;
        this.embeddings = embeddings;
        this.transactions = transactions;
        this.exactLimit = exactLimit;
    }

    public PassageSearch create() {
        return new JdbcPassageSearch(jdbc, spaces, embeddings, transactions, PoolProperties.defaults(), exactLimit);
    }
}
