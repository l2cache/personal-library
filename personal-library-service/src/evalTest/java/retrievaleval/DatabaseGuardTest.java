package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;

import org.junit.jupiter.api.Test;

/** The evaluation refuses the real database, before anything is started. */
class DatabaseGuardTest {

    private static void check(String url) {
        DatabaseGuard.check(url, false, null, null);
    }

    @Test
    void thePortOfTheDefaultComposeProjectIsRefused() {
        assertThatThrownBy(() -> check("jdbc:postgresql://localhost:55432/eval_copy"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("55432");
        assertThatThrownBy(() -> check("jdbc:postgresql://127.0.0.1:55432/personal_library?user=x"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theConfiguredComposePortAndServiceHostAndDatabaseNameAreRefusedToo() {
        assertThatThrownBy(() -> DatabaseGuard.check("jdbc:postgresql://localhost:6000/copy", false, "6000", null))
                .hasMessageContaining("PL_POSTGRES_PORT");
        assertThatThrownBy(() -> check("jdbc:postgresql://postgres:5432/copy")).hasMessageContaining("compose");
        assertThatThrownBy(() -> check("jdbc:postgresql://localhost:55433/personal_library")).hasMessageContaining("personal_library");
        assertThatThrownBy(() -> DatabaseGuard.check("jdbc:postgresql://localhost:55433/copy", false, null, "jdbc:postgresql://localhost:55433/copy"))
                .hasMessageContaining("PL_DB_URL");
    }

    @Test
    void anIsolatedCopyIsAccepted() {
        assertThatCode(() -> check("jdbc:postgresql://localhost:55433/personal_library_eval")).doesNotThrowAnyException();
        assertThatCode(() -> check("jdbc:postgresql://localhost/eval")).doesNotThrowAnyException();
    }

    @Test
    void aUrlThatCannotBeReadIsRefusedRatherThanGuessed() {
        assertThatThrownBy(() -> check("jdbc:postgresql://a:1,b:2/db")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> check("jdbc:mysql://localhost/db")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> check(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyIKnowLiftsTheRefusal() {
        assertThatCode(() -> DatabaseGuard.check("jdbc:postgresql://localhost:55432/personal_library", true, null, null))
                .doesNotThrowAnyException();
    }

    @Test
    void thePasswordIsNotEchoed() {
        assertThat(DatabaseGuard.redact("jdbc:postgresql://h:1/d?user=u&password=secret&x=1")).doesNotContain("secret");
    }

    @Test
    void theCommandLineStopsWithTheRefusalCodeAndStartsNothing() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = EvalMain.run(new String[] {"--jdbc-url", "jdbc:postgresql://localhost:55432/personal_library", "--out", "unused", "--stub"},
                new PrintStream(new ByteArrayOutputStream()), new PrintStream(err));

        assertThat(code).isEqualTo(EvalMain.REFUSED);
        assertThat(err.toString()).contains("Refusing to run against the real database");
    }
}
