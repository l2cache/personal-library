package com.personallibrary.shared;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PdfTextTest {

    @Test
    void dropsNulAndOtherControlCharactersButKeepsTabAndNewline() {
        assertThat(PdfText.sanitise("a\u0000b\u0001c\u0008d\u001fe\u007ff\tg\nh")).isEqualTo("abcdef\tg\nh");
    }

    @Test
    void aUtf16StringReadAsBytesBecomesThePlainString() {
        assertThat(PdfText.sanitise("T\u0000i\u0000t\u0000l\u0000e\u0000")).isEqualTo("Title");
        assertThat(PdfText.sanitise("\u0000T\u0000i\u0000t\u0000l\u0000e")).isEqualTo("Title");
    }

    @Test
    void lineEndingsAndUnpairedSurrogatesAreNormalised() {
        assertThat(PdfText.sanitise("a\r\nb\rc")).isEqualTo("a\nb\nc");
        assertThat(PdfText.sanitise("a\ud800b\udc00c")).isEqualTo("a�b�c");
        assertThat(PdfText.sanitise("😀")).isEqualTo("😀");
        assertThat(PdfText.sanitise(null)).isNull();
    }
}
