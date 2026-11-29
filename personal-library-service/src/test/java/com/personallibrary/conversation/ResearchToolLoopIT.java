package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.ResearchTools;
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
}
