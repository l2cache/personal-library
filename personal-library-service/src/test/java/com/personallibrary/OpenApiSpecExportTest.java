package com.personallibrary;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Writes the generated OpenAPI document to {@code build/openapi.json}; the UI generates its types from that file.
 */
@AutoConfigureMockMvc
class OpenApiSpecExportTest extends AbstractIntegrationTest {

    static final Path TARGET = Path.of("build", "openapi.json");

    @Autowired
    MockMvc mvc;

    @Test
    void exportsOpenApiJson() throws Exception {
        String json = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Files.createDirectories(TARGET.getParent());
        Files.writeString(TARGET, json, StandardCharsets.UTF_8);
    }
}