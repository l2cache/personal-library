package com.personallibrary.model;

import java.time.Instant;
import java.util.UUID;

/** Call-log filters; null means no restriction. {@code from} is inclusive, {@code to} exclusive. */
public record LlmCallFilter(String purpose, String prompt, String role, String vendor, String model, UUID book,
        UUID conversation, UUID trace, String status, Instant from, Instant to) {

    public static final LlmCallFilter NONE = new LlmCallFilter(null, null, null, null, null, null, null, null, null,
            null, null);
}
