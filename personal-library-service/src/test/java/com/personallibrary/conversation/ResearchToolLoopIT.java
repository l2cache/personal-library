package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.AnswerComposer;
import com.personallibrary.conversation.internal.ResearchTools;
import com.personallibrary.processing.SectionTree.Kind;
import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationTool;
import com.personallibrary.processing.SectionService;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.retrieval.ScopeResolver;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The research tools: what the scripted model asks for is answered inside the scope of the question; whatever is outside
 * is refused in the text of the result; every passage a tool returned carries a label and can be cited.
 */
class ResearchToolLoopIT extends AbstractIntentIT {

    @Autowired
    ScopeResolver scopes;
    @Autowired
    PassageRetriever retriever;
    @Autowired
    SectionService sectionService;
    @Autowired
    AnswerComposer composer;

    private Map<String, Function<String, String>> tools(SourceScope scope, ResearchTools[] holder) {
        ScopeResolution resolution = scopes.resolve(scope);
        ResearchTools tools = new ResearchTools(resolution, retriever, sectionService, RetrievalSettings.defaults(),
                CallContext.of("test"));
        holder[0] = tools;
        return tools.tools().stream().collect(Collectors.toMap(GenerationTool::name, GenerationTool::handler));
    }

    @Test
    void theScriptedLoopAnswersInsideTheScopeAndRefusesWhatIsOutside() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        Asked asked = ask(c.id(), "How does the aggregate guard its boundary? RESEARCHOUT", Intent.RESEARCH, null, false);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(asked.answer().intent()).isEqualTo(Intent.RESEARCH);
        assertThat(asked.answer().content()).contains("Requests outside the scope that were refused: 3 [P");
        assertThat(asked.done().citations()).isNotEmpty();
        assertThat(asked.done().citations()).allSatisfy(ci -> assertThat(ci.bookId()).isEqualTo(builders));
        // every citation names a passage the tools returned, stored with its label
        List<String> labels = jdbc.queryForList("SELECT label FROM message_passage WHERE message_id = ?", String.class,
                asked.answer().id());
        assertThat(labels).isNotEmpty().containsAll(asked.done().citations().stream().map(Citation::label).toList());
        assertThat(asked.of(AnswerEvent.Status.class)).extracting(AnswerEvent.Status::phase).contains("RESEARCHING");
        assertThat(AnswerService.RESEARCH_ROUNDS).isEqualTo(8);
    }

    @Test
    void aBookOutsideTheScopeHasNoHandleAndASectionNobodyListedCannotBeRead() {
        ResearchTools[] holder = new ResearchTools[1];
        Map<String, Function<String, String>> t = tools(new SourceScope.OneBook(builders), holder);

        String books = t.get("get_outline").apply("{}");
        assertThat(books).contains("B1").contains("Builders").doesNotContain("Gartenbuch");
        assertThat(t.get("get_outline").apply("{\"book\":\"B2\"}")).startsWith("Error:");
        assertThat(t.get("search_passages").apply("{\"query\":\"Tomaten\",\"book\":\"B2\"}")).startsWith("Error:");
        assertThat(t.get("read_passage").apply("{\"section\":\"S1\"}")).startsWith("Error:");
        assertThat(t.get("read_passage").apply("not json")).startsWith("Error:");
        assertThat(t.get("search_passages").apply("{}")).startsWith("Error:");
        assertThat(holder[0].passages()).isEmpty();

        String outline = t.get("get_outline").apply("{\"book\":\"B1\"}");
        assertThat(outline).contains("S1").contains("Chapter 1 Roots").contains("Chapter 3 Factories");
        String read = t.get("read_passage").apply("{\"section\":\"S2\"}");
        assertThat(read).contains("[P1]").contains("repository");
        assertThat(holder[0].passages()).hasSize(2).allSatisfy(p -> assertThat(p.passage().book().id()).isEqualTo(builders));
        // the same chunk keeps its label when it is returned again
        assertThat(t.get("read_passage").apply("{\"section\":\"S2\"}")).contains("[P1]").doesNotContain("[P3]");
        assertThat(holder[0].passages()).hasSize(2);
        assertThat(holder[0].refused()).isEqualTo(5);
    }

    @Test
    void aSectionScopeShowsAndReadsOnlyThatSection() {
        ResearchTools[] holder = new ResearchTools[1];
        Map<String, Function<String, String>> t = tools(chapter(1), holder);

        String outline = t.get("get_outline").apply("{\"book\":\"B1\"}");
        assertThat(outline).contains("Chapter 2 Repositories").doesNotContain("Chapter 1").doesNotContain("Chapter 3");
        String found = t.get("search_passages").apply("{\"query\":\"aggregate root invariants factory\"}");
        assertThat(found).doesNotContain("factory builds").doesNotContain("guards the consistency");
        assertThat(holder[0].passages()).allSatisfy(p -> assertThat(chunksOf(1)).contains(p.passage().chunkId()));
    }

    @Test
    void toolCallsAreBoundedAndTheAnswerRecordsThatItStoppedAtTheLimit() {
        ResearchTools[] holder = new ResearchTools[1];
        Map<String, Function<String, String>> t = tools(new SourceScope.OneBook(builders), holder);

        for (int i = 0; i < ResearchTools.MAX_TOOL_CALLS; i++) {
            assertThat(t.get("get_outline").apply("{}")).startsWith("Books in scope");
        }
        assertThat(holder[0].stoppedAtLimit()).isFalse();
        assertThat(t.get("get_outline").apply("{}")).startsWith("Error:").contains("tool calls");
        assertThat(t.get("search_passages").apply("{\"query\":\"aggregate\"}")).startsWith("Error:");

        assertThat(holder[0].calls()).isEqualTo(ResearchTools.MAX_TOOL_CALLS);
        assertThat(holder[0].refused()).isEqualTo(2);
        assertThat(holder[0].stoppedAtLimit()).isTrue();
        assertThat(holder[0].passages()).isEmpty();
    }

    @Test
    void anAnswerThatAskedForMoreThanTheBudgetStoresThatItStoppedAtTheLimit() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        Asked asked = ask(c.id(), "How does the aggregate guard its boundary? RESEARCHLOOP", Intent.RESEARCH, null, false);

        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        MessageSnapshot.Research research = asked.answer().snapshot().research();
        assertThat(research.stoppedAtLimit()).isTrue();
        assertThat(research.callBudget()).isEqualTo(ResearchTools.MAX_TOOL_CALLS);
        assertThat(research.toolCalls()).isEqualTo(ResearchTools.MAX_TOOL_CALLS);
        assertThat(research.refused()).isGreaterThan(0);
        // the stored message says it again when the conversation is read
        Message stored = store.messages(c.id()).stream().filter(m -> m.id().equals(asked.answer().id())).findFirst().get();
        assertThat(stored.snapshot().research().stoppedAtLimit()).isTrue();
    }

    @Test
    void anAnswerThatStayedWithinTheBudgetRecordsItsCallsAndNoLimit() {
        Conversation c = conversation(new SourceScope.OneBook(builders));

        Asked asked = ask(c.id(), "How does the aggregate guard its boundary?", Intent.RESEARCH, null, false);

        MessageSnapshot.Research research = asked.answer().snapshot().research();
        assertThat(research.stoppedAtLimit()).isFalse();
        assertThat(research.toolCalls()).isBetween(3, ResearchTools.MAX_TOOL_CALLS);
    }

    @Test
    void aPassageThatWasOnlySearchedIsShownShortAndTheCheckIsGivenNoMoreThanWasShown() throws Exception {
        UUID book = fixture.library.upload("Long passage " + System.nanoTime(), List.of("Carl Long"), List.of());
        String head = "zebraquartz opens the chapter with its first claim. ";
        String text = head + "Filler sentence about nothing in particular. ".repeat(100) + "The tail says TAILMARKERCLAIM.";
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Chapter 1 Long", Kind.CHAPTER, -1, text)));
        ResearchTools[] holder = new ResearchTools[1];
        Map<String, Function<String, String>> t = tools(new SourceScope.OneBook(book), holder);

        String searched = t.get("search_passages").apply("{\"query\":\"zebraquartz\"}");

        assertThat(searched).contains("[P1]").contains("zebraquartz").doesNotContain("TAILMARKERCLAIM");
        assertThat(holder[0].passages().get(0).shownChars()).isEqualTo(ResearchTools.SEARCH_PASSAGE_CHARS);
        assertThat(shownToTheCheck(holder[0])).doesNotContain("TAILMARKERCLAIM");

        t.get("get_outline").apply("{}");
        String outline = t.get("get_outline").apply("{\"book\":\"B1\"}");
        String handle = outline.lines().filter(l -> l.contains("Chapter 1 Long")).findFirst().get().split("\s+")[0];
        String read = t.get("read_passage").apply("{\"section\":\"" + handle + "\"}");

        assertThat(read).contains("[P1]").contains("TAILMARKERCLAIM"); // the same label, now shown whole
        assertThat(holder[0].passages()).hasSize(1);
        assertThat(holder[0].passages().get(0).shownChars()).isEqualTo(ResearchTools.READ_PASSAGE_CHARS);
        assertThat(shownToTheCheck(holder[0])).contains("TAILMARKERCLAIM");
    }

    /** The text of the passages in the variables the answer is generated and checked with. */
    @SuppressWarnings("unchecked")
    private String shownToTheCheck(ResearchTools tools) {
        Map<String, Object> variables = composer.variables("q", tools.passages(), List.of(), GroundingMode.STRICT_LIBRARY,
                false);
        return ((List<Map<String, Object>>) variables.get("passages")).stream().map(p -> (String) p.get("text"))
                .collect(Collectors.joining(" "));
    }
}
