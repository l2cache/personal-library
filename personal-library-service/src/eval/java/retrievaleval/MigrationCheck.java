package retrievaleval;

import java.io.IOException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * The evaluation runs the application's own queries on a copy of the database and never migrates it, so the copy's schema
 * must be the one this code expects: the latest Flyway version applied to the copy has to be the highest migration the code
 * carries. A copy from an older or a newer deployment is refused before anything is read or written.
 */
final class MigrationCheck {

    private static final Pattern FILE = Pattern.compile("V(\\d+(?:_\\d+)*)__.*\\.sql");

    private MigrationCheck() {
    }

    /**
     * @param codeVersion the version to expect instead of the code's highest migration (tests); null: the code's
     * @throws IllegalStateException when the copy's version differs, or cannot be read
     */
    static void verify(String jdbcUrl, String user, String password, String codeVersion) {
        String code = codeVersion != null ? codeVersion : highestMigration();
        String applied = applied(jdbcUrl, user, password);
        require(applied, code);
    }

    /** @throws IllegalStateException unless the two versions are the same */
    static void require(String applied, String code) {
        if (compare(applied, code) != 0) {
            throw new IllegalStateException("The database copy is at Flyway version " + applied + " but this code's highest migration is "
                    + code + ". The evaluation never migrates a copy: restore a dump of the deployed database and run the code of the "
                    + "same deployment. Nothing was read or written.");
        }
    }

    /** The highest version among the migrations on the classpath, e.g. {@code 123.1}. */
    static String highestMigration() {
        List<String> versions = new ArrayList<>();
        try {
            for (Resource resource : new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/V*__*.sql")) {
                Matcher m = FILE.matcher(String.valueOf(resource.getFilename()));
                if (m.matches()) {
                    versions.add(m.group(1).replace('_', '.'));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot list the migrations of the code: " + e.getMessage(), e);
        }
        return versions.stream().max(MigrationCheck::compare).orElseThrow(() -> new IllegalStateException("The code has no migrations"));
    }

    /** The highest version Flyway applied successfully to the database at the URL. */
    static String applied(String jdbcUrl, String user, String password) {
        List<String> versions = new ArrayList<>();
        try (Connection connection = DriverManager.getConnection(jdbcUrl, user, password);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL")) {
            while (rs.next()) {
                versions.add(rs.getString(1));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read flyway_schema_history of the database copy (is it restored, and are the user "
                    + "and password right?): " + e.getMessage(), e);
        }
        return versions.stream().max(MigrationCheck::compare)
                .orElseThrow(() -> new IllegalStateException("The database copy has no applied migrations"));
    }

    /** Numeric comparison of dotted versions: 123.1 is above 123 and below 123.10. */
    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long l = i < x.length ? Long.parseLong(x[i]) : 0;
            long r = i < y.length ? Long.parseLong(y[i]) : 0;
            if (l != r) {
                return Long.compare(l, r);
            }
        }
        return 0;
    }
}
