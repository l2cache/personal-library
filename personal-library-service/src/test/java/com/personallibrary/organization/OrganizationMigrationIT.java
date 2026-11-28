package com.personallibrary.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * {@code V100_1} and the Java migration {@code V100_2} applied to a database that has the schema of {@code V060_1}
 * (the processing step) and already holds books with text pages and processing jobs, like the owner's database:
 * every book gets a card with facets and search columns, the processing data is untouched, and the rebuild runs in
 * batches over more books than one batch.
 */
class OrganizationMigrationIT {

    private static final int BOOKS = 1_200;

    @Test
    void booksOfTheProcessingStepGetCardsAndFacets() throws SQLException {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer(
                DockerImageName.parse("pgvector/pgvector:0.8.7-pg18").asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration").target("30.2").load().migrate();

            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                    postgres.getPassword());
                    SingleConnectionDataSource dataSource = new SingleConnectionDataSource(connection, true)) {
                JdbcClient jdbc = JdbcClient.create(dataSource);
                jdbc.sql("""
                        INSERT INTO pdf_blob (id, oid, size_bytes, sha256)
                        SELECT gen_random_uuid(), lo_create(0), 10, md5(i::text) || md5(i::text)
                        FROM generate_series(1, :n) i""").param("n", BOOKS).update();
                jdbc.sql("""
                        INSERT INTO book (id, pdf_blob_id, original_filename, page_count, created_at)
                        SELECT gen_random_uuid(), b.id, 'Book ' || row_number() OVER () || '.pdf', 12,
                               now() - interval '1 day'
                        FROM pdf_blob b""").update();
                Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                        .locations("classpath:db/migration").target("60.1").load().migrate();
                UUID first = jdbc.sql("SELECT id FROM book ORDER BY id LIMIT 1").query(UUID.class).single();
                jdbc.sql("""
                        INSERT INTO processing_job (id, book_id, stage, mode, status)
                        VALUES (gen_random_uuid(), :id, 'EXTRACT_TEXT', 'SYNC', 'DONE')""").param("id", first)
                        .update();
                jdbc.sql("""
                        INSERT INTO book_text (book_id, generation, extractor_version, page_count, char_count,
                                               text_pages, failed_pages, has_text_layer)
                        VALUES (:id, 1, 'x', 1, 5, 1, 0, true)""").param("id", first).update();
                jdbc.sql("""
                        INSERT INTO book_page (book_id, generation, page_no, text, char_start, char_end)
                        VALUES (:id, 1, 1, 'hello', 0, 5)""").param("id", first).update();

                Flyway after = Flyway.configure()
                        .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                        .locations("classpath:db/migration").load();
                assertThat(after.migrate().success).isTrue();

                assertThat(jdbc.sql("SELECT count(*) FROM book_card").query(Long.class).single())
                        .isEqualTo(BOOKS);
                assertThat(jdbc.sql("""
                        SELECT count(*) FROM book_card
                        WHERE favorite = false AND reading_status = 'UNREAD' AND tag_ids = ARRAY[]::uuid[]
                          AND category_ids = ARRAY[]::uuid[] AND search_tsv IS NOT NULL""").query(Long.class)
                        .single()).isEqualTo(BOOKS);
                assertThat(jdbc.sql("SELECT count(*) FROM processing_job").query(Long.class).single()).isEqualTo(1);
                assertThat(jdbc.sql("SELECT count(*) FROM book_page").query(Long.class).single()).isEqualTo(1);

                // the rebuild is idempotent and covers every card, across batches
                CardFacetProjector projector = new CardFacetProjector(jdbc,
                        new com.personallibrary.catalog.BookCardFacets(jdbc));
                assertThat(projector.rebuildAll()).isEqualTo(BOOKS);
            }
        }
    }
}
