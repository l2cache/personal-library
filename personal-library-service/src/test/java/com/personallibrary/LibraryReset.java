package com.personallibrary;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

import org.springframework.jdbc.core.JdbcOperations;

/**
 * Empties the library of the shared test database: the one place that says what "a test starts with an empty library"
 * means.
 *
 * <p>{@code TRUNCATE book CASCADE} clears {@code book} and every table that references it, directly or through another
 * table: the jobs, text, pages, sections, chunks, embeddings, batches, cards, reading state, collection membership, the
 * category suggestions of the books and the {@code citation} rows (they reference {@code chunk}; deleting a book through
 * the application would leave them, a test does not need them without the book). It does not clear what is not tied to a
 * book: tags, categories, collections, prompts, the call log ({@code llm_call}), the model catalog.
 * {@code event_publication} is cleared too, so that no publication of an earlier class is seen by a later one.
 *
 * <p>A listener of an earlier class that is still running (the asynchronous {@code BookCatalogued} handler) can try to
 * write for a book that was just truncated. It fails on the foreign key, which the event registry records as a failed
 * publication of a row that no longer exists; nothing else reads it. Tests that upload wait for their jobs before they end,
 * so this only concerns classes that do not drive the engine, and they never look at the rows of another class.
 */
public final class LibraryReset {

    private static final String SQL = """
            DO $$ BEGIN
                IF to_regclass('book') IS NOT NULL THEN TRUNCATE book CASCADE; END IF;
                IF to_regclass('concept') IS NOT NULL THEN TRUNCATE concept CASCADE; END IF;
                IF to_regclass('event_publication') IS NOT NULL THEN TRUNCATE event_publication; END IF;
            END $$""";

    private LibraryReset() {
    }

    /** For the start of a class, before any application context exists. */
    public static void empty(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(SQL);
        }
    }

    /** For the start of a test, through the context's database. */
    public static void empty(JdbcOperations jdbc) {
        jdbc.execute(SQL);
    }
}
