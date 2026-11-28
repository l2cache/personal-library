package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Reads the active text of a book by character range and by page; the offsets are code points. */
@Component
class BookTexts {

    private final JdbcTemplate jdbc;

    BookTexts(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The pages of the active generation with their character ranges and printed labels. */
    PageSpans pages(BookId bookId) {
        List<PageSpans.Page> pages = jdbc.query("""
                SELECT page_no, char_start, char_end, printed_label FROM book_page_active
                WHERE book_id = ? ORDER BY page_no""",
                (rs, n) -> new PageSpans.Page(rs.getInt(1), rs.getLong(2), rs.getLong(3), rs.getString(4)),
                bookId.value());
        return new PageSpans(new ArrayList<>(pages));
    }

    /** The text between two offsets: the pages that overlap the range, joined by newlines as in the book text. */
    SectionBoundedChunker.TextSource source(BookId bookId) {
        return (start, end) -> {
            record Part(long start, String text) {
            }
            List<Part> parts = jdbc.query("""
                    SELECT char_start, text FROM book_page_active
                    WHERE book_id = ? AND char_end >= ? AND char_start < ? ORDER BY page_no""",
                    (rs, n) -> new Part(rs.getLong(1), rs.getString(2)), bookId.value(), start, end);
            StringBuilder out = new StringBuilder();
            for (Part part : parts) {
                long length = part.text().codePointCount(0, part.text().length());
                long from = Math.max(start, part.start());
                long to = Math.min(end, part.start() + length);
                if (to > from) {
                    int a = part.text().offsetByCodePoints(0, (int) (from - part.start()));
                    int b = part.text().offsetByCodePoints(a, (int) (to - from));
                    out.append(part.text(), a, b);
                }
                long newline = part.start() + length; // the newline that joins this page to the next one
                if (newline >= start && newline < end) {
                    out.append((char) 10);
                }
            }
            return out.toString();
        };
    }
}
