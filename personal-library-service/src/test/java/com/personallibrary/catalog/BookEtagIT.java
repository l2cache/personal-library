package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

/**
 * The ETag of a book validates the whole representation (processing changes the status without a new version), while
 * the optimistic-locking version stays the part of the ETag before the dash, which is all that {@code If-Match} checks.
 */
@AutoConfigureMockMvc
class BookEtagIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    ObjectMapper json;

    private String upload() throws Exception {
        var file = new MockMultipartFile("file", "etag.pdf", "application/pdf",
                TestPdfFactory.withText("etag-validator-" + System.nanoTime(), null, null, "x"));
        return json.readTree(mvc.perform(multipart("/api/books").file(file)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asText();
    }

    private String etag(String id) throws Exception {
        return mvc.perform(get("/api/books/" + id)).andReturn().getResponse().getHeader(HttpHeaders.ETAG);
    }

    @Test
    void theEtagChangesWhenOnlyTheStatusChangesAndAConditionalGetIsNotAnsweredWithAStaleCopy() throws Exception {
        String id = upload();
        String before = etag(id);
        mvc.perform(get("/api/books/" + id).header(HttpHeaders.IF_NONE_MATCH, before))
                .andExpect(status().isNotModified());

        jdbc.update("UPDATE book SET indexing_status = 'RUNNING' WHERE id = ?::uuid", id);

        mvc.perform(get("/api/books/" + id).header(HttpHeaders.IF_NONE_MATCH, before)).andExpect(status().isOk())
                .andExpect(jsonPath("$.indexingStatus").value("RUNNING"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-cache"));
        assertThat(etag(id)).isNotEqualTo(before);
    }

    @Test
    void ifMatchChecksOnlyTheVersionSoAStatusChangeNeverCausesAConflict() throws Exception {
        String id = upload();
        String loaded = etag(id);
        jdbc.update("UPDATE book SET indexing_status = 'READY' WHERE id = ?::uuid", id);

        var patched = mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.IF_MATCH, loaded).content("{\"title\": \"After processing\"}"))
                .andExpect(status().isOk()).andReturn().getResponse();

        String version = loaded.replace("\"", "").replaceFirst("-.*$", "");
        assertThat(patched.getHeader(HttpHeaders.ETAG)).isNotEqualTo(loaded).doesNotStartWith("\"" + version + "-");
        // the old ETag is stale now: its version moved on
        mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.IF_MATCH, loaded).content("{\"title\": \"Again\"}"))
                .andExpect(status().isPreconditionFailed());
        // a bare version is accepted as before
        String next = patched.getHeader(HttpHeaders.ETAG).replace("\"", "").replaceFirst("-.*$", "");
        mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.IF_MATCH, "\"" + next + "\"").content("{\"title\": \"Bare\"}"))
                .andExpect(status().isOk());
    }
}
