package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.model.decision.MockVendorServer.Reply;

/** With {@code store-embedding-payloads} on, an embedding row keeps texts and vectors as they were. */
@TestPropertySource(properties = "personal-library.models.raw-capture.store-embedding-payloads=true")
class EmbeddingPayloadsVerbatimTest extends AbstractDecisionContractTest {

    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    JdbcClient jdbc;

    @Test
    void textsAndVectorsAreStoredVerbatim() {
        OPENAI.requests().clear();
        OPENAI.respondWith(r -> Reply.json("{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,"
                + "\"embedding\":[0.5,0.25,0.125]}],\"model\":\"text-embedding-3-small\","
                + "\"usage\":{\"prompt_tokens\":1,\"total_tokens\":1}}"));

        embeddings.embed(EmbeddingGateway.Call.of(List.of("a whole chunk of text"), EmbeddingGateway.Purpose.DOCUMENT,
                CallContext.of("rawgen.embed.verbatim")).withReferences(Arrays.asList("chunk:1")));

        String row = jdbc.sql("SELECT concat(request::text, response::text) FROM llm_call WHERE purpose = "
                + "'rawgen.embed.verbatim'").query(String.class).single();
        assertThat(row).contains("a whole chunk of text").contains("0.5").contains("0.125")
                .doesNotContain("\"ref\"");
    }
}
