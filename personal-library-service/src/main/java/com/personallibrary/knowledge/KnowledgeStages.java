package com.personallibrary.knowledge;

import com.personallibrary.processing.StageKey;

/** The pipeline stages of the knowledge graph, in the order they run for a book. */
public final class KnowledgeStages {

    /** Reads the book's parts and records concepts, mentions, relations and referenced works. */
    public static final StageKey EXTRACT = new StageKey("EXTRACT_KNOWLEDGE");
    /** Links the concepts to those of the library and resolves the references to owned books. */
    public static final StageKey LINK = new StageKey("LINK_KNOWLEDGE");
    /** Finds the content the book shares with the other books; the book is ready for discovery when it is done. */
    public static final StageKey OVERLAP = new StageKey("OVERLAP");

    private KnowledgeStages() {
    }
}
