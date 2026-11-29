package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import com.personallibrary.conversation.ConversationFixture.Asked;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/** The conversation list (search, order, rename, delete), titles, selecting a path and regenerating over HTTP. */
class ConversationHistoryApiIT extends AbstractTreeIT {

    private JsonNode body(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode list(String query) throws Exception {
        return body(mvc.perform(get("/api/conversations" + query)).andExpect(status().isOk()).andReturn()).get("items");
    }

    private List<String> ids(JsonNode items) {
        return items.valueStream().map(i -> i.get("id").asText()).toList();
    }

    @Test
    void theFirstCompleteAnswerNamesTheConversationAndARenameIsNeverReplaced() throws Exception {
        Conversation c = conversation();
        assertThat(c.title()).isNull();

        Asked first = fixture.ask(c.id(), FIRST);
        // titled by the model after the answer (the stub: "About:" and the first words of the question)
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20))
                .until(() -> "About: Where do quokkas hop across mudflats".equals(conversations.get(c.id()).title()));
        assertThat(calls(first.answer().id(), "conversation/title")).isEqualTo(1);
        // later answers do not title it again
        Asked second = fixture.ask(c.id(), SECOND);
        assertThat(conversations.get(c.id()).title()).isEqualTo("About: Where do quokkas hop across mudflats");
        assertThat(calls(second.answer().id(), "conversation/title")).isZero();

        // a conversation the owner renamed before its first answer completed keeps the name
        Conversation named = conversation();
        mvc.perform(patch("/api/conversations/" + named.id()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"  My   quokkas \"}")).andExpect(status().isOk());
        fixture.ask(named.id(), FIRST);
        assertThat(conversations.get(named.id()).title()).isEqualTo("My quokkas");

        // a title that cannot be made leaves the one cut from the question
        Conversation failing = conversation();
        Asked failed = fixture.ask(failing.id(), FIRST + " TITLEFAIL");
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20))
                .until(() -> calls(failed.answer().id(), "conversation/title") == 1);
        assertThat(conversations.get(failing.id()).title()).startsWith("Where do quokkas hop across mudflats");
    }

    @Test
    void theListIsSearchedAndOrdered() throws Exception {
        String needle = "zebrafinch" + System.nanoTime();
        Conversation older = conversation();
        fixture.ask(older.id(), "What do " + needle + " eat near lighthouses?");
        Conversation newer = conversation();
        fixture.ask(newer.id(), FIRST);
        mvc.perform(patch("/api/conversations/" + older.id()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"title\":\"AAA " + needle + " birds\"}")).andExpect(status().isOk());

        // a search finds the title and the words of any question or answer, and says where
        JsonNode found = list("?q=" + needle.toUpperCase());
        assertThat(ids(found)).containsExactly(older.id().toString());
        assertThat(found.get(0).get("snippet").asText()).containsIgnoringCase(needle);
        assertThat(found.get(0).get("lastQuestion").asText()).contains(needle);
        assertThat(ids(list("?q=" + needle + "nothing"))).isEmpty();
        // % and _ are ordinary characters
        assertThat(ids(list("?q=%25"))).doesNotContain(older.id().toString(), newer.id().toString());

        // the other branch is searched too
        Asked a1 = fixture.ask(newer.id(), "second branch question " + needle + "x");
        fixture.askAfter(newer.id(), null, true, "a root branch about " + needle + "y", null);
        assertThat(ids(list("?q=" + needle + "y"))).containsExactly(newer.id().toString());
        assertThat(a1.answer().id()).isNotNull();

        // orders
        List<String> recent = ids(list("?order=RECENT"));
        assertThat(recent.indexOf(newer.id().toString())).isLessThan(recent.indexOf(older.id().toString()));
        List<String> created = ids(list("?order=CREATED"));
        assertThat(created.indexOf(newer.id().toString())).isLessThan(created.indexOf(older.id().toString()));
        List<String> titles = ids(list("?order=TITLE"));
        assertThat(titles.indexOf(older.id().toString())).isLessThan(titles.indexOf(newer.id().toString()));
        mvc.perform(get("/api/conversations?order=NOPE")).andExpect(status().isBadRequest());
    }

    @Test
    void renameAndDeleteRemoveTheWholeTree() throws Exception {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        fixture.regenerate(a1.answer().id(), null);

        mvc.perform(delete("/api/conversations/" + c.id())).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM message WHERE conversation_id = ?", Integer.class, c.id()))
                .isZero();
        mvc.perform(get("/api/conversations/" + c.id())).andExpect(status().isNotFound());
    }

    @Test
    void selectingAPathOverHttpMovesTheActiveLeaf() throws Exception {
        Conversation c = conversation();
        Asked a1 = fixture.ask(c.id(), FIRST);
        Asked a2 = fixture.ask(c.id(), SECOND);
        Asked a3 = fixture.askAfter(c.id(), a1.answer().id(), false, OTHER, null);

        JsonNode moved = body(mvc.perform(put("/api/conversations/" + c.id() + "/active-leaf")
                .contentType(MediaType.APPLICATION_JSON).content("{\"messageId\":\"" + a2.answer().parentId() + "\"}"))
                .andExpect(status().isOk()).andReturn());

        assertThat(moved.get("activeLeafId").asText()).isEqualTo(a2.answer().id().toString());
        JsonNode detail = body(mvc.perform(get("/api/conversations/" + c.id())).andReturn());
        assertThat(detail.get("conversation").get("activeLeafId").asText()).isEqualTo(a2.answer().id().toString());
        assertThat(detail.get("messages")).hasSize(6);
        mvc.perform(put("/api/conversations/" + c.id() + "/active-leaf").contentType(MediaType.APPLICATION_JSON)
                .content("{\"messageId\":\"" + UUID.randomUUID() + "\"}")).andExpect(status().isNotFound());
        assertThat(a3.answer().id()).isNotNull();
    }

    @Test
    void regeneratingOverHttpStreamsAnotherAnswerAndStoresItNextToTheFirst() throws Exception {
        Conversation c = conversation();
        Asked first = fixture.ask(c.id(), FIRST);

        MvcResult started = mvc.perform(post("/api/messages/" + first.answer().id() + "/regenerate")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                .content("{\"settings\":{\"retrieval\":{\"limit\":2,\"neighbours\":0}}}"))
                .andExpect(request().asyncStarted()).andReturn();
        started.getAsyncResult(60_000);
        MvcResult finished = mvc.perform(asyncDispatch(started)).andExpect(status().isOk()).andReturn();

        String stream = finished.getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<String> names = stream.lines().filter(l -> l.startsWith("event:")).map(l -> l.substring(6).strip()).toList();
        assertThat(names.get(0)).isEqualTo("message");
        assertThat(names).endsWith("done");
        JsonNode detail = body(mvc.perform(get("/api/conversations/" + c.id())).andReturn());
        assertThat(detail.get("messages")).hasSize(3);
        JsonNode again = detail.get("messages").get(2);
        assertThat(again.get("message").get("parentId").asText()).isEqualTo(first.answer().parentId().toString());
        assertThat(again.get("message").get("snapshot").get("regeneratedFrom").asText())
                .isEqualTo(first.answer().id().toString());
        assertThat(again.get("message").get("snapshot").get("retrieval").get("limit").asInt()).isEqualTo(2);
        assertThat(again.get("passages")).hasSize(2);
        assertThat(detail.get("messages").get(1).get("passages")).hasSize(3);

        mvc.perform(post("/api/messages/" + first.answer().parentId() + "/regenerate")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/messages/" + UUID.randomUUID() + "/regenerate")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNotFound());
    }
}
