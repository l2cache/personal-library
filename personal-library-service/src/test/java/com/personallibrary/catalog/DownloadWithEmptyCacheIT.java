package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class DownloadWithEmptyCacheIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    @Test
    void downloadAndRangeWorkAfterTheCacheDirectoryIsDeleted() throws Exception {
        byte[] pdf = TestPdfFactory.pdf(12, "empty-cache-it");
        String body = mvc.perform(multipart("/api/books")
                        .file(new MockMultipartFile("file", "cache.pdf", "application/pdf", pdf)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(body).get("id").asText();
        assertThat(CACHE_DIR.resolve("pdf")).as("upload materialised a local copy").isDirectory();

        deleteRecursively(CACHE_DIR);
        assertThat(CACHE_DIR).doesNotExist();

        assertThat(mvc.perform(get("/api/books/" + id + "/file")).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsByteArray()).isEqualTo(pdf);
        mvc.perform(get("/api/books/" + id + "/file").header("Range", "bytes=0-9"))
                .andExpect(status().isPartialContent());
    }

    private static void deleteRecursively(Path root) throws IOException {
        try (Stream<Path> paths = Files.walk(root)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
