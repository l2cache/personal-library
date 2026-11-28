package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;

/** Settings "Test model" for the classification role runs the ping decision and logs a DECISION row. */
@AutoConfigureMockMvc
class DecisionTestEndpointIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;

    @Test
    void classificationTestRunsThePingDecisionOnTheStubAndReportsTheRequestedVendor() throws Exception {
        mvc.perform(post("/api/models/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"classification\",\"vendor\":\"typesafe\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.vendorRequested").value("typesafe"))
                .andExpect(jsonPath("$.modelRequested").value("jev-1.14.0")).andExpect(jsonPath("$.vendor").value("stub"))
                .andExpect(jsonPath("$.promptVersion").value(1))
                .andExpect(jsonPath("$.text").value(org.hamcrest.Matchers.containsString("billing:")))
                .andExpect(jsonPath("$.callId").isNotEmpty());

        var row = jdbc.sql("SELECT mode, role, prompt_id FROM llm_call WHERE purpose = 'settings.test-model' "
                + "AND role = 'classification' ORDER BY started_at DESC LIMIT 1").query().singleRow();
        assertThat(row).containsEntry("mode", "DECISION").containsEntry("prompt_id", "system/ping-decision");
    }

    @Test
    void embeddingsCannotBeTested() throws Exception {
        mvc.perform(post("/api/models/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"embeddings\"}")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MODEL_TEST_UNSUPPORTED"));
    }
}
