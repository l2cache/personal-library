package com.personallibrary.system;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class SystemInfoIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Test
    void reportsPgvectorVersionOfTheContainer() throws Exception {
        mvc.perform(get("/api/system/info"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pgvectorVersion").value("0.8.7"))
                .andExpect(jsonPath("$.databaseVersion").value(org.hamcrest.Matchers.matchesPattern("18\\.\\d+")))
                .andExpect(jsonPath("$.applicationName").value("personal-library-service"))
                .andExpect(jsonPath("$.modelProfile").value("stub"));
    }

    @Test
    void unknownApiPathIsProblemJson() throws Exception {
        mvc.perform(get("/api/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }
}