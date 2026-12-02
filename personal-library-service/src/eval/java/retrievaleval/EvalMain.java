package retrievaleval;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.PersonalLibraryApplication;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.PassageSearch;
import com.personallibrary.retrieval.ScopeResolver;

import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Command line of the retrieval evaluation ({@code .\gradlew.bat retrievalEval --args="..."}). It starts the application
 * without a web server, workers or migrations against the JDBC URL it is given, refuses the real database, and runs
 * {@link EvalPipeline} (or only prints the dry-run estimate).
 *
 * <pre>
 * --jdbc-url URL        isolated copy of the database (required)    --out DIR   output directory (required)
 * --dry-run             calls and cost per phase, no vendor call    --max-spend-usd N   stop before spending more
 * --config FILE         JSON overrides of EvalConfig                --no-filter skip the end-to-end retriever
 * --rerank-model NAME   Voyage reranker (default rerank-2.5)        --stub      offline stub vendors, no keys
 * --i-know              lift the refusal of the real database (the lead never passes it)
 * --books ID,ID,...     only these books are indexed and used as sources; B0 searches them through production's book scope
 * --max-passages N      the same, with whole books chosen by seed until N passages
 * --strict-only         no judge: only the strict measures (the source passage of each question), no unanswerable questions
 * --source-passages N   the questions of every type are written from the first N passages of the stratified order; the
 *                       library that is indexed and searched stays whole (quotas of the pilot unless --config has quotas)
 * --question-model V/M  vendor and model that write the questions, e.g. anthropic/claude-haiku-5-5
 * --variants LIST      only these variants: names, or the groups all, basic, r2 (the R2 fusion options with their baselines)
 * --cache-dir DIR       cache of model results (default: cache under --out); index results found there are reused
 * </pre>
 * {@code --max-spend-usd} is required for a real run (not with {@code --dry-run} or {@code --stub}).
 * The database user and password come from {@code PL_EVAL_DB_USER} and {@code PL_EVAL_DB_PASSWORD}
 * (default {@code personal_library} for both) or {@code --db-user}/{@code --db-password}.
 */
public final class EvalMain {

    static final int OK = 0;
    static final int ERROR = 1;
    static final int REFUSED = 2;
    static final int SHORTFALL = 3;
    static final int SPEND_CAP = 4;
    static final int ABORTED = 5;

    private EvalMain() {
    }

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        Map<String, String> options = parse(args);
        try {
            DatabaseGuard.check(options.get("jdbc-url"), options.containsKey("i-know"));
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return REFUSED;
        }
        if (!options.containsKey("out")) {
            err.println("--out DIR is required");
            return ERROR;
        }
        boolean stub = options.containsKey("stub");
        double cap = 0;
        if (!stub && !options.containsKey("dry-run")) {
            if (!options.containsKey("max-spend-usd")) {
                err.println("--max-spend-usd N is required for a real run (a number of US dollars above 0); nothing was called. "
                        + "Use --dry-run to see the estimate first.");
                return ERROR;
            }
        }
        if (options.containsKey("max-spend-usd")) {
            try {
                cap = Double.parseDouble(options.get("max-spend-usd"));
            } catch (NumberFormatException e) {
                cap = -1;
            }
            if (!(cap > 0)) {
                err.println("--max-spend-usd must be a number of US dollars above 0, not '" + options.get("max-spend-usd") + "'");
                return ERROR;
            }
        }
        CorpusLoader.Selection selection;
        try {
            selection = selection(options);
        } catch (IllegalArgumentException e) {
            err.println(e.getMessage());
            return ERROR;
        }
        if (!stub) {
            List<String> missing = new ArrayList<>();
            for (String key : List.of("PL_ANTHROPIC_API_KEY", "PL_OPENAI_API_KEY", "PL_VOYAGE_API_KEY")) {
                String v = System.getenv(key);
                if (v == null || v.isBlank()) {
                    missing.add(key);
                }
            }
            if (!missing.isEmpty() && !options.containsKey("dry-run")) {
                err.println("Missing API key variables: " + String.join(", ", missing)
                        + ". Load them from the Windows user environment (see CLAUDE.md, API keys); nothing was called.");
                return ERROR;
            }
        }
        Path outDir = Path.of(options.get("out")).toAbsolutePath();
        EvalConfig config;
        try {
            config = EvalConfig.load(options.containsKey("config") ? Path.of(options.get("config")) : null);
            if (options.containsKey("rerank-model")) {
                config.rerankModel = options.get("rerank-model");
            }
            if (options.containsKey("concurrency")) {
                config.concurrency = Integer.parseInt(options.get("concurrency"));
            }
            applyModeOptions(options, config);
            Files.createDirectories(outDir);
            new PromptFiles(outDir.resolve("prompts")).install();
        } catch (IOException | RuntimeException e) {
            err.println("Cannot read the configuration: " + e.getMessage());
            return ERROR;
        }
        String user = options.getOrDefault("db-user", envOr("PL_EVAL_DB_USER", "personal_library"));
        String password = options.getOrDefault("db-password", envOr("PL_EVAL_DB_PASSWORD", "personal_library"));
        try {
            MigrationCheck.verify(options.get("jdbc-url"), user, password, null);
        } catch (IllegalStateException e) {
            err.println(e.getMessage());
            return REFUSED;
        }
        List<String> arguments = new ArrayList<>(List.of(
                "--spring.datasource.url=" + options.get("jdbc-url"),
                "--spring.datasource.username=" + user,
                "--spring.datasource.password=" + password,
                "--spring.flyway.enabled=false", // never migrate a copy; the schema must already be current
                "--spring.main.banner-mode=off",
                "--personal-library.processing.startup-enqueue=false",
                "--personal-library.processing.workers-enabled=false",
                "--personal-library.models.batch.poller-enabled=false",
                "--personal-library.prompts.directory=" + outDir.resolve("prompts"),
                // the application's own cache of files (PDF copies and the like) goes under the output directory, never to the
                // directory of the real installation
                "--personal-library.cache.directory=" + outDir.resolve("appcache"),
                "--spring.datasource.hikari.maximum-pool-size=" + Math.max(8, config.concurrency * 3)));
        SpringApplicationBuilder builder = new SpringApplicationBuilder(PersonalLibraryApplication.class)
                .web(WebApplicationType.NONE)
                .initializers(context -> context.addBeanFactoryPostProcessor(new EvalIsolation()));
        if (stub) {
            builder.sources(EvalStubConfiguration.class).profiles("stub");
        }
        try (ConfigurableApplicationContext context = builder.run(arguments.toArray(new String[0]))) {
            Services services = new Services(context.getBean(JdbcClient.class), context.getBean(EmbeddingSpaces.class),
                    context.getBean(EmbeddingGateway.class), context.getBean(GenerationGateway.class),
                    context.getBean(ClassificationGateway.class), context.getBean(PassageSearch.class),
                    context.getBean(PassageRetriever.class), context.getBean(ScopeResolver.class),
                    context.getBean(PromptRepository.class), stub);
            if (options.containsKey("dry-run")) {
                Corpus corpus = new CorpusLoader(services.jdbc()).load(services.spaces().active(),
                        new CorpusLoader.Selection(selection.books(), selection.maxPassages(), config.seed));
                CostEstimator estimator = new CostEstimator(corpus, config, outDir).withFilter(!options.containsKey("no-filter"));
                String text = estimator.render(estimator.estimate());
                Files.writeString(outDir.resolve("dry-run.txt"), text);
                out.println(text);
                return OK;
            }
            Rerank.Backend rerank = stub ? new Rerank.Stub()
                    : new Rerank.Voyage(Rerank.Voyage.OFFICIAL, System.getenv("PL_VOYAGE_API_KEY"), config.rerankModel, 2000);
            EvalPipeline pipeline = new EvalPipeline(services, new EvalPipeline.Options(outDir, config, cap, rerank, Map.of(),
                    !options.containsKey("no-filter"), selection));
            RunData data = pipeline.run();
            out.println("Status: " + data.status + "; report: " + outDir.resolve("report.md"));
            data.warnings.forEach(w -> out.println("WARNING: " + w));
            out.printf(java.util.Locale.ROOT, "Paid this run: $%.4f%n", data.ledger.paidNow());
            return switch (data.status) {
                case "COMPLETE", "COMPLETE_BELOW_TARGET" -> OK;
                case "STOPPED_AT_SPEND_CAP" -> SPEND_CAP;
                case "ABORTED_TOO_MANY_FAILURES" -> ABORTED;
                default -> SHORTFALL;
            };
        } catch (IOException e) {
            err.println(e.getMessage());
            return ERROR;
        }
    }

    /** {@code --strict-only}, {@code --source-passages}, {@code --question-model} and {@code --cache-dir} onto the configuration. */
    static void applyModeOptions(Map<String, String> options, EvalConfig config) throws IOException {
        config.strictOnly = config.strictOnly || options.containsKey("strict-only");
        if (options.containsKey("source-passages")) {
            int n;
            try {
                n = Integer.parseInt(options.get("source-passages"));
            } catch (NumberFormatException e) {
                n = -1;
            }
            if (n <= 0) {
                throw new IllegalArgumentException("--source-passages must be a whole number above 0, not '" + options.get("source-passages") + "'");
            }
            config.sourcePassages = n;
            boolean quotasInFile = options.containsKey("config") && Json.tree(Files.readString(Path.of(options.get("config")))).has("quotas");
            if (!quotasInFile) {
                config.quotas = EvalConfig.pilotQuotas(n);
            }
        }
        if (options.containsKey("question-model")) {
            String[] parts = options.get("question-model").split("/", 2);
            if (parts.length != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                throw new IllegalArgumentException("--question-model takes vendor/model, e.g. anthropic/claude-haiku-5-5");
            }
            config.questionVendor = parts[0];
            config.questionModel = parts[1];
        }
        if (options.containsKey("variants")) {
            config.variants = java.util.Arrays.stream(options.get("variants").split(",")).map(String::strip).filter(v -> !v.isEmpty()).toList();
            Variants.select(config, List.of()); // an unknown name is refused before anything runs
        }
        if (options.containsKey("cache-dir")) {
            config.cacheDirectory = Path.of(options.get("cache-dir")).toAbsolutePath().toString();
        }
    }

    /** {@code --books} and {@code --max-passages} as a selection. */
    static CorpusLoader.Selection selection(Map<String, String> options) {
        List<java.util.UUID> books = new ArrayList<>();
        if (options.containsKey("books")) {
            for (String id : options.get("books").split(",")) {
                try {
                    books.add(java.util.UUID.fromString(id.strip()));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("--books takes book ids (UUIDs) separated by commas, not '" + id + "'");
                }
            }
        }
        int max = 0;
        if (options.containsKey("max-passages")) {
            try {
                max = Integer.parseInt(options.get("max-passages"));
            } catch (NumberFormatException e) {
                max = -1;
            }
            if (max <= 0) {
                throw new IllegalArgumentException("--max-passages must be a whole number above 0, not '" + options.get("max-passages") + "'");
            }
        }
        return new CorpusLoader.Selection(books, max, 0);
    }

    private static String envOr(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v;
    }

    static Map<String, String> parse(String[] args) {
        Map<String, String> options = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--")) {
                continue;
            }
            String key = a.substring(2);
            if (key.contains("=")) {
                options.put(key.substring(0, key.indexOf('=')), key.substring(key.indexOf('=') + 1));
            } else if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                options.put(key, args[++i]);
            } else {
                options.put(key, "true");
            }
        }
        return options;
    }
}
