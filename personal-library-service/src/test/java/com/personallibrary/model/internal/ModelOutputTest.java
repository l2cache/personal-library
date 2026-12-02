package com.personallibrary.model.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ModelOutputTest {

    private static final String BS = "\\";

    @Test
    void jsonLosesTheCharacterAndEveryEscapeOfNul() {
        String escape = BS + "u0000";
        assertThat(ModelOutput.json("{\"a\":\"x" + escape + "y\",\"b\":[\"" + escape + escape + "z\0\"]}"))
                .isEqualTo("{\"a\":\"xy\",\"b\":[\"z\"]}");
    }

    @Test
    void anEscapedBackslashBeforeU0000IsText() {
        String text = "{\"a\":\"" + BS + BS + "u0000\"}";
        assertThat(ModelOutput.json(text)).isEqualTo(text);
        assertThat(ModelOutput.json("{\"a\":\"" + BS + BS + BS + "u0000\"}")).isEqualTo("{\"a\":\"" + BS + BS + "\"}");
    }

    @Test
    void otherEscapesAndNullAreKept() {
        String text = "{\"a\":\"" + BS + "n" + BS + "\"" + BS + "u0041\"}";
        assertThat(ModelOutput.json(text)).isEqualTo(text);
        assertThat(ModelOutput.json(null)).isNull();
        assertThat(ModelOutput.text(null)).isNull();
    }

    @Test
    void aBackslashFollowedByTheNulCharacterIsDroppedWholly() {
        assertThat(ModelOutput.json("{\"a\":\"x" + BS + "\0y\"}")).isEqualTo("{\"a\":\"xy\"}");
    }

    @Test
    void plainTextKeepsTheLettersOfAnEscape() {
        assertThat(ModelOutput.text("a\0b " + BS + "u0000")).isEqualTo("ab " + BS + "u0000");
    }
}
