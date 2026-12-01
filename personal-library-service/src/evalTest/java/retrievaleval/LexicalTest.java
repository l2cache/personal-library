package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** The lexical-overlap measure that the paraphrase filter and the overlap terciles rest on. */
class LexicalTest {

    private static final String SOURCE = "Lensing of light by gravitational mass was observed";

    private Lexical small() {
        return new Lexical(List.of(SOURCE, "A telescope array observes telescope images", "Telescope time is scarce"));
    }

    @Test
    void plainOverlapIsTheShareOfQuestionTermsFoundInTheSource() {
        Lexical lexical = small();
        // question terms: gravitational, lens (lensing), telescope; the source has two of them
        assertThat(lexical.overlap("gravitational lensing telescope", SOURCE)).isCloseTo(2.0 / 3, within(1e-12));
        assertThat(lexical.overlap("completely unrelated words", SOURCE)).isEqualTo(0.0);
        assertThat(lexical.overlap("gravitational lensing", SOURCE)).isEqualTo(1.0);
    }

    @Test
    void weightedOverlapCountsARareSharedTermMoreThanACommonOne() {
        Lexical lexical = small();
        double lens = Math.log(4.0 / 2) + 1;      // df 1 of 3 documents
        double telescope = Math.log(4.0 / 3) + 1; // df 2 of 3 documents
        double expected = 2 * lens / (2 * lens + telescope);

        assertThat(lexical.weightedOverlap("gravitational lensing telescope", SOURCE)).isCloseTo(expected, within(1e-9));
        assertThat(lexical.weightedOverlap("gravitational lensing telescope", SOURCE))
                .isGreaterThan(lexical.overlap("gravitational lensing telescope", SOURCE));
    }

    @Test
    void caseAccentsPluralsAndStopWordsDoNotMatter() {
        Lexical lexical = new Lexical(List.of("Café societies", "other"));
        assertThat(lexical.terms("The CAFE societies, and the cafés")).containsExactlyInAnyOrder("cafe", "society");
        assertThat(lexical.overlap("cafe", "Cafés everywhere")).isEqualTo(1.0);
    }

    @Test
    void aQuestionWithoutTermsHasNoOverlap() {
        assertThat(small().overlap("is it so?", SOURCE)).isEqualTo(0.0);
        assertThat(small().weightedOverlap("", SOURCE)).isEqualTo(0.0);
    }

    @Test
    void aTermInMostPassagesOfALargeLibraryIsCommonWhateverTheLanguage() {
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            texts.add("bibliothek unique" + i + " wissen");
        }
        Lexical lexical = new Lexical(texts);
        assertThat(lexical.terms("bibliothek unique3")).containsExactly("unique3");
    }

    @Test
    void aTextOfOnlyCommonTermsKeepsThemSoItsOverlapIsNeverSilentlyZero() {
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            texts.add("alphaword betaword gammaword " + i);
        }
        Lexical lexical = new Lexical(texts);
        assertThat(lexical.terms("alphaword betaword")).containsExactlyInAnyOrder("alphaword", "betaword");
        assertThat(lexical.overlap("alphaword betaword", "alphaword betaword gammaword 4")).isEqualTo(1.0);
        assertThat(lexical.weightedOverlap("alphaword betaword", "alphaword betaword gammaword 4")).isEqualTo(1.0);
    }

    @Test
    void theDistinctiveTermsOfASourceAreTheRarestFirst() {
        Lexical lexical = small();
        List<String> terms = lexical.distinctive("telescope gravitational lensing", 2);
        assertThat(terms).hasSize(2).doesNotContain("telescope");
    }

    @Test
    void theStemmerOnlyTrimsLongWords() {
        assertThat(Lexical.stem("cats")).isEqualTo("cats");
        assertThat(Lexical.stem("studies")).isEqualTo("study");
        assertThat(Lexical.stem("walking")).isEqualTo("walk");
        assertThat(Lexical.stem("lensing")).isEqualTo("lens");
        assertThat(Lexical.stem("telescope")).isEqualTo("telescope");
    }
}
