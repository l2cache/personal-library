package com.personallibrary.model;

/** Which retry profile a decision uses: indexing work can wait minutes, a user waiting for an answer cannot. */
public enum DecisionPriority {
    /** Up to 6 retries with backoff from 1 s to 60 s, honouring the vendor's retry hint, at most 5 minutes. */
    BACKGROUND,
    /** Up to 2 retries, at most 10 seconds. */
    INTERACTIVE
}
