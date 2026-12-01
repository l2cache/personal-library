package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;

/**
 * The owner's runtime switch of a role (stored in {@code user_settings}): calls of the role are requested from the
 * switched vendor and model, clearing it restores the vendor of each file. The stub profile answers every call itself,
 * so the log shows the request ({@code vendor_requested}, {@code model_requested}, source {@code role-switch}); the
 * answering vendor is checked without the stub profile in {@link RoleSwitchResolutionIT}.
 */
@AutoConfigureMockMvc
class RoleSwitchIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;

    @AfterEach
    void clear() {
        jdbc.sql("UPDATE user_settings SET generation_vendor = NULL, generation_model = NULL,"
                + " classification_vendor = NULL, classification_model = NULL").update();
    }

    private void test(String role) throws Exception {
        mvc.perform(post("/api/models/test").contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"" + role + "\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
    }

    private Map<String, Object> lastCall(String role) {
        return jdbc.sql("SELECT vendor_requested, model_requested, parameters ->> 'source' AS source FROM llm_call"
                + " WHERE role = :role AND purpose = 'settings.test-model' ORDER BY started_at DESC LIMIT 1")
                .param("role", role).query().singleRow();
    }

    @Test
    void classificationSwitchedToOpenAiIsRequestedFromOpenAiAndBackFromTypeSafe() throws Exception {
        test("classification");
        assertThat(lastCall("classification")).containsEntry("vendor_requested", "typesafe");

        mvc.perform(put("/api/models/roles/classification").contentType(MediaType.APPLICATION_JSON)
                .content("{\"vendor\":\"openai\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.roleSwitches[0].role").value("classification"))
                .andExpect(jsonPath("$.roleSwitches[0].vendor").value("openai"))
                .andExpect(jsonPath("$.roleSwitches[0].model").value("gpt-6-luna"))
                .andExpect(jsonPath("$.roleSwitches[0].source").value("runtime"))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].requestedVendor").value("openai"))
                .andExpect(jsonPath("$.roleEffects[?(@.role=='classification')].fileVendor").value("typesafe"));
        test("classification");
        assertThat(lastCall("classification")).containsEntry("vendor_requested", "openai")
                .containsEntry("model_requested", "gpt-6-luna");

        mvc.perform(delete("/api/models/roles/classification")).andExpect(status().isOk())
                .andExpect(jsonPath("$.roleSwitches").isEmpty());
        test("classification");
        assertThat(lastCall("classification")).containsEntry("vendor_requested", "typesafe")
                .containsEntry("model_requested", "jev-1.14.0");
    }

    @Test
    void generationSwitchedToOpenAiIsRequestedFromOpenAiAndBackFromAnthropic() throws Exception {
        test("generation");
        assertThat(lastCall("generation")).containsEntry("vendor_requested", "anthropic");

        mvc.perform(put("/api/models/roles/generation").contentType(MediaType.APPLICATION_JSON)
                .content("{\"vendor\":\"openai\",\"model\":\"gpt-5.5\"}")).andExpect(status().isOk());
        test("generation");
        assertThat(lastCall("generation")).containsEntry("vendor_requested", "openai")
                .containsEntry("model_requested", "gpt-5.5");

        mvc.perform(delete("/api/models/roles/generation")).andExpect(status().isOk());
        test("generation");
        assertThat(lastCall("generation")).containsEntry("vendor_requested", "anthropic");
    }

    @Test
    void theSwitchIsStoredAndSurvivesAnotherSettingBeingSaved() throws Exception {
        mvc.perform(put("/api/models/roles/classification").contentType(MediaType.APPLICATION_JSON)
                .content("{\"vendor\":\"openai\"}")).andExpect(status().isOk());
        mvc.perform(put("/api/settings").contentType(MediaType.APPLICATION_JSON).content("{\"language\":\"German\"}"))
                .andExpect(status().isOk());
        mvc.perform(put("/api/settings").contentType(MediaType.APPLICATION_JSON).content("{\"language\":null}"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/models")).andExpect(status().isOk())
                .andExpect(jsonPath("$.roleSwitches[0].vendor").value("openai"));
        assertThat(jdbc.sql("SELECT classification_vendor FROM user_settings WHERE id = 1").query(String.class)
                .single()).isEqualTo("openai");
    }

    @Test
    void impossibleSwitchesAreRefused() throws Exception {
        for (String[] bad : new String[][] {{"classification", "{\"vendor\":\"anthropic\"}"},
                {"generation", "{\"vendor\":\"typesafe\"}"}, {"classification", "{\"vendor\":\"nobody\"}"},
                {"classification", "{\"vendor\":\"openai\",\"model\":\"gpt-5.5\"}"},
                {"embeddings", "{\"vendor\":\"openai\"}"}, {"classification", "{}"}}) {
            mvc.perform(put("/api/models/roles/" + bad[0]).contentType(MediaType.APPLICATION_JSON).content(bad[1]))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("ROLE_SWITCH_INVALID"));
        }
        mvc.perform(get("/api/models")).andExpect(jsonPath("$.roleSwitches").isEmpty());
    }
}
