package com.personallibrary.catalog;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.TestPdfFactory;
import tools.jackson.databind.ObjectMapper;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@AutoConfigureMockMvc
class BookPatchIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;

    private String uploadIdentifiedByStub() throws Exception {
        String body = mvc.perform(multipart("/api/books").file(new MockMultipartFile("file", "Patch Me.pdf",
                        "application/pdf", TestPdfFactory.pdf(2, "patch-" + System.nanoTime()))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("id").asText();
    }

    private org.springframework.test.web.servlet.ResultActions patchBook(String id, String body) throws Exception {
        return mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void correctedFieldsBecomeUserAndTheOthersKeepTheirProvenance() throws Exception {
        String id = uploadIdentifiedByStub();

        patchBook(id, """
                {"title": "Corrected Title", "authors": ["Real Author", "Second Author"],
                 "publicationYear": 2003, "isbn": "9780321125217", "tags": ["Architecture", "DDD"]}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Corrected Title"))
                .andExpect(jsonPath("$.sources.TITLE").value("USER"))
                .andExpect(jsonPath("$.authors[0].name").value("Real Author"))
                .andExpect(jsonPath("$.authors[1].name").value("Second Author"))
                .andExpect(jsonPath("$.sources.AUTHORS").value("USER"))
                .andExpect(jsonPath("$.publicationYear").value(2003))
                .andExpect(jsonPath("$.sources.YEAR").value("USER"))
                .andExpect(jsonPath("$.isbn").value("9780321125217"))
                .andExpect(jsonPath("$.publisher").value("Stub Press"))
                .andExpect(jsonPath("$.sources.PUBLISHER").value("MODEL"))
                .andExpect(jsonPath("$.tags.length()").value(2));

        // Clearing: empty text clears an optional field, year 0 clears the year, empty tags clear the user tags.
        patchBook(id, """
                {"publisher": "", "publicationYear": 0, "tags": []}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publisher").doesNotExist())
                .andExpect(jsonPath("$.sources.PUBLISHER").doesNotExist())
                .andExpect(jsonPath("$.publicationYear").doesNotExist())
                .andExpect(jsonPath("$.title").value("Corrected Title"))
                .andExpect(jsonPath("$.tags.length()").value(0));
    }

    @Test
    void invalidCorrectionsAreRejected() throws Exception {
        String id = uploadIdentifiedByStub();

        patchBook(id, "{\"title\": \"  \"}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BOOK_INVALID_METADATA"));
        patchBook("00000000-0000-7000-8000-000000000000", "{\"title\": \"x\"}").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
    }
}
