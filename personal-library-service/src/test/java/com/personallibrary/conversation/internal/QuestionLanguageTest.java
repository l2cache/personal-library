package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class QuestionLanguageTest {

    @Test
    void shortImperativeQuestionsAreNamedByTheirLanguage() {
        assertThat(QuestionLanguage.detect("Summarise this book.")).isEqualTo("English");
        assertThat(QuestionLanguage.detect("Fasse dieses Buch zusammen.")).isEqualTo("German");
        assertThat(QuestionLanguage.detect("Resume este libro.")).isEqualTo("Spanish");
        assertThat(QuestionLanguage.detect("Résume ce livre.")).isEqualTo("French");
        assertThat(QuestionLanguage.detect("Vat dit boek samen.")).isEqualTo("Dutch");
    }

    @Test
    void aQuestionWithNoTellingWordsHasNoLanguage() {
        assertThat(QuestionLanguage.detect("Kotlin DSL")).isNull();
        assertThat(QuestionLanguage.detect("")).isNull();
        assertThat(QuestionLanguage.detect(null)).isNull();
    }

    @Test
    void theNoteNamesTheLanguageOrFallsBackToTheQuestion() {
        assertThat(QuestionLanguage.note("English")).contains("Language of the answer: English")
                .contains("also when the passages are in another language");
        assertThat(QuestionLanguage.note(null)).isEqualTo("Write the answer in the language of the question.");
    }
}
