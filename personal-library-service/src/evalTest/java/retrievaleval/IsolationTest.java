package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.context.annotation.ClassPathBeanDefinitionScanner;

/** What keeps the evaluation off the copy it reads (Flyway version, start-up repairs) and its command line (cap, books). */
class IsolationTest {

    @Test
    void versionsCompareNumericallyPartByPart() {
        assertThat(MigrationCheck.compare("123.1", "123.1")).isZero();
        assertThat(MigrationCheck.compare("123.1", "123")).isPositive();
        assertThat(MigrationCheck.compare("123.2", "123.10")).isNegative();
        assertThat(MigrationCheck.compare("9", "10")).isNegative();
        assertThat(MigrationCheck.compare("124", "123.9")).isPositive();
        assertThat(MigrationCheck.compare("1", "1.0")).isZero();
    }

    @Test
    void aCopyAtAnotherVersionIsRefusedWithBothVersionsInTheMessage() {
        MigrationCheck.require("123.1", "123.1");
        assertThatThrownBy(() -> MigrationCheck.require("122.1", "123.1")).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("122.1").hasMessageContaining("123.1").hasMessageContaining("never migrates");
        assertThatThrownBy(() -> MigrationCheck.require("124", "123.1")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theCodesHighestMigrationIsFoundOnTheClasspath() {
        String highest = MigrationCheck.highestMigration();
        assertThat(highest).matches("\\d+(\\.\\d+)*");
        assertThat(MigrationCheck.compare(highest, "100")).isPositive();
    }

    @Test
    void anUnreachableDatabaseIsRefusedNotAStackTrace() {
        assertThatThrownBy(() -> MigrationCheck.verify("jdbc:postgresql://127.0.0.1:1/none", "u", "p", null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("flyway_schema_history");
    }

    @Test
    void theStartUpRepairsAreRemovedFromTheRealApplicationsBeansAndNothingElseIs() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        new ClassPathBeanDefinitionScanner(factory).scan("com.personallibrary.catalog", "com.personallibrary.conversation");
        for (String repair : EvalIsolation.REPAIRS) {
            assertThat(classNames(factory)).as("scanned: " + repair).contains(repair);
        }
        int before = factory.getBeanDefinitionCount();

        new EvalIsolation().postProcessBeanFactory(factory);

        for (String repair : EvalIsolation.REPAIRS) {
            assertThat(classNames(factory)).doesNotContain(repair);
        }
        assertThat(factory.getBeanDefinitionCount()).isEqualTo(before - EvalIsolation.REPAIRS.size());
    }

    @Test
    void aRepairThatIsNoLongerABeanStopsTheStartInsteadOfLeavingItBehind() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("other", new RootBeanDefinition(String.class));
        assertThatThrownBy(() -> new EvalIsolation().postProcessBeanFactory(factory)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("IdentificationRecovery").hasMessageContaining("EvalIsolation");
    }

    private static List<String> classNames(DefaultListableBeanFactory factory) {
        return Arrays.stream(factory.getBeanDefinitionNames()).map(n -> factory.getBeanDefinition(n).getBeanClassName()).toList();
    }

    // ----- command line

    private static int run(Path out, String... args) {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = EvalMain.run(args, new PrintStream(new ByteArrayOutputStream()), new PrintStream(err));
        lastError = err.toString();
        return code;
    }

    private static volatile String lastError = "";

    /** A database that cannot be reached: every case below is decided before any connection could matter. */
    private static final String NOWHERE = "jdbc:postgresql://127.0.0.1:1/none";

    @Test
    void aRealRunWithoutTheSpendCapIsRefusedBeforeAnythingIsCalled(@TempDir Path out) {
        int code = run(out, "--jdbc-url", NOWHERE, "--out", out.toString());
        assertThat(code).isEqualTo(EvalMain.ERROR);
        assertThat(lastError).contains("--max-spend-usd").contains("--dry-run");
        assertThat(out.resolve("prompts")).as("nothing was installed or read").doesNotExist();
    }

    @Test
    void theCapMustBeANumberAboveZero(@TempDir Path out) {
        for (String bad : List.of("0", "-5", "abc")) {
            assertThat(run(out, "--jdbc-url", NOWHERE, "--out", out.toString(), "--max-spend-usd", bad)).as(bad).isEqualTo(EvalMain.ERROR);
            assertThat(lastError).contains("--max-spend-usd");
        }
    }

    @Test
    void aDryRunAndAStubRunNeedNoCapAndGoOnToTheDatabaseCheck(@TempDir Path out) {
        assertThat(run(out, "--jdbc-url", NOWHERE, "--out", out.toString(), "--dry-run")).isEqualTo(EvalMain.REFUSED);
        assertThat(lastError).doesNotContain("--max-spend-usd").contains("flyway_schema_history");
        assertThat(run(out, "--jdbc-url", NOWHERE, "--out", out.toString(), "--stub")).isEqualTo(EvalMain.REFUSED);
        assertThat(lastError).doesNotContain("--max-spend-usd").contains("flyway_schema_history");
    }

    @Test
    void theRealPortIsStillRefusedFirst(@TempDir Path out) {
        assertThat(run(out, "--jdbc-url", "jdbc:postgresql://localhost:55432/personal_library", "--out", out.toString(), "--max-spend-usd", "5"))
                .isEqualTo(EvalMain.REFUSED);
    }

    @Test
    void booksAndMaxPassagesAreParsedAndChecked() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        CorpusLoader.Selection selection = EvalMain.selection(Map.of("books", a + ", " + b, "max-passages", "500"));
        assertThat(selection.books()).containsExactly(a, b);
        assertThat(selection.maxPassages()).isEqualTo(500);
        assertThat(selection.restricts()).isTrue();
        assertThat(EvalMain.selection(Map.of()).restricts()).isFalse();
        assertThatThrownBy(() -> EvalMain.selection(Map.of("books", "not-a-uuid"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--books");
        assertThatThrownBy(() -> EvalMain.selection(Map.of("max-passages", "0"))).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--max-passages");
        assertThatThrownBy(() -> EvalMain.selection(Map.of("max-passages", "many"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theBadBooksOptionIsAnErrorOnTheCommandLine(@TempDir Path out) {
        assertThat(run(out, "--jdbc-url", NOWHERE, "--out", out.toString(), "--stub", "--books", "xyz")).isEqualTo(EvalMain.ERROR);
        assertThat(lastError).contains("--books");
    }
}
