package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class CoverEndpointIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    private String upload(byte[] pdf) throws Exception {
        String body = mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "c.pdf",
                        "application/pdf", pdf)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asText();
    }

    private BufferedImage image(String id, String query) throws Exception {
        byte[] png = mvc.perform(get("/api/books/" + id + "/cover" + query)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();
        return ImageIO.read(new ByteArrayInputStream(png));
    }

    @Test
    void coverIsPage1At600PxAndThumbnailAt200Px() throws Exception {
        String id = upload(TestPdfFactory.withText("cover-" + System.nanoTime(), null, null, "A cover page"));

        BufferedImage cover = image(id, "");
        assertThat(cover.getWidth()).isEqualTo(600);
        assertThat(cover.getHeight()).isBetween(770, 790); // US Letter 612 x 792 pt
        assertThat(image(id, "?size=full").getWidth()).isEqualTo(600);
        BufferedImage thumbnail = image(id, "?size=thumb");
        assertThat(thumbnail.getWidth()).isEqualTo(200);
        assertThat(thumbnail.getHeight()).isBetween(255, 265);

        // The page is white with dark text: the rendering is not blank.
        boolean dark = false;
        for (int y = 0; y < cover.getHeight() && !dark; y++) {
            for (int x = 0; x < cover.getWidth(); x++) {
                if ((cover.getRGB(x, y) & 0xFF) < 100) {
                    dark = true;
                    break;
                }
            }
        }
        assertThat(dark).isTrue();

        mvc.perform(get("/api/books/" + id + "/cover")).andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().contentType("image/png"));
    }

    @Test
    void aRotatedFirstPageIsRenderedUpright() throws Exception {
        // A 600 x 200 media box rotated by 90 degrees is a 200 x 600 portrait page.
        String id = upload(TestPdfFactory.rotated("rotated-" + System.nanoTime(), 90));

        BufferedImage cover = image(id, "");
        // 200 x 600 pt is bounded by the height: 400 x 1200 px, never wider than the page's own aspect ratio.
        assertThat(cover.getWidth()).isEqualTo(400);
        assertThat(cover.getHeight()).isEqualTo(1200);
    }

    @Test
    void coverIsServedFromPostgresWhenTheCacheIsEmpty() throws Exception {
        String id = upload(TestPdfFactory.withText("cover-cache-" + System.nanoTime(), null, null, "cache"));
        deleteRecursively(CACHE_DIR);

        assertThat(image(id, "").getWidth()).isEqualTo(600);
    }

    @Test
    void invalidSizeAndUnknownBookAreProblems() throws Exception {
        String id = upload(TestPdfFactory.pdf(1, "cover-bad-" + System.nanoTime()));

        mvc.perform(get("/api/books/" + id + "/cover?size=huge")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COVER_SIZE_INVALID"));
        mvc.perform(get("/api/books/00000000-0000-7000-8000-000000000000/cover")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
    }

    private static void deleteRecursively(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) files.sorted(Comparator.reverseOrder())::iterator) {
                if (!p.equals(dir)) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
