package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.EmbeddingGateway;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The dry run: it makes no call, and a cached result counts as paid only when its key is the one a run would look up. */
class CostEstimatorTest {

    @TempDir
    Path out;

    private static final FileCache.Entry ANY = new FileCache.Entry("x", 10, 0, 0.001, "m", 1);

    private CostEstimator.Row row(List<CostEstimator.Row> rows, String phase) {
        return rows.stream().filter(r -> r.phase().equals(phase)).findFirst().orElseThrow();
    }

    private void cacheEmbeddings(Corpus corpus, String phase, List<String> texts) {
        FileCache cache = new FileCache(out.resolve("cache"));
        for (String text : texts) {
            cache.put(phase, Embedder.key(corpus.vendor, corpus.model, EmbeddingGateway.Purpose.DOCUMENT, text), ANY);
        }
    }

    @Test
    void anEmptyCacheMatchesNothingAndEverythingIsStillToPay() {
        Corpus corpus = TestSupport.corpus(8, 8);
        List<CostEstimator.Row> rows = new CostEstimator(corpus, new EvalConfig(), out).estimate();

        assertThat(rows).allSatisfy(r -> assertThat(r.cachedCalls()).as(r.phase()).isZero());
        assertThat(rows).allSatisfy(r -> assertThat(r.usdRemaining()).as(r.phase()).isCloseTo(r.usd(), org.assertj.core.api.Assertions.within(1e-9)));
        assertThat(row(rows, "v0.embed").calls()).isEqualTo(16);
        assertThat(row(rows, "v2.context").calls()).isEqualTo(16);
    }

    @Test
    void embeddingsOfTheSameTextCountAndOthersDoNot() {
        Corpus corpus = TestSupport.corpus(8, 8);
        cacheEmbeddings(corpus, "v0.embed", corpus.passages.stream().map(Corpus.Passage::text).toList());
        cacheEmbeddings(corpus, "v1.embed", corpus.passages.stream().limit(5).map(IndexBuilder::v1Text).toList());
        cacheEmbeddings(corpus, "v0.embed", List.of("a text that is not a passage of this library"));

        List<CostEstimator.Row> rows = new CostEstimator(corpus, new EvalConfig(), out).estimate();

        assertThat(row(rows, "v0.embed").cachedCalls()).isEqualTo(16);
        assertThat(row(rows, "v0.embed").usdRemaining()).isZero();
        assertThat(row(rows, "v1.embed").cachedCalls()).isEqualTo(5);
        assertThat(row(rows, "v1.embed").usdRemaining()).isCloseTo(row(rows, "v1.embed").usd() * 11 / 16, org.assertj.core.api.Assertions.within(1e-12));
    }

    @Test
    void aChangedPassageAnotherModelOrAnotherPurposeIsNotCounted() {
        Corpus corpus = TestSupport.corpus(6);
        cacheEmbeddings(corpus, "v0.embed", corpus.passages.stream().map(Corpus.Passage::text).toList());
        assertThat(row(new CostEstimator(corpus, new EvalConfig(), out).estimate(), "v0.embed").cachedCalls()).isEqualTo(6);

        // the same files, but the library's passages changed
        List<Corpus.Passage> edited = corpus.passages.stream().map(p -> new Corpus.Passage(p.id(), p.bookId(), p.bookTitle(), p.ordinal(),
                p.sectionId(), p.kind(), p.headingPath(), p.text() + " edited", p.position(), p.sectionSummary())).toList();
        Corpus changed = new Corpus(corpus.spaceKey, corpus.vendor, corpus.model, corpus.dimensions, edited, corpus.vectors);
        assertThat(row(new CostEstimator(changed, new EvalConfig(), out).estimate(), "v0.embed").cachedCalls()).isZero();

        // the same text in another embedding model
        Corpus otherModel = new Corpus("test/other", "test", "other-model", 8, corpus.passages, corpus.vectors);
        assertThat(row(new CostEstimator(otherModel, new EvalConfig(), out).estimate(), "v0.embed").cachedCalls()).isZero();

        // the same text embedded as a query is another cache entry
        FileCache cache = new FileCache(out.resolve("cache"));
        Corpus fresh = TestSupport.corpus(3);
        cache.put("v1.embed", Embedder.key(fresh.vendor, fresh.model, EmbeddingGateway.Purpose.QUERY, IndexBuilder.v1Text(fresh.passages.get(0))), ANY);
        assertThat(row(new CostEstimator(fresh, new EvalConfig(), out).estimate(), "v1.embed").cachedCalls()).isZero();
    }

    @Test
    void aContextCountsOnlyUnderTheCurrentPromptFileAndModel() throws Exception {
        Corpus corpus = TestSupport.corpus(5);
        EvalConfig config = new EvalConfig();
        PromptFiles prompts = new PromptFiles(out.resolve("prompts"));
        prompts.install();
        FileCache cache = new FileCache(out.resolve("cache"));
        Map<UUID, String> context = new HashMap<>();
        for (Corpus.Passage p : corpus.passages) {
            String key = Llm.key(prompts, "eval/context", IndexBuilder.contextVariables(corpus, config, p), config.indexVendor, config.indexModel);
            cache.put("v2.context", key, new FileCache.Entry("{\"context\":\"About " + p.ordinal() + "\"}", 10, 5, 0.001, "m", 1));
            context.put(p.id(), "About " + p.ordinal());
        }
        assertThat(row(new CostEstimator(corpus, config, out).estimate(), "v2.context").cachedCalls()).isEqualTo(5);

        // the embedding of the contextualised text matches through the cached context
        cacheEmbeddings(corpus, "v2.embed", corpus.passages.stream().limit(3).map(p -> IndexBuilder.v2Text(p, context.get(p.id()))).toList());
        List<CostEstimator.Row> rows = new CostEstimator(corpus, config, out).estimate();
        assertThat(row(rows, "v2.embed").cachedCalls()).isEqualTo(3);

        // another model: the results of the first one do not count
        EvalConfig other = new EvalConfig();
        other.indexModel = "claude-sonnet-5-5";
        assertThat(row(new CostEstimator(corpus, other, out).estimate(), "v2.context").cachedCalls()).isZero();

        // an edited prompt file: the hash of the file is in the key
        Path file = out.resolve("prompts/eval/context.md");
        Files.writeString(file, Files.readString(file) + "\nWrite in the plural.\n");
        assertThat(row(new CostEstimator(corpus, config, out).estimate(), "v2.context").cachedCalls())
                .as("the estimator keeps the edited file and looks up its key").isZero();
    }

    @Test
    void generatedQuestionsAndTheirEmbeddingsMatchTheSameWay() {
        Corpus corpus = TestSupport.corpus(4);
        EvalConfig config = new EvalConfig();
        PromptFiles prompts = new PromptFiles(out.resolve("prompts"));
        prompts.install();
        FileCache cache = new FileCache(out.resolve("cache"));
        Corpus.Passage p = corpus.passages.get(0);
        String key = Llm.key(prompts, "eval/doc2query", IndexBuilder.questionVariables(config, p), config.indexVendor, config.indexModel);
        cache.put("v4.questions", key, new FileCache.Entry("{\"questions\":[\"What is one?\",\"What is two?\",\"What is three?\"]}", 10, 5, 0.001, "m", 1));
        cacheEmbeddings(corpus, "v4.embed", List.of("What is one?", "What is two?"));

        List<CostEstimator.Row> rows = new CostEstimator(corpus, config, out).estimate();

        assertThat(row(rows, "v4.questions").cachedCalls()).isEqualTo(1);
        assertThat(row(rows, "v4.embed").cachedCalls()).isEqualTo(2);
    }

    @Test
    void phasesThatDependOnEarlierResultsAreNeverCountedAndTheTextSaysSo() {
        Corpus corpus = TestSupport.corpus(4);
        FileCache cache = new FileCache(out.resolve("cache"));
        for (String phase : List.of("questions", "validate", "judge", "judge2", "rerank", "filter.production", "filter.port", "query.embed")) {
            cache.put(phase, "ab" + phase.hashCode() + "0000", ANY);
        }
        CostEstimator estimator = new CostEstimator(corpus, new EvalConfig(), out);
        List<CostEstimator.Row> rows = estimator.estimate();

        for (String phase : List.of("questions", "validate", "judge", "judge2", "query.embed")) {
            assertThat(row(rows, phase).cachedCalls()).as(phase).isZero();
        }
        assertThat(rows.stream().filter(r -> r.phase().startsWith("rerank") || r.phase().startsWith("filter"))).allSatisfy(r -> assertThat(r.cachedCalls()).isZero());
        String text = estimator.render(rows);
        assertThat(text).contains("no call was made", "characters / 3", "key matches", "show 0 until they are run again");
        assertThat(text).doesNotContain("characters / 4");
    }

    @Test
    void theDryRunWritesNothingButItsPromptFilesAndMakesNoCall() throws Exception {
        Corpus corpus = TestSupport.corpus(4);
        new CostEstimator(corpus, new EvalConfig(), out).estimate();
        try (var files = Files.walk(out)) {
            assertThat(files.filter(Files::isRegularFile).map(f -> out.relativize(f).toString().replace('\\', '/')))
                    .allMatch(f -> f.startsWith("prompts/"));
        }
    }

    @Test
    void aRestrictedLibraryIsNamedInTheText() {
        Corpus corpus = TestSupport.corpus(4);
        corpus.restriction = "--books: 1 book(s)";
        CostEstimator estimator = new CostEstimator(corpus, new EvalConfig(), out);
        assertThat(estimator.render(estimator.estimate())).contains("Restricted: --books: 1 book(s)");
    }
}
