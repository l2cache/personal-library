package com.personallibrary.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class SafeTextTest {

    private static final String SIGMA = "𝜎"; // a mathematical symbol outside the BMP: two UTF-16 units

    @Test
    void aCutNeverLeavesALoneSurrogate() {
        String text = "ab" + SIGMA + "cd";

        assertThat(SafeText.cut(text, 3)).isEqualTo("ab");
        assertThat(SafeText.cut(text, 4)).isEqualTo("ab" + SIGMA);
        assertThat(SafeText.cut(text, 100)).isSameAs(text);
        assertThat(SafeText.cut(null, 3)).isNull();
    }

    @Test
    void anEllipsisCutStaysWithinTheLimitAndWhole() {
        assertThat(SafeText.cutWithEllipsis("ab " + SIGMA + SIGMA, 5)).isEqualTo("ab…");
        assertThat(SafeText.cutWithEllipsis("short", 10)).isEqualTo("short");
    }

    @Test
    void aTailStartsAtAWholeCharacter() {
        assertThat(SafeText.tail("a" + SIGMA + "bc", 3)).isEqualTo("bc");
    }

    @Test
    void forVendorDropsNulAndReplacesLoneSurrogates() {
        String dirty = "a\0b" + SIGMA + "\uD835c\uDF0Ed";

        assertThat(SafeText.forVendor(dirty)).isEqualTo("ab" + SIGMA + "�c�d");
    }

    @Test
    void forVendorKeepsCleanTextAsIs() {
        String clean = "plain " + SIGMA;
        List<String> list = List.of(clean, "x");

        assertThat(SafeText.forVendor(clean)).isSameAs(clean);
        assertThat(SafeText.forVendor(list)).isSameAs(list);
        assertThat(SafeText.forVendor((String) null)).isNull();
    }
}
