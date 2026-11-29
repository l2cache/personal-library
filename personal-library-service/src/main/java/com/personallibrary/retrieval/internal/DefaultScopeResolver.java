package com.personallibrary.retrieval.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.catalog.CatalogCriteria;
import com.personallibrary.catalog.CatalogSearch;
import com.personallibrary.catalog.CatalogSearch.BookCard;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.organization.CollectionMembership;
import com.personallibrary.organization.CollectionService;
import com.personallibrary.organization.CollectionState;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.Section;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolution.CollectionInfo;
import com.personallibrary.retrieval.ScopeResolution.ConsultedBook;
import com.personallibrary.retrieval.ScopeResolution.Exclusion;
import com.personallibrary.retrieval.ScopeResolution.ExclusionReason;
import com.personallibrary.retrieval.ScopeResolution.Problem;
import com.personallibrary.retrieval.ScopeResolution.ProblemCode;
import com.personallibrary.retrieval.ScopeResolution.Rebinding;
import com.personallibrary.retrieval.ScopeResolution.SectionSpan;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SectionLocator;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.retrieval.StoredScope;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import com.personallibrary.shared.TextFolding;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** See {@link ScopeResolver}; the rules are in {@code documentation/retrieval/scopes.md}. */
@Service
class DefaultScopeResolver implements ScopeResolver {

    private final CatalogSearch catalog;
    private final BookIndex index;
    private final EmbeddingSpaces spaces;
    private final SectionService sections;
    private final CollectionMembership membership;
    private final CollectionService collections;

    DefaultScopeResolver(CatalogSearch catalog, BookIndex index, EmbeddingSpaces spaces, SectionService sections,
            CollectionMembership membership, CollectionService collections) {
        this.catalog = catalog;
        this.index = index;
        this.spaces = spaces;
        this.sections = sections;
        this.membership = membership;
        this.collections = collections;
    }

    @Override
    public ScopeResolution resolve(StoredScope stored) {
        if (!stored.readable()) {
            return unusable(null, spaces.active().key(), ProblemCode.SCOPE_UNREADABLE,
                    "The stored scope cannot be read: " + stored.problem(), null, null);
        }
        return resolve(stored.scope());
    }

    @Override
    public ScopeResolution resolve(SourceScope scope) {
        String space = spaces.active().key();
        return switch (scope) {
            case SourceScope.Library library -> {
                List<UUID> all = catalog.bookIds(CatalogCriteria.NONE);
                if (all.isEmpty()) {
                    yield unusable(scope, space, ProblemCode.LIBRARY_EMPTY, "The library holds no book yet.", null,
                            null);
                }
                yield classify(scope, space, all, null, null, null);
            }
            case SourceScope.OfCollection of -> resolveCollection(of, space);
            case SourceScope.SelectedBooks selected -> classify(scope, space, selected.bookIds(), null, null, null);
            case SourceScope.OneBook one -> {
                if (catalog.cards(List.of(one.bookId())).isEmpty()) {
                    yield unusable(scope, space, ProblemCode.BOOK_NOT_FOUND,
                            "The book is not in the library (deleted, or not catalogued yet).", null, null);
                }
                yield classify(scope, space, List.of(one.bookId()), null, null, null);
            }
            case SourceScope.OfSection section -> resolveSection(section, space);
        };
    }

    @Override
    public SourceScope anchor(SourceScope scope) {
        if (!(scope instanceof SourceScope.OfSection)) {
            return scope;
        }
        ScopeResolution resolution = resolve(scope);
        if (resolution.section() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SCOPE_INVALID", resolution.problem() == null
                    ? "The section cannot be found" : resolution.problem().message());
        }
        return resolution.scope();
    }

    // ----- collection

    private ScopeResolution resolveCollection(SourceScope.OfCollection scope, String space) {
        CollectionMembership.Status status;
        String name;
        try {
            status = membership.status(scope.collectionId());
            name = collections.get(scope.collectionId()).name();
        } catch (ApiException e) {
            if ("COLLECTION_NOT_FOUND".equals(e.code())) {
                return unusable(scope, space, ProblemCode.COLLECTION_NOT_FOUND, "The collection no longer exists.",
                        null, null);
            }
            throw e;
        }
        CollectionInfo info = new CollectionInfo(scope.collectionId(), name, status.state().name());
        if (status.state() == CollectionState.NEEDS_ATTENTION) {
            int gone = status.dangling().authorIds().size() + status.dangling().tagIds().size()
                    + status.dangling().categoryIds().size();
            return unusable(scope, space, ProblemCode.COLLECTION_NEEDS_ATTENTION, "The collection \"" + name
                    + "\" refers to " + gone + " tag, author or category that was deleted; repair its criteria before"
                    + " asking about it.", null, info);
        }
        if (status.state() == CollectionState.UNREADABLE) {
            return unusable(scope, space, ProblemCode.COLLECTION_UNREADABLE, "The criteria of the collection \""
                    + name + "\" cannot be read by this version; replace them before asking about it.", null, info);
        }
        List<UUID> ids = membership.bookIds(scope.collectionId());
        if (ids.isEmpty()) {
            return unusable(scope, space, ProblemCode.COLLECTION_EMPTY, "The collection \"" + name
                    + "\" holds no book.", null, info);
        }
        return classify(scope, space, ids, null, null, info);
    }

    // ----- section

    private ScopeResolution resolveSection(SourceScope.OfSection scope, String space) {
        SectionTree tree;
        try {
            Optional<SectionTree> found = sections.tree(new BookId(scope.bookId()));
            if (found.isEmpty()) {
                return unusable(scope, space, ProblemCode.SECTION_TREE_UNAVAILABLE,
                        "The book has no section tree for its current text yet (it is being processed or rebuilt).",
                        null, null);
            }
            tree = found.get();
        } catch (ApiException e) {
            if ("BOOK_NOT_FOUND".equals(e.code())) {
                return unusable(scope, space, ProblemCode.BOOK_NOT_FOUND, "The book is not in the library.", null,
                        null);
            }
            throw e;
        }
        Map<UUID, List<String>> paths = paths(tree);
        Section section = null;
        Rebinding how = Rebinding.ID;
        if (scope.sectionId() != null) {
            section = tree.sections().stream().filter(s -> s.id().equals(scope.sectionId())).findFirst().orElse(null);
        }
        if (section == null && scope.locator() != null) {
            List<String> wanted = fold(scope.locator().path());
            List<Section> same = tree.sections().stream().filter(s -> fold(paths.get(s.id())).equals(wanted)).toList();
            if (scope.locator().occurrence() < same.size()) {
                section = same.get(scope.locator().occurrence());
                how = Rebinding.HEADING_PATH;
            }
        }
        if (section == null) {
            String title = scope.locator() != null ? String.join(" > ", scope.locator().path()) : "(unknown)";
            return unusable(scope, space, ProblemCode.SECTION_NOT_FOUND, "The section \"" + title
                    + "\" is not in the current table of contents of the book: after the contents were read again no"
                    + " section has that title path.", null, null);
        }
        if (!section.resolved()) {
            return unusable(scope, space, ProblemCode.SECTION_NOT_PLACED, "The section \"" + section.title()
                    + "\" could not be placed in the text of the book.", null, null);
        }
        if (section.kind() == Kind.CONTENTS || section.kind() == Kind.INDEX) {
            return unusable(scope, space, ProblemCode.SECTION_NOT_SEARCHABLE, "The section \"" + section.title()
                    + "\" is a " + section.kind().name().toLowerCase() + " and holds no passages.", null, null);
        }
        List<String> path = paths.get(section.id());
        List<String> folded = fold(path);
        int occurrence = 0;
        for (Section s : tree.sections()) {
            if (s.id().equals(section.id())) {
                break;
            }
            if (fold(paths.get(s.id())).equals(folded)) {
                occurrence++;
            }
        }
        SourceScope anchored = new SourceScope.OfSection(scope.bookId(), section.id(),
                new SectionLocator(section.kind(), path, occurrence, tree.textGeneration()));
        SectionSpan span = new SectionSpan(scope.bookId(), section.id(), section.title(), section.kind(),
                section.level(), path, tree.textGeneration(), section.charStart(), section.charEnd(),
                section.pdfPageStart(), section.pdfPageEnd(), section.printedPageLabel(), how);
        return classify(anchored, space, List.of(scope.bookId()), tree.textGeneration(), span, null);
    }

    private static Map<UUID, List<String>> paths(SectionTree tree) {
        Map<UUID, Section> byId = new HashMap<>();
        tree.sections().forEach(s -> byId.put(s.id(), s));
        Map<UUID, List<String>> paths = new HashMap<>();
        for (Section s : tree.sections()) {
            List<String> path = new ArrayList<>();
            Section current = s;
            int guard = 0;
            while (current != null && guard++ < 64) {
                path.add(0, current.title());
                current = current.parentId() == null ? null : byId.get(current.parentId());
            }
            paths.put(s.id(), path);
        }
        return paths;
    }

    private static List<String> fold(List<String> path) {
        return path.stream().map(TextFolding::key).toList();
    }

    // ----- books and readiness

    private ScopeResolution classify(SourceScope scope, String space, List<UUID> ids, Long requiredGeneration,
            SectionSpan span, CollectionInfo collection) {
        Map<UUID, BookCard> cards = new HashMap<>();
        catalog.cards(ids).forEach(c -> cards.put(c.id(), c));
        Map<UUID, BookIndex.Readiness> readiness = index.readiness(ids, space);
        List<UUID> consultedIds = new ArrayList<>();
        List<ConsultedBook> consulted = new ArrayList<>();
        List<Exclusion> excluded = new ArrayList<>();
        int excludedCount = 0;
        for (UUID id : ids) {
            BookCard card = cards.get(id);
            Exclusion exclusion = null;
            if (card == null) {
                exclusion = new Exclusion(id, null, ExclusionReason.NOT_IN_LIBRARY,
                        "The book is not in the library any more (or is not catalogued yet).");
            } else {
                BookIndex.Readiness r = readiness.get(id);
                if (r != null && r.ready()) {
                    if (requiredGeneration != null && r.chunkGeneration() != requiredGeneration.longValue()) {
                        exclusion = new Exclusion(id, card.title(), ExclusionReason.PASSAGES_OUTDATED,
                                "The passages of the book were cut from an older text than its table of contents;"
                                        + " they are being rebuilt.");
                    }
                } else {
                    exclusion = notReady(card, r, space);
                }
            }
            if (exclusion == null) {
                consultedIds.add(id);
                if (consulted.size() < ScopeResolution.LISTED_BOOKS) {
                    consulted.add(new ConsultedBook(id, card.title(), card.authors()));
                }
            } else {
                excludedCount++;
                if (excluded.size() < ScopeResolution.LISTED_BOOKS) {
                    excluded.add(exclusion);
                }
            }
        }
        if (consultedIds.isEmpty()) {
            String detail = excluded.isEmpty() ? "" : " " + excluded.get(0).detail();
            return new ScopeResolution(scope, space, Instant.now(), false, new Problem(ProblemCode.NO_READY_BOOKS,
                    "None of the books of this scope is ready for questions in the embedding space " + space + "."
                            + detail), List.of(), 0, excluded, excludedCount, span, collection, List.of());
        }
        return new ScopeResolution(scope, space, Instant.now(), true, null, consulted, consultedIds.size(), excluded,
                excludedCount, span, collection, consultedIds);
    }

    private static Exclusion notReady(BookCard card, BookIndex.Readiness readiness, String space) {
        IndexingStatus status = card.indexingStatus();
        if (card.questions() != null && card.questions().empty()) {
            return new Exclusion(card.id(), card.title(), ExclusionReason.NOTHING_TO_INDEX,
                    "The book has a text but no passage to search (only contents and index).");
        }
        return switch (status) {
            case NO_TEXT_LAYER -> new Exclusion(card.id(), card.title(), ExclusionReason.NO_TEXT_LAYER,
                    "The PDF has no text layer (a scan), so it cannot be searched.");
            case FAILED -> new Exclusion(card.id(), card.title(), ExclusionReason.INDEXING_FAILED,
                    "Indexing of the book failed.");
            case READY -> new Exclusion(card.id(), card.title(), ExclusionReason.NOT_EMBEDDED_IN_SPACE,
                    "The book is indexed but not embedded in " + space + (readiness == null ? "."
                            : " (" + readiness.embeddedChunks() + " of " + readiness.totalChunks()
                                    + " passages)."));
            default -> new Exclusion(card.id(), card.title(), ExclusionReason.INDEXING_IN_PROGRESS,
                    "The book is still being processed.");
        };
    }

    private ScopeResolution unusable(SourceScope scope, String space, ProblemCode code, String message,
            SectionSpan span, CollectionInfo collection) {
        return new ScopeResolution(scope, space, Instant.now(), false, new Problem(code, message), List.of(), 0,
                List.of(), 0, span, collection, List.of());
    }
}
