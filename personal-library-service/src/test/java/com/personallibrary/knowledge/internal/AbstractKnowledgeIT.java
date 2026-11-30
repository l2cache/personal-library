package com.personallibrary.knowledge.internal;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import com.personallibrary.catalog.IndexingProgress;
import com.personallibrary.model.EmbeddingGateway;
import com.personallibrary.processing.EmbeddingSpaces;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.RetrievalLibrary;
import com.personallibrary.retrieval.RetrievalLibrary.Sec;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Base of the knowledge-graph tests: books uploaded with an owner title (so the catalog knows them) whose chunks are
 * seeded (the stub embeds them), and the three knowledge stages queued for the book. The offline answers are scripted
 * through {@link KnowledgeStubs.Controls}.
 */
abstract class AbstractKnowledgeIT extends AbstractClassifyIT {

    static final String[] STAGES = {"EXTRACT_KNOWLEDGE", "LINK_KNOWLEDGE", "OVERLAP"};

    @Autowired
    KnowledgeStubs.Controls knowledge;
    @Autowired
    EmbeddingGateway embeddings;
    @Autowired
    EmbeddingSpaces spaces;
    @Autowired
    IndexingProgress progress;

    @AfterEach
    void resetKnowledgeStubs() {
        knowledge.reset();
    }

    RetrievalLibrary library() {
        return new RetrievalLibrary(jdbc, embeddings, spaces, progress);
    }

    /** Seeds the chunks of the book (a new text generation replaces the old text) and makes their hash their text. */
    RetrievalLibrary.Seeded seed(UUID book, long generation, Sec... sections) {
        RetrievalLibrary.Seeded seeded = library().seed(book, generation, false, true, List.of(sections));
        // the chunker stores a hash of the text; the seeder stores the id, which would make every chunk look changed
        jdbc.update("UPDATE chunk SET text_hash = md5(text) WHERE book_id = ?", book);
        return seeded;
    }

    /** Queues the three knowledge stages of the book again (the stored answers stay). */
    void start(UUID book) {
        for (String stage : STAGES) {
            jdbc.update("UPDATE processing_job SET status = 'PENDING', run_after = now(), attempts = 0 WHERE book_id = ?"
                    + " AND stage = ?", book, stage);
        }
    }

    /** A book of the catalog with these chunks, its knowledge stages queued. */
    UUID book(String title, String mode, Sec... sections) throws Exception {
        UUID book = upload(title, mode);
        Awaitility.await().atMost(Duration.ofSeconds(20)).until(() -> count("SELECT count(*) FROM book_card WHERE book_id"
                + " = ?", book) == 1);
        seed(book, 1, sections);
        start(book);
        return book;
    }

    int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    /** A chapter with the given chunks. */
    static Sec chapter(String title, String... chunks) {
        return sec(title, Kind.CHAPTER, -1, chunks);
    }

    /**
     * About {@code chars} characters of text that says something of each of the words, in short words of its own: the
     * only words of seven letters or more in it are the given ones, which the offline extraction names as the concepts.
     */
    static String prose(int chars, String... words) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; text.length() < chars; i++) {
            String word = words[i % words.length];
            text.append("We use ").append(word).append(" here and ").append(word).append(" there, and so ").append(word)
                    .append(" stays. ");
        }
        return text.toString();
    }

    /**
     * About {@code chars} characters of text made of words that exist only under this tag: it shares no word with
     * {@link #prose} and none with another {@code lore} tag, so the stub's vectors of two such texts are unrelated.
     */
    static String lore(int chars, String tag) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; text.length() < chars; i++) {
            text.append(tag).append(i).append("a ").append(tag).append(i).append("b ").append(tag).append(i)
                    .append("c ").append(tag).append(i).append("d. ");
        }
        return text.toString();
    }
}
