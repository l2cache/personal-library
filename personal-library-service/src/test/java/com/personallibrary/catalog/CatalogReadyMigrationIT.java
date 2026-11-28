package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
 * {@code V040_1} applied to a database that already holds books of the earlier steps: the books get a title from
 * their file name, count as catalog-ready with the fallback identification state, appear in {@code book_card}, and the
 * new constraints hold.
 */
class CatalogReadyMigrationIT {

    @Test
    void existingBooksAreBackfilledAndTheConstraintsHold() throws SQLException {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer(
                DockerImageName.parse("pgvector/pgvector:0.8.7-pg18").asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            Flyway before = Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration").target("30.2").load();
            before.migrate();

            UUID blob = UUID.randomUUID();
            UUID book = UUID.randomUUID();
            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                    postgres.getPassword());
                    SingleConnectionDataSource dataSource = new SingleConnectionDataSource(connection, true)) {
                JdbcClient jdbc = JdbcClient.create(dataSource);
                jdbc.sql("INSERT INTO pdf_blob (id, oid, size_bytes, sha256) VALUES (:id, lo_create(0), 10, :sha)")
                        .param("id", blob).param("sha", "a".repeat(64)).update();
                jdbc.sql("""
                        INSERT INTO book (id, pdf_blob_id, original_filename, page_count, created_at)
                        VALUES (:id, :blob, 'Old Book.PDF', 12, now() - interval '1 day')""")
                        .param("id", book).param("blob", blob).update();

                Flyway after = Flyway.configure()
                        .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                        .locations("classpath:db/migration").load();
                assertThat(after.migrate().migrationsExecuted).isGreaterThanOrEqualTo(1);

                var row = jdbc.sql("""
                        SELECT title, title_source, identification_state, identification_failure,
                               catalog_ready_at = created_at AS ready_at_creation, indexing_mode, authors_source
                        FROM book WHERE id = :id""").param("id", book).query().singleRow();
                assertThat(row).containsEntry("title", "Old Book").containsEntry("title_source", "FILENAME")
                        .containsEntry("identification_state", "FALLBACK").containsEntry("ready_at_creation", true)
                        .containsEntry("indexing_mode", "SYNC").containsEntry("authors_source", null);
                assertThat((String) row.get("identification_failure")).isNotBlank();

                var card = jdbc.sql("""
                        SELECT title, authors, status, identification_state, has_cover FROM book_card
                        WHERE book_id = :id""").param("id", book).query().singleRow();
                assertThat(card).containsEntry("title", "Old Book").containsEntry("status", "PENDING")
                        .containsEntry("identification_state", "FALLBACK").containsEntry("has_cover", false);

                // The constraints: a pending book has no readiness, a ready one is not pending, sources are known.
                assertThatThrownBy(() -> jdbc.sql("UPDATE book SET identification_state = 'PENDING' WHERE id = :id")
                        .param("id", book).update()).hasMessageContaining("book_ready_iff_identified");
                assertThatThrownBy(() -> jdbc.sql("UPDATE book SET title_source = 'GUESS' WHERE id = :id")
                        .param("id", book).update()).hasMessageContaining("book_field_source_check");
                assertThatThrownBy(() -> jdbc.sql("UPDATE book SET indexing_mode = 'LATER' WHERE id = :id")
                        .param("id", book).update()).hasMessageContaining("book_indexing_mode_check");
                assertThatThrownBy(() -> jdbc.sql("UPDATE book SET title = NULL WHERE id = :id").param("id", book)
                        .update()).hasMessageContaining("title");
            }
        }
    }
}
