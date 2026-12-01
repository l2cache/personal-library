package com.personallibrary.knowledge.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the knowledge stages ({@code personal-library.knowledge}).
 *
 * <p>{@code maxParts}: parts of a book that EXTRACT_KNOWLEDGE reads at most. A part is about
 * {@link KnowledgeRules#PART_CHARS} characters, so a book costs one Haiku-class call per part (a 300-page book is about
 * 50 to 70 parts, a book of the maximum size up to 500). A book with more parts is read at parts spread evenly over
 * it and says which were not read. The default (500 parts, about 7 million characters) reads the whole text of
 * practically any book up to the page limit; a smaller value caps the cost of a very long one. The value is read when
 * a book is processed, so a change is applied to a book by the next run of its stage (see
 * {@code ExtractKnowledgeStage#outdated}).
 */
@ConfigurationProperties("personal-library.knowledge")
public class KnowledgeProperties {

    /** Default of {@link #getMaxParts()}. */
    public static final int DEFAULT_MAX_PARTS = 500;

    private volatile int maxParts = DEFAULT_MAX_PARTS;

    public int getMaxParts() {
        return maxParts;
    }

    public void setMaxParts(int maxParts) {
        if (maxParts < 1) {
            throw new IllegalArgumentException("personal-library.knowledge.max-parts must be at least 1");
        }
        this.maxParts = maxParts;
    }
}
