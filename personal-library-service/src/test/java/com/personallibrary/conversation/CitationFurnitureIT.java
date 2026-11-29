package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;
import com.personallibrary.UploadRequests;
import com.personallibrary.catalog.ExcerptPolicy;
import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.AnswerComposer;
import com.personallibrary.conversation.internal.CitationHighlighter;
import com.personallibrary.conversation.internal.ParsedAnswer;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.HighlightService.HighlightPage;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.internal.PdfTextExtractor;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalSettings;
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

/**
 * Pages with a running header and footer ("Summary 21" ... "21"): the chunk text leaves them out, the book's text keeps
 * them. A citation must count in the book's text: the range starts after the header, runs over the page break (the next
 * page's header inside it) and the rectangles cover exactly the cited words, without the furniture lines.
 */
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CitationFurnitureIT extends AbstractIntegrationTest {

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
    PdfTextExtractor extractor;
    @Autowired
    PassageRetriever retriever;
    @Autowired
    AnswerComposer composer;
    @Autowired
    CitationHighlighter highlighter;
    @Autowired
    com.personallibrary.conversation.internal.ConversationStore store;

    ConversationFixture fixture;
    UUID book;
    String raw;
    static final PDType1Font FONT = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    static final String[][] PAGES = {
            {"Summary 21", "The aggregate root guards the consistency", "boundary of the aggregate and keeps every",
                    "invariant true while the repository hides", "21"},
            {"Summary 22", "persistence details from the domain model.", "A second unrelated sentence follows here.",
                    "Closing remark of the page ends here.", "22"}};
    static final String SENTENCE_ONE = "The aggregate root guards the consistency\nboundary of the aggregate and keeps every"
            + "\ninvariant true while the repository hides\n21\nSummary 22\npersistence details from the domain model.";
    static final String SENTENCE_TWO = "A second unrelated sentence follows here.";
    static final String QUESTION = "How does the aggregate root guard the consistency boundary?";

    @BeforeAll
    void seed() throws Exception {
        fixture = new ConversationFixture(mvc, json, jdbc, embeddings, spaces, progress, conversations, answers);
        byte[] pdf = pdf();
        String title = "Furniture Book " + System.nanoTime();
        String metadata = json.writeValueAsString(Map.of("title", title, "authors", List.of("Fay Furniture"),
                "tags", List.of()));
        String body = mvc.perform(multipart("/api/books").file(UploadRequests.file("book.pdf", pdf))
                        .file(UploadRequests.metadata(metadata)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        book = UUID.fromString(json.readTree(body).get("id").asText());
        Path file = Files.createTempFile("furniture", ".pdf");
        Files.write(file, pdf);
        List<String> texts = new ArrayList<>();
        extractor.extract(file, () -> { }, page -> texts.add(page.text()));
        raw = texts.get(0) + "\n" + texts.get(1);
        assertThat(raw).isEqualTo(String.join("\n", PAGES[0]) + "\n" + String.join("\n", PAGES[1]));
        // the chunk text has no furniture; the chunk's offsets are those of the book's text, furniture counted
        String chunk = "The aggregate root guards the consistency\nboundary of the aggregate and keeps every\n"
                + "invariant true while the repository hides\npersistence details from the domain model.\n"
                + "A second unrelated sentence follows here.\nClosing remark of the page ends here.";
        fixture.seeder.seed(book, 1, false, true, List.of(sec("Aggregates", Kind.CHAPTER, -1, chunk)));
        int length = raw.codePointCount(0, raw.length());
        jdbc.update("UPDATE chunk SET char_start = 0, core_start = 0, char_end = ?, page_start = 1, page_end = 2 "
                + "WHERE book_id = ?", length, book);
        int split = texts.get(0).codePointCount(0, texts.get(0).length());
        jdbc.update("""
                INSERT INTO book_page (book_id, generation, page_no, printed_label, label_source, text, char_start, char_end)
                VALUES (?, 1, 1, '21', 'HEADER_FOOTER', ?, 0, ?), (?, 1, 2, '22', 'HEADER_FOOTER', ?, ?, ?)""", book,
                texts.get(0), split, book, texts.get(1), split + 1, length);
    }

    private static byte[] pdf() throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String[] lines : PAGES) {
                PDPage page = new PDPage(new PDRectangle(612, 792));
                document.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(document, page)) {
                    float y = 740;
                    for (int i = 0; i < lines.length; i++) {
                        float lineY = i == lines.length - 1 ? 40 : y;
                        content.beginText();
                        content.setFont(FONT, 14);
                        content.newLineAtOffset(72, lineY);
                        content.showText(lines[i]);
                        content.endText();
                        y -= 24;
                    }
                }
            }
            document.save(out);
            return out.toByteArray();
        }
    }

    private static double widthOf(String text) throws IOException {
        return FONT.getStringWidth(text) / 1000.0 * 14 / 612.0;
    }

    private Asked ask() {
        return fixture.ask(fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(book),
                GroundingMode.STRICT_LIBRARY, null, null, false)).id(), QUESTION);
    }

    private int cp(int utf16) {
        return raw.codePointCount(0, utf16);
    }

    @Test
    void aSpanAfterTheHeaderOverThePageBreakIsCountedInTheBooksText() throws Exception {
        Citation citation = ask().done().citations().get(0);

        int start = raw.indexOf("The aggregate root");
        int end = raw.indexOf("domain model.") + "domain model.".length();
        assertThat(citation.charStart()).isEqualTo(cp(start)).isEqualTo(11L); // after "Summary 21\n", not at 0
        assertThat(citation.charEnd()).isEqualTo(cp(end));
        assertThat(raw.substring(start, end)).isEqualTo(SENTENCE_ONE);
        assertThat(citation.pdfPage()).isEqualTo(1);
        assertThat(citation.pdfPageEnd()).isEqualTo(2);
        assertThat(citation.excerpt()).isEqualTo("The aggregate root guards the consistency boundary of the aggregate and keeps "
                + "every invariant true while the repository hides persistence details from the domain model.");

        CitationHighlight highlight = citation.highlight();
        assertThat(highlight.status()).isEqualTo(CitationHighlight.Status.LOCATED);
        assertThat(highlight.partial()).isFalse();
        assertThat(highlight.pages()).extracting(HighlightPage::page).containsExactly(1, 2);
        // three body lines on the first page (not the header), and on the second only the line the span ends in
        // (not the header "Summary 22" that stands inside the range)
        assertThat(highlight.pages().get(0).rects()).hasSize(3);
        assertThat(highlight.pages().get(1).rects()).hasSize(1);
        var last = highlight.pages().get(1).rects().get(0);
        assertThat(last.width()).isCloseTo(widthOf("persistence details from the domain model."),
                org.assertj.core.data.Offset.offset(0.01));
        assertThat(last.x()).isCloseTo(72.0 / 612, org.assertj.core.data.Offset.offset(0.005));
        var first = highlight.pages().get(0).rects().get(0);
        assertThat(first.width()).isCloseTo(widthOf("The aggregate root guards the consistency"),
                org.assertj.core.data.Offset.offset(0.01));
        // the first body line stands below the header line (header at 740 pt, body at 716 pt of 792)
        assertThat(first.y()).isCloseTo((792 - 716 - 14) / 792.0, org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void aSpanOnTheSecondPageAfterItsHeaderIsExactlyThatSentence() throws Exception {
        FoundPassage passage = retriever.retrieve(new PassageRetriever.Request("second unrelated sentence",
                new SourceScope.OneBook(book), RetrievalSettings.fromJson("{\"neighbours\":0}"))).passages().get(0);
        var passages = composer.byLabel(composer.label(List.of(passage)));
        ParsedAnswer parsed = composer.parse("A second unrelated sentence follows here [P1].", Set.of("P1"),
                GroundingMode.STRICT_LIBRARY);
        Citation citation = composer.citations(UUID.randomUUID(), parsed, passages, Map.of(book, ExcerptPolicy.FULL))
                .get(0);

        int start = raw.indexOf(SENTENCE_TWO);
        assertThat(citation.charStart()).isEqualTo(cp(start));
        assertThat(citation.charEnd()).isEqualTo(cp(start + SENTENCE_TWO.length()));
        assertThat(citation.pdfPage()).isEqualTo(2);
        assertThat(citation.pdfPageEnd()).isEqualTo(2);
        assertThat(citation.printedPage()).isEqualTo("22");

        var computed = highlighter.compute(citation, citation.anchor()).orElseThrow().highlight();
        assertThat(computed.pages()).hasSize(1);
        assertThat(computed.pages().get(0).page()).isEqualTo(2);
        assertThat(computed.pages().get(0).rects()).hasSize(1);
        assertThat(computed.pages().get(0).rects().get(0).width()).isCloseTo(widthOf(SENTENCE_TWO),
                org.assertj.core.data.Offset.offset(0.01));
    }

    @Test
    void aStep13CitationWithAShiftedRangeIsCorrectedThroughTheAnchorOnItsFirstRead() throws Exception {
        Citation made = ask().done().citations().get(0);
        // what Step 13 stored: the offsets of the text without furniture, so shifted by the first header's length
        jdbc.update("UPDATE citation SET highlight = NULL, char_start = 0, char_end = char_end - 11, pdf_page = 1, "
                + "pdf_page_end = 1, printed_page_label = '21', printed_page_end = '21' WHERE id = ?", made.id());

        JsonNode read = fixture.library.get("/api/citations/" + made.id());

        assertThat(read.get("charStart").asLong()).isEqualTo(made.charStart());
        assertThat(read.get("charEnd").asLong()).isEqualTo(made.charEnd());
        assertThat(read.get("pdfPageEnd").asInt()).isEqualTo(2);
        assertThat(read.get("printedPageEnd").asText()).isEqualTo("22");
        assertThat(read.get("highlight").get("status").asText()).isEqualTo("RELOCATED");
        assertThat(read.get("highlight").get("pages")).hasSize(2);
        assertThat(read.get("highlight").get("pages").get(0).get("rects")).hasSize(3);
        // stored too: the next read needs no work
        assertThat(jdbc.queryForObject("SELECT char_start FROM citation WHERE id = ?", Long.class, made.id()))
                .isEqualTo(made.charStart());
        assertThat(jdbc.queryForObject("SELECT highlight->>'algorithm' FROM citation WHERE id = ?", String.class,
                made.id())).isNotNull();
    }

    @Test
    void aStoredRangeThatHoldsTheCitedTextIsTrustedAsItIs() throws Exception {
        Citation made = ask().done().citations().get(0);
        jdbc.update("UPDATE citation SET highlight = NULL WHERE id = ?", made.id());

        JsonNode read = fixture.library.get("/api/citations/" + made.id());

        assertThat(read.get("highlight").get("status").asText()).isEqualTo("LOCATED");
        assertThat(read.get("charStart").asLong()).isEqualTo(made.charStart());
    }

    @Test
    void aPageThatCannotBeMatchedIsLeftOutAndTheRestIsMarkedAsPartial() throws Exception {
        String original = jdbc.queryForObject("SELECT text FROM book_page WHERE book_id = ? AND page_no = 2", String.class,
                book);
        // the same length, but nothing the PDF draws
        jdbc.update("UPDATE book_page SET text = regexp_replace(text, '[a-zA-Z]', 'q', 'g') WHERE book_id = ? AND page_no = 2",
                book);
        try {
            int length = raw.codePointCount(0, raw.length());
            JsonNode body = fixture.library.get("/api/books/" + book + "/highlight?generation=1&start=11&end=" + length);

            assertThat(body.get("status").asText()).isEqualTo("LOCATED");
            assertThat(body.get("partial").asBoolean()).isTrue();
            assertThat(body.get("pages")).hasSize(1);
            assertThat(body.get("pages").get(0).get("page").asInt()).isEqualTo(1);
        } finally {
            jdbc.update("UPDATE book_page SET text = ? WHERE book_id = ? AND page_no = 2", original, book);
        }
    }
}
