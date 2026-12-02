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

    /** Default of {@link #getOverlapConcurrency()}. */
    public static final int DEFAULT_OVERLAP_CONCURRENCY = 4;
    /** Default of {@link #getLinkConcurrency()}. */
    public static final int DEFAULT_LINK_CONCURRENCY = 4;
    /** Default of {@link #getOverlapNeighboursMax()}. */
    public static final int DEFAULT_OVERLAP_NEIGHBOURS_MAX = 1000;
    /** Default of {@link #getOverlapNeighbours()}. */
    public static final int DEFAULT_OVERLAP_NEIGHBOURS = 200;

    /** How OVERLAP finds the sections of other books that its chunks are compared with. */
    public enum OverlapSearch {
        /** The nearest chunks of each anchor through the chunk index, then the exact chunk comparison inside their sections. */
        INDEX,
        /** Every chunk of every other ready book is compared with the anchors (the reference; cost grows with the library). */
        EXACT
    }

    private volatile int maxParts = DEFAULT_MAX_PARTS;
    private volatile int overlapConcurrency = DEFAULT_OVERLAP_CONCURRENCY;
    private volatile int linkConcurrency = DEFAULT_LINK_CONCURRENCY;
    private volatile OverlapSearch overlapSearch = OverlapSearch.INDEX;
    private volatile int overlapNeighbours = DEFAULT_OVERLAP_NEIGHBOURS;
    private volatile int overlapNeighboursMax = DEFAULT_OVERLAP_NEIGHBOURS_MAX;

    public int getMaxParts() {
        return maxParts;
    }

    public void setMaxParts(int maxParts) {
        if (maxParts < 1) {
            throw new IllegalArgumentException("personal-library.knowledge.max-parts must be at least 1");
        }
        this.maxParts = maxParts;
    }

    public int getOverlapConcurrency() {
        return overlapConcurrency;
    }

    /** Books whose OVERLAP runs at the same time (they share the database's CPUs with the other workers). */
    public void setOverlapConcurrency(int overlapConcurrency) {
        if (overlapConcurrency < 1) {
            throw new IllegalArgumentException("personal-library.knowledge.overlap-concurrency must be at least 1");
        }
        this.overlapConcurrency = overlapConcurrency;
    }

    public int getLinkConcurrency() {
        return linkConcurrency;
    }

    /** Books whose LINK_KNOWLEDGE runs at the same time; only their commits are one after the other. */
    public void setLinkConcurrency(int linkConcurrency) {
        if (linkConcurrency < 1) {
            throw new IllegalArgumentException("personal-library.knowledge.link-concurrency must be at least 1");
        }
        this.linkConcurrency = linkConcurrency;
    }

    public OverlapSearch getOverlapSearch() {
        return overlapSearch;
    }

    public void setOverlapSearch(OverlapSearch overlapSearch) {
        this.overlapSearch = overlapSearch;
    }

    public int getOverlapNeighboursMax() {
        return overlapNeighboursMax;
    }

    /**
     * The most nearest chunks per anchor the number grows to as the library grows (one per 1,000 chunks of the
     * books that are ready, never fewer than {@link #getOverlapNeighbours()}).
     */
    public void setOverlapNeighboursMax(int overlapNeighboursMax) {
        if (overlapNeighboursMax < 1) {
            throw new IllegalArgumentException("personal-library.knowledge.overlap-neighbours-max must be at least 1");
        }
        this.overlapNeighboursMax = overlapNeighboursMax;
    }

    public int getOverlapNeighbours() {
        return overlapNeighbours;
    }

    /** The least nearest chunks of the library that the index search takes for each anchor (INDEX search). */
    public void setOverlapNeighbours(int overlapNeighbours) {
        if (overlapNeighbours < 1) {
            throw new IllegalArgumentException("personal-library.knowledge.overlap-neighbours must be at least 1");
        }
        this.overlapNeighbours = overlapNeighbours;
    }
}
