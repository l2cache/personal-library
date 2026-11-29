package com.personallibrary.conversation;

/**
 * What it takes to find the cited span again in another text generation of the book, kept whatever the book's excerpt
 * policy lets the owner see: the span itself, the text around it in the passage, and the SHA-256 (hex) of the span. It
 * is stored with the citation and never sent to the browser.
 *
 * @param text   the span exactly as it is in the text of generation {@code Citation.textGeneration}
 * @param before up to {@value #CONTEXT_CHARS} characters of the passage's text before the span
 * @param after  up to {@value #CONTEXT_CHARS} characters of the passage's text after the span
 * @param sha256 hash of {@code text} in UTF-8
 */
public record CitationAnchor(String text, String before, String after, String sha256) {

    public static final int CONTEXT_CHARS = 80;
}
