package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.ConversationStore;
import com.personallibrary.conversation.internal.StubTitleGate;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** The findings of the review of step 15: titles, branch settings, field-wise regeneration, the active leaf, the list. */
class ConversationReviewIT extends AbstractTreeIT {

    @Autowired
    ConversationStore store;

    private String title(UUID id) {
        return conversations.get(id).title();
    }

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    // ----- S1, S2: titles

    @Test
    void aTitleGivenWhenTheConversationIsCreatedIsNeverReplaced() throws Exception {
        Conversation c = conversations.create("My quokka notes",
                ConversationFixture.settings(new SourceScope.OneBook(bookA), GroundingMode.LIBRARY_FIRST));

        fixture.ask(c.id(), FIRST);
        // the generated title would be there by now, were it asked for: ask a second, titled conversation to know
        Conversation other = conversation();
        fixture.ask(other.id(), FIRST);
        await().atMost(Duration.ofSeconds(20)).until(() -> title(other.id()).startsWith("About:"));

        assertThat(title(c.id())).isEqualTo("My quokka notes");
        assertThat(jdbc.queryForObject("SELECT title_source FROM conversation WHERE id = ?", String.class, c.id()))
                .isEqualTo("OWNER");
    }

    @Test
    void theAnswerIsCompleteAndTheConversationFreeWhileTheTitleIsStillBeingMade() throws Exception {
        Conversation c = conversation();
        StubTitleGate.close();
        try {
            Asked first = fixture.ask(c.id(), FIRST + " TITLEHOLD");

            // ask() returned: the stream of the answer has ended, though the title call has not
            assertThat(first.answer().status()).isEqualTo(Message.Status.COMPLETE);
            assertThat(first.names()).endsWith("done");
            await().atMost(Duration.ofSeconds(20)).until(() -> StubTitleGate.waiting() == 1);
            assertThat(title(c.id())).startsWith("Where do quokkas");
            // the conversation is not answering: the next question is accepted and answered meanwhile
            assertThat(store.hasStreamingAnswer(c.id())).isFalse();
            Asked second = fixture.ask(c.id(), SECOND);
            assertThat(second.answer().status()).isEqualTo(Message.Status.COMPLETE);
            assertThat(title(c.id())).startsWith("Where do quokkas");

            StubTitleGate.open();
            await().atMost(Duration.ofSeconds(20)).until(() -> title(c.id()).startsWith("About:"));
            assertThat(calls(first.answer().id(), "conversation/title")).isEqualTo(1);
        } finally {
            StubTitleGate.open();
        }
    }

    @Test
    void anAnswerThatFoundNoPassagesDoesNotNameTheConversation() throws Exception {
        // a scope with no usable book: the general answer has no passages
        Conversation c = fixture.conversation(
                ConversationFixture.settings(new SourceScope.OneBook(UUID.randomUUID()), GroundingMode.GENERAL));

        Asked none = fixture.ask(c.id(), "Anything about quokkas at all?");

        assertThat(none.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(passageRows(none.answer().id())).isEmpty();
        // a question with passages in the same conversation would be titled; wait for the one that is
        Conversation withPassages = conversation();
        fixture.ask(withPassages.id(), FIRST);
        await().atMost(Duration.ofSeconds(20)).until(() -> title(withPassages.id()).startsWith("About:"));
        assertThat(calls(none.answer().id(), "conversation/title")).isZero();
        assertThat(title(c.id())).startsWith("Anything about quokkas");
    }

    // ----- S3: follow-ups on a regenerated branch

    @Test
    void aFollowUpAfterARegeneratedAnswerKeepsHowThatAnswerWasMade() {
        Conversation c = conversation(); // library first, neighbours 0, limit 3
        Asked a1 = fixture.ask(c.id(), FIRST);
        Asked again = fixture.regenerate(a1.answer().id(), new RegenerateOverride(GroundingMode.GENERAL, null,
                ConversationFixture.override("{\"limit\":2}").retrieval(), null, null));

        Asked follow = fixture.ask(c.id(), SECOND); // after the active leaf: the regenerated answer

        assertThat(follow.answer().snapshot().grounding()).isEqualTo(GroundingMode.GENERAL);
        assertThat(follow.answer().snapshot().retrieval().limit()).isEqualTo(2);
        assertThat(follow.answer().snapshot().retrieval().neighbours()).isZero();
        // and the one after that: the branch keeps it
        Asked third = fixture.ask(c.id(), "and one more thing about them?");
        assertThat(third.answer().snapshot().grounding()).isEqualTo(GroundingMode.GENERAL);
        assertThat(third.answer().snapshot().retrieval().limit()).isEqualTo(2);
        // the conversation's own settings are untouched
        assertThat(conversations.get(c.id()).settings().grounding()).isEqualTo(GroundingMode.LIBRARY_FIRST);
        assertThat(conversations.get(c.id()).settings().retrieval().limit()).isEqualTo(3);
        // a question of its own settings wins for that question only
        Asked own = fixture.ask(c.id(), "yet another?", ConversationFixture.retrieval("{\"neighbours\":0,\"limit\":1}"),
                null);
        assertThat(own.answer().snapshot().retrieval().limit()).isEqualTo(1);
        assertThat(own.answer().snapshot().grounding()).isEqualTo(GroundingMode.GENERAL);
        // the original branch and a new root are asked with the conversation's settings
        Asked other = fixture.askAfter(c.id(), a1.answer().id(), false, OTHER, null);
        assertThat(other.answer().snapshot().grounding()).isEqualTo(GroundingMode.LIBRARY_FIRST);
        assertThat(other.answer().snapshot().retrieval().limit()).isEqualTo(3);
        Asked root = fixture.askAfter(c.id(), null, true, FIRST, null);
        assertThat(root.answer().snapshot().grounding()).isEqualTo(GroundingMode.LIBRARY_FIRST);
        assertThat(again.answer().snapshot().settings().grounding()).isEqualTo(GroundingMode.GENERAL);
    }

    @Test
    void theScopeOfARegenerationCannotChangeOverHttp() throws Exception {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        String scope = json.writeValueAsString(new SourceScope.OneBook(bookB).document());

        mvc.perform(post("/api/messages/" + a1.answer().id() + "/regenerate").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM).content("{\"settings\":{\"scope\":" + scope + "}}"))
                .andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code")
                        .value("SCOPE_NOT_REGENERABLE"));
        assertThat(tree(c.id()).siblings(a1.answer().id())).hasSize(1);
    }

    // ----- S4: field by field

    @Test
    void aRegenerationChangesOnlyTheFieldsItNames() throws Exception {
        Conversation c = conversation(new SourceScope.OneBook(bookA), "{\"neighbours\":0,\"limit\":3,\"mode\":\"VECTOR\"}");
        Asked a1 = fixture.ask(c.id(), FIRST);

        MvcResult started = mvc.perform(post("/api/messages/" + a1.answer().id() + "/regenerate")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"settings\":{\"retrieval\":{\"limit\":2}}}")).andExpect(request().asyncStarted())
                .andReturn();
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());

        MessageTree tree = tree(c.id());
        Message again = tree.siblings(a1.answer().id()).get(1);
        assertThat(again.snapshot().retrieval().limit()).isEqualTo(2);
        assertThat(again.snapshot().retrieval().neighbours()).isZero();
        assertThat(again.snapshot().retrieval().mode().name()).isEqualTo("VECTOR");
        assertThat(again.snapshot().retrieval().perBookMin()).isLessThanOrEqualTo(2);
    }

    @Test
    void theRelevanceFilterOfAnAnswerIsWrittenOutSoAnotherGroundingDoesNotMoveItBehindTheOwnersBack() {
        Conversation c = fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(bookA),
                GroundingMode.STRICT_LIBRARY, null, "{\"neighbours\":0,\"limit\":3}", null));
        // a question of its own: the relevance decisions are cached by question and passage, and another test must still
        // find its own decisions made, not these
        Asked a1 = fixture.ask(c.id(), FIRST + " Relevance case " + System.nanoTime());
        assertThat(a1.answer().snapshot().settings().relevanceFilter()).isTrue();

        Asked again = fixture.regenerate(a1.answer().id(), ConversationFixture.override(GroundingMode.GENERAL));

        // the conversation leaves the filter to its grounding mode; the answers keep what they were made with
        assertThat(conversations.get(c.id()).settings().relevanceFilter()).isNull();
        assertThat(again.answer().snapshot().settings().relevanceFilter()).isTrue();
        assertThat(again.answer().snapshot().retrieval().relevance().enabled())
                .isEqualTo(a1.answer().snapshot().retrieval().relevance().enabled());
        // the owner can still turn it off
        Asked off = fixture.regenerate(a1.answer().id(),
                new RegenerateOverride(GroundingMode.GENERAL, null, null, false, null));
        assertThat(off.answer().snapshot().settings().relevanceFilter()).isFalse();
        assertThat(off.answer().snapshot().retrieval().relevance().enabled()).isFalse();
    }

    // ----- N4, N5: the active leaf

    @Test
    void aFailedRegenerationNeverHidesTheAnswerThatWasGood() {
        Conversation c = conversation();
        fixture.ask(c.id(), FIRST);
        // a follow-up completes in library-first mode; made again in general mode, the stub refuses to answer it
        Asked follow = fixture.ask(c.id(), SECOND + " GENFAIL");
        assertThat(follow.answer().status()).isEqualTo(Message.Status.COMPLETE);

        Asked again = fixture.regenerate(follow.answer().id(), ConversationFixture.override(GroundingMode.GENERAL));

        assertThat(again.answer().status()).isEqualTo(Message.Status.FAILED);
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(follow.answer().id());
        // while the failed one is still a version of that answer, to look at
        assertThat(tree(c.id()).siblings(again.answer().id())).hasSize(2);
    }

    @Test
    void aFailedFirstAttemptAtANewQuestionStaysOnThePathAndAnAnswerInProgressIsOnItFromTheStart() {
        Conversation c = conversation();
        Asked first = fixture.ask(c.id(), FIRST);
        Asked failed = fixture.ask(c.id(), SECOND + " GENFAIL",
                new ConversationSettings(null, null, GroundingMode.GENERAL, null, null, null), null);
        assertThat(failed.answer().status()).isEqualTo(Message.Status.FAILED);
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(failed.answer().id());

        // it can be tried again: a regeneration of the failed answer is another version under the same question
        Asked retry = fixture.regenerate(failed.answer().id(), ConversationFixture.override(GroundingMode.LIBRARY_FIRST));
        assertThat(retry.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(retry.answer().id());

        // an answer that is being written is on the path before it ends, so that a restart that interrupts it leaves it
        // there, marked as failed, instead of beside the path
        AnswerService.Pending pending = answers.start(new AnswerService.Ask(c.id(), null, "A third question?", null,
                null));
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(pending.answerId());
        assertThat(store.failInterrupted()).isGreaterThanOrEqualTo(1);
        Message interrupted = store.findMessage(pending.answerId()).orElseThrow();
        assertThat(interrupted.status()).isEqualTo(Message.Status.FAILED);
        assertThat(interrupted.errorCode()).isEqualTo("INTERRUPTED");
        assertThat(conversations.get(c.id()).activeLeafId()).isEqualTo(interrupted.id());
        assertThat(tree(c.id()).path(conversations.get(c.id()).activeLeafId())).extracting(Message::id)
                .contains(first.answer().id(), interrupted.id());
    }

    // ----- N1, N2, N7: the list

    @Test
    void theSearchDoesNotSeeCitationMarkersOrTagsAndTheSnippetShowsNone() throws Exception {
        Conversation c = conversation();
        Asked a = fixture.ask(c.id(), FIRST);
        assertThat(a.answer().content()).contains("[P1]");

        // a marker alone is not a word of any answer
        JsonNode byMarker = body(mvc.perform(get("/api/conversations?q=[P1]")).andExpect(status().isOk()).andReturn())
                .get("items");
        assertThat(byMarker.valueStream().map(i -> i.get("id").asText())).doesNotContain(c.id().toString());

        // the words are found, and the snippet around them has no marker
        JsonNode found = body(mvc.perform(get("/api/conversations?q=According to")).andExpect(status().isOk())
                .andReturn()).get("items");
        JsonNode item = found.valueStream().filter(i -> i.get("id").asText().equals(c.id().toString())).findFirst()
                .orElseThrow();
        assertThat(item.get("snippet").asText()).contains("According to").doesNotContain("[P").doesNotContain("<gk>");
        assertThat(item.get("snippet").asText().length()).isLessThanOrEqualTo(202 + 2);
        assertThat(item.get("lastQuestion").asText()).isEqualTo(FIRST);
    }

    @Test
    void theSearchDoesNotSeeTheApplicationTagsOfAnAnswerEither() throws Exception {
        Conversation c = conversation();
        Asked a = fixture.ask(c.id(), FIRST);
        jdbc.update("UPDATE message SET content = ? WHERE id = ?",
                "The books state the rule [P1]. <app>Zebrafishing suits your zzqx problem.</app> <APP>Again.</APP>",
                a.answer().id());

        JsonNode byTag = body(mvc.perform(get("/api/conversations?q=app")).andExpect(status().isOk()).andReturn())
                .get("items");
        assertThat(byTag.valueStream().map(i -> i.get("id").asText())).doesNotContain(c.id().toString());

        JsonNode found = body(mvc.perform(get("/api/conversations?q=Zebrafishing")).andExpect(status().isOk())
                .andReturn()).get("items");
        JsonNode item = found.valueStream().filter(i -> i.get("id").asText().equals(c.id().toString())).findFirst()
                .orElseThrow();
        assertThat(item.get("snippet").asText()).contains("Zebrafishing suits your zzqx problem.")
                .doesNotContain("<app>").doesNotContain("</app>").doesNotContain("<APP>").doesNotContain("[P");
    }

    @Test
    void theListSaysWhenThereAreMoreConversationsThanItShows() throws Exception {
        assertThat(body(mvc.perform(get("/api/conversations")).andReturn()).get("more").asBoolean()).isFalse();
        jdbc.update("""
                INSERT INTO conversation (id, title, title_source, settings)
                SELECT gen_random_uuid(), 'bulk ' || g, 'OWNER', '{}'::jsonb FROM generate_series(1, 205) g""");
        try {
            JsonNode list = body(mvc.perform(get("/api/conversations")).andReturn());
            assertThat(list.get("items")).hasSize(200);
            assertThat(list.get("more").asBoolean()).isTrue();
        } finally {
            jdbc.update("DELETE FROM conversation WHERE title LIKE 'bulk %'");
        }
        assertThat(body(mvc.perform(get("/api/conversations")).andReturn()).get("more").asBoolean()).isFalse();
    }

    @Test
    void aMessageThatIsNotAnAnswerCannotBeMadeAgain() {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        assertThatThrownBy(() -> fixture.regenerate(a1.answer().parentId(), null))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("MESSAGE_NOT_AN_ANSWER"));
    }
}
