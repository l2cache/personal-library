package com.personallibrary.catalog;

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
 * {@code V101_1} and {@code V101_2}: books recorded as IDENTIFIED without a title from the owner or the model (title still
 * the file name or the PDF property) go back to FALLBACK, whatever else the model gave; the others are left alone.
 */
class IdentificationRepairMigrationIT {

    @Test
    void identifiedBooksWithoutAnythingFromTheModelBecomeFallback() throws SQLException {
        try (PostgreSQLContainer postgres = new PostgreSQLContainer(
                DockerImageName.parse("pgvector/pgvector:0.8.7-pg18").asCompatibleSubstituteFor("postgres"))) {
            postgres.start();
            Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration").target("100.1").load().migrate();

            try (Connection connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(),
                    postgres.getPassword());
                    SingleConnectionDataSource dataSource = new SingleConnectionDataSource(connection, true)) {
                JdbcClient jdbc = JdbcClient.create(dataSource);
                UUID emptyAnswer = book(jdbc, "empty", "FILENAME", null, "IDENTIFIED");
                UUID pdfTitle = book(jdbc, "pdf", "PDF_METADATA", null, "IDENTIFIED");
                UUID partlyModel = book(jdbc, "partly", "FILENAME", "MODEL", "IDENTIFIED");
                UUID modelTitle = book(jdbc, "model", "MODEL", null, "IDENTIFIED");
                UUID ownerTitle = book(jdbc, "owner", "USER", null, "IDENTIFIED");
                UUID alreadyFallback = book(jdbc, "fallback", "FILENAME", null, "FALLBACK");

                Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                        .locations("classpath:db/migration").load().migrate();

                assertThat(state(jdbc, emptyAnswer)).isEqualTo("FALLBACK");
                assertThat(state(jdbc, pdfTitle)).isEqualTo("FALLBACK");
                assertThat(state(jdbc, partlyModel)).as("V101_2: no model or owner title").isEqualTo("FALLBACK");
                assertThat(state(jdbc, modelTitle)).isEqualTo("IDENTIFIED");
                assertThat(state(jdbc, ownerTitle)).isEqualTo("IDENTIFIED");
                assertThat(state(jdbc, alreadyFallback)).isEqualTo("FALLBACK");
                assertThat(jdbc.sql("SELECT identification_failure FROM book WHERE id = :id").param("id", emptyAnswer)
                        .query(String.class).single()).contains("The model returned no title");
                // the version moved, so cached representations revalidate; the grid card follows
                assertThat(jdbc.sql("SELECT version FROM book WHERE id = :id").param("id", emptyAnswer)
                        .query(Long.class).single()).isEqualTo(1L);
                assertThat(jdbc.sql("SELECT version FROM book WHERE id = :id").param("id", modelTitle)
                        .query(Long.class).single()).isZero();
                assertThat(jdbc.sql("SELECT identification_state FROM book_card WHERE book_id = :id")
                        .param("id", emptyAnswer).query(String.class).single()).isEqualTo("FALLBACK");
                assertThat(jdbc.sql("SELECT identification_state FROM book_card WHERE book_id = :id")
                        .param("id", modelTitle).query(String.class).single()).isEqualTo("IDENTIFIED");
            }
        }
    }

    private static String state(JdbcClient jdbc, UUID id) {
        return jdbc.sql("SELECT identification_state FROM book WHERE id = :id").param("id", id).query(String.class)
                .single();
    }

    private static UUID book(JdbcClient jdbc, String name, String titleSource, String publisherSource, String state) {
        UUID blob = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO pdf_blob (id, oid, size_bytes, sha256) VALUES (:id, lo_create(0), 10, :sha)")
                .param("id", blob).param("sha", UUID.randomUUID().toString().replace("-", "").repeat(2)).update();
        jdbc.sql("""
                INSERT INTO book (id, pdf_blob_id, original_filename, page_count, title, title_source, publisher,
                                  publisher_source, identification_state, identification_failure, catalog_ready_at)
                VALUES (:id, :blob, :file, 3, :title, :titleSource, :publisher, :publisherSource, :state, :failure,
                        now())""")
                .param("id", id).param("blob", blob).param("file", name + ".pdf").param("title", name)
                .param("titleSource", titleSource).param("publisher", publisherSource == null ? null : "Packt")
                .param("publisherSource", publisherSource).param("state", state)
                .param("failure", state.equals("FALLBACK") ? "earlier failure" : null).update();
        jdbc.sql("""
                INSERT INTO book_card (book_id, title, authors, original_filename, page_count, status,
                                       identification_state, has_cover, catalog_ready_at, created_at)
                VALUES (:id, :title, ARRAY[]::text[], :file, 3, 'PENDING', :state, false, now(), now())""")
                .param("id", id).param("title", name).param("file", name + ".pdf").param("state", state).update();
        return id;
    }
}
