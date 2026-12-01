package com.personallibrary.model;

import java.util.List;

/**
 * Scripts the scores of the offline stub vendor where a test needs a known order. Implement it as a bean (at most one);
 * without one the stub keeps the order it was given: the first document scores highest.
 */
public interface StubReranker {

    /** @return one score per document, higher is more relevant; null: keep the order given, as without a bean */
    double[] score(String query, List<String> documents);
}
