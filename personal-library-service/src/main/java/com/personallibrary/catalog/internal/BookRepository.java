package com.personallibrary.catalog.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.personallibrary.catalog.Book;
import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class BookRepository {

    private static final String COLUMNS =
            "id, pdf_blob_id, original_filename, page_count, indexing_status, created_at";

    private final JdbcClient jdbc;

    BookRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(Book book) {
        jdbc.sql("""
                INSERT INTO book (id, pdf_blob_id, original_filename, page_count, indexing_status, created_at)
                VALUES (?, ?, ?, ?, ?, ?)""")
                .params(book.id().value(), book.pdfBlobId(), book.originalFilename(), book.pageCount(),
                        book.indexingStatus().name(), Timestamp.from(book.createdAt()))
                .update();
    }

    public Optional<Book> findById(BookId id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM book WHERE id = ?").param(id.value())
                .query((rs, row) -> map(rs)).optional();
    }

    public Optional<Book> findByBlobId(UUID blobId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM book WHERE pdf_blob_id = ?").param(blobId)
                .query((rs, row) -> map(rs)).optional();
    }

    public List<Book> findAllNewestFirst() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM book ORDER BY created_at DESC, id DESC")
                .query((rs, row) -> map(rs)).list();
    }

    private static Book map(ResultSet rs) throws SQLException {
        return new Book(new BookId(rs.getObject("id", UUID.class)), rs.getObject("pdf_blob_id", UUID.class),
                rs.getString("original_filename"), rs.getInt("page_count"),
                IndexingStatus.valueOf(rs.getString("indexing_status")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant());
    }
}
