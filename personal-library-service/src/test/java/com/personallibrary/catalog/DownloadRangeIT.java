package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class DownloadRangeIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    byte[] pdf;
    String id;
    String sha256;

    @BeforeEach
    void upload() throws Exception {
        pdf = TestPdfFactory.pdf(40, "download-range-" + System.nanoTime());
        String body = mvc.perform(multipart("/api/books")
                        .file(new MockMultipartFile("file", "ranges.pdf", "application/pdf", pdf)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        id = json.readTree(body).get("id").asText();
        sha256 = json.readTree(body).get("sha256").asText();
    }

    @Test
    void fullDownloadIsByteIdentical() throws Exception {
        byte[] body = mvc.perform(get("/api/books/" + id + "/file"))
                .andExpect(status().isOk())
                .andExpect(header().string("Accept-Ranges", "bytes"))
                .andExpect(header().string("ETag", "\"" + sha256 + "\""))
                .andExpect(header().longValue("Content-Length", pdf.length))
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("inline")))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(body).isEqualTo(pdf);
    }

    @Test
    void downloadParameterRequestsAnAttachment() throws Exception {
        mvc.perform(get("/api/books/" + id + "/file").param("download", "true"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.startsWith("attachment"),
                                org.hamcrest.Matchers.containsString("ranges.pdf"))));
    }

    @Test
    void rangeReturnsPartialContentWithTheRequestedBytes() throws Exception {
        byte[] body = mvc.perform(get("/api/books/" + id + "/file").header("Range", "bytes=100-299"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string("Content-Range", "bytes 100-299/" + pdf.length))
                .andExpect(header().longValue("Content-Length", 200))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(body).isEqualTo(Arrays.copyOfRange(pdf, 100, 300));
    }

    @Test
    void openEndedAndSuffixRanges() throws Exception {
        byte[] tail = mvc.perform(get("/api/books/" + id + "/file").header("Range", "bytes=-50"))
                .andExpect(status().isPartialContent())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(tail).isEqualTo(Arrays.copyOfRange(pdf, pdf.length - 50, pdf.length));

        byte[] rest = mvc.perform(get("/api/books/" + id + "/file").header("Range", "bytes=" + (pdf.length - 10) + "-"))
                .andExpect(status().isPartialContent())
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(rest).isEqualTo(Arrays.copyOfRange(pdf, pdf.length - 10, pdf.length));
    }

    @Test
    void unsatisfiableRangeIs416() throws Exception {
        mvc.perform(get("/api/books/" + id + "/file").header("Range", "bytes=" + pdf.length + "-"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string("Content-Range", "bytes */" + pdf.length))
                .andExpect(jsonPath("$.code").value("RANGE_NOT_SATISFIABLE"));
    }

    @Test
    void matchingEtagIs304AndStaleIfRangeFallsBackToFullContent() throws Exception {
        mvc.perform(get("/api/books/" + id + "/file").header("If-None-Match", "\"" + sha256 + "\""))
                .andExpect(status().isNotModified());
        mvc.perform(get("/api/books/" + id + "/file").header("Range", "bytes=0-9").header("If-Range", "\"stale\""))
                .andExpect(status().isOk())
                .andExpect(header().longValue("Content-Length", pdf.length));
    }
}
