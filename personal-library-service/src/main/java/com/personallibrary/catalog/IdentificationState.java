package com.personallibrary.catalog;

/**
 * How far identification of a book is.
 * <ul>
 *   <li>{@code PENDING} - stored, identification not finished; the book is not in the catalog yet;</li>
 *   <li>{@code IDENTIFIED} - the model identified it;</li>
 *   <li>{@code SUPPLIED} - the owner gave title and authors, no model call was needed;</li>
 *   <li>{@code FALLBACK} - the model could not identify it; the catalog entry uses the owner's values, the PDF
 *       properties and the file name, and identification can be retried.</li>
 * </ul>
 */
public enum IdentificationState {
    PENDING, IDENTIFIED, SUPPLIED, FALLBACK
}
