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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;

/** The real (non-stub) profile without any API key: the application starts and reports what is unavailable. */
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@TestPropertySource(properties = {
        "personal-library.vendors.anthropic.api-key=",
        "personal-library.vendors.openai.api-key=" })
class MissingKeysStartupIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;

    @Test
    void startsAndReportsVendorsWithoutCredentialsAsUnavailable() throws Exception {
        mvc.perform(get("/api/models")).andExpect(status().isOk())
                .andExpect(jsonPath("$.profile").value("default"))
                .andExpect(jsonPath("$.vendors[?(@.key=='anthropic')].credentialsPresent").value(false))
                .andExpect(jsonPath("$.vendors[?(@.key=='anthropic')].roles[0].available").value(false))
                .andExpect(jsonPath("$.vendors[?(@.key=='openai')].credentialsPresent").value(false))
                .andExpect(jsonPath("$.vendors[?(@.key=='stub')].credentialsPresent").value(true))
                .andExpect(jsonPath("$.substitutions[?(@.vendor=='anthropic')].active").value(true))
                .andExpect(jsonPath("$.models[?(@.model=='claude-opus-5-5')].supportsTemperature").value(false));
    }

    @Test
    void aTestCallExplainsWhyNothingCanAnswer() throws Exception {
        mvc.perform(post("/api/models/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"vendor\":\"anthropic\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.errorCode").value("MODEL_VENDOR_UNAVAILABLE"));

        // the refused call is in the log with the reason, although no vendor was reached
        var row = jdbc.sql("SELECT status, error, vendor_requested FROM llm_call WHERE purpose = 'settings.test-model'"
                + " AND status = 'ERROR' ORDER BY started_at DESC LIMIT 1").query().singleRow();
        assertThat(row).containsEntry("vendor_requested", "anthropic");
        assertThat((String) row.get("error")).startsWith("MODEL_VENDOR_UNAVAILABLE");
    }

    @Test
    void anOtherwiseUnavailableVendorIsReplacedByTheStubOnlyWhenRequestedExplicitly() throws Exception {
        mvc.perform(post("/api/models/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"vendor\":\"stub\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.vendor").value("stub"))
                .andExpect(jsonPath("$.text").value("pong"));
    }
}
