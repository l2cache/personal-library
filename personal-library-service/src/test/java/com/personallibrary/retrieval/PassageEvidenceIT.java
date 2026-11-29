package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary.Seeded;
import com.personallibrary.retrieval.RetrievalResult.Note;
import com.personallibrary.retrieval.RetrievalResult.Outcome;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * What a result may contain and in which order: the ranking follows the score, a book with nothing relevant is not
 * given filler places and is named, publisher and author boilerplate is not evidence unless asked for, and no passage
 * leaves a section scope, with or without neighbours. The two real cases of the review are seeded here: a question about
 * domain-specific languages over a Kotlin book, a test-automation book whose only match is the advertisement "Other
 * Books You May Enjoy", and a Power BI book whose preface has nothing to do with it.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PassageEvidenceIT extends AbstractIntegrationTest {

    static final String QUERY = "which book explains domain specific languages in Kotlin";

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
    PassageRetriever retriever;
    @Autowired
    ScopeResolver resolver;

    String u = String.valueOf(System.nanoTime());
    RetrievalLibrary seeder;
    UUID kotlin;
    UUID automation;
    UUID powerBi;
    UUID structure;
    Seeded kotlinSeeded;
    Seeded structureSeeded;

    @BeforeAll
    void seed() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        kotlin = lib.upload("Kotlin DSLs " + u, List.of("Ann Author"), List.of());
        automation = lib.upload("Test Automation " + u, List.of("Bob Tester"), List.of());
        seedStructure(lib);
        powerBi = lib.upload("Power BI " + u, List.of("Cy Analyst"), List.of());
        kotlinSeeded = seeder.seed(kotlin, 1, false, true, List.of(
                sec("Copyright and Credits", Kind.PUBLISHER_MATTER, -1,
                        "Copyright Packt Publishing. Kotlin domain specific languages, all rights reserved."),
                sec("Domain specific languages", Kind.CHAPTER, -1,
                        "A domain specific language in Kotlin is built with lambdas with receivers.",
                        "Type safe builders make a Kotlin domain specific language read like the domain.",
                        "Which domain specific languages are worth writing? Those with a narrow domain."),
                sec("Other Books You May Enjoy", Kind.PUBLISHER_MATTER, -1,
                        "Other books you may enjoy: domain specific languages in Kotlin, Kotlin in practice.")));
        seeder.seed(automation, 1, false, true, List.of(
                sec("Selenium", Kind.CHAPTER, -1, "Locate the button with a CSS selector and click it.",
                        "Wait for the page to load before asserting on the title."),
                sec("Other Books You May Enjoy", Kind.PUBLISHER_MATTER, -1,
                        "Other books you may enjoy: Kotlin domain specific languages explained, learn domain specific"
                                + " languages in a weekend.")));
        seeder.seed(powerBi, 1, false, true, List.of(
                sec("Preface", Kind.FRONT_MATTER, -1,
                        "This volume shows how to build dashboards and reports from sales data."),
                sec("Visuals", Kind.CHAPTER, -1, "A bar chart compares categories.", "A slicer filters the report page.")));
    }

    private void seedStructure(LibraryFixture lib) throws Exception {
        structure = lib.upload("Structure " + u, List.of("Dee Divider"), List.of());
        structureSeeded = seeder.seed(structure, 1, false, true, List.of(
                sec("Copyright and Credits", Kind.FRONT_MATTER, -1),
                sec("Part One", Kind.PART, -1),
                sec("Chapter A", Kind.CHAPTER, 1, "Words of the first chapter about gardens."),
                sec("Chapter B", Kind.CHAPTER, 1, "Words of the second chapter about orchards.")));
    }

    @Test
    void aSectionWithoutTextOfItsOwnIsNotSearchableAndSaysWhy() {
        ScopeResolution empty = resolver.resolve(new SourceScope.OfSection(structure, structureSeeded.sectionIds().get(0), null));

        assertThat(empty.usable()).isFalse();
        assertThat(empty.problem().code()).isEqualTo(ScopeResolution.ProblemCode.SECTION_EMPTY);
        assertThat(empty.problem().message()).contains("holds no text of its own");
        assertThat(search("gardens", new SourceScope.OfSection(structure, structureSeeded.sectionIds().get(0), null), "{}")
                .outcome()).isEqualTo(Outcome.SCOPE_UNUSABLE);
    }

    @Test
    void aParentWhoseOwnOpeningIsEmptyStaysUsableThroughItsSubsections() {
        UUID part = structureSeeded.sectionIds().get(1);

        ScopeResolution r = resolver.resolve(new SourceScope.OfSection(structure, part, null));
        assertThat(r.usable()).isTrue();
        RetrievalResult found = search("chapter gardens orchards", new SourceScope.OfSection(structure, part, null), "{}");
        assertThat(found.passages()).extracting(p -> p.place().sectionTitle()).containsExactlyInAnyOrder("Chapter A", "Chapter B");
    }

    private RetrievalResult search(String query, SourceScope scope, String settings) {
        return retriever.retrieve(new PassageRetriever.Request(query, scope, RetrievalSettings.fromJson(settings)));
    }

    private SourceScope three() {
        return new SourceScope.SelectedBooks(List.of(kotlin, automation, powerBi));
    }

    // ----- order and floor

    @Test
    void theRankFollowsTheScoreWhateverTheDiversificationDecided() {
        RetrievalResult r = search(QUERY, three(), "{\"limit\":10,\"neighbours\":0,\"includePublisherMatter\":true,"
                + "\"perBookFloor\":0}");

        assertThat(r.passages()).hasSizeGreaterThan(3);
        assertThat(r.passages()).extracting(FoundPassage::rank).isEqualTo(
                java.util.stream.IntStream.rangeClosed(1, r.passages().size()).boxed().toList());
        assertThat(r.passages()).extracting(FoundPassage::score).isSortedAccordingTo(
                java.util.Comparator.reverseOrder());
    }

    @Test
    void aBookWithNothingRelevantGetsNoFillerAndIsNamed() {
        RetrievalResult r = search(QUERY, three(), "{\"limit\":10,\"neighbours\":0,\"perBookFloor\":0.6}");

        assertThat(r.outcome()).isEqualTo(Outcome.FOUND);
        // a tiny corpus has no ranks deep enough to fall below the default floor of 0.3 (rank 41 of a leg), so the floor
        // is raised: a passage found by one leg at rank 4 or deeper is then below 0.6 of the best (found by both)
        // the Kotlin chapter answers; the advertisement of the test-automation book and the Power BI preface do not
        assertThat(r.passages()).allSatisfy(p -> assertThat(p.book().id()).isEqualTo(kotlin));
        assertThat(r.passages()).extracting(p -> p.place().sectionTitle()).containsOnly("Domain specific languages");
        assertThat(r.booksWithoutEvidence()).extracting(RetrievalResult.MissingBook::bookId)
                .containsExactlyInAnyOrder(automation, powerBi);
        assertThat(r.booksWithoutEvidence()).extracting(RetrievalResult.MissingBook::title)
                .anyMatch(t -> t.startsWith("Power BI"));
        assertThat(r.notes()).contains(Note.NO_RELEVANT_PASSAGE_IN_BOOKS);
        assertThat(r.stats().missingBookCount()).isEqualTo(2);
    }

    @Test
    void withoutTheFloorTheBooksAreGivenTheirGuaranteedPlacesAgain() {
        RetrievalResult r = search(QUERY, three(), "{\"limit\":10,\"neighbours\":0,\"perBookFloor\":0}");

        // the setting is what keeps filler out: at 0 the Power BI preface takes a place
        assertThat(r.passages()).extracting(p -> p.book().id()).contains(powerBi);
        assertThat(r.booksWithoutEvidence()).extracting(RetrievalResult.MissingBook::bookId).doesNotContain(powerBi);
    }

    // ----- publisher matter

    @Test
    void publisherAndAuthorBoilerplateIsNoEvidenceUnlessAskedFor() {
        RetrievalResult byDefault = search(QUERY, new SourceScope.Library(), "{\"limit\":50,\"candidates\":200,\"neighbours\":0}");
        assertThat(byDefault.passages()).allSatisfy(p -> assertThat(p.place().sectionKind()).isNotEqualTo(Kind.PUBLISHER_MATTER));

        RetrievalResult asked = search(QUERY, three(),
                "{\"limit\":50,\"candidates\":200,\"neighbours\":0,\"includePublisherMatter\":true,\"perBookFloor\":0}");
        assertThat(asked.passages()).anySatisfy(p -> assertThat(p.place().sectionKind()).isEqualTo(Kind.PUBLISHER_MATTER));
    }

    @Test
    void chosenPublisherSectionIsSearchedAndSaysSo() {
        UUID advert = kotlinSeeded.sectionIds().get(2);

        RetrievalResult r = search("other books", new SourceScope.OfSection(kotlin, advert, null), "{\"neighbours\":0}");

        assertThat(r.passages()).isNotEmpty().allSatisfy(p -> assertThat(p.place().sectionTitle())
                .isEqualTo("Other Books You May Enjoy"));
        assertThat(r.notes()).contains(Note.PUBLISHER_MATTER_INCLUDED_BY_SCOPE);
    }

    // ----- containment

    @Test
    void noPassageLeavesASectionScopeNeitherWithNeighboursNor_afterTheTextWasCutAgain() {
        List<UUID> books = new ArrayList<>(List.of(kotlin, automation, powerBi));
        int checked = 0;
        for (UUID book : books) {
            var tree = resolver.resolve(new SourceScope.OneBook(book));
            assertThat(tree.usable()).isTrue();
            for (var section : jdbc.queryForList(
                    "SELECT id, kind, char_start, char_end FROM section WHERE book_id = ? ORDER BY ordinal", book)) {
                long start = ((Number) section.get("char_start")).longValue();
                long end = ((Number) section.get("char_end")).longValue();
                UUID id = (UUID) section.get("id");
                if (end <= start) {
                    continue;
                }
                RetrievalResult r = search("domain specific languages page chart selector preface",
                        new SourceScope.OfSection(book, id, null), "{\"limit\":50,\"candidates\":200,\"neighbours\":3,"
                                + "\"includePublisherMatter\":true,\"includeBibliography\":true}");
                checked++;
                assertThat(r.scope().usable()).isTrue();
                long generation = r.scope().section().textGeneration();
                assertThat(r.passages()).allSatisfy(p -> {
                    assertThat(p.book().id()).isEqualTo(book);
                    assertThat(p.textGeneration()).isEqualTo(generation);
                    assertThat(p.coreStart()).isGreaterThanOrEqualTo(start);
                    assertThat(p.charEnd()).isLessThanOrEqualTo(end);
                });
            }
        }
        assertThat(checked).isGreaterThanOrEqualTo(7);
    }

    @Test
    void aResolutionOfAnOlderTextGenerationFindsNothingInTheNewOne() {
        UUID book = jdbc.queryForObject("SELECT id FROM book WHERE title = ?", UUID.class, "Test Automation " + u);
        UUID selenium = jdbc.queryForObject("SELECT id FROM section WHERE book_id = ? AND title = 'Selenium'",
                UUID.class, book);
        ScopeResolution old = resolver.resolve(new SourceScope.OfSection(book, selenium, null));
        assertThat(old.usable()).isTrue();
        assertThat(retriever.retrieve("css selector", old, RetrievalSettings.defaults(), null).passages()).isNotEmpty();

        // the text is cut again: generation 2, other offsets; the old resolution still says generation 1
        seeder.seed(book, 2, false, true, List.of(
                sec("Intro", Kind.CHAPTER, -1, "A new first chapter that shifts every offset of the book by a lot."),
                sec("Selenium", Kind.CHAPTER, -1, "Locate the button with a CSS selector and click it.")));

        RetrievalResult stale = retriever.retrieve("css selector", old, RetrievalSettings.defaults(), null);
        assertThat(stale.passages()).isEmpty();
        assertThat(stale.outcome()).isEqualTo(Outcome.NO_MATCHES);
        // a resolution made now binds to the new generation and finds the passage
        ScopeResolution now = resolver.resolve(new SourceScope.OfSection(book, null, old.section() == null ? null
                : ((SourceScope.OfSection) old.scope()).locator()));
        assertThat(now.usable()).isTrue();
        assertThat(now.section().textGeneration()).isEqualTo(2);
        assertThat(retriever.retrieve("css selector", now, RetrievalSettings.defaults(), null).passages())
                .extracting(p -> p.textGeneration()).containsOnly(2L);
    }

    @Test
    void helperCollectsTitles() {
        assertThat(List.of("a", "b").stream().collect(Collectors.joining())).isEqualTo("ab");
    }
}
