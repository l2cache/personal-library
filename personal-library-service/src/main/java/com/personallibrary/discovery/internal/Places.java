package com.personallibrary.discovery.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.discovery.DiscoveryRun.ConceptPlace;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryBook;
import com.personallibrary.knowledge.KnowledgeGraph;

import org.springframework.stereotype.Component;

/** Where the ready books speak of a concept, as places to open in the reader. */
@Component
class Places {

    private static final List<String> KIND_ORDER = List.of("DEFINES", "EXPLAINS", "APPLIES", "CRITIQUES", "MENTIONS");

    private final KnowledgeGraph knowledge;

    Places(KnowledgeGraph knowledge) {
        this.knowledge = knowledge;
    }

    /** The rank of a mention kind: {@code DEFINES} first. */
    static int kindRank(String kind) {
        int rank = KIND_ORDER.indexOf(kind);
        return rank < 0 ? KIND_ORDER.size() : rank;
    }

    /**
     * Where books of {@code books} speak of the concept: at most {@code perBook} places per book (definitions and
     * explanations first), the book with most mentions first, at most {@code limit} places.
     */
    List<ConceptPlace> of(UUID concept, Map<UUID, DiscoveryBook> books, int perBook, int limit) {
        KnowledgeGraph.ConceptDetail detail = knowledge.concept(concept);
        List<ConceptPlace> places = new ArrayList<>();
        for (KnowledgeGraph.ConceptBook b : detail.books()) {
            DiscoveryBook book = books.get(b.book().id());
            if (book == null) {
                continue;
            }
            b.examples().stream().sorted(Comparator.comparingInt(m -> kindRank(m.kind()))).limit(perBook)
                    .forEach(m -> places.add(new ConceptPlace(book, m.sectionTitle() == null ? "" : m.sectionTitle(),
                            m.headingPath() == null ? "" : m.headingPath(), m.pdfPage(), m.kind(), m.statement(),
                            m.readerPath())));
        }
        return places.size() > limit ? places.subList(0, limit) : places;
    }
}
