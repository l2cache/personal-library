package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import com.personallibrary.catalog.PageLabelProvider;
import com.personallibrary.catalog.PageLabelSource;
import com.personallibrary.catalog.PageLabels;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Serves the labels decided by {@code PAGE_LABELS} (PDF labels or inferred) to {@code GET /api/books/{id}/pages}; has
 * no answer before that stage ran, and the catalog then reads the PDF's own labels.
 */
@Component
class InferredPageLabels implements PageLabelProvider {

    private final JdbcTemplate jdbc;

    InferredPageLabels(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<PageLabels> find(BookId bookId, int pageCount) {
        List<String> source = jdbc.queryForList("SELECT label_source FROM book_text WHERE book_id = ?", String.class,
                bookId.value());
        if (source.isEmpty() || source.get(0) == null) {
            return Optional.empty();
        }
        List<String> labels = new ArrayList<>(jdbc.query(
                "SELECT printed_label FROM book_page_active WHERE book_id = ? ORDER BY page_no",
                (rs, n) -> rs.getString(1), bookId.value()));
        if (labels.size() != pageCount) {
            return Optional.empty();
        }
        return Optional.of(new PageLabels(PageLabelSource.valueOf(source.get(0)),
                Collections.unmodifiableList(labels)));
    }
}
