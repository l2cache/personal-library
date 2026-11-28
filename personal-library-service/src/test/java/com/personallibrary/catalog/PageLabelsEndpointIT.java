package com.personallibrary.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import com.personallibrary.TestPdfFactory.LabelRange;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class PageLabelsEndpointIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    private String upload(byte[] pdf) throws Exception {
        String body = mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "b.pdf",
                        "application/pdf", pdf)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asText();
    }

    @Test
    void romanThenArabicLabelsAreReturnedPerPdfPage() throws Exception {
        String id = upload(TestPdfFactory.withRomanThenArabicLabels(3, 2, "labels-" + System.nanoTime()));

        mvc.perform(get("/api/books/" + id + "/pages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("PDF_PAGE_LABELS"))
                .andExpect(jsonPath("$.labels.length()").value(5))
                .andExpect(jsonPath("$.labels[0]").value("i"))
                .andExpect(jsonPath("$.labels[2]").value("iii"))
                .andExpect(jsonPath("$.labels[3]").value("1"))
                .andExpect(jsonPath("$.labels[4]").value("2"));
    }

    @Test
    void pdfWithoutLabelsHasSourceNoneAndNullLabels() throws Exception {
        String id = upload(TestPdfFactory.pdf(3, "no-labels-" + System.nanoTime()));

        mvc.perform(get("/api/books/" + id + "/pages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("NONE"))
                .andExpect(jsonPath("$.labels.length()").value(3))
                .andExpect(jsonPath("$.labels[0]").doesNotExist());
    }

    @Test
    void prefixStartOffsetAndAlphaStylesAreApplied() throws Exception {
        String id = upload(TestPdfFactory.withPageLabels(7, "styles-" + System.nanoTime(),
                new LabelRange(0, LabelRange.LETTERS_UPPER, null, 1),
                new LabelRange(2, LabelRange.DECIMAL, "A-", 5),
                new LabelRange(4, LabelRange.LETTERS_LOWER, null, 3),
                new LabelRange(6, null, "Plate", 1)));

        mvc.perform(get("/api/books/" + id + "/pages"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("PDF_PAGE_LABELS"))
                .andExpect(jsonPath("$.labels[0]").value("A"))
                .andExpect(jsonPath("$.labels[1]").value("B"))
                .andExpect(jsonPath("$.labels[2]").value("A-5"))
                .andExpect(jsonPath("$.labels[3]").value("A-6"))
                .andExpect(jsonPath("$.labels[4]").value("c"))
                .andExpect(jsonPath("$.labels[5]").value("d"))
                .andExpect(jsonPath("$.labels[6]").value("Plate"));
    }

    @Test
    void malformedLabelTreesYieldSourceNoneInsteadOfAnError() throws Exception {
        for (byte[] pdf : new byte[][] {TestPdfFactory.withCyclicPageLabels("cyclic-" + System.nanoTime()),
                TestPdfFactory.withGarbagePageLabels("garbage-" + System.nanoTime())}) {
            String id = upload(pdf);
            mvc.perform(get("/api/books/" + id + "/pages"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.source").value("NONE"))
                    .andExpect(jsonPath("$.labels[0]").doesNotExist());
        }
    }

    @Test
    void unknownBookIs404() throws Exception {
        mvc.perform(get("/api/books/" + UUID.randomUUID() + "/pages"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
    }
}
