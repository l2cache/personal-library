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
 * </pre>
 * The database user and password come from {@code PL_EVAL_DB_USER} and {@code PL_EVAL_DB_PASSWORD}
 * (default {@code personal_library} for both) or {@code --db-user}/{@code --db-password}.
 */
public final class EvalMain {

    static final int OK = 0;
    static final int ERROR = 1;
    static final int REFUSED = 2;
    static final int SHORTFALL = 3;
    static final int SPEND_CAP = 4;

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
            Files.createDirectories(outDir);
            new PromptFiles(outDir.resolve("prompts")).install();
        } catch (IOException | RuntimeException e) {
            err.println("Cannot read the configuration: " + e.getMessage());
            return ERROR;
        }
        String user = options.getOrDefault("db-user", envOr("PL_EVAL_DB_USER", "personal_library"));
        String password = options.getOrDefault("db-password", envOr("PL_EVAL_DB_PASSWORD", "personal_library"));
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
                "--spring.datasource.hikari.maximum-pool-size=" + Math.max(8, config.concurrency * 3)));
        SpringApplicationBuilder builder = new SpringApplicationBuilder(PersonalLibraryApplication.class)
                .web(WebApplicationType.NONE);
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
                Corpus corpus = new CorpusLoader(services.jdbc()).load(services.spaces().active());
                CostEstimator estimator = new CostEstimator(corpus, config, outDir);
                String text = estimator.render(estimator.estimate());
                Files.writeString(outDir.resolve("dry-run.txt"), text);
                out.println(text);
                return OK;
            }
            double cap = options.containsKey("max-spend-usd") ? Double.parseDouble(options.get("max-spend-usd")) : 0;
            Rerank.Backend rerank = stub ? new Rerank.Stub()
                    : new Rerank.Voyage(Rerank.Voyage.OFFICIAL, System.getenv("PL_VOYAGE_API_KEY"), config.rerankModel, 2000);
            EvalPipeline pipeline = new EvalPipeline(services, new EvalPipeline.Options(outDir, config, cap, rerank, Map.of(),
                    !options.containsKey("no-filter")));
            RunData data = pipeline.run();
            out.println("Status: " + data.status + "; report: " + outDir.resolve("report.md"));
            data.warnings.forEach(w -> out.println("WARNING: " + w));
            out.printf(java.util.Locale.ROOT, "Paid this run: $%.4f%n", data.ledger.paidNow());
            return switch (data.status) {
                case "COMPLETE", "COMPLETE_BELOW_TARGET" -> OK;
                case "STOPPED_AT_SPEND_CAP" -> SPEND_CAP;
                default -> SHORTFALL;
            };
        } catch (IOException e) {
            err.println(e.getMessage());
            return ERROR;
        }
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
