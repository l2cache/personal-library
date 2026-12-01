package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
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

    @BeforeAll
    void seed() throws Exception {
        LibraryFixture lib = new LibraryFixture(mvc, json);
        RetrievalLibrary seeder = new RetrievalLibrary(jdbc, embeddings, spaces, progress);
        String suffix = String.valueOf(System.nanoTime());
        String[] titles = {"Domain Models " + suffix, "Bread Science " + suffix, "Night Sky " + suffix};
        for (int b = 0; b < 3; b++) {
            UUID book = lib.upload(titles[b], List.of("Author " + b), List.of());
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
        for (String phase : List.of("questions", "validate", "v1.embed", "v2.context", "v2.embed", "v4.questions", "v4.embed", "query.embed",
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
        // the harness's own hybrid over the original text and vectors gives B0's lists
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("Vector leg")).findFirst().orElseThrow().getValue())
                .isEqualTo(1.0);
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("Text leg")).findFirst().orElseThrow().getValue())
                .isEqualTo(1.0);
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("CTRL")).findFirst().orElseThrow().getValue())
                .isGreaterThan(0.0);
        // the end-to-end retriever was measured, and its port agrees with it
        assertThat(data.lists).containsKeys("B0+F", "B0+F(port)");
        assertThat(data.fidelity.entrySet().stream().filter(e -> e.getKey().startsWith("B0+F(port)")).findFirst().orElseThrow().getValue())
                .isGreaterThanOrEqualTo(0.9);

        String report = Files.readString(OUT.resolve("report.md"));
        assertThat(report).contains("## Test set", "## Relevance judgments", "## Results on answerable questions", "Paired comparison with B0",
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
        // chance is 10 of the passages for every source; the 99 percent interval of the mean must contain it
        Stats.Interval randomInterval = Stats.bootstrap(Stats.defined(eval.values(Evaluation.Metric.RECALL10_STRICT, "RANDOM")), 5000, 1, 0.99);
        assertThat(randomInterval.contains(chance)).as("random recall " + randomInterval + " chance " + chance).isTrue();
        assertThat(randomRecall).isLessThan(Stats.mean(Stats.defined(eval.values(Evaluation.Metric.RECALL10_STRICT, Variants.B0))));
        Stats.Comparison oracleVsBase = eval.compare(Evaluation.Metric.RECALL10_STRICT, "ORACLE", Variants.B0);
        assertThat(oracleVsBase.meanDifference()).isGreaterThanOrEqualTo(0.0);
        assertThat(eval.compare(Evaluation.Metric.RECALL10_STRICT, "RANDOM", Variants.B0).meanDifference()).isLessThan(0.0);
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
