package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.personallibrary.AbstractIntegrationTest;

/** The call-log read side: summary view, keyset pagination, filters and the indexes behind them. */
class LlmCallQueriesIT extends AbstractIntegrationTest {

    @Autowired
    GenerationGateway generation;
    @Autowired
    LlmCallQueries queries;
    @Autowired
    JdbcClient jdbc;

    private LlmCallFilter purpose(String purpose) {
        return new LlmCallFilter(purpose, null, null, null, null, null, null, null, null, null, null);
    }

    private UUID ping(String purpose) {
        return generation.complete(PromptCall.of("system/ping", Map.of("word", "pong"), CallContext.of(purpose)))
                .callId();
    }

    @Test
    void pagesWalkTheWholeLogNewestFirstWithoutGapsOrRepeats() {
        List<UUID> written = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            written.add(ping("page.walk"));
        }

        List<UUID> seen = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            LlmCallPage page = queries.list(purpose("page.walk"), cursor, 3);
            page.items().forEach(i -> seen.add(i.id()));
            cursor = page.nextCursor();
            pages++;
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(seen).hasSize(7).doesNotHaveDuplicates();
        List<UUID> newestFirst = new ArrayList<>(written);
        java.util.Collections.reverse(newestFirst);
        assertThat(seen).containsExactlyElementsOf(newestFirst);
    }

    @Test
    void theLastPageHasNoCursorAndAnExactFitDoesNotInventOne() {
        for (int i = 0; i < 4; i++) {
            ping("page.exact");
        }

        LlmCallPage page = queries.list(purpose("page.exact"), null, 4);

        assertThat(page.items()).hasSize(4);
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void aForeignCursorIsRejected() {
        assertThatThrownBy(() -> queries.list(LlmCallFilter.NONE, "not-a-cursor", 10))
                .isInstanceOf(ModelException.class).extracting("code").isEqualTo("CURSOR_INVALID");
    }

    @Test
    void filtersNarrowTheListAndTheDetailHoldsTheBodiesTheListLeavesOut() {
        UUID id = ping("filter.one");
        ping("filter.two");

        LlmCallPage byPurpose = queries.list(purpose("filter.one"), null, 10);
        LlmCallPage byPrompt = queries.list(new LlmCallFilter("filter.two", "system/ping", "generation", "stub", null,
                null, null, null, "SUCCEEDED", null, null), null, 10);
        LlmCallPage none = queries.list(new LlmCallFilter("filter.two", null, null, null, null, null, null, null,
                "ERROR", null, null), null, 10);

        assertThat(byPurpose.items()).extracting(LlmCallSummary::id).containsExactly(id);
        assertThat(byPrompt.items()).hasSize(1);
        assertThat(none.items()).isEmpty();
        LlmCallDetail detail = queries.find(id).orElseThrow();
        assertThat(detail.request()).containsKey("user");
        assertThat(detail.response()).isNotNull();
    }

    @Test
    void everySupportedFilterHasAnIndexThatEndsInTheSortKey() {
        List<String> indexes = jdbc.sql("SELECT indexdef FROM pg_indexes WHERE tablename = 'llm_call'")
                .query(String.class).list();

        for (String column : List.of("purpose", "prompt_id", "role", "vendor", "model", "status", "conversation_id",
                "book_id", "trace_id")) {
            assertThat(indexes).as(column).anyMatch(def -> def.contains("(" + column + ", started_at DESC, id DESC)"));
        }
        assertThat(indexes).anyMatch(def -> def.contains("(started_at DESC, id DESC)"));
    }
}
