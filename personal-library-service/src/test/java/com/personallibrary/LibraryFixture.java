package com.personallibrary;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Drives the API in integration tests: uploads books with supplied metadata (no model call) and reads pages. */
public final class LibraryFixture {

    private final MockMvc mvc;
    private final ObjectMapper json;

    public LibraryFixture(MockMvc mvc, ObjectMapper json) {
        this.mvc = mvc;
        this.json = json;
    }

    /** Uploads a book whose title and authors are supplied, so it is catalog-ready at once. */
    public UUID upload(String title, List<String> authors, List<String> tags) throws Exception {
        String metadata = json.writeValueAsString(java.util.Map.of("title", title, "authors", authors, "tags", tags));
        String body = mvc.perform(multipart("/api/books")
                        .file(UploadRequests.file("book.pdf", TestPdfFactory.pdf(2, title + System.nanoTime())))
                        .file(UploadRequests.metadata(metadata)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return UUID.fromString(json.readTree(body).get("id").asText());
    }

    public UUID upload(String title, String author) throws Exception {
        return upload(title, List.of(author), List.of());
    }

    public void patchBook(UUID id, String body) throws Exception {
        mvc.perform(patch("/api/books/" + id).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    public JsonNode post(String url, String body, int expectedStatus) throws Exception {
        var result = mvc.perform(MockMvcRequestBuilders.post(url).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return result.isEmpty() ? null : json.readTree(result);
    }

    public JsonNode patchJson(String url, String body, int expectedStatus) throws Exception {
        var result = mvc.perform(patch(url).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return result.isEmpty() ? null : json.readTree(result);
    }

    public JsonNode patchTag(UUID tagId, String body) throws Exception {
        return patchJson("/api/tags/" + tagId, body, 200);
    }

    public JsonNode put(String url, String body, int expectedStatus) throws Exception {
        var result = mvc.perform(MockMvcRequestBuilders.put(url).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expectedStatus)).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return result.isEmpty() ? null : json.readTree(result);
    }

    public JsonNode delete(String url, int expectedStatus) throws Exception {
        var result = mvc.perform(MockMvcRequestBuilders.delete(url)).andExpect(status().is(expectedStatus)).andReturn()
                .getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        return result.isEmpty() ? null : json.readTree(result);
    }

    public JsonNode get(String url) throws Exception {
        return json.readTree(mvc.perform(MockMvcRequestBuilders.get(url)).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    /**
     * The titles of the books that match the text (sent as a parameter, so any character is taken literally) on every
     * page, page size 2.
     */
    public List<String> titlesFor(String text, String sort) throws Exception {
        List<String> titles = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var request = MockMvcRequestBuilders.get("/api/books").param("limit", "2").param("sort", sort);
            if (text != null) {
                request.param("q", text);
            }
            if (cursor != null) {
                request.param("cursor", cursor);
            }
            JsonNode page = json.readTree(mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
            page.get("items").forEach(item -> titles.add(item.get("title").asText()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
        } while (cursor != null && ++pages < 200);
        return titles;
    }

    /** The titles of the books on every page of {@code GET /api/books?query}, page size 2. */
    public List<String> titles(String query) throws Exception {
        List<String> titles = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            JsonNode page = get("/api/books?limit=2&" + query + (cursor == null ? "" : "&cursor=" + cursor));
            page.get("items").forEach(item -> titles.add(item.get("title").asText()));
            cursor = page.get("nextCursor").isNull() ? null : page.get("nextCursor").asText();
        } while (cursor != null && ++pages < 200);
        return titles;
    }
}
