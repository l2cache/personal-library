package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.SummaryReader;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The summary of a chapter cites the passages of that chapter and no other; a part without a stored summary is sampled. */
class SummaryIntentIT extends AbstractIntentIT {

    @Autowired
    SummaryReader reader;
    @Autowired
    ScopeResolver scopes;

    @BeforeEach
    void summaries() {
        jdbc.update("DELETE FROM section_summary WHERE book_id = ?", builders);
        jdbc.update("DELETE FROM summary_gap WHERE book_id = ?", builders);
    }

    @Test
    void aChapterSummaryCitesChunksOfThatChapterOnly() {
        List<UUID> own = chunksOf(0);
        // the stored summary of chapter 1 names a chunk of chapter 2 as well: the scope keeps it out
        summarise(0, "Chapter 1 explains that the aggregate root guards the boundary.",
                List.of(own.get(0), own.get(1), chunksOf(1).get(0)));
        summarise(1, "Chapter 2 explains repositories.", chunksOf(1));

        Asked asked = ask(conversation(chapter(0)).id(), "Summarise this chapter", Intent.SUMMARIZE, null, false);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().intent()).isEqualTo(Intent.SUMMARIZE);
        assertThat(asked.answer().intentSource()).isEqualTo("USER");
        assertThat(asked.answer().snapshot().intent()).isEqualTo(Intent.SUMMARIZE);
        assertThat(asked.done().citations()).isNotEmpty();
        Set<UUID> cited = new HashSet<>();
        asked.done().citations().forEach(c -> cited.add(c.chunkId()));
        assertThat(own).containsAll(cited);
        assertThat(asked.done().citations()).allSatisfy(c -> assertThat(c.title()).startsWith("Builders"));
        assertThat(jdbc.queryForList("SELECT chunk_id FROM message_passage WHERE message_id = ?", UUID.class,
                asked.answer().id())).isNotEmpty().isSubsetOf(own);
        assertThat(asked.answer().snapshot().promptVersions()).containsKey("answer/summarize");
    }

    @Test
    void aPartWithoutAStoredSummaryIsReadFromASampleOfItsPassages() {
        Asked asked = ask(conversation(chapter(2)).id(), "Summarise this chapter", Intent.SUMMARIZE, null, false);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.done().citations()).isNotEmpty();
        assertThat(asked.done().citations()).allSatisfy(c -> assertThat(chunksOf(2)).contains(c.chunkId()));
    }

    @Test
    void aSummaryThatOpensWithARemarkAboutItsPassagesIsStoredWithoutIt() {
        summarise(0, "Roots.", chunksOf(0));

        Asked plain = ask(conversation(new SourceScope.OneBook(builders)).id(), "Summarise the book", Intent.SUMMARIZE,
                null, false);
        Asked remark = ask(conversation(new SourceScope.OneBook(builders)).id(), "Summarise the book PREAMBLE",
                Intent.SUMMARIZE, null, false);

        // the stub opens the second answer with "Using only the passages available,"; the check drops it
        assertThat(remark.done().content()).doesNotContain("Using only the passages").startsWith("In summary");
        assertThat(remark.done().content()).isEqualTo(plain.done().content());
        assertThat(remark.answer().content()).doesNotContain("passages available");
    }

    @Test
    void aWholeBookIsSummarisedFromItsSummaries() {
        summarise(0, "Roots.", chunksOf(0));
        summarise(1, "Repositories.", chunksOf(1));

        Asked asked = ask(conversation(new SourceScope.OneBook(builders)).id(), "Summarise the book",
                Intent.SUMMARIZE, null, false);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.done().citations()).isNotEmpty();
        assertThat(asked.done().citations()).allSatisfy(c -> assertThat(c.bookId()).isEqualTo(builders));
    }

    @Test
    void aScopeOfSeveralBooksCannotBeSummarisedAndNothingIsStored() {
        Conversation conversation = conversation(new SourceScope.SelectedBooks(List.of(builders, garden)));

        assertThatThrownBy(() -> ask(conversation.id(), "Summarise", Intent.SUMMARIZE, null, false))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.code()).isEqualTo("INTENT_SCOPE_UNSUPPORTED"));
        assertThat(store.messages(conversation.id())).isEmpty();
    }

    @Test
    void aChapterThatIsAGapIsReadFromASampleAndTheReadingNamesIt() {
        gap(2);

        var reading = reader.read(scopes.resolve(chapter(2)));
        Asked asked = ask(conversation(chapter(2)).id(), "Summarise this chapter", Intent.SUMMARIZE, null, false);

        assertThat(reading.sampled()).isTrue();
        assertThat(reading.gaps()).containsExactly("Chapter 3");
        assertThat(reading.passages()).isNotEmpty().allSatisfy(p -> assertThat(chunksOf(2)).contains(p.chunkId()));
        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.done().citations()).isNotEmpty()
                .allSatisfy(c -> assertThat(chunksOf(2)).contains(c.chunkId()));
    }

    @Test
    void aWholeBookWithAGapReadsSomePassagesOfTheGapBesideTheSummariesOfTheRest() {
        summarise(0, "Roots.", chunksOf(0));
        summarise(1, "Repositories.", chunksOf(1));
        gap(2);

        var reading = reader.read(scopes.resolve(new SourceScope.OneBook(builders)));

        assertThat(reading.sampled()).isFalse();
        assertThat(reading.gaps()).containsExactly("Chapter 3");
        assertThat(reading.passages().stream().map(p -> p.chunkId()).toList()).containsAnyElementsOf(chunksOf(2));
        assertThat(reading.passages().stream().map(p -> p.chunkId()).toList()).containsAnyElementsOf(chunksOf(0));
    }

    @Test
    void theRepairOfASampledSummaryKeepsWhatIsSummarisedAndThatItIsASample() {
        gap(2);

        Asked asked = ask(conversation(chapter(2)).id(), "Summarise this chapter UNMARKED REPAIRECHO", Intent.SUMMARIZE,
                null, false);

        assertThat(asked.answer().report().support().repaired()).isTrue();
        assertThat(asked.answer().content()).contains("What is summarised = the chapter").contains("Chapter 3")
                .contains("Parts that could not be summarised = Chapter 3").contains("a sample of it");
    }

    @Test
    void aWholePartSummaryIsToldItsExtentAndTheLanguageOfTheQuestionAsData() {
        summarise(0, "Roots.", chunksOf(0));
        summarise(1, "Repositories.", chunksOf(1));
        summarise(2, "Factories.", chunksOf(2));

        Asked asked = ask(conversation(new SourceScope.OneBook(builders)).id(), "Summarise this book.",
                Intent.SUMMARIZE, null, false);

        String system = jdbc.queryForObject("SELECT request->>'system' FROM llm_call WHERE message_id = ? AND"
                + " prompt_id = 'answer/summarize' ORDER BY started_at DESC LIMIT 1", String.class,
                asked.answer().id());
        assertThat(system).contains("THE EXTENT OF THE PART").contains("never write that the passages cover only some")
                .contains("Language of the answer: English");
        // a sample is the one reading that says so
        jdbc.update("DELETE FROM section_summary WHERE book_id = ?", builders);
        Asked sampled = ask(conversation(new SourceScope.OneBook(builders)).id(), "Fasse dieses Buch zusammen.",
                Intent.SUMMARIZE, null, false);
        String sampledSystem = jdbc.queryForObject("SELECT request->>'system' FROM llm_call WHERE message_id = ? AND"
                + " prompt_id = 'answer/summarize' ORDER BY started_at DESC LIMIT 1", String.class,
                sampled.answer().id());
        assertThat(sampledSystem).doesNotContain("THE EXTENT OF THE PART").contains("Language of the answer: German");
    }

    @Test
    void aBookWithMoreChaptersThanTheCapShowsAnEvenSpreadAndTheReportAndThePromptSayHowMany() throws Exception {
        UUID big = fixture.library.upload("Big " + System.nanoTime(), List.of("Carl Author"), List.of());
        var seeded = fixture.seeder.seed(big, 1, false, true, IntStream.rangeClosed(1, 60).mapToObj(i -> sec(
                "Chapter " + i + " Topic", Kind.CHAPTER, -1, "Chapter " + i + " says one distinct thing about topic " + i
                        + " in plain words.")).toList());
        for (int i = 0; i < 60; i++) {
            long[] range = seeded.sectionRanges().get(i);
            String chunk = null;
            for (int c = 0; c < seeded.chunkIds().size(); c++) {
                if (seeded.chunkSections().get(c) == i) {
                    chunk = seeded.chunkIds().get(c).toString();
                }
            }
            jdbc.update("""
                    INSERT INTO section_summary (id, book_id, level, top, section_id, ordinal, title, heading_path,
                        char_start, char_end, text_generation, summary, supporting_chunk_ids, input_hash)
                    VALUES (?, ?, 'LEAF', true, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS uuid[]), 'test')""",
                    com.personallibrary.shared.UuidV7.generate(), big, seeded.sectionIds().get(i), i,
                    "Chapter " + (i + 1) + " Topic", "Chapter " + (i + 1) + " Topic", range[0], range[1],
                    seeded.generation(), "Summary of chapter " + (i + 1) + ".", "{" + chunk + "}");
        }

        Asked asked = ask(conversation(new SourceScope.OneBook(big)).id(), "Summarise this book.", Intent.SUMMARIZE,
                null, false);

        assertThat(asked.answer().report().summaryScope()).isEqualTo(new AnswerReport.SummaryScope(40, 60));
        String system = jdbc.queryForObject("SELECT request->>'system' FROM llm_call WHERE message_id = ? AND"
                + " prompt_id = 'answer/summarize' ORDER BY started_at DESC LIMIT 1", String.class, asked.answer().id());
        String user = jdbc.queryForObject("SELECT request->>'user' FROM llm_call WHERE message_id = ? AND"
                + " prompt_id = 'answer/summarize' ORDER BY started_at DESC LIMIT 1", String.class, asked.answer().id());
        assertThat(system).contains("Only 40 of the 60 summaries").contains("make no remark about it")
                .doesNotContain("there are passages for every summary");
        assertThat(user).contains("Chapter 1 Topic").contains("Chapter 59 Topic");
        assertThat(user).as("an even spread, not the first forty").doesNotContain("Chapter 60 Topic: Summary of chapter 60")
                .contains("Chapter 40 Topic");
        // a book whose summaries all fit says nothing of the kind
        summarise(0, "Roots.", chunksOf(0));
        Asked small = ask(conversation(new SourceScope.OneBook(builders)).id(), "Summarise this book.", Intent.SUMMARIZE,
                null, false);
        assertThat(small.answer().report().summaryScope()).isNull();
    }

    @Test
    void aQuestionInAnUnlistedLanguageIsNotToldALanguageButToWriteInTheLanguageOfItsOwnWords() {
        summarise(0, "Roots.", chunksOf(0));

        Asked asked = ask(conversation(new SourceScope.OneBook(builders)).id(),
                "لخص هذا الكتاب \"Domain-Driven Design and the aggregate\".", Intent.SUMMARIZE, null, false);

        String system = jdbc.queryForObject("SELECT request->>'system' FROM llm_call WHERE message_id = ? AND"
                + " prompt_id = 'answer/summarize' ORDER BY started_at DESC LIMIT 1", String.class, asked.answer().id());
        assertThat(system).contains("the language of the question's own words").contains("Ignore quoted text")
                .doesNotContain("Language of the answer:");
    }

    @Test
    void aSummaryWithStoredSummariesIsNotPresentedAsASample() {
        summarise(0, "Roots.", chunksOf(0));
        summarise(1, "Repositories.", chunksOf(1));
        summarise(2, "Factories.", chunksOf(2));

        var reading = reader.read(scopes.resolve(new SourceScope.OneBook(builders)));
        Asked asked = ask(conversation(new SourceScope.OneBook(builders)).id(), "Summarise the book UNMARKED REPAIRECHO",
                Intent.SUMMARIZE, null, false);

        assertThat(asked.answer().content()).contains("answerLanguage = Language of the answer: English");
        assertThat(reading.sampled()).isFalse();
        assertThat(reading.gaps()).isEmpty();
        assertThat(reading.summaries()).hasSize(3);
        assertThat(asked.answer().content()).contains("What is summarised = the whole book")
                .doesNotContain("a sample of it").doesNotContain("Parts that could not be summarised");
        // with no stored summary at all it really is a sample
        var sampled = reader.read(scopes.resolve(chapter(2)));
        assertThat(sampled.sampled()).isFalse(); // chapter 3 has a stored summary here
        jdbc.update("DELETE FROM section_summary WHERE book_id = ?", builders);
        assertThat(reader.read(scopes.resolve(chapter(2))).sampled()).isTrue();
    }
}
