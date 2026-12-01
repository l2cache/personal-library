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
    void aQuestionInAnotherScriptIsNamedByItsOwnWordsNotByTheEnglishInIt() {
        assertThat(QuestionLanguage.detect("Что говорит книга \"How to Win Friends and Influence People\" о критике?"))
                .isEqualTo("Russian");
        assertThat(QuestionLanguage.detect("Как книга объясняет Domain-Driven Design and the aggregate in the model?"))
                .isEqualTo("Russian");
        assertThat(QuestionLanguage.detect("Що говорить книга про the aggregate and the repository?")).isEqualTo("Ukrainian");
        assertThat(QuestionLanguage.detect("Какво казва книгата за the aggregate and the repository?")).isEqualTo("Bulgarian");
        assertThat(QuestionLanguage.detect("Τι λέει το βιβλίο για the aggregate and the repository?")).isEqualTo("Greek");
        assertThat(QuestionLanguage.detect("この本は the aggregate についてどう説明していますか")).isEqualTo("Japanese");
        assertThat(QuestionLanguage.detect("这本书如何解释聚合根和仓储的关系")).isEqualTo("Chinese");
        assertThat(QuestionLanguage.detect("이 책은 집합체를 어떻게 설명합니까")).isEqualTo("Korean");
        assertThat(QuestionLanguage.detect("מה הספר אומר על ביקורת")).isEqualTo("Hebrew");
    }

    @Test
    void anEnglishQuestionWithAForeignTitleStaysUnnamedOrEnglish() {
        assertThat(QuestionLanguage.detect("What does the book Война и мир say about war and peace in the novel?"))
                .isIn("English", null);
        assertThat(QuestionLanguage.detect("What does Что делать say about the author?")).isIn("English", null);
        assertThat(QuestionLanguage.detect("Explain the chapter on 聚合 in the book and the rest of the ideas"))
                .isNotIn("Chinese", "Japanese");
    }

    @Test
    void oneRealQuestionPerNewLatinLanguageIsNamed() {
        assertThat(QuestionLanguage.detect("Co mówi książka o krytyce innych ludzi i jak jej unikać?"))
                .isEqualTo("Polish");
        assertThat(QuestionLanguage.detect("Jak kniha vysvětluje kořenový agregát a jeho kritiku?")).isEqualTo("Czech");
        assertThat(QuestionLanguage.detect("Kitap agregat kalıbını nasıl açıklıyor ve neden önemli olduğunu söylüyor?"))
                .isEqualTo("Turkish");
        assertThat(QuestionLanguage.detect("Vad säger boken om kritik av andra människor och hur man undviker den?"))
                .isEqualTo("Swedish");
        assertThat(QuestionLanguage.detect("Hvad siger bogen om kritik af andre mennesker, og hvordan undgår man den?"))
                .isEqualTo("Danish");
        assertThat(QuestionLanguage.detect("Hva sier boken om kritikk av andre mennesker, og hvordan unngår man den?"))
                .isEqualTo("Norwegian");
    }

    @Test
    void namesWithMarkingLettersDoNotNameALanguageOnTheirOwn() {
        assertThat(QuestionLanguage.detect("Summarize Łódź Gdańsk Wałęsa Poznań")).isIn("English", null);
        assertThat(QuestionLanguage.detect("Summarize Příliš žluťoučký kůň úpěl ďábelské ódy")).isIn("English", null);
    }

    @Test
    void aQuestionWithAnUnquotedEnglishPhraseIsNeverAnsweredInEnglish() {
        // observed live: the model answered a Turkish question in English because of the English phrase in it
        assertThat(QuestionLanguage.detect("Kitap the aggregate hakkında ne söylüyor, how does it work?"))
                .isNotEqualTo("English").isIn("Turkish", null);
        assertThat(QuestionLanguage.detect("Jak działa the aggregate w Domain-Driven Design?")).isIn("Polish", null);
        assertThat(QuestionLanguage.detect("Jak kniha vysvětluje how to win friends a kritiku?")).isIn("Czech", null);
    }

    @Test
    void closeLanguagesAbstainWhenNoWordTellsThemApart() {
        // Danish and Norwegian words only
        assertThat(QuestionLanguage.detect("Hvordan forklarer forfatteren det, og hvorfor er det ikke det samme?")).isNull();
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
        assertThat(QuestionLanguage.directive(null)).contains("the language of the question's own words")
                .contains("Ignore quoted text").contains("language of the passages").doesNotContain("Language of the answer");
    }
}
