package com.personallibrary.processing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.model.EmbeddingGateway;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * With no key at all no embedding model can be resolved: the stored active space stays and is shown as one that cannot
 * be called, instead of an error.
 */
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@TestPropertySource(properties = {
        "personal-library.vendors.anthropic.api-key=",
        "personal-library.vendors.openai.api-key=",
        "personal-library.vendors.typesafe.api-key=",
        "personal-library.vendors.voyage.api-key=" })
class EmbeddingSpacesNoModelIT extends AbstractIntegrationTest {

    private static final String VOYAGE = "voyage/voyage-4";

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingSpaces spaces;

    @AfterEach
    void backToTheStub() {
        jdbc.update("UPDATE embedding_space SET status = 'INACTIVE', fell_back_from = NULL WHERE status <> 'INACTIVE'");
        jdbc.update("UPDATE embedding_space SET status = 'ACTIVE' WHERE key = 'stub/stub'");
    }

    private void voyageIsActive() {
        spaces.register(new EmbeddingGateway.ModelInfo("voyage", "voyage-4", 1024, "voyage", "voyage-4"));
        jdbc.update("UPDATE embedding_space SET status = 'INACTIVE' WHERE status <> 'INACTIVE'");
        jdbc.update("UPDATE embedding_space SET status = 'ACTIVE' WHERE key = ?", VOYAGE);
    }

    @Test
    void withNoResolvableEmbeddingModelTheStoredSpaceIsShownWithTheReason() throws Exception {
        voyageIsActive();

        assertThat(spaces.active().key()).isEqualTo(VOYAGE);

        mvc.perform(get("/api/embedding-spaces")).andExpect(status().isOk())
                .andExpect(jsonPath("$.activeKey").value(VOYAGE))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + VOYAGE + "')].callable").value(false))
                .andExpect(jsonPath("$.spaces[?(@.key=='" + VOYAGE + "')].status").value("ACTIVE"));
    }
}
