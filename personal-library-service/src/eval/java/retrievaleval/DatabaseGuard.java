package retrievaleval;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Refuses the owner's real database. The evaluation reads chunks and writes its own tables, and the model gateways log
 * into the database they are given, so it must only ever run against an isolated copy (a {@code pg_dump} restored into
 * a separate container). Refused: the port the default compose project publishes (55432, or the port configured for it
 * in {@code PL_POSTGRES_PORT}), the compose service host {@code postgres}, the database name {@code personal_library}
 * and the URL the application itself is configured with ({@code PL_DB_URL}); {@code --i-know} lifts the refusal.
 */
final class DatabaseGuard {

    static final int DEFAULT_COMPOSE_PORT = 55432;
    private static final Pattern URL = Pattern.compile("^jdbc:postgresql://([^/:?,]+)(?::(\\d+))?/([^?]*)(?:\\?.*)?$");

    private DatabaseGuard() {
    }

    /** @throws IllegalArgumentException with the reason when the URL is not an isolated copy */
    static void check(String jdbcUrl, boolean iKnow) {
        check(jdbcUrl, iKnow, System.getenv("PL_POSTGRES_PORT"), System.getenv("PL_DB_URL"));
    }

    static void check(String jdbcUrl, boolean iKnow, String composePortEnv, String applicationUrl) {
        if (jdbcUrl == null || jdbcUrl.isBlank()) {
            throw new IllegalArgumentException("--jdbc-url is required: the URL of an isolated copy of the database");
        }
        Matcher m = URL.matcher(jdbcUrl.strip());
        if (!m.matches()) {
            throw new IllegalArgumentException("The JDBC URL is not of the form jdbc:postgresql://host:port/database; refusing to guess: " + redact(jdbcUrl));
        }
        String host = m.group(1);
        int port = m.group(2) == null ? 5432 : Integer.parseInt(m.group(2));
        String database = m.group(3);
        String reason = null;
        if (port == DEFAULT_COMPOSE_PORT) {
            reason = "port " + DEFAULT_COMPOSE_PORT + " is the port of the real database (default compose project)";
        } else if (composePortEnv != null && !composePortEnv.isBlank() && composePortEnv.strip().equals(String.valueOf(port))) {
            reason = "port " + port + " is PL_POSTGRES_PORT, the port of the default compose project";
        } else if (host.equals("postgres")) {
            reason = "host 'postgres' is the database service of the default compose project";
        } else if (database.equals("personal_library")) {
            reason = "the database is named personal_library, the name of the real database; restore the dump into a database of another name";
        } else if (applicationUrl != null && applicationUrl.strip().equals(jdbcUrl.strip())) {
            reason = "this is the URL the application itself is configured with (PL_DB_URL)";
        }
        if (reason != null && !iKnow) {
            throw new IllegalArgumentException("Refusing to run against the real database: " + reason
                    + ". Restore a pg_dump into a separate container and pass its URL (documentation/retrieval/retrieval-evaluation.md).");
        }
    }

    /** The URL without a password parameter, for the report and messages. */
    static String redact(String jdbcUrl) {
        return jdbcUrl.replaceAll("(?i)(password=)[^&]*", "$1***");
    }
}
