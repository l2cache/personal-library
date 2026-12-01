package com.personallibrary.model;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.personallibrary.AbstractIntegrationTest;

/**
 * Without the stub profile (placeholder keys, no call is made): a classification switch to OpenAI makes OpenAI
 * {@code gpt-6-luna} the answering vendor of decisions although the files request TypeSafe; clearing it restores
 * TypeSafe. Same for generation.
 */
@AutoConfigureMockMvc
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@TestPropertySource(properties = {
        "personal-library.vendors.anthropic.api-key=placeholder-a",
        "personal-library.vendors.openai.api-key=placeholder-o",
        "personal-library.vendors.typesafe.api-key=placeholder-t",
        "personal-library.vendors.voyage.api-key=placeholder-v" })
class RoleSwitchResolutionIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcClient jdbc;

    @AfterEach
    void clear() {
        jdbc.sql("UPDATE user_settings SET generation_vendor = NULL, generation_model = NULL,"
                + " classification_vendor = NULL, classification_model = NULL").update();
    }

    @Test
    void classificationIsAnsweredByTypeSafeThenOpenAiThenTypeSafeAgain() throws Exception {
        String role = "$.roleEffects[?(@.role=='classification')]";
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/models"))
                .andExpect(jsonPath(role + ".vendor").value("typesafe"))
                .andExpect(jsonPath(role + ".model").value("jev-1.14.0"))
                .andExpect(jsonPath(role + ".substituted").value(false));

        mvc.perform(put("/api/models/roles/classification").contentType(MediaType.APPLICATION_JSON)
                .content("{\"vendor\":\"openai\"}")).andExpect(status().isOk())
                .andExpect(jsonPath(role + ".fileVendor").value("typesafe"))
                .andExpect(jsonPath(role + ".requestedVendor").value("openai"))
                .andExpect(jsonPath(role + ".vendor").value("openai"))
                .andExpect(jsonPath(role + ".model").value("gpt-6-luna"))
                .andExpect(jsonPath(role + ".switchSource").value("runtime"))
                .andExpect(jsonPath(role + ".substituted").value(false));

        mvc.perform(delete("/api/models/roles/classification")).andExpect(status().isOk())
                .andExpect(jsonPath(role + ".vendor").value("typesafe"))
                .andExpect(jsonPath(role + ".switchVendor").value(org.hamcrest.Matchers.contains((Object) null)));
    }

    @Test
    void generationIsAnsweredByAnthropicThenOpenAiThenAnthropicAgain() throws Exception {
        String role = "$.roleEffects[?(@.role=='generation')]";
        mvc.perform(put("/api/models/roles/generation").contentType(MediaType.APPLICATION_JSON)
                .content("{\"vendor\":\"openai\"}")).andExpect(status().isOk())
                .andExpect(jsonPath(role + ".vendor").value("openai"))
                .andExpect(jsonPath(role + ".model").value("gpt-5.5"));
        mvc.perform(delete("/api/models/roles/generation")).andExpect(status().isOk())
                .andExpect(jsonPath(role + ".vendor").value("anthropic"));
    }
}
