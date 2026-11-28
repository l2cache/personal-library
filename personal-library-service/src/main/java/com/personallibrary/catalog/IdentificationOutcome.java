package com.personallibrary.catalog;

import java.util.UUID;

/**
 * What an identification run did to a book.
 *
 * @param book    the book after the run
 * @param result  see {@link Result}
 * @param message why the model result was not applied, null for {@link Result#IDENTIFIED}
 * @param callId  the model call of this run, null when none was made or logged
 */
public record IdentificationOutcome(Book book, Result result, String message, UUID callId) {

    public enum Result {
        /** The model's answer was applied; the book is {@code IDENTIFIED} (or {@code SUPPLIED}). */
        IDENTIFIED,
        /** The model gave no usable answer, but the book already had a good identification, which was kept. */
        KEPT,
        /** The book has no model- or owner-sourced title: it is {@code FALLBACK} and can be identified again. */
        FALLBACK
    }
}
