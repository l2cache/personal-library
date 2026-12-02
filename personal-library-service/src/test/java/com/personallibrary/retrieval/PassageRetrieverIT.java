package com.personallibrary.retrieval;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.FoundPassage.Gap;
import com.personallibrary.retrieval.RetrievalLibrary.Seeded;
import com.personallibrary.retrieval.RetrievalResult.Note;
import com.personallibrary.retrieval.RetrievalResult.Outcome;
import com.personallibrary.shared.ApiException;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The passage retriever on a small seeded library in the stub embedding space (hashed bag-of-words vectors, so texts
 * that share words are close): scope enforcement for every kind, hybrid legs, diversification, neighbour merging, the
 * section-kind policy, the relevance filter and its memo, citation data, and robustness.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class PassageRetrieverIT extends AbstractIntegrationTest {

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
    UUID big;
    UUID small;
    UUID third;
    UUID outsider;
    UUID waiting;
    Seeded bigSeeded;
    Seeded smallSeeded;
    UUID smartCollection;

    static final String AGG = "The aggregate root guards the consistency boundary of the aggregate";

    @BeforeAll
    void seed() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        RetrievalLibrary seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        String tagId = lib.post("/api/tags", "{\"name\":\"retr" + u + "\"}", 201).get("id").asText();
        big = lib.upload("Big Book " + u, List.of("Alice Author"), List.of("retr" + u));
        small = lib.upload("Small Book " + u, List.of("Bob Writer"), List.of("retr" + u));
        third = lib.upload("Third Book " + u, List.of("Carol Cook"), List.of());
        outsider = lib.upload("Outsider " + u, List.of("Olga Other"), List.of());
        waiting = lib.upload("Waiting " + u, List.of("Wendy Wait"), List.of());
        lib.patchBook(big, "{\"edition\":\"Second edition\"}");

        List<String> bigChunks = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            bigChunks.add(AGG + " variant number " + i + " of the big book marker" + i + ". Further padding text about design " + i + ".");
        }
        bigSeeded = seeder.seed(big, 1, true, true, List.of(
                sec("Preface", Kind.FRONT_MATTER, -1, "A preface about the aggregate and how to read this book."),
                sec("Contents", Kind.CONTENTS, -1, "aggregate root consistency boundary contents listing"),
                sec("Modelling", Kind.CHAPTER, -1, bigChunks.subList(0, 4).toArray(String[]::new)),
                sec("Aggregates", Kind.SECTION, 2, bigChunks.subList(4, 8).toArray(String[]::new)),
                sec("Repositories", Kind.CHAPTER, -1, bigChunks.subList(8, 12).toArray(String[]::new)),
                sec("Bibliography", Kind.BIBLIOGRAPHY, -1, "Evans aggregate root consistency boundary reference list")));
        smallSeeded = seeder.seed(small, 1, false, false, List.of(
                sec("Everything", Kind.CHAPTER, -1,
                        "An aggregate is a cluster of objects treated as one unit.",
                        "The rare word xylophonic appears only here in the whole library.",
                        "Unrelated musings about gardens and weather.")));
        seeder.seed(third, 1, false, true, List.of(sec("Cooking", Kind.CHAPTER, -1,
                "Boil the pasta in salted water.", "Season the sauce with basil and garlic.")));
        seeder.seed(outsider, 1, false, true, List.of(sec("Outside", Kind.CHAPTER, -1,
                AGG + " but in the outsider book.", "xylophonic outsider passage")));
        smartCollection = UUID.fromString(lib.post("/api/collections", "{\"name\":\"Retr " + u
                + "\",\"kind\":\"SMART\",\"criteria\":{\"tagIds\":[\"" + tagId + "\"]}}", 201).get("id").asText());
    }

    private RetrievalResult search(String query, SourceScope scope, String settings) {
        return retriever.retrieve(new PassageRetriever.Request(query, scope, RetrievalSettings.fromJson(settings)));
    }

    private static Set<UUID> books(RetrievalResult r) {
        return r.passages().stream().map(p -> p.book().id()).collect(Collectors.toSet());
    }

    // ----- scope enforcement

    @Test
    void noPassageComesFromOutsideTheScopeForAnyKind() {
        String all = "{\"limit\":50,\"candidates\":200,\"neighbours\":0}";

        RetrievalResult one = search(AGG, new SourceScope.OneBook(small), all);
        assertThat(books(one)).containsExactly(small);

        RetrievalResult selected = search(AGG, new SourceScope.SelectedBooks(List.of(big, small, waiting)), all);
        assertThat(books(selected)).isSubsetOf(Set.of(big, small)).doesNotContain(outsider, third, waiting);
        assertThat(selected.scope().excluded()).extracting(ScopeResolution.Exclusion::bookId).containsExactly(waiting);
        assertThat(selected.notes()).contains(Note.BOOKS_EXCLUDED);

        RetrievalResult collection = search(AGG, new SourceScope.OfCollection(smartCollection), all);
        assertThat(books(collection)).isSubsetOf(Set.of(big, small)).doesNotContain(third, outsider);

        RetrievalResult library = search(AGG, new SourceScope.Library(), all);
        assertThat(books(library)).contains(big, outsider).doesNotContain(waiting);

        UUID aggregates = bigSeeded.sectionIds().get(3);
        RetrievalResult section = search(AGG, new SourceScope.OfSection(big, aggregates, null), all);
        ScopeResolution.SectionSpan span = section.scope().section();
        assertThat(section.passages()).isNotEmpty().allSatisfy(p -> {
            assertThat(p.book().id()).isEqualTo(big);
            assertThat(p.coreStart()).isGreaterThanOrEqualTo(span.charStart());
            assertThat(p.charEnd()).isLessThanOrEqualTo(span.charEnd());
            assertThat(p.place().sectionTitle()).isEqualTo("Aggregates");
        });
        // a chapter covers its sections too
        RetrievalResult chapter = search(AGG, new SourceScope.OfSection(big, bigSeeded.sectionIds().get(2), null), all);
        assertThat(chapter.passages().stream().map(p -> p.place().sectionTitle()).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder("Modelling", "Aggregates");
    }

    @Test
    void aScopeWithoutReadyBooksIsAnExplicitOutcome() {
        RetrievalResult r = search(AGG, new SourceScope.SelectedBooks(List.of(waiting)), "{}");

        assertThat(r.outcome()).isEqualTo(Outcome.SCOPE_UNUSABLE);
        assertThat(r.passages()).isEmpty();
        assertThat(r.scope().problem().code()).isEqualTo(ScopeResolution.ProblemCode.NO_READY_BOOKS);
        assertThat(r.stats().embeddingCallId()).isNull();
    }

    // ----- legs

    @Test
    void aWordThatOnlyTheFullTextLegKnowsIsFoundAndSoIsAParaphraseByVector() {
        RetrievalResult lexical = search("xylophonic", new SourceScope.Library(), "{\"mode\":\"FULL_TEXT\",\"neighbours\":0}");
        assertThat(lexical.passages()).extracting(p -> p.book().id()).contains(small, outsider);
        assertThat(lexical.passages().get(0).text()).contains("xylophonic");
        assertThat(lexical.passages().get(0).textRank()).isEqualTo(1);
        assertThat(lexical.passages().get(0).vectorRank()).isNull();
        assertThat(lexical.stats().embeddingCallId()).as("no embedding for a full-text search").isNull();

        RetrievalResult semantic = search("a cluster of objects treated as a unit", new SourceScope.OneBook(small),
                "{\"mode\":\"VECTOR\",\"neighbours\":0}");
        assertThat(semantic.passages().get(0).text()).contains("cluster of objects");
        assertThat(semantic.passages().get(0).vectorRank()).isEqualTo(1);
        assertThat(semantic.passages().get(0).textRank()).isNull();
        assertThat(semantic.passages().get(0).vectorScore()).isNotNull();

        RetrievalResult hybrid = search("xylophonic cluster", new SourceScope.OneBook(small), "{\"neighbours\":0}");
        assertThat(hybrid.passages()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(hybrid.passages()).allSatisfy(p -> assertThat(p.score()).isPositive());
    }

    @Test
    void theQueryEmbeddingIsLoggedAsAQueryWithTheTraceOfTheSearch() {
        RetrievalResult r = search(AGG, new SourceScope.OneBook(big), "{}");

        assertThat(r.stats().embeddingCallId()).isNotNull();
        assertThat(jdbc.queryForObject("SELECT purpose || '/' || trace_id::text FROM llm_call WHERE id = ?",
                String.class, r.stats().embeddingCallId())).isEqualTo("SEARCH_QUERY/" + r.stats().traceId());
        assertThat(jdbc.queryForObject("SELECT request->>'purpose' FROM llm_call WHERE id = ?", String.class,
                r.stats().embeddingCallId())).containsIgnoringCase("QUERY");
    }

    // ----- diversification

    @Test
    void oneLargeBookCannotCrowdOutTheOthers() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(big, small, third));
        String crowded = "{\"limit\":6,\"candidates\":30,\"neighbours\":0,\"diversify\":false}";
        String diverse = "{\"limit\":6,\"candidates\":30,\"neighbours\":0}";

        RetrievalResult without = search(AGG, scope, crowded);
        RetrievalResult with = search(AGG, scope, diverse);

        assertThat(books(without)).containsExactly(big);
        assertThat(books(with)).containsExactlyInAnyOrder(big, small, third);
        assertThat(with.passages().stream().filter(p -> p.book().id().equals(small)).count()).isEqualTo(2);
        assertThat(with.passages().stream().filter(p -> p.book().id().equals(big)).count()).isLessThanOrEqualTo(3);
        assertThat(with.passages()).extracting(FoundPassage::rank).containsExactly(1, 2, 3, 4, 5, 6);
        // the rank follows the score, whatever the diversification decided to include
        assertThat(with.passages()).extracting(FoundPassage::score).isSortedAccordingTo(
                java.util.Comparator.reverseOrder());
    }

    @Test
    void aCapPerBookLeavesRoomForTheRest() {
        RetrievalResult r = search(AGG, new SourceScope.SelectedBooks(List.of(big, small)),
                "{\"limit\":8,\"candidates\":30,\"neighbours\":0,\"perBookMin\":1,\"perBookMax\":3,\"perBookFloor\":0}");
        // the floor is off: this is about the cap (the stub embeds disjoint texts at cosine 0, which the floor would keep out)
        assertThat(r.passages().stream().filter(p -> p.book().id().equals(big)).count()).isEqualTo(3);
        assertThat(r.passages().stream().filter(p -> p.book().id().equals(small)).count()).isGreaterThanOrEqualTo(3);
    }

    // ----- expansion

    @Test
    void aHitIsExpandedWithItsNeighboursAndTheOverlapIsNotCountedTwice() {
        // chunk 3 of the Modelling chapter is the only one with the word; neighbours 2 and 4 are in the same section
        RetrievalResult r = search("variant number 1 of the big book", new SourceScope.OfSection(big,
                bigSeeded.sectionIds().get(2), null), "{\"mode\":\"FULL_TEXT\",\"neighbours\":1,\"limit\":1}");

        assertThat(r.passages()).hasSize(1);
        FoundPassage p = r.passages().get(0);
        int hit = 3; // ordinal of "variant number 1": preface has 1 chunk, contents 1, Modelling starts at 2
        assertThat(p.chunkIds()).containsExactly(bigSeeded.chunkIds().get(hit - 1), bigSeeded.chunkIds().get(hit),
                bigSeeded.chunkIds().get(hit + 1));
        assertThat(p.hitChunks()).isEqualTo(1);
        assertThat(p.chunkId()).isEqualTo(bigSeeded.chunkIds().get(hit));
        // every core appears once: the 15-character overlap prefix of a chunk is the end of the chunk before it
        for (int variant = 0; variant <= 2; variant++) {
            String core = AGG + " variant number " + variant + " of the big book marker" + variant + ".";
            assertThat(countOccurrences(p.text(), core)).as("variant " + variant).isEqualTo(1);
        }
        assertThat(p.coreStart()).isEqualTo(jdbc.queryForObject("SELECT core_start FROM chunk WHERE id = ?", Long.class,
                bigSeeded.chunkIds().get(hit - 1)));
        assertThat(p.charEnd()).isEqualTo(jdbc.queryForObject("SELECT char_end FROM chunk WHERE id = ?", Long.class,
                bigSeeded.chunkIds().get(hit + 1)));
    }

    @Test
    void adjacentHitsAreOnePassageAndDistantOnesAreTwoAndTheMergeIsBounded() {
        SourceScope scope = new SourceScope.OfSection(big, bigSeeded.sectionIds().get(2), null);
        RetrievalResult merged = search("marker1 marker2", scope,
                "{\"mode\":\"FULL_TEXT\",\"neighbours\":1,\"limit\":2}");
        assertThat(merged.passages()).hasSize(1);
        assertThat(merged.passages().get(0).hitChunks()).isEqualTo(2);
        assertThat(merged.passages().get(0).chunkIds()).hasSize(4);

        RetrievalResult bounded = search("marker1 marker2", scope,
                "{\"mode\":\"FULL_TEXT\",\"neighbours\":1,\"limit\":2,\"maxMergedChunks\":2}");
        assertThat(bounded.passages()).allSatisfy(p -> assertThat(p.chunkIds().size()).isLessThanOrEqualTo(2));
        Set<UUID> chunks = new java.util.HashSet<>();
        bounded.passages().forEach(p -> p.chunkIds().forEach(c -> assertThat(chunks.add(c)).as("chunk once").isTrue()));
    }

    @Test
    void aPassageNeverReachesAcrossASectionBoundary() {
        // the last chunk of "Modelling" (its own text) is followed by the first chunk of its section "Aggregates"
        RetrievalResult r = search("variant number 3 of the big book", new SourceScope.OneBook(big),
                "{\"mode\":\"FULL_TEXT\",\"neighbours\":3,\"limit\":1}");
        FoundPassage p = r.passages().get(0);
        assertThat(p.place().sectionTitle()).isEqualTo("Modelling");
        assertThat(p.text()).doesNotContain("variant number 4 of the big book");
    }

    // ----- section-kind policy

    @Test
    void contentsAndIndexAreNeverReturnedAndBibliographyOnlyOnRequest() {
        String q = "aggregate root consistency boundary";
        RetrievalResult byDefault = search(q, new SourceScope.OneBook(big), "{\"limit\":50,\"candidates\":200,\"neighbours\":0}");
        assertThat(byDefault.passages()).extracting(p -> p.place().sectionKind())
                .doesNotContain(Kind.CONTENTS, Kind.BIBLIOGRAPHY, Kind.INDEX);

        RetrievalResult asked = search(q, new SourceScope.OneBook(big),
                "{\"limit\":50,\"candidates\":200,\"neighbours\":0,\"includeBibliography\":true}");
        assertThat(asked.passages()).extracting(p -> p.place().sectionKind()).contains(Kind.BIBLIOGRAPHY)
                .doesNotContain(Kind.CONTENTS);

        // choosing the bibliography section itself is asking for it
        RetrievalResult scoped = search(q, new SourceScope.OfSection(big, bigSeeded.sectionIds().get(5), null),
                "{\"neighbours\":0}");
        assertThat(scoped.passages()).isNotEmpty();
        assertThat(scoped.notes()).contains(Note.BIBLIOGRAPHY_INCLUDED_BY_SCOPE);
    }

    // ----- relevance filter

    private int decisionRows() {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose = 'SEARCH_RELEVANCE'", Integer.class);
    }

    @Test
    void theRelevanceFilterDropsPassagesBelowTheThresholdAndReportsThem() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(big, small, third));
        String query = "aggregate cluster objects consistency";
        // default threshold of the decision file (0.60)
        RetrievalResult r = search(query, scope, "{\"limit\":5,\"neighbours\":0,\"relevance\":{\"enabled\":true}}");
        assertThat(r.stats().judged()).isPositive();
        assertThat(r.stats().decisionCallIds()).isNotEmpty();
        assertThat(r.stats().relevanceModel()).isNotBlank();
        assertThat(r.passages()).allSatisfy(p -> {
            assertThat(p.relevance()).isNotNull();
            assertThat(p.relevance().status()).isEqualTo(FoundPassage.RelevanceVerdict.Status.RELEVANT);
            assertThat(p.relevance().probability()).isGreaterThanOrEqualTo(0.6);
        });
        assertThat(r.dropped()).isNotEmpty().allSatisfy(d -> {
            assertThat(d.probability()).isLessThan(0.6);
            assertThat(d.bookTitle()).isNotBlank();
        });

        // an explicit threshold wins over the file's
        RetrievalResult lenient = search(query, scope,
                "{\"limit\":5,\"neighbours\":0,\"relevance\":{\"enabled\":true,\"threshold\":0.2}}");
        RetrievalResult strict = search(query, scope,
                "{\"limit\":5,\"neighbours\":0,\"relevance\":{\"enabled\":true,\"threshold\":0.99}}");
        assertThat(lenient.passages().size()).isGreaterThan(r.passages().size());
        assertThat(strict.passages()).isEmpty();
        assertThat(strict.outcome()).isEqualTo(Outcome.NO_MATCHES);
        assertThat(strict.dropped()).isNotEmpty();

        // minKept keeps the most probable ones and says so
        RetrievalResult kept = search(query, scope,
                "{\"limit\":5,\"neighbours\":0,\"relevance\":{\"enabled\":true,\"threshold\":0.99,\"minKept\":2}}");
        assertThat(kept.passages()).hasSize(2);
        assertThat(kept.passages()).allSatisfy(p -> assertThat(p.relevance().status())
                .isEqualTo(FoundPassage.RelevanceVerdict.Status.KEPT_ANYWAY));
    }

    @Test
    void verdictsAreRememberedAndTheNumberOfJudgedPassagesIsBounded() {
        SourceScope scope = new SourceScope.OneBook(big);
        String query = "memo query " + u + " aggregate consistency";
        String settings = "{\"limit\":3,\"neighbours\":0,\"relevance\":{\"enabled\":true,\"maxCandidates\":3}}";

        RetrievalResult first = search(query, scope, settings);
        int rows = decisionRows();
        RetrievalResult second = search(query, scope, settings);

        assertThat(first.relevance().reason()).as("relevance report").isNull();
        assertThat(first.stats().judged()).isEqualTo(3);
        assertThat(second.stats().judged()).isZero();
        assertThat(second.stats().memoised()).isEqualTo(3);
        assertThat(second.stats().decisionCallIds()).isEmpty();
        assertThat(decisionRows()).isEqualTo(rows);
        assertThat(second.passages()).extracting(FoundPassage::chunkId).isEqualTo(
                first.passages().stream().map(FoundPassage::chunkId).toList());

        // another vendor is another judge: asked again
        RetrievalResult other = search(query, scope,
                "{\"limit\":3,\"neighbours\":0,\"relevance\":{\"enabled\":true,\"maxCandidates\":3,\"vendor\":\"openai\"}}");
        assertThat(other.stats().judged()).isEqualTo(3);

        RetrievalResult bounded = search(query, scope,
                "{\"limit\":3,\"candidates\":60,\"neighbours\":0,\"diversify\":false,\"relevance\":{\"enabled\":true,\"maxCandidates\":5}}");
        assertThat(bounded.stats().judged() + bounded.stats().memoised()).isLessThanOrEqualTo(5);
    }

    // ----- citation data

    @Test
    void everyPassageCarriesWhatACitationNeedsAndSaysWhatIsMissing() {
        RetrievalResult r = search("An aggregate is a cluster of objects", new SourceScope.Library(),
                "{\"mode\":\"FULL_TEXT\",\"neighbours\":0,\"limit\":30}");
        FoundPassage inSmall = r.passages().stream().filter(p -> p.book().id().equals(small)).findFirst().orElseThrow();
        assertThat(inSmall.book().title()).isEqualTo("Small Book " + u);
        assertThat(inSmall.book().authors()).containsExactly("Bob Writer");
        assertThat(inSmall.book().edition()).isNull();
        assertThat(inSmall.gaps()).contains(Gap.NO_EDITION, Gap.NO_PRINTED_PAGE).doesNotContain(Gap.NO_CHAPTER);
        assertThat(inSmall.printedPageStart()).isNull();
        assertThat(inSmall.pdfPageStart()).isEqualTo(1);
        assertThat(inSmall.place().chapterTitle()).isEqualTo("Everything");
        assertThat(inSmall.textGeneration()).isEqualTo(1);

        RetrievalResult inBig = search("variant number 5 of the big book", new SourceScope.OneBook(big),
                "{\"mode\":\"FULL_TEXT\",\"neighbours\":0,\"limit\":1}");
        FoundPassage p = inBig.passages().get(0);
        assertThat(p.book().edition()).isEqualTo("Second edition");
        assertThat(p.place().sectionTitle()).isEqualTo("Aggregates");
        assertThat(p.place().sectionKind()).isEqualTo(Kind.SECTION);
        assertThat(p.place().chapterTitle()).isEqualTo("Modelling");
        assertThat(p.place().trail()).extracting(FoundPassage.Step::title).containsExactly("Modelling", "Aggregates");
        assertThat(p.place().trail()).extracting(FoundPassage.Step::kind).containsExactly(Kind.CHAPTER, Kind.SECTION);
        assertThat(p.place().headingPath()).isEqualTo("Modelling" + RetrievalLibrary.SEPARATOR + "Aggregates");
        assertThat(p.printedPageStart()).isEqualTo(String.valueOf(p.pdfPageStart() + 10));
        assertThat(p.gaps()).doesNotContain(Gap.NO_PRINTED_PAGE, Gap.NO_EDITION);
        assertThat(p.coreStart()).isLessThan(p.charEnd());

        RetrievalResult preface = search("A preface about the aggregate", new SourceScope.OneBook(big),
                "{\"mode\":\"FULL_TEXT\",\"neighbours\":0,\"limit\":1}");
        assertThat(preface.passages().get(0).place().sectionKind()).isEqualTo(Kind.FRONT_MATTER);
        assertThat(preface.passages().get(0).gaps()).contains(Gap.NO_CHAPTER);
        assertThat(preface.passages().get(0).place().chapterTitle()).isNull();
    }

    // ----- robustness

    @Test
    void anyQueryTextIsSafeAndEmptyOrHugeQueriesAreHandledExplicitly() {
        SourceScope scope = new SourceScope.Library();
        List<String> nasty = List.of("'; DROP TABLE chunk; --", "\"unbalanced quote", "a & | ! ( ) :* \\ <-> b",
                "%_ [] {} ^$", "x", "\u0000 null byte", "😀 emoji 🚀", "and or not", "!!!", "((((",
                "to_tsquery('a & b')", "\\", "café 中文 русский");
        for (String query : nasty) {
            RetrievalResult r = retriever.retrieve(new PassageRetriever.Request(query, scope, RetrievalSettings.defaults()));
            assertThat(r.outcome()).as(query).isIn(Outcome.FOUND, Outcome.NO_MATCHES);
        }
        for (String blank : new String[] {"", "   ", "\n\t "}) {
            assertThatThrownBy(() -> retriever.retrieve(new PassageRetriever.Request(blank, scope, null)))
                    .isInstanceOf(ApiException.class).extracting(e -> ((ApiException) e).code()).isEqualTo("QUERY_EMPTY");
        }
        String thousandWords = "aggregate "
                + java.util.stream.IntStream.range(0, 1500).mapToObj(i -> "token" + i).collect(Collectors.joining(" "));
        RetrievalResult longQuery = retriever.retrieve(new PassageRetriever.Request(thousandWords, scope, null));
        assertThat(longQuery.notes()).contains(Note.QUERY_TRUNCATED, Note.FULL_TEXT_TERMS_LIMITED);
        assertThat(longQuery.query().length()).isLessThanOrEqualTo(PassageRetriever.MAX_QUERY_CHARS);

        assertThatThrownBy(() -> retriever.retrieve(new PassageRetriever.Request("a ".repeat(15_000), scope, null)))
                .isInstanceOf(ApiException.class).extracting(e -> ((ApiException) e).code()).isEqualTo("QUERY_TOO_LONG");
    }

    private static int countOccurrences(String text, String part) {
        int count = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) {
            count++;
        }
        return count;
    }
}
