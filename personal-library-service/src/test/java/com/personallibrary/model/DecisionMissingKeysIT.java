package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;

/** No decision key at all: startup works, Settings shows the substitution, a decision fails visibly and is logged. */
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@TestPropertySource(properties = {
        "personal-library.vendors.anthropic.api-key=",
        "personal-library.vendors.openai.api-key=",
        "personal-library.vendors.typesafe.api-key=",
        "personal-library.vendors.voyage.api-key=" })
class DecisionMissingKeysIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;

    @Test
    void overviewShowsTypeSafeWithoutKeyAndItsSubstitutionInEffect() throws Exception {
        mvc.perform(get("/api/models")).andExpect(status().isOk())
                .andExpect(jsonPath("$.vendors[?(@.key=='typesafe')].credentialsPresent").value(false))
                .andExpect(jsonPath("$.vendors[?(@.key=='typesafe')].roles[0].role").value("classification"))
                .andExpect(jsonPath("$.vendors[?(@.key=='typesafe')].roles[0].available").value(false))
                .andExpect(jsonPath("$.substitutions[?(@.vendor=='typesafe')].substituteVendor").value("openai"))
                .andExpect(jsonPath("$.substitutions[?(@.vendor=='typesafe')].substituteModel").value("gpt-6-luna"))
                .andExpect(jsonPath("$.substitutions[?(@.vendor=='typesafe')].active").value(true))
                .andExpect(jsonPath("$.models[?(@.model=='jev-1.14.0')].roles[0]").value("classification"));
    }

    @Test
    void aDecisionTestWithoutAnyKeyExplainsAndIsLogged() throws Exception {
        mvc.perform(post("/api/models/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"classification\",\"vendor\":\"typesafe\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.errorCode").value("MODEL_VENDOR_UNAVAILABLE"));

        var row = jdbc.sql("SELECT status, error, vendor_requested, mode FROM llm_call WHERE role = 'classification' "
                + "AND purpose = 'settings.test-model' ORDER BY started_at DESC LIMIT 1").query().singleRow();
        assertThat(row).containsEntry("status", "ERROR").containsEntry("vendor_requested", "typesafe")
                .containsEntry("mode", "DECISION");
        assertThat((String) row.get("error")).startsWith("MODEL_VENDOR_UNAVAILABLE");
    }
}
