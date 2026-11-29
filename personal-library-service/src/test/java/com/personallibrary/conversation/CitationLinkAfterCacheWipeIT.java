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

/**
 * A citation link works after the container was recreated with an empty cache: the citation and its rectangles come
 * from PostgreSQL, the PDF is materialised again from its large object, and the file streams with Range requests.
 */
class CitationLinkAfterCacheWipeIT extends AbstractHighlightBookIT {

    @Test
    void aCitationWithoutRectanglesGetsThemOnTheFirstReadAlsoWithAnEmptyCache() throws Exception {
        Citation made = cite();
        jdbc.update("UPDATE citation SET highlight = NULL WHERE id = ?", made.id());
        deleteCache();

        JsonNode read = read(made.id());

        assertThat(read.get("highlight").get("status").asText()).isEqualTo("LOCATED");
        assertThat(read.get("highlight").get("pages")).hasSize(2);
        assertThat(stored(made.id())).isNotNull().contains("LOCATED");
    }

    @Test
    void theBookStillStreamsAfterTheCacheWasWiped() throws Exception {
        Citation made = cite();
        deleteCache();

        mvc.perform(get("/api/books/" + book + "/file").header("Range", "bytes=0-99")).andExpect(status().isPartialContent());
        assertThat(read(made.id()).get("highlight").get("status").asText()).isEqualTo("LOCATED");
    }

    @Test
    void aCitationReadAfterTheWipeNeedsNoPdfWhenItsRectanglesAreStored() throws Exception {
        Citation made = cite();
        deleteCache();

        JsonNode read = read(made.id());

        assertThat(read.get("highlight").get("status").asText()).isEqualTo("LOCATED");
        assertThat(read.get("readerPath").asText()).startsWith("/books/" + book + "/read?page=1&citation=" + made.id());
        assertThat(Files.exists(CACHE_DIR.resolve("pdf")) ? Files.list(CACHE_DIR.resolve("pdf")).count() : 0).isZero();
    }
}
