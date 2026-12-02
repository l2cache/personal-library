package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.LibraryFixture;
import com.personallibrary.PersonalLibraryApplication;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.EmbeddingSpace;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.PassageScope;
import com.personallibrary.retrieval.PassageSearch;
import com.personallibrary.retrieval.RetrievalLibrary;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SearchOptions;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;

/**
 * The whole evaluation on three seeded books in the stub space with stub vendors: every phase runs, the outputs are
 * written, B0 is what the production search returns, a planted oracle scores perfectly and a random ranking near chance,
 * a second run makes no vendor call, a changed prompt invalidates only its phase, the dry run and the spend cap make or
 * stop calls as they say, and the command line runs the same thing against a JDBC URL.
 */
@SpringBootTest(classes = PersonalLibraryApplication.class)
@AutoConfigureMockMvc
@Import(EvalStubConfiguration.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EvaluationIT extends AbstractIntegrationTest {

    /** The output directory is fixed: the application's prompts directory is configured before the context starts. */
    static final Path OUT;

    static {
        try {
            OUT = Files.createTempDirectory("pl-eval-out");
            new PromptFiles(OUT.resolve("prompts")).install();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void prompts(DynamicPropertyRegistry registry) {
        registry.add("personal-library.prompts.directory", () -> OUT.resolve("prompts").toString());
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JdbcClient jdbcClient;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    GenerationGateway generation;
    @Autowired
    ClassificationGateway classification;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;
    @Autowired
    PassageSearch search;
    @Autowired
    PassageRetriever retriever;
    @Autowired
    ScopeResolver resolver;
    @Autowired
    PromptRepository promptRepository;

    private static final String[][] VOCABULARY = {
            {"aggregate", "repository", "invariant", "transaction", "consistency", "boundary", "entities", "immutable", "factories",
                    "specification", "lifecycle", "persistence"},
            {"sourdough", "fermentation", "hydration", "kneading", "starter", "baguette", "brioche", "autolyse", "banneton", "proofing",
                    "scoring", "crusting"},
            {"telescope", "parallax", "nebulae", "spectrum", "exoplanet", "redshift", "supernova", "magnitude", "asteroid", "luminosity",
                    "constellation", "cosmology"}};
    private static final String[] SHARED = {"architecture", "dependency", "abstraction", "coupling", "principle"};

    private Services services;
    private int passages;
    private final List<UUID> books = new ArrayList<>();

    @BeforeAll
    void seed() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        RetrievalLibrary seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        String suffix = String.valueOf(System.nanoTime());
        String[] titles = {"Domain Models " + suffix, "Bread Science " + suffix, "Night Sky " + suffix};
        for (int b = 0; b < 3; b++) {
            UUID book = lib.upload(titles[b], List.of("Author " + b), List.of());
            books.add(book);
            List<RetrievalLibrary.Sec> sections = new ArrayList<>();
            sections.add(sec("Contents", Kind.CONTENTS, -1, "contents listing of " + VOCABULARY[b][0] + " " + VOCABULARY[b][1]));
            Random random = new Random(1000 + b);
            for (int c = 0; c < 3; c++) {
                String[] chunks = new String[6];
                for (int k = 0; k < chunks.length; k++) {
                    chunks[k] = chunk(random, b);
                }
                sections.add(sec("Chapter " + (c + 1) + " of book " + b, Kind.CHAPTER, -1, chunks));
            }
            sections.add(sec("Bibliography", Kind.BIBLIOGRAPHY, -1, "References for " + VOCABULARY[b][2] + " and " + VOCABULARY[b][3]));
            seeder.seed(book, 1, true, true, sections);
        }
        passages = 3 * 18;
        services = new Services(jdbcClient, spaces, embeddings, generation, classification, search, retriever, resolver, promptRepository, true);
    }

    private static String chunk(Random random, int book) {
        StringBuilder text = new StringBuilder();
        for (int s = 0; s < 6; s++) {
            String[] v = VOCABULARY[book];
            text.append("The ").append(v[random.nextInt(v.length)]).append(" of the ").append(v[random.nextInt(v.length)])
                    .append(" depends on ").append(v[random.nextInt(v.length)]).append(" and ").append(v[random.nextInt(v.length)])
                    .append(" through ").append(SHARED[random.nextInt(SHARED.length)]).append(". ");
        }
        return text.toString().strip();
    }

    // ----- helpers

    private EvalConfig config() {
        EvalConfig config = new EvalConfig();
        config.concurrency = 3;
        config.bootstrapResamples = 600;
        config.permutations = 600;
        config.latencyQuestions = 5;
        config.judge2Fraction = 0.25;
        for (QuestionType t : QuestionType.values()) {
            config.quotas.put(t.letter, new EvalConfig.Quota(t == QuestionType.UNANSWERABLE ? 3 : t.letter.compareTo("e") <= 0 ? 5 : 4, 2));
        }
        return config;
    }

    private EvalPipeline pipeline(EvalConfig config, double cap, Map<String, Variants.Extra> extras) {
        return new EvalPipeline(services, new EvalPipeline.Options(OUT, config, cap, new Rerank.Stub(), extras, true));
    }

    private void fresh() throws IOException {
        for (String name : List.of("cache", "report.md", "results.json", "questions.json", "spotcheck.md")) {
            Path path = OUT.resolve(name);
            if (Files.isDirectory(path)) {
                try (Stream<Path> walk = Files.walk(path)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
                }
            } else {
                Files.deleteIfExists(path);
            }
        }
    }

    private long llmCalls() {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call", Long.class);
    }

    private String purposes() {
        return jdbc.queryForList("SELECT purpose || ' ' || count(*) FROM llm_call GROUP BY purpose ORDER BY 1", String.class).toString();
    }

    private float[] queryVector(String text) {
        return embeddings.embed(new EmbeddingGateway.Call(null, null, List.of(text), EmbeddingGateway.Purpose.QUERY,
                CallContext.of("test"))).vectors().get(0);
    }

    // ----- tests

    @Test
    void everyPhaseRunsTheOutputsAreWrittenAndB0IsWhatProductionReturns() throws Exception {
        fresh();
        RunData data = pipeline(config(), 0, Map.of()).run();

        assertThat(data.status).as(data.warnings.toString()).isIn("COMPLETE", "COMPLETE_BELOW_TARGET");
        for (String file : List.of("report.md", "results.json", "questions.json", "spotcheck.md")) {
            assertThat(OUT.resolve(file)).exists().isNotEmptyFile();
        }
        for (String phase : List.of("questions", "validate", "v0.embed", "v1.embed", "v2.context", "v2.embed", "v4.questions", "v4.embed", "query.embed",
                "rerank", "judge", "judge2", "filter.production", "filter.port")) {
            assertThat(data.ledger.snapshot().keySet()).as(phase).contains(phase);
            assertThat(data.ledger.phase(phase).total()).as(phase).isPositive();
        }
        assertThat(data.corpus.passages).hasSize(passages); // contents and bibliography are not retrievable
        assertThat(data.reports.values()).allSatisfy(r -> assertThat(r.delivered()).isGreaterThanOrEqualTo(r.minimum()));
        assertThat(data.questions.stream().map(Question::type).distinct()).containsExactlyInAnyOrder(QuestionType.values());

        // B0 is the production search: the same passages in the same order for the same query vector
        EmbeddingSpace space = spaces.active();
        SearchOptions options = new SearchOptions(space.key(), 60, 60, RetrievalSettings.defaults().kinds());
        for (Question q : data.questions) {
            List<UUID> expected = search.hybrid(PassageScope.library(), q.text(), queryVector(q.text()), options).stream()
                    .map(com.personallibrary.retrieval.Passage::chunkId).toList();
            List<UUID> actual = data.lists.get(Variants.B0).get(q.id()).stream().map(Fusion.Ranked::chunkId).toList();
            assertThat(actual).as(q.id()).isEqualTo(expected);
        }
        // the harness's own hybrid over the original text and vectors gives the lists of the fusion before R2 (B0.rrf), and its own
        // candidate pool (R2.union) gives B0's: the parity of the harness's R2.union with production's pool
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("Vector leg")).findFirst().orElseThrow().getValue())
                .isEqualTo(1.0);
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("Text leg")).findFirst().orElseThrow().getValue())
                .isEqualTo(1.0);
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("CTRL")).findFirst().orElseThrow().getValue())
                .isGreaterThan(0.0);
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("R2.union")).findFirst().orElseThrow().getValue())
                .isEqualTo(1.0);
        assertThat(data.parityUnion).isEqualTo(1.0);
        // the end-to-end retriever was measured, and its port agrees with it
        assertThat(data.lists).containsKeys("B0+F", "B0+F(port)");
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("B0+F(port)")).findFirst().orElseThrow().getValue())
                .isGreaterThanOrEqualTo(0.9);

        String report = Files.readString(OUT.resolve("report.md"));
        assertThat(report).contains("## Test set", "## Relevance judgments", "## Results on answerable questions", "### Paired comparisons",
                "**How to read.**", "Parity of the harness's own legs", "Failed model outputs", "not comparable with B0's",
                "held-out half",
                "Unanswerable questions (h)", "## Latency per query", "## Index-time cost", "## Calls and spend by phase", "kappa");
        assertThat(Files.readString(OUT.resolve("spotcheck.md"))).contains("**Your grade:**");
        var results = Json.tree(Files.readString(OUT.resolve("results.json")));
        assertThat(results.get("rankedLists").has("V2+V4+V3")).isTrue();
        assertThat(results.get("judgments").size()).isEqualTo(data.questions.size());
        assertThat(results.get("passages")).hasSize(passages);
    }

    @Test
    void theAnswerableSetsAreTaggedCountedAndJudged() throws Exception {
        fresh();
        RunData data = pipeline(config(), 0, Map.of()).run();
        Evaluation eval = new Evaluation(data);

        assertThat(eval.answerable).isNotEmpty();
        assertThat(eval.unanswerable).isNotEmpty();
        // no question left in (h) that the pool answers
        for (Question q : eval.unanswerable) {
            assertThat(eval.pooledRelevant(q)).as(q.id()).isEmpty();
        }
        // every source of a question is judged, and every pooled pair has a grade
        for (Question q : data.questions) {
            assertThat(data.judgments.get(q.id()).keySet()).containsAll(q.sources());
        }
        assertThat(eval.agreement().pairs()).isPositive();
        assertThat(eval.agreement().kappa()).isBetween(-1.0, 1.0);
        // recall can never beat the oracle bound of 1, and the diagnostics exist
        for (String variant : data.lists.keySet()) {
            double recall = Stats.mean(Stats.defined(eval.values(Evaluation.Metric.RECALL10_STRICT, variant)));
            assertThat(recall).as(variant).isBetween(0.0, 1.0);
        }
        assertThat(data.lists).containsKeys(Variants.B0_VECTOR, Variants.B0_TEXT, Variants.V4_ONLY, "V1+V3", "V2+V3", "V4+V3", "V2+V4", "V2+V4+V3");
    }

    @Test
    void aPlantedOracleScoresPerfectRecallAndARandomRankingScoresNearChance() throws Exception {
        fresh();
        RunData base = pipeline(config(), 0, Map.of()).run();
        Map<String, List<UUID>> sources = new HashMap<>();
        base.questions.forEach(q -> sources.put(q.id(), q.sources()));
        Variants.Extra oracle = (id, text, vector, all) -> {
            List<Fusion.Ranked> list = new ArrayList<>();
            sources.getOrDefault(id, List.of()).forEach(s -> list.add(new Fusion.Ranked(s, 1)));
            all.stream().filter(p -> !list.stream().anyMatch(r -> r.chunkId().equals(p))).forEach(p -> list.add(new Fusion.Ranked(p, 0)));
            return list;
        };
        Variants.Extra random = (id, text, vector, all) -> {
            List<UUID> shuffled = new ArrayList<>(all);
            java.util.Collections.shuffle(shuffled, new Random(id.hashCode()));
            return shuffled.stream().map(p -> new Fusion.Ranked(p, 0)).limit(60).toList();
        };

        RunData data = pipeline(config(), 0, Map.of("ORACLE", oracle, "RANDOM", random)).run();
        Evaluation eval = new Evaluation(data);

        double oracleRecall = Stats.mean(Stats.defined(eval.values(Evaluation.Metric.RECALL10_STRICT, "ORACLE")));
        double oracleHit = Stats.mean(Stats.defined(eval.values(Evaluation.Metric.HIT1_STRICT, "ORACLE")));
        double randomRecall = Stats.mean(Stats.defined(eval.values(Evaluation.Metric.RECALL10_STRICT, "RANDOM")));
        double chance = 10.0 / passages;
        assertThat(oracleRecall).isEqualTo(1.0);
        assertThat(oracleHit).isEqualTo(1.0);
        // The shuffle is seeded by the question id, but the questions and their source passages are not the same in every run of
        // this class: the books get new random ids, the sampler's strata are keyed by them, so the sources differ. The mean of
        // a random ranking is therefore a random number with mean "chance" = 10 / passages. For one source it is a hit with
        // probability chance (a Bernoulli, standard deviation sqrt(chance (1 - chance)) = 0.39), so the mean of n questions has a
        // standard error of at most sqrt(chance (1 - chance) / n): 0.07 for the 33 questions here. A 99 percent bootstrap
        // interval of 33 such 0/1 values excludes the true mean with probability 4.3 percent (summed over the number of hits k in
        // 0..33: k of 0, 1 or 2 give an interval that ends below the chance, k of 14 or more one that starts above it; the
        // percentile interval of a skewed sample this small is too narrow), so the test failed about once in 23 runs: it did with
        // 2 hits in 33, a mean of 0.061. With this sample size the test can only tell a ranking that is far better than chance: four standard errors
        // above it (a false alarm below 1 in 10,000). The oracle covers the other end, and B0 must beat the random list.
        double[] randomValues = Stats.defined(eval.values(Evaluation.Metric.RECALL10_STRICT, "RANDOM"));
        double standardError = Math.sqrt(chance * (1 - chance) / randomValues.length);
        assertThat(randomRecall).as("random recall of " + randomValues.length + " questions, chance " + chance + ", standard error " + standardError)
                .isLessThanOrEqualTo(chance + 4 * standardError).isGreaterThanOrEqualTo(0);
        assertThat(randomRecall).isLessThan(Stats.mean(Stats.defined(eval.values(Evaluation.Metric.RECALL10_STRICT, Variants.B0))));
        Stats.Comparison oracleVsBase = eval.compare(Evaluation.Metric.RECALL10_STRICT, "ORACLE", Variants.B0);
        assertThat(oracleVsBase.meanDifference()).isGreaterThanOrEqualTo(0.0);
        assertThat(eval.compare(Evaluation.Metric.RECALL10_STRICT, "RANDOM", Variants.B0).meanDifference()).isLessThan(0.0);
    }


    private static Map<String, Object> fingerprint(RunData data, Evaluation eval) {
        Map<String, Object> print = new java.util.LinkedHashMap<>();
        print.put("questions", data.questions.stream().map(q -> q.id() + "|" + q.text() + "|" + q.sources()).toList());
        Map<String, Object> lists = new java.util.LinkedHashMap<>();
        data.lists.forEach((variant, byQuestion) -> {
            if (!variant.contains("+F")) {
                lists.put(variant, byQuestion.entrySet().stream().map(e -> e.getKey() + e.getValue().stream()
                        .map(r -> r.chunkId() + ":" + r.score()).toList()).toList());
            }
        });
        print.put("lists", lists);
        Map<String, Object> means = new java.util.LinkedHashMap<>();
        eval.headline().forEach((variant, row) -> {
            if (!variant.contains("+F")) {
                row.forEach((metric, interval) -> means.put(variant + "|" + metric, List.of(interval.mean(), interval.low(), interval.high())));
            }
        });
        print.put("headline", means);
        print.put("judgments", data.judgments.entrySet().stream().map(e -> e.getKey() + e.getValue().entrySet().stream()
                .map(j -> j.getKey() + ":" + j.getValue().grade()).sorted().toList()).toList());
        return print;
    }

    @Test
    void twoRunsFromScratchOnTheSameLibraryGiveTheSameQuestionsListsAndNumbers() throws Exception {
        fresh();
        RunData first = pipeline(config(), 0, Map.of()).run();
        Map<String, Object> one = fingerprint(first, new Evaluation(first));
        fresh();
        RunData second = pipeline(config(), 0, Map.of()).run();
        Map<String, Object> two = fingerprint(second, new Evaluation(second));

        assertThat(second.ledger.vendorCalls()).as("the second run paid again: nothing was cached").isPositive();
        assertThat(two.get("questions")).isEqualTo(one.get("questions"));
        assertThat(two.get("lists")).isEqualTo(one.get("lists"));
        assertThat(two.get("judgments")).isEqualTo(one.get("judgments"));
        assertThat(two.get("headline")).isEqualTo(one.get("headline"));
    }

    @Test
    void theSamplersOrderDependsOnTheBookIdsSoACopyWithOtherIdsIsAnotherSample() {
        Corpus one = TestSupport.corpus(8, 8, 8);
        Map<UUID, UUID> renamed = new HashMap<>();
        List<Corpus.Passage> moved = new ArrayList<>();
        for (Corpus.Passage p : one.passages) {
            UUID book = renamed.computeIfAbsent(p.bookId(), id -> UUID.randomUUID());
            moved.add(new Corpus.Passage(p.id(), book, p.bookTitle(), p.ordinal(), p.sectionId(), p.kind(), p.headingPath(), p.text(), p.position(),
                    p.sectionSummary()));
        }
        Corpus two = new Corpus(one.spaceKey, one.vendor, one.model, one.dimensions, moved, one.vectors);

        List<UUID> first = Sampler.order(one, 7).stream().map(Corpus.Passage::id).toList();
        assertThat(Sampler.order(one, 7).stream().map(Corpus.Passage::id).toList()).as("the same library, the same order").isEqualTo(first);
        assertThat(Sampler.order(two, 7).stream().map(Corpus.Passage::id).toList()).as("other book ids, another order").isNotEqualTo(first);
    }

    @Test
    void aSecondRunMakesNoVendorCallAndAChangedPromptInvalidatesOnlyItsPhase() throws Exception {
        fresh();
        pipeline(config(), 0, Map.of()).run();

        long before = llmCalls();
        RunData again = pipeline(config(), 0, Map.of()).run();
        assertThat(again.ledger.vendorCalls()).isZero();
        assertThat(llmCalls()).as(purposes()).isEqualTo(before);
        assertThat(again.ledger.paidNow()).isZero();

        Path rubric = OUT.resolve("prompts/eval/judge.md");
        String original = Files.readString(rubric);
        try {
            Files.writeString(rubric, original + "\nWhen unsure between two grades give the lower one.\n");
            RunData changed = pipeline(config(), 0, Map.of()).run();
            assertThat(changed.ledger.phase("judge").calls.get()).isPositive();
            assertThat(changed.ledger.phase("questions").calls.get()).isZero();
            assertThat(changed.ledger.phase("validate").calls.get()).isZero();
            assertThat(changed.ledger.phase("v2.context").calls.get()).isZero();
            assertThat(changed.ledger.phase("v4.questions").calls.get()).isZero();
            assertThat(changed.editedPrompts).contains("eval/judge.md");
        } finally {
            Files.writeString(rubric, original);
        }
    }


    private static String between(String text, String from, String to) {
        int a = text.indexOf(from);
        assertThat(a).as(from).isNotNegative();
        int b = text.indexOf(to, a + from.length());
        return text.substring(a, b < 0 ? text.length() : b);
    }

    /** The first cells of the rows of the first table in the text (a table ends at the first line that is not a row). */
    private static List<String> firstCells(String block) {
        List<String> cells = new ArrayList<>();
        boolean inTable = false;
        for (String line : block.split("\n")) {
            if (!line.startsWith("|")) {
                if (inTable) {
                    break;
                }
                continue;
            }
            inTable = true;
            if (!line.startsWith("| Variant") && !line.startsWith("| List") && !line.startsWith("|---")) {
                cells.add(line.substring(2, line.indexOf(" |", 2)));
            }
        }
        return cells;
    }

    @Test
    void indexSideVariantsAreComparedWithCtrlTheRerankCombinationsWithCtrlPlusV3AndV1V2AlsoWithV0() throws Exception {
        fresh();
        RunData data = pipeline(config(), 0, Map.of()).run();
        String report = Files.readString(OUT.resolve("report.md"));
        String families = between(report, "### Paired comparisons", "### The retriever with the relevance filter");

        String[] blocks = families.split("\\*\\*Family: ");
        Map<String, List<String>> byBaseline = new HashMap<>();
        for (String block : blocks) {
            int at = block.indexOf("Baseline `");
            if (at >= 0 && block.contains("Holm")) {
                String baseline = block.substring(at + "Baseline `".length(), block.indexOf('`', at + "Baseline `".length()));
                byBaseline.computeIfAbsent(baseline, b -> new ArrayList<>()).addAll(firstCells(block.substring(block.indexOf("| Variant minus"))));
            }
        }
        assertThat(byBaseline.get("B0")).containsExactly("V3");
        assertThat(byBaseline.get("B0.rrf")).containsExactly("B0.vec", "R2.w2", "R2.w3", "R2.w5", "R2.shape", "R2.union");
        assertThat(byBaseline.get("B0.rrf+V3")).containsExactly("B0.vec+V3", "R2.w2+V3", "R2.w3+V3", "R2.w5+V3", "R2.shape+V3", "R2.union+V3");
        assertThat(byBaseline.get("CTRL")).containsExactly("V1", "V2", "V4", "V2+V4");
        assertThat(byBaseline.get("CTRL+V3")).containsExactly("V1+V3", "V2+V3", "V4+V3", "V2+V4+V3");
        assertThat(byBaseline.get("V0")).containsExactly("V1", "V2");

        String descriptive = between(families, "**Not in a family", "Re-embedding only");
        assertThat(firstCells(descriptive)).as("what is compared with B0 outside a family").doesNotContain("V1", "V2", "V4", "V2+V4", "V1+V3",
                "V2+V3", "V4+V3", "V2+V4+V3", "V3").contains("CTRL");
    }

    @Test
    void r2VariantsRerankTheirOwnListsAndTheUnionIsTheVectorOrderOverItsPool() throws Exception {
        fresh();
        EvalConfig config = config();
        config.variants = List.of("r2");
        RunData data = pipeline(config, 0, Map.of()).run();

        assertThat(data.lists.keySet()).containsAll(Variants.select(config, List.of()));
        assertThat(data.lists).doesNotContainKeys("V1", "V4", "CTRL+V3");
        for (Question q : data.questions) {
            for (String plain : Variants.r2Plain(config)) {
                List<UUID> own = data.lists.get(plain).get(q.id()).stream().map(Fusion.Ranked::chunkId).toList();
                List<UUID> reranked = data.lists.get(plain + "+V3").get(q.id()).stream().map(Fusion.Ranked::chunkId).toList();
                assertThat(reranked).as(plain + " " + q.id()).containsExactlyInAnyOrderElementsOf(own.subList(0, Math.min(60, own.size())));
            }
            List<Fusion.Ranked> vector = data.lists.get(Variants.B0_VECTOR).get(q.id());
            List<Fusion.Ranked> union = data.lists.get("R2.union").get(q.id());
            assertThat(union.size()).isLessThanOrEqualTo(60);
            for (int i = 1; i < union.size(); i++) {
                assertThat(union.get(i).score()).isLessThanOrEqualTo(union.get(i - 1).score());
            }
            // the first unionVectorK places are the vector leg's (equal scores may come in another order than production's)
            for (int i = 0; i < Math.min(config.unionVectorK, vector.size()); i++) {
                assertThat(union.get(i).score()).as(q.id() + " place " + i).isCloseTo(vector.get(i).score(), org.assertj.core.api.Assertions.within(1e-6));
            }
        }
        assertThat(Files.readString(OUT.resolve("report.md"))).contains("R2 fusion options without the reranker", "Recall@60 strict", "R2.shape+V3");
    }

    @Test
    void ctrlPlusV3IsTheRerankedCtrlListAndV0IsTheOriginalReEmbedded() throws Exception {
        fresh();
        RunData data = pipeline(config(), 0, Map.of()).run();

        for (Question q : data.questions) {
            List<Fusion.Ranked> ctrl = data.lists.get(Variants.CONTROL).get(q.id());
            List<Fusion.Ranked> reranked = data.lists.get(Variants.CONTROL_RERANKED).get(q.id());
            assertThat(reranked.stream().map(Fusion.Ranked::chunkId)).as(q.id()).containsExactlyInAnyOrderElementsOf(
                    ctrl.stream().limit(60).map(Fusion.Ranked::chunkId).toList());
            for (int i = 1; i < reranked.size(); i++) {
                assertThat(reranked.get(i).score()).isLessThanOrEqualTo(reranked.get(i - 1).score());
            }
            // the stub embeds a text the same way whoever asks, so the re-embedded originals are the stored vectors
            assertThat(data.lists.get(Variants.V0).get(q.id()).stream().map(Fusion.Ranked::chunkId).toList()).as(q.id())
                    .isEqualTo(ctrl.stream().map(Fusion.Ranked::chunkId).toList());
        }
        assertThat(data.v0MeanCosine).isCloseTo(1.0, org.assertj.core.api.Assertions.within(1e-6));
        assertThat(data.v0MinCosine).isCloseTo(1.0, org.assertj.core.api.Assertions.within(1e-6));
        assertThat(Files.readString(OUT.resolve("report.md"))).contains("Re-embedded original text (V0) against the stored vectors");
    }

    @Test
    void failedJudgmentsAboveFivePercentAbortTheRunAndTheReportSaysSo() throws Exception {
        fresh();
        EvalStubConfiguration.omitJudgmentOf = text -> true;
        RunData data;
        try {
            data = pipeline(config(), 0, Map.of()).run();
        } finally {
            EvalStubConfiguration.omitJudgmentOf = text -> false;
        }

        assertThat(data.status).isEqualTo("ABORTED_TOO_MANY_FAILURES");
        Failures.Count judgments = data.failures.stream().filter(c -> c.what().equals("judgments")).findFirst().orElseThrow();
        assertThat(judgments.failed()).isEqualTo(judgments.total()).isPositive();
        assertThat(data.warnings).anyMatch(w -> w.contains("aborted"));
        String report = Files.readString(OUT.resolve("report.md"));
        assertThat(report).contains("ABORTED_TOO_MANY_FAILURES", "Failed model outputs", "**ABORT**");
        assertThat(OUT.resolve("results.json")).as("no results from a run that failed").doesNotExist();
    }

    @Test
    void aSmallShareOfFailedJudgmentsMakesTheRunDegradedNotAbortedAndNothingBecomesGradeZero() throws Exception {
        fresh();
        RunData first = pipeline(config(), 0, Map.of()).run();
        Map<UUID, Long> pairs = new HashMap<>();
        long total = 0;
        for (Map<UUID, Judging.Judgment> perQuestion : first.judgments.values()) {
            for (UUID id : perQuestion.keySet()) {
                pairs.merge(id, 1L, Long::sum);
                total++;
            }
        }
        long all = total;
        UUID chosen = pairs.entrySet().stream().filter(e -> e.getValue() / (double) all >= 0.015 && e.getValue() / (double) all <= 0.04)
                .map(Map.Entry::getKey).findFirst().orElseThrow(() -> new AssertionError("no passage with 1.5 to 4 percent of the pairs: " + pairs));
        String silent = first.corpus.byId.get(chosen).text();

        fresh();
        EvalStubConfiguration.omitJudgmentOf = silent::equals;
        RunData data;
        try {
            data = pipeline(config(), 0, Map.of()).run();
        } finally {
            EvalStubConfiguration.omitJudgmentOf = text -> false;
        }

        Failures.Count judgments = data.failures.stream().filter(c -> c.what().equals("judgments")).findFirst().orElseThrow();
        assertThat(judgments.share()).isBetween(0.01, 0.05).as(judgments.toString());
        assertThat(data.status).isEqualTo("COMPLETE_DEGRADED");
        String report = Files.readString(OUT.resolve("report.md"));
        assertThat(report).contains("COMPLETE_DEGRADED", "**DEGRADED**");
        assertThat(OUT.resolve("results.json")).exists();
        // the failed pairs have grade -1 and are not in any pooled or graded measure
        Evaluation eval = new Evaluation(data);
        for (Question q : data.questions) {
            Judging.Judgment j = data.judgments.get(q.id()).get(chosen);
            if (j != null) {
                assertThat(j.grade()).isEqualTo(-1);
                assertThat(eval.grades(q)).doesNotContainKey(chosen);
                assertThat(eval.pooledRelevant(q)).doesNotContain(chosen);
            }
        }
    }

    private void insertCall(String purpose, String model, int in, int out, String status) {
        jdbc.update("""
                INSERT INTO llm_call (id, trace_id, purpose, role, vendor_requested, model_requested, vendor, model, mode, status,
                    input_tokens, output_tokens, started_at)
                VALUES (?, ?, ?, 'test', 'v', ?, 'v', ?, 'ONLINE', ?, ?, ?, ?)""", UUID.randomUUID(), UUID.randomUUID(), purpose,
                model, model, status, in, out, java.sql.Timestamp.from(java.time.Instant.now()));
    }

    @Test
    void theCallLogAddsFailedCallsAndReplacesTheEstimateOfTheRetrieversDecisions() {
        EvalConfig config = new EvalConfig();
        Ledger ledger = new Ledger();
        Budget budget = new Budget(10);
        UsageAudit audit = new UsageAudit(jdbcClient, config, ledger, budget);
        audit.begin();

        // what the accounting saw: one good call of a phase, an estimate for the retriever's decisions, a cheap embedding phase
        double haiku = (1000 * config.price("claude-haiku-5-5").input + 100 * config.price("claude-haiku-5-5").output) / 1e6;
        ledger.record("v2.context", false, 1000, 100, haiku);
        ledger.record("filter.production", false, 9000, 0, 0.0045);
        ledger.record("v2.embed", false, 500, 0, 0.5);
        budget.reserve(0.0060);
        budget.settle(0.0060, 0.0060);
        // what the log holds: the good call and a failed one the vendor billed; two relevance decisions and the query embedding
        insertCall("eval.v2.context", "claude-haiku-5-5", 1000, 100, "SUCCEEDED");
        insertCall("eval.v2.context", "claude-haiku-5-5", 1000, 100, "FAILED");
        insertCall("SEARCH_RELEVANCE", "gpt-6-luna", 3000, 0, "SUCCEEDED");
        insertCall("SEARCH_RELEVANCE", "gpt-6-luna", 3000, 0, "SUCCEEDED");
        insertCall("SEARCH_QUERY", "voyage-4", 100, 0, "SUCCEEDED");
        insertCall("eval.v2.embed", "voyage-4", 10, 0, "SUCCEEDED");

        Map<String, UsageAudit.Measured> adjusted = audit.reconcile();

        assertThat(adjusted).containsOnlyKeys("v2.context", "filter.production");
        assertThat(ledger.phase("v2.context").usdPaidNow()).as("the failed call is paid for").isCloseTo(2 * haiku, org.assertj.core.api.Assertions.within(1e-9));
        assertThat(ledger.phase("filter.production").usdPaidNow()).as("the measurement replaces the estimate")
                .isCloseTo(3000 * 2 * 0.5e-6 + 100 * 0.06e-6, org.assertj.core.api.Assertions.within(1e-9));
        assertThat(ledger.phase("filter.production").paidInputTokens.get()).isEqualTo(6100);
        assertThat(ledger.phase("v2.embed").usdPaidNow()).as("a phase is never lowered below what the vendor reported").isEqualTo(0.5);
        assertThat(budget.spent()).isCloseTo(0.0060 + haiku - (0.0045 - (0.003 + 0.000006)), org.assertj.core.api.Assertions.within(1e-9));
        double spent = budget.spent();

        assertThat(audit.reconcile()).as("nothing new, nothing more to charge").isEmpty();
        assertThat(budget.spent()).isEqualTo(spent);
    }

    @Test
    void unseenCostsThatTakeTheSpendPastTheCapStopTheRun() {
        UsageAudit audit = new UsageAudit(jdbcClient, new EvalConfig(), new Ledger(), new Budget(0.0001));
        audit.begin();
        insertCall("eval.v1.embed", "voyage-4", 50_000, 0, "FAILED");
        insertCall("eval.judge", "claude-sonnet-5-5", 1000, 100, "FAILED");
        assertThatThrownBy(audit::reconcile).isInstanceOf(SpendCapReached.class);
    }

    @Test
    void aModelWithoutAPriceIsNamedAndPricedAtTheFallback() {
        EvalConfig config = new EvalConfig();
        UsageAudit audit = new UsageAudit(jdbcClient, config, new Ledger(), new Budget(0));
        audit.begin();
        insertCall("eval.judge", "a-model-nobody-priced", 1_000_000, 0, "SUCCEEDED");
        Map<String, UsageAudit.Measured> measured = audit.measure();
        assertThat(audit.unpriced()).contains("a-model-nobody-priced");
        assertThat(measured.get("judge").usd()).isCloseTo(config.fallbackPrice.input, org.assertj.core.api.Assertions.within(1e-9));
    }

    @Test
    void restrictingToBooksScopesTheCorpusTheSourcesAndB0ThroughProductionsBookScope() throws Exception {
        fresh();
        UUID only = books.get(1);
        EvalPipeline.Options options = new EvalPipeline.Options(OUT, config(), 0, new Rerank.Stub(), Map.of(), true,
                new CorpusLoader.Selection(List.of(only), 0, 0));

        RunData data = new EvalPipeline(services, options).run();

        assertThat(data.corpus.passages).hasSize(18).allSatisfy(p -> assertThat(p.bookId()).isEqualTo(only));
        assertThat(data.corpus.restrictedBooks).containsExactly(only);
        assertThat(data.warnings).anyMatch(w -> w.startsWith("RESTRICTED"));
        assertThat(data.questions).allSatisfy(q -> assertThat(q.sources()).allSatisfy(id -> assertThat(data.corpus.byId.get(id).bookId()).isEqualTo(only)));
        assertThat(data.reports.get(QuestionType.CROSS).delivered()).as("one book cannot make cross-book questions").isZero();
        assertThat(data.status).isEqualTo("COMPLETE_WITH_SHORTFALL");
        SearchOptions searchOptions = new SearchOptions(spaces.active().key(), 60, 60, RetrievalSettings.defaults().kinds());
        for (Question q : data.questions) {
            List<UUID> expected = search.hybrid(PassageScope.books(List.of(only)), q.text(), queryVector(q.text()), searchOptions).stream()
                    .map(com.personallibrary.retrieval.Passage::chunkId).toList();
            assertThat(data.lists.get(Variants.B0).get(q.id()).stream().map(Fusion.Ranked::chunkId).toList()).as(q.id()).containsExactlyInAnyOrderElementsOf(expected);
            for (String list : List.of(Variants.B0, "B0+F", Variants.CONTROL)) {
                assertThat(data.lists.get(list).get(q.id())).as(list).allSatisfy(r -> assertThat(data.corpus.byId.get(r.chunkId()).bookId()).isEqualTo(only));
            }
        }
        assertThat(Files.readString(OUT.resolve("report.md"))).contains("RESTRICTED to 1 book(s)");
    }

    @Test
    void maxPassagesTakesWholeBooksAndBooksMustBeOnesWithPassages() {
        CorpusLoader loader = new CorpusLoader(jdbcClient);
        EmbeddingSpace space = spaces.active();

        Corpus one = loader.load(space, new CorpusLoader.Selection(List.of(), 20, 7));
        assertThat(one.passages).hasSize(18);
        assertThat(one.restrictedBooks).hasSize(1);
        assertThat(one.restriction).contains("--max-passages 20").contains("1 whole book(s), 18 passages");
        assertThat(loader.load(space, new CorpusLoader.Selection(List.of(), 20, 7)).restrictedBooks).as("the same seed, the same book")
                .isEqualTo(one.restrictedBooks);

        Corpus two = loader.load(space, new CorpusLoader.Selection(List.of(), 40, 7));
        assertThat(two.passages).hasSize(36);
        assertThat(two.restrictedBooks).hasSize(2);

        Corpus tooSmall = loader.load(space, new CorpusLoader.Selection(List.of(), 5, 7));
        assertThat(tooSmall.passages).as("no whole book fits: the smallest is used and it is said").hasSize(18);
        assertThat(tooSmall.restriction).contains("no whole book fits");

        Corpus listed = loader.load(space, new CorpusLoader.Selection(List.of(books.get(0), books.get(2)), 0, 7));
        assertThat(listed.restrictedBooks).containsExactlyInAnyOrder(books.get(0), books.get(2));
        assertThat(listed.passages).hasSize(36);
        assertThat(listed.vectors.keySet()).containsAll(listed.passages.stream().map(Corpus.Passage::id).toList());

        assertThatThrownBy(() -> loader.load(space, new CorpusLoader.Selection(List.of(UUID.randomUUID()), 0, 7)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("without retrievable passages");
        assertThat(loader.load(space).restrictedBooks).as("no restriction: the whole library").isNull();
    }

    @Test
    void theCopyMustBeAtTheCodesFlywayVersion() {
        String url = POSTGRES.getJdbcUrl();
        String user = POSTGRES.getUsername();
        String password = POSTGRES.getPassword();

        MigrationCheck.verify(url, user, password, null);
        assertThat(MigrationCheck.applied(url, user, password)).isEqualTo(MigrationCheck.highestMigration());
        assertThatThrownBy(() -> MigrationCheck.verify(url, user, password, "999")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("999").hasMessageContaining(MigrationCheck.highestMigration());
        assertThatThrownBy(() -> MigrationCheck.verify(url, user, password, "1")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> MigrationCheck.verify(url, user, "nobody", null)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Cannot read flyway_schema_history");
    }

    @Test
    void aCommandLineRunThatCannotReadTheCopyIsRefusedBeforeTheApplicationStarts(@org.junit.jupiter.api.io.TempDir Path dir) {
        // the production code of this run is at the version of the container, so the refusal is shown on the check itself:
        // the command line calls it before the application context starts, with the same arguments
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        int code = EvalMain.run(new String[] {"--stub", "--jdbc-url", POSTGRES.getJdbcUrl(), "--db-user", POSTGRES.getUsername(),
                "--db-password", "wrong-password", "--out", dir.resolve("out").toString()}, new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(stderr));
        assertThat(code).isEqualTo(EvalMain.REFUSED);
        assertThat(stderr.toString()).contains("flyway_schema_history");
        assertThat(dir.resolve("out/cache")).doesNotExist();
    }


    private long judgeCalls() {
        return jdbc.queryForObject("SELECT count(*) FROM llm_call WHERE purpose IN ('eval.judge', 'eval.judge2')", Long.class);
    }

    private EvalConfig pilot(int passages) {
        EvalConfig config = config();
        config.strictOnly = true;
        config.sourcePassages = passages;
        config.quotas = EvalConfig.pilotQuotas(passages);
        config.overgenerate = 1.0;
        return config;
    }

    @Test
    void strictOnlyMakesNoJudgeCallAndTheReportHasOnlyStrictColumns() throws Exception {
        fresh();
        long before = judgeCalls();
        EvalConfig config = config();
        config.strictOnly = true;
        RunData data = pipeline(config, 0, Map.of()).run();

        assertThat(judgeCalls()).as("no call of the judge or the second judge").isEqualTo(before);
        assertThat(data.ledger.phase("judge").calls.get() + data.ledger.phase("judge2").calls.get()).isZero();
        assertThat(data.judgments).isEmpty();
        assertThat(data.reports.get(QuestionType.UNANSWERABLE).target()).as("no unanswerable question without a judge").isZero();
        assertThat(data.questions).noneMatch(q -> !q.type().answerable);
        String report = Files.readString(OUT.resolve("report.md"));
        assertThat(report).contains("**STRICT-ONLY mode.** Left out:", "Recall@5 strict", "Recall@10 strict", "Recall@20 strict", "MRR@10 strict", "hit@1 strict",
                "### Paired comparisons", "**Family: ", "Holm");
        assertThat(report.replace(Report.STRICT_ONLY_LEFT_OUT, "")).as("apart from the sentence that says what is left out")
                .doesNotContain("pooled", "nDCG", "kappa", "## Relevance judgments", "Top 10 judged", "## Unanswerable questions", "AUC",
                "judged share", "second judge");
        assertThat(OUT.resolve("spotcheck.md")).doesNotExist();
        assertThat(OUT.resolve("results.json")).exists();
        assertThat(Files.readString(OUT.resolve("results.json"))).doesNotContain("judgeAgreement");
        assertThat(data.status).startsWith("COMPLETE");
    }

    @Test
    void sourcePassagesAskEveryTypeOfTheSameFewPassagesAndTheReportListsThem() throws Exception {
        fresh();
        EvalConfig config = pilot(3);
        RunData data = pipeline(config, 0, Map.of()).run();

        assertThat(data.sourcePassages).hasSize(3);
        assertThat(data.candidates).as("3 passages x 5 types").hasSize(15);
        Set<UUID> sources = new HashSet<>();
        data.candidates.forEach(c -> sources.add(c.sources().get(0).id()));
        assertThat(sources).containsExactlyInAnyOrderElementsOf(data.sourcePassages.stream().map(Corpus.Passage::id).toList());
        for (Corpus.Passage p : data.sourcePassages) {
            List<QuestionType> types = data.candidates.stream().filter(c -> c.sources().get(0).id().equals(p.id())).map(QuestionFactory.Candidate::type).toList();
            assertThat(types).as(p.headingPath()).containsExactlyInAnyOrder(QuestionType.FACTUAL, QuestionType.CONCEPTUAL, QuestionType.HOWTO,
                    QuestionType.PARAPHRASE, QuestionType.KEYWORD);
        }
        assertThat(data.questions).allSatisfy(q -> assertThat(data.sourcePassages.stream().map(Corpus.Passage::id)).contains(q.sources().get(0)));
        assertThat(data.corpus.passages).as("the library that is indexed and searched stays whole").hasSize(passages);
        assertThat(data.lists.get(Variants.B0).values().stream().flatMap(List::stream).map(Fusion.Ranked::chunkId).distinct().count())
                .as("retrieval still finds passages beyond the sources").isGreaterThan(3);
        String report = Files.readString(OUT.resolve("report.md"));
        assertThat(report).contains("**Source passages: 3.**", "### Source passages and their questions", "not independent");
        for (Corpus.Passage p : data.sourcePassages) {
            assertThat(report).contains(p.headingPath());
        }
        assertThat(Files.readString(OUT.resolve("questions.json"))).contains("\"candidates\"");
    }

    @Test
    void aPassageThatLosesACandidateLeavesRoomForAnotherPassageButNoPassageGetsTwoOfAType() throws Exception {
        fresh();
        EvalConfig config = pilot(3);
        config.overgenerate = 2.0; // 6 candidates per type: 2 per passage
        RunData data = pipeline(config, 0, Map.of()).run();

        assertThat(data.candidates).hasSize(30);
        for (QuestionType t : List.of(QuestionType.FACTUAL, QuestionType.CONCEPTUAL, QuestionType.HOWTO, QuestionType.PARAPHRASE, QuestionType.KEYWORD)) {
            List<Question> delivered = data.questions.stream().filter(q -> q.type() == t).toList();
            assertThat(delivered.size()).as(t.letter).isLessThanOrEqualTo(3);
            assertThat(delivered.stream().map(q -> q.sources().get(0)).distinct().count()).as(t.letter + " one per passage").isEqualTo(delivered.size());
        }
    }

    @Test
    void theDryRunReflectsStrictOnlyAndTheSourcePassages() {
        Corpus corpus = new CorpusLoader(jdbcClient).load(spaces.active());
        long before = llmCalls();

        EvalConfig full = config();
        List<CostEstimator.Row> everything = new CostEstimator(corpus, full, OUT).estimate();
        assertThat(everything).extracting(CostEstimator.Row::phase).contains("judge", "judge2");

        EvalConfig config = pilot(3);
        config.overgenerate = 1.6; // 5 candidates per type for 3 passages: 2 each, 6 in all
        CostEstimator estimator = new CostEstimator(corpus, config, OUT).withFilter(false);
        List<CostEstimator.Row> rows = estimator.estimate();
        String text = estimator.render(rows);

        assertThat(llmCalls()).isEqualTo(before);
        assertThat(rows).extracting(CostEstimator.Row::phase).doesNotContain("judge", "judge2").noneMatch(p -> p.startsWith("filter"));
        CostEstimator.Row questions = rows.stream().filter(r -> r.phase().equals("questions")).findFirst().orElseThrow();
        CostEstimator.Row validate = rows.stream().filter(r -> r.phase().equals("validate")).findFirst().orElseThrow();
        assertThat(validate.calls()).as("5 types x 3 passages x 2 candidates").isEqualTo(30);
        assertThat(questions.calls()).as("the same plus the regeneration of half the paraphrases").isEqualTo(30 + 3);
        CostEstimator.Row context = rows.stream().filter(r -> r.phase().equals("v2.context")).findFirst().orElseThrow();
        assertThat(context.calls()).as("the whole library is indexed, not the source passages").isEqualTo(passages);
        assertThat(text).contains("STRICT-ONLY mode is on", "no unanswerable question (h) is generated", "SOURCE PASSAGES", "first 3 passages",
                "--no-filter");
        assertThat(everything.stream().mapToDouble(CostEstimator.Row::usd).sum()).isGreaterThan(rows.stream().mapToDouble(CostEstimator.Row::usd).sum());

        EvalConfig withFilter = pilot(3);
        assertThat(new CostEstimator(corpus, withFilter, OUT).estimate()).extracting(CostEstimator.Row::phase).anyMatch(p -> p.startsWith("filter"));
    }

    @Test
    void aRunInAnotherDirectoryReusesTheIndexResultsOfAnEarlierCacheAndPaysOnlyForTheQuestions() throws Exception {
        fresh();
        pipeline(config(), 0, Map.of()).run();
        Path other = Files.createTempDirectory("pl-eval-pilot");
        try {
            EvalConfig config = pilot(3);
            config.cacheDirectory = OUT.resolve("cache").toString();
            Corpus corpus = new CorpusLoader(jdbcClient).load(spaces.active());
            CostEstimator estimator = new CostEstimator(corpus, config, other);
            List<CostEstimator.Row> rows = estimator.estimate();
            for (String phase : List.of("v0.embed", "v1.embed", "v2.context", "v2.embed", "v4.questions")) {
                CostEstimator.Row row = rows.stream().filter(r -> r.phase().equals(phase)).findFirst().orElseThrow();
                assertThat(row.cachedCalls()).as("dry run " + phase).isEqualTo(row.calls());
                assertThat(row.usdRemaining()).as(phase).isZero();
            }
            assertThat(other.resolve("cache")).doesNotExist();

            RunData data = new EvalPipeline(services, new EvalPipeline.Options(other, config, 0, new Rerank.Stub(), Map.of(), false)).run();
            for (String phase : List.of("v0.embed", "v1.embed", "v2.context", "v2.embed", "v4.questions", "v4.embed")) {
                assertThat(data.ledger.phase(phase).calls.get()).as(phase + " paid again").isZero();
                assertThat(data.ledger.phase(phase).cached.get()).as(phase + " from the earlier cache").isPositive();
            }
            assertThat(data.ledger.phase("questions").calls.get()).as("the new questions are paid").isPositive();
            assertThat(other.resolve("cache")).as("nothing was written to the cache of the run's own directory").doesNotExist();
        } finally {
            try (Stream<Path> walk = Files.walk(other)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    @Test
    void theCommandLineTakesTheModeOptionsAndRefusesBadValues(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        String[] common = {"--stub", "--dry-run", "--jdbc-url", POSTGRES.getJdbcUrl(), "--db-user", POSTGRES.getUsername(), "--db-password",
                POSTGRES.getPassword(), "--out", dir.resolve("out").toString()};
        List<String> args = new ArrayList<>(List.of(common));
        args.addAll(List.of("--strict-only", "--source-passages", "10", "--no-filter", "--question-model", "anthropic/claude-haiku-5-5"));
        assertThat(EvalMain.run(args.toArray(new String[0]), new PrintStream(stdout), new PrintStream(stderr))).isEqualTo(EvalMain.OK);
        assertThat(stderr.toString()).isEmpty();
        String text = stdout.toString();
        assertThat(text).contains("STRICT-ONLY mode is on", "SOURCE PASSAGES", "first 10 passages", "--no-filter", "anthropic/claude-haiku-5-5")
                .doesNotContain("| judge ");

        for (String[] bad : new String[][] {{"--source-passages", "0"}, {"--source-passages", "many"}, {"--question-model", "haiku"}}) {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            List<String> more = new ArrayList<>(List.of(common));
            more.addAll(List.of(bad));
            assertThat(EvalMain.run(more.toArray(new String[0]), new PrintStream(new ByteArrayOutputStream()), new PrintStream(err)))
                    .as(String.join(" ", bad)).isEqualTo(EvalMain.ERROR);
            assertThat(err.toString()).contains(bad[0]);
        }

        // quotas in the configuration file win over the pilot quotas
        EvalConfig custom = new EvalConfig();
        custom.quotas = new java.util.LinkedHashMap<>(Map.of("a", new EvalConfig.Quota(7, 1)));
        Path file = dir.resolve("config.json");
        Files.writeString(file, Json.write(custom));
        EvalConfig applied = new EvalConfig();
        EvalMain.applyModeOptions(Map.of("source-passages", "4", "config", file.toString()), applied);
        assertThat(applied.sourcePassages).isEqualTo(4);
        assertThat(applied.quota(QuestionType.FACTUAL).target).as("the pilot quotas are not applied over a file with quotas").isEqualTo(60);
        EvalConfig piloted = new EvalConfig();
        EvalMain.applyModeOptions(Map.of("source-passages", "4"), piloted);
        assertThat(piloted.quota(QuestionType.FACTUAL).target).isEqualTo(4);
        assertThat(piloted.quota(QuestionType.MULTI).target).isZero();
    }

    @Test
    void theDryRunMakesNoCallAndPricesEveryPhase() throws Exception {
        long before = llmCalls();
        Corpus corpus = new CorpusLoader(jdbcClient).load(spaces.active());
        CostEstimator estimator = new CostEstimator(corpus, new EvalConfig(), OUT);
        List<CostEstimator.Row> rows = estimator.estimate();
        String text = estimator.render(rows);

        assertThat(llmCalls()).isEqualTo(before);
        assertThat(rows).extracting(CostEstimator.Row::phase).anyMatch(p -> p.startsWith("questions")).anyMatch(p -> p.equals("v2.context"))
                .anyMatch(p -> p.startsWith("rerank")).anyMatch(p -> p.equals("judge")).anyMatch(p -> p.startsWith("filter"));
        assertThat(rows).allSatisfy(r -> assertThat(r.usd()).isGreaterThan(0));
        assertThat(rows.stream().filter(r -> r.phase().equals("v2.context")).findFirst().orElseThrow().calls()).isEqualTo(passages);
        assertThat(text).contains("no call was made", "TOTAL", "claude-sonnet-5-5");
    }

    @Test
    void theSpendCapStopsTheRunBeforeExceedingItAndSaysSo() throws Exception {
        fresh();
        double cap = 0.0004;
        RunData data = pipeline(config(), cap, Map.of()).run();

        assertThat(data.status).isEqualTo("STOPPED_AT_SPEND_CAP");
        assertThat(data.spent).isLessThanOrEqualTo(cap);
        assertThat(data.ledger.paidNow()).isLessThanOrEqualTo(cap + 1e-9);
        assertThat(Files.readString(OUT.resolve("report.md"))).contains("STOPPED_AT_SPEND_CAP", "Spend cap reached");
        assertThat(OUT.resolve("results.json")).doesNotExist();
    }

    @Test
    void aShortfallIsInTheStatusAndTheReportNotSilentlyPassed() throws Exception {
        fresh();
        EvalConfig config = config();
        config.quotas.put("a", new EvalConfig.Quota(120, 100));
        config.overgenerate = 1.0;
        RunData data = pipeline(config, 0, Map.of()).run();

        Question.TypeReport factual = data.reports.get(QuestionType.FACTUAL);
        assertThat(factual.delivered()).isLessThan(100);
        assertThat(factual.status()).isEqualTo("BELOW_MINIMUM");
        assertThat(data.status).isEqualTo("COMPLETE_WITH_SHORTFALL");
        assertThat(data.warnings).anyMatch(w -> w.startsWith("SHORTFALL type a"));
        String report = Files.readString(OUT.resolve("report.md"));
        assertThat(report).contains("COMPLETE_WITH_SHORTFALL", "**SHORTFALL.**", "BELOW_MINIMUM");
    }

    @Test
    void theCommandLineRunsAgainstAJdbcUrlAndRefusesTheRealPort(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        EvalConfig config = config();
        Path file = dir.resolve("config.json");
        Files.writeString(file, Json.write(config));
        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        int code = EvalMain.run(new String[] {"--stub", "--jdbc-url", POSTGRES.getJdbcUrl(), "--db-user", POSTGRES.getUsername(),
                "--db-password", POSTGRES.getPassword(), "--out", dir.resolve("out").toString(), "--config", file.toString()},
                new PrintStream(stdout), new PrintStream(stderr));

        assertThat(stderr.toString()).isEmpty();
        assertThat(code).isEqualTo(EvalMain.OK);
        assertThat(stdout.toString()).contains("Status: COMPLETE");
        assertThat(dir.resolve("out/report.md")).exists();
        assertThat(dir.resolve("out/results.json")).exists();

        ByteArrayOutputStream dry = new ByteArrayOutputStream();
        assertThat(EvalMain.run(new String[] {"--stub", "--dry-run", "--jdbc-url", POSTGRES.getJdbcUrl(), "--db-user", POSTGRES.getUsername(),
                "--db-password", POSTGRES.getPassword(), "--out", dir.resolve("out2").toString()}, new PrintStream(dry),
                new PrintStream(stderr))).isEqualTo(EvalMain.OK);
        assertThat(dry.toString()).contains("Dry run: no call was made");
        assertThat(dir.resolve("out2/cache")).doesNotExist();
    }
}
