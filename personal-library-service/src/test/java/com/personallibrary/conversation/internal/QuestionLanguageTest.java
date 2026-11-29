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
    void ordinaryQuestionsAreNamedByTheirLanguage() {
        assertThat(QuestionLanguage.detect("How does the author explain the aggregate root pattern in domain-driven design?"))
                .isEqualTo("English");
        assertThat(QuestionLanguage.detect("Was sagt das Buch über die Kritik an anderen Menschen?")).isEqualTo("German");
        assertThat(QuestionLanguage.detect("¿Qué dice el libro sobre la crítica a los demás?")).isEqualTo("Spanish");
    }

    @Test
    void ordinaryEnglishSentencesFullOfContentWordsAreNamed() {
        // observed live: 4 of 12 words on the list was not enough and the model answered in Spanish
        assertThat(QuestionLanguage.detect("Compare how these two books treat automation and the role of tools."))
                .isEqualTo("English");
        assertThat(QuestionLanguage.detect("What are the main differences between the two approaches to testing?"))
                .isEqualTo("English");
        assertThat(QuestionLanguage.detect("Summarise this book.")).isEqualTo("English");
    }

    @Test
    void shortRealQuestionsAreNamedInEachLanguage() {
        assertThat(QuestionLanguage.detect("Why does the author recommend small tests for the build?"))
                .isEqualTo("English");
        assertThat(QuestionLanguage.detect("Vergleiche, wie diese beiden Bücher die Automatisierung und die Rolle der Werkzeuge behandeln."))
                .isEqualTo("German");
        assertThat(QuestionLanguage.detect("Comment ces deux livres traitent-ils l'automatisation et le rôle des outils ?"))
                .isEqualTo("French");
        assertThat(QuestionLanguage.detect("Compara cómo estos dos libros tratan la automatización y el papel de las herramientas."))
                .isEqualTo("Spanish");
        assertThat(QuestionLanguage.detect("Confronta come questi due libri trattano l'automazione e il ruolo degli strumenti."))
                .isEqualTo("Italian");
        assertThat(QuestionLanguage.detect("Compare como estes dois livros tratam a automação e o papel das ferramentas."))
                .isEqualTo("Portuguese");
        assertThat(QuestionLanguage.detect("Vergelijk hoe deze twee boeken de automatisering en de rol van tools behandelen."))
                .isEqualTo("Dutch");
    }

    @Test
    void aQuestionInAnotherScriptIsNeverNamedFromTheEnglishWordsInIt() {
        assertThat(QuestionLanguage.detect("Что говорит книга \"How to Win Friends and Influence People\" о критике?"))
                .isNull();
        assertThat(QuestionLanguage.detect("Как книга объясняет Domain-Driven Design and the aggregate in the model?"))
                .isNull();
        assertThat(QuestionLanguage.detect("Τι λέει το βιβλίο για the aggregate and the repository?")).isNull();
    }

    @Test
    void aQuestionInALanguageWithoutAListIsNotNamedFromStrayWords() {
        assertThat(QuestionLanguage.detect("Jak działa the aggregate w Domain-Driven Design?")).isNull();
        assertThat(QuestionLanguage.detect("Jak kniha vysvětluje how to win friends a kritiku?")).isNull();
        assertThat(QuestionLanguage.detect("Kitap the aggregate hakkında ne söylüyor, how does it work?")).isNull();
    }

    @Test
    void quotedTitlesAndCodeDoNotCountAsWords() {
        // without the quote the English words would name the language
        assertThat(QuestionLanguage.detect("Was ist \"the book of the year and how it is\"?")).isNull();
        assertThat(QuestionLanguage.detect("Was ist `the book of the year and how it is`?")).isNull();
        assertThat(QuestionLanguage.detect("Was sagt das Buch über \"The Art of the Deal and the Rest\" und die Kritik?"))
                .isEqualTo("German");
    }

    @Test
    void aTieOrASmallMarginIsNotANaming() {
        // three English hits against four Dutch hits: no clear margin
        assertThat(QuestionLanguage.detect("the of and de van het een")).isNull();
        // a clear majority is still named when a word of another language is in it
        assertThat(QuestionLanguage.detect("Explain the book and the chapter, de")).isEqualTo("English");
        // too few hits
        assertThat(QuestionLanguage.detect("Kotlin DSL")).isNull();
        assertThat(QuestionLanguage.detect("Summarise it")).isNull();
        assertThat(QuestionLanguage.detect("")).isNull();
        assertThat(QuestionLanguage.detect(null)).isNull();
    }

    @Test
    void theDirectiveNamesTheLanguageOrLeavesTheReadingToTheModel() {
        assertThat(QuestionLanguage.directive("English")).contains("Language of the answer: English")
                .contains("also when the passages are in another language");
        assertThat(QuestionLanguage.directive(null)).contains("the language the question itself is written in")
                .contains("not the language of quoted titles").doesNotContain("Language of the answer");
    }
}
