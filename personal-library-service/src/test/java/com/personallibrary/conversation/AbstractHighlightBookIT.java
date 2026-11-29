package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.UploadRequests;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.SourceScope;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** A book with a real two-page PDF whose first sentence runs over the page break, its text and a seeded chunk. */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
abstract class AbstractHighlightBookIT extends AbstractIntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;
    @Autowired
    ConversationService conversations;
    @Autowired
    AnswerService answers;
    @Autowired
    com.personallibrary.processing.internal.PdfTextExtractor extractor;

    @Autowired
    com.personallibrary.conversation.internal.ConversationStore store;

    ConversationFixture fixture;
    UUID book;
    String page1;
    String page2;

    static final String QUESTION = "How does the aggregate root guard the consistency boundary?";
    /** Two pages of two lines; the first sentence runs over the page break. */
    static final String[][] LINES = {
            {"The aggregate root guards the consistency boundary of", "the aggregate and keeps every invariant true while the"},
            {"sentence continues here on the next page.", "A different closing sentence follows after it."}};

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        byte[] pdf = pdf();
        String title = "Highlight Book " + System.nanoTime();
        String metadata = json.writeValueAsString(java.util.Map.of("title", title, "authors", List.of("Hana Highlight"),
                "tags", List.of()));
        String body = mvc.perform(multipart("/api/books").file(UploadRequests.file("book.pdf", pdf))
                        .file(UploadRequests.metadata(metadata)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        book = UUID.fromString(json.readTree(body).get("id").asText());
        Path file = Files.createTempFile("hl", ".pdf");
        Files.write(file, pdf);
        List<String> texts = new ArrayList<>();
        extractor.extract(file, () -> { }, page -> texts.add(page.text()));
        page1 = texts.get(0);
        page2 = texts.get(1);
        assertThat(page1).isEqualTo(LINES[0][0] + "\n" + LINES[0][1]);
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1, page1 + "\n" + page2)));
        jdbc.update("UPDATE chunk SET page_start = 1, page_end = 2 WHERE book_id = ?", book);
        insertPages(1, page1, page2);
    }

    void insertPages(long generation, String first, String second) {
        int split = first.codePointCount(0, first.length());
        jdbc.update("""
                INSERT INTO book_page (book_id, generation, page_no, label_source, text, char_start, char_end)
                VALUES (?, ?, 1, 'NONE', ?, 0, ?), (?, ?, 2, 'NONE', ?, ?, ?)""", book, generation, first, split, book,
                generation, second, split + 1, split + 1 + second.codePointCount(0, second.length()));
    }

    private static byte[] pdf() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (String[] lines : LINES) {
                PDPage page = new PDPage(new PDRectangle(612, 792));
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    float y = 700;
                    for (String line : lines) {
                        content.beginText();
                        content.setFont(font, 14);
                        content.newLineAtOffset(72, y);
                        content.showText(line);
                        content.endText();
                        y -= 20;
                    }
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    Citation cite() {
        Asked asked = fixture.ask(fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.STRICT_LIBRARY, null, null, false)).id(), QUESTION);
        return asked.done().citations().get(0);
    }

    JsonNode read(UUID citation) throws Exception {
        return fixture.library.get("/api/citations/" + citation);
    }

    String stored(UUID citation) {
        return jdbc.queryForObject("SELECT highlight::text FROM citation WHERE id = ?", String.class, citation);
    }

    static void deleteCache() throws IOException {
        if (Files.exists(CACHE_DIR)) {
            try (var paths = Files.walk(CACHE_DIR)) {
                for (Path p : paths.sorted(java.util.Comparator.reverseOrder()).filter(p -> !p.equals(CACHE_DIR)).toList()) {
                    Files.deleteIfExists(p);
                }
            }
        }
    }
}
