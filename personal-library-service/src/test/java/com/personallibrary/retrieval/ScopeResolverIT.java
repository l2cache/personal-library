package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary.Seeded;
import com.personallibrary.retrieval.ScopeResolution.ExclusionReason;
import com.personallibrary.retrieval.ScopeResolution.ProblemCode;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Every kind of scope and every reason for which a scope or a book of it cannot be used. */
@AutoConfigureMockMvc
class ScopeResolverIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;
    @Autowired
    ScopeResolver resolver;

    private LibraryFixture lib() {
        return new LibraryFixture(mvc, json);
    }

    private RetrievalLibrary seeder() {
        return new RetrievalLibrary(jdbc, embeddings, spaces, progress);
    }

    private static String unique() {
        return String.valueOf(System.nanoTime());
    }

    private UUID readyBook(String title, List<String> tags) throws Exception {
        UUID id = lib().upload(title, List.of("Author " + unique()), tags);
        seeder().seedChapters(id, "Chunk one of " + title + ".", "Chunk two of " + title + ".");
        return id;
    }

    private static List<UUID> ids(ScopeResolution r) {
        return r.books().stream().map(ScopeResolution.ConsultedBook::bookId).toList();
    }

    @Test
    void oneReadyBookIsConsultedInTheActiveSpace() throws Exception {
        UUID book = readyBook("One " + unique(), List.of());

        ScopeResolution r = resolver.resolve(new SourceScope.OneBook(book));

        assertThat(r.usable()).isTrue();
        assertThat(r.problem()).isNull();
        assertThat(ids(r)).containsExactly(book);
        assertThat(r.spaceKey()).isEqualTo(spaces.active().key());
        assertThat(r.excluded()).isEmpty();
        assertThat(r.passageScope()).isEqualTo(PassageScope.books(List.of(book)));
    }

    @Test
    void selectedBooksThatAreNotReadyAreReportedWithTheirReasonNotDropped() throws Exception {
        String u = unique();
        UUID ready = readyBook("Ready " + u, List.of());
        UUID inProgress = lib().upload("Progress " + u, List.of("A " + u), List.of());
        UUID failed = lib().upload("Failed " + u, List.of("A " + u), List.of());
        progress.setStatus(new BookId(failed), IndexingStatus.FAILED);
        UUID scan = lib().upload("Scan " + u, List.of("A " + u), List.of());
        progress.setStatus(new BookId(scan), IndexingStatus.NO_TEXT_LAYER);
        UUID notEmbedded = lib().upload("NotEmbedded " + u, List.of("A " + u), List.of());
        progress.setStatus(new BookId(notEmbedded), IndexingStatus.READY);
        UUID deleted = UUID.randomUUID();

        // the uploaded books are still processed in the background, which may overwrite a status set above: set it
        // again until the resolution sees the one under test
        SourceScope scope = new SourceScope.SelectedBooks(List.of(ready, inProgress, failed, scan, notEmbedded, deleted));
        ScopeResolution r = resolver.resolve(scope);
        for (int attempt = 0; attempt < 40 && reasonOf(r, failed) != ExclusionReason.INDEXING_FAILED; attempt++) {
            Thread.sleep(250);
            progress.setStatus(new BookId(failed), IndexingStatus.FAILED);
            progress.setStatus(new BookId(scan), IndexingStatus.NO_TEXT_LAYER);
            progress.setStatus(new BookId(notEmbedded), IndexingStatus.READY);
            r = resolver.resolve(scope);
        }

        assertThat(r.usable()).isTrue();
        assertThat(ids(r)).containsExactly(ready);
        assertThat(r.excludedCount()).isEqualTo(5);
        assertThat(r.excluded()).extracting(ScopeResolution.Exclusion::bookId, ScopeResolution.Exclusion::reason)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(inProgress, ExclusionReason.INDEXING_IN_PROGRESS),
                        org.assertj.core.groups.Tuple.tuple(failed, ExclusionReason.INDEXING_FAILED),
                        org.assertj.core.groups.Tuple.tuple(scan, ExclusionReason.NO_TEXT_LAYER),
                        org.assertj.core.groups.Tuple.tuple(notEmbedded, ExclusionReason.NOT_EMBEDDED_IN_SPACE),
                        org.assertj.core.groups.Tuple.tuple(deleted, ExclusionReason.NOT_IN_LIBRARY));
        assertThat(r.excluded()).allSatisfy(e -> assertThat(e.detail()).isNotBlank());
        assertThat(r.passageScope()).isEqualTo(PassageScope.books(List.of(ready)));
    }

    @Test
    void aBookWithNothingToIndexIsReportedAsSuch() throws Exception {
        UUID book = lib().upload("Empty " + unique(), List.of("A"), List.of());
        progress.setStatus(new BookId(book), IndexingStatus.READY);
        progress.setQuestionReadiness(new BookId(book), spaces.active().key(), java.time.Instant.now(), true);

        ScopeResolution r = resolver.resolve(new SourceScope.OneBook(book));

        assertThat(r.usable()).isFalse();
        assertThat(r.problem().code()).isEqualTo(ProblemCode.NO_READY_BOOKS);
        assertThat(r.excluded()).extracting(ScopeResolution.Exclusion::reason)
                .containsExactly(ExclusionReason.NOTHING_TO_INDEX);
    }

    @Test
    void aScopeWithoutAReadyBookIsAnExplicitProblemNotAnEmptySuccess() throws Exception {
        UUID waiting = lib().upload("Waiting " + unique(), List.of("A"), List.of());

        ScopeResolution r = resolver.resolve(new SourceScope.SelectedBooks(List.of(waiting)));

        assertThat(r.usable()).isFalse();
        assertThat(r.problem().code()).isEqualTo(ProblemCode.NO_READY_BOOKS);
        assertThat(r.problem().message()).contains(spaces.active().key());
        assertThat(r.books()).isEmpty();
        assertThat(r.passageScope()).isNull();
        assertThat(resolver.resolve(new SourceScope.OneBook(UUID.randomUUID())).problem().code())
                .isEqualTo(ProblemCode.BOOK_NOT_FOUND);
    }

    @Test
    void theLibraryHoldsEveryReadyBookAndReportsTheOthers() throws Exception {
        String u = unique();
        UUID ready = readyBook("Lib ready " + u, List.of());
        UUID waiting = lib().upload("Lib waiting " + u, List.of("A"), List.of());

        ScopeResolution r = resolver.resolve(new SourceScope.Library());

        assertThat(r.usable()).isTrue();
        assertThat(ids(r)).contains(ready).doesNotContain(waiting);
        assertThat(r.bookCount()).isEqualTo(r.bookIds().size());
        assertThat(r.excluded()).extracting(ScopeResolution.Exclusion::bookId).contains(waiting);
    }

    @Test
    void aManualCollectionHoldsItsBooksAndAnEmptyOneIsAProblem() throws Exception {
        String u = unique();
        UUID ready = readyBook("Coll ready " + u, List.of());
        UUID waiting = lib().upload("Coll waiting " + u, List.of("A"), List.of());
        String id = lib().post("/api/collections", "{\"name\":\"Manual " + u + "\",\"kind\":\"MANUAL\"}", 201)
                .get("id").asText();
        UUID collection = UUID.fromString(id);

        ScopeResolution empty = resolver.resolve(new SourceScope.OfCollection(collection));
        assertThat(empty.usable()).isFalse();
        assertThat(empty.problem().code()).isEqualTo(ProblemCode.COLLECTION_EMPTY);

        lib().put("/api/collections/" + id + "/books/" + ready, "{}", 200);
        lib().put("/api/collections/" + id + "/books/" + waiting, "{}", 200);
        ScopeResolution r = resolver.resolve(new SourceScope.OfCollection(collection));

        assertThat(r.usable()).isTrue();
        assertThat(ids(r)).containsExactly(ready);
        assertThat(r.excluded()).extracting(ScopeResolution.Exclusion::bookId).containsExactly(waiting);
        assertThat(r.collection().name()).isEqualTo("Manual " + u);
        assertThat(r.collection().state()).isEqualTo("OK");
        assertThat(resolver.resolve(new SourceScope.OfCollection(UUID.randomUUID())).problem().code())
                .isEqualTo(ProblemCode.COLLECTION_NOT_FOUND);
    }

    @Test
    void aSmartCollectionIsEvaluatedWhenTheQuestionIsAsked() throws Exception {
        String u = unique();
        String tagId = lib().post("/api/tags", "{\"name\":\"topic" + u + "\"}", 201).get("id").asText();
        UUID first = readyBook("Smart one " + u, List.of("topic" + u));
        String id = lib().post("/api/collections", "{\"name\":\"Smart " + u + "\",\"kind\":\"SMART\",\"criteria\":"
                + "{\"tagIds\":[\"" + tagId + "\"]}}", 201).get("id").asText();
        SourceScope scope = new SourceScope.OfCollection(UUID.fromString(id));

        assertThat(ids(resolver.resolve(scope))).containsExactly(first);

        UUID second = readyBook("Smart two " + u, List.of("topic" + u));
        ScopeResolution later = resolver.resolve(scope);

        assertThat(ids(later)).containsExactlyInAnyOrder(first, second);
        assertThat(later.passageScope()).isInstanceOf(PassageScope.Books.class);
    }

    @Test
    void aCollectionThatNeedsAttentionOrCannotBeReadIsNeverTheWholeLibraryAndNeverSilentlyEmpty() throws Exception {
        String u = unique();
        String tagId = lib().post("/api/tags", "{\"name\":\"gone" + u + "\"}", 201).get("id").asText();
        readyBook("Tagged " + u, List.of("gone" + u));
        readyBook("Other " + u, List.of());
        String needs = lib().post("/api/collections", "{\"name\":\"Needs " + u + "\",\"kind\":\"SMART\",\"criteria\":"
                + "{\"tagIds\":[\"" + tagId + "\"]}}", 201).get("id").asText();
        lib().delete("/api/tags/" + tagId, 204);
        String unreadable = lib().post("/api/collections", "{\"name\":\"Bad " + u + "\",\"kind\":\"SMART\","
                + "\"criteria\":{\"text\":\"Tagged\"}}", 201).get("id").asText();
        jdbc.update("UPDATE collection SET criteria = CAST(? AS jsonb) WHERE id = ?",
                "{\"version\": 2, \"text\": \"future\"}", UUID.fromString(unreadable));

        ScopeResolution attention = resolver.resolve(new SourceScope.OfCollection(UUID.fromString(needs)));
        ScopeResolution bad = resolver.resolve(new SourceScope.OfCollection(UUID.fromString(unreadable)));

        assertThat(attention.usable()).isFalse();
        assertThat(attention.problem().code()).isEqualTo(ProblemCode.COLLECTION_NEEDS_ATTENTION);
        assertThat(attention.collection().state()).isEqualTo("NEEDS_ATTENTION");
        assertThat(attention.books()).isEmpty();
        assertThat(attention.passageScope()).isNull();
        assertThat(bad.usable()).isFalse();
        assertThat(bad.problem().code()).isEqualTo(ProblemCode.COLLECTION_UNREADABLE);
        assertThat(bad.passageScope()).isNull();
    }

    // ----- sections

    private static final List<RetrievalLibrary.Sec> TREE = List.of(
            sec("Preface", Kind.FRONT_MATTER, -1, "Preface text one.", "Preface text two."),
            sec("Contents", Kind.CONTENTS, -1, "Chapter 1 .... 3"),
            sec("Chapter 1", Kind.CHAPTER, -1, "Chapter one opening text."),
            sec("Notes", Kind.SECTION, 2, "Notes of chapter one.", "More notes of chapter one."),
            sec("Chapter 2", Kind.CHAPTER, -1, "Chapter two opening text."),
            sec("Notes", Kind.SECTION, 4, "Notes of chapter two."),
            sec("Bibliography", Kind.BIBLIOGRAPHY, -1, "Author, A. (1999). Book."));

    private UUID sectionBook(String title, Seeded[] seeded) throws Exception {
        UUID id = lib().upload(title, List.of("Author"), List.of());
        seeded[0] = seeder().seed(id, 1, true, true, TREE);
        return id;
    }

    @Test
    void aChapterCoversItsWholeRangeIncludingItsSections() throws Exception {
        Seeded[] seeded = new Seeded[1];
        UUID book = sectionBook("Sections " + unique(), seeded);
        UUID chapter1 = seeded[0].sectionIds().get(2);

        ScopeResolution r = resolver.resolve(new SourceScope.OfSection(book, chapter1, null));

        assertThat(r.usable()).isTrue();
        ScopeResolution.SectionSpan span = r.section();
        assertThat(span.title()).isEqualTo("Chapter 1");
        assertThat(span.headingPath()).containsExactly("Chapter 1");
        assertThat(span.reboundBy()).isEqualTo(ScopeResolution.Rebinding.ID);
        assertThat(span.textGeneration()).isEqualTo(1);
        assertThat(span.charStart()).isEqualTo(seeded[0].sectionRanges().get(2)[0]);
        assertThat(span.charEnd()).isEqualTo(seeded[0].sectionRanges().get(3)[1]).isGreaterThan(
                seeded[0].sectionRanges().get(2)[0] + "Chapter one opening text.".length());
        assertThat(r.passageScope()).isEqualTo(PassageScope.span(book, 1, span.charStart(), span.charEnd()));
        SourceScope.OfSection anchored = (SourceScope.OfSection) r.scope();
        assertThat(anchored.locator().path()).containsExactly("Chapter 1");
        assertThat(anchored.locator().occurrence()).isZero();
        assertThat(resolver.anchor(new SourceScope.OfSection(book, chapter1, null))).isEqualTo(anchored);
    }

    @Test
    void aSectionIsFoundAgainByItsHeadingPathAfterTheTreeIsRebuilt() throws Exception {
        Seeded[] seeded = new Seeded[1];
        UUID book = sectionBook("Rebuilt " + unique(), seeded);
        // the second "Notes" of the tree: same title, other chapter; and the one of chapter 1
        SourceScope.OfSection stored = (SourceScope.OfSection) resolver
                .anchor(new SourceScope.OfSection(book, seeded[0].sectionIds().get(5), null));
        assertThat(stored.locator().path()).containsExactly("Chapter 2", "Notes");

        Seeded rebuilt = seeder().seed(book, 2, true, true, TREE);
        ScopeResolution r = resolver.resolve(stored);

        assertThat(rebuilt.sectionIds()).doesNotContain(stored.sectionId());
        assertThat(r.usable()).isTrue();
        assertThat(r.section().sectionId()).isEqualTo(rebuilt.sectionIds().get(5));
        assertThat(r.section().reboundBy()).isEqualTo(ScopeResolution.Rebinding.HEADING_PATH);
        assertThat(r.section().textGeneration()).isEqualTo(2);
        assertThat(r.section().headingPath()).containsExactly("Chapter 2", "Notes");
        // what survives is the title path and the occurrence, not the id
        assertThat(((SourceScope.OfSection) r.scope()).sectionId()).isEqualTo(rebuilt.sectionIds().get(5));
    }

    @Test
    void equallyNamedSectionsAreToldApartByTheirOccurrence() throws Exception {
        List<RetrievalLibrary.Sec> twins = List.of(sec("Exercises", Kind.APPENDIX, -1, "First exercises."),
                sec("Exercises", Kind.APPENDIX, -1, "Second exercises."));
        UUID book = lib().upload("Twins " + unique(), List.of("A"), List.of());
        Seeded seeded = seeder().seed(book, 1, false, true, twins);
        SourceScope.OfSection second = (SourceScope.OfSection) resolver
                .anchor(new SourceScope.OfSection(book, seeded.sectionIds().get(1), null));
        assertThat(second.locator().occurrence()).isEqualTo(1);

        Seeded rebuilt = seeder().seed(book, 2, false, true, twins);

        assertThat(resolver.resolve(second).section().sectionId()).isEqualTo(rebuilt.sectionIds().get(1));
    }

    @Test
    void aSectionThatIsGoneIsNotMovedToANeighbour() throws Exception {
        Seeded[] seeded = new Seeded[1];
        UUID book = sectionBook("Gone " + unique(), seeded);
        SourceScope.OfSection stored = (SourceScope.OfSection) resolver
                .anchor(new SourceScope.OfSection(book, seeded[0].sectionIds().get(4), null));
        seeder().seed(book, 2, false, true, List.of(sec("Chapter 1", Kind.CHAPTER, -1, "Only chapter now.")));

        ScopeResolution r = resolver.resolve(stored);

        assertThat(r.usable()).isFalse();
        assertThat(r.problem().code()).isEqualTo(ProblemCode.SECTION_NOT_FOUND);
        assertThat(r.problem().message()).contains("Chapter 2");
        assertThatThrownBy(() -> resolver.anchor(stored)).isInstanceOf(ApiException.class);
    }

    @Test
    void contentsAndBooksWithoutAFreshTreeCannotBeSearchedBySection() throws Exception {
        Seeded[] seeded = new Seeded[1];
        UUID book = sectionBook("Policy " + unique(), seeded);

        assertThat(resolver.resolve(new SourceScope.OfSection(book, seeded[0].sectionIds().get(1), null)).problem()
                .code()).isEqualTo(ProblemCode.SECTION_NOT_SEARCHABLE);

        // the text was extracted again: the old tree is not served until it is rebuilt
        jdbc.update("UPDATE book_text SET generation = 2 WHERE book_id = ?", book);
        assertThat(resolver.resolve(new SourceScope.OfSection(book, seeded[0].sectionIds().get(2), null)).problem()
                .code()).isEqualTo(ProblemCode.SECTION_TREE_UNAVAILABLE);

        // the tree is rebuilt but the passages are still cut from the old text
        jdbc.update("UPDATE section_tree SET text_generation = 2 WHERE book_id = ?", book);
        ScopeResolution outdated = resolver.resolve(new SourceScope.OfSection(book, seeded[0].sectionIds().get(2), null));
        assertThat(outdated.usable()).isFalse();
        assertThat(outdated.problem().code()).isEqualTo(ProblemCode.NO_READY_BOOKS);
        assertThat(outdated.excluded()).extracting(ScopeResolution.Exclusion::reason)
                .containsExactly(ExclusionReason.PASSAGES_OUTDATED);

        assertThat(resolver.resolve(new SourceScope.OfSection(UUID.randomUUID(), UUID.randomUUID(), null)).problem()
                .code()).isEqualTo(ProblemCode.BOOK_NOT_FOUND);
    }

    @Test
    void aStoredScopeThatCannotBeReadResolvesToAProblem() {
        ScopeResolution r = resolver.resolve(StoredScope.read("{\"version\":9,\"kind\":\"LIBRARY\"}"));

        assertThat(r.usable()).isFalse();
        assertThat(r.problem().code()).isEqualTo(ProblemCode.SCOPE_UNREADABLE);
        assertThat(r.passageScope()).isNull();
    }

    private static ExclusionReason reasonOf(ScopeResolution r, UUID book) {
        return r.excluded().stream().filter(e -> e.bookId().equals(book)).map(ScopeResolution.Exclusion::reason)
                .findFirst().orElse(null);
    }
}
