package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.personallibrary.catalog.PageLabelService;
import com.personallibrary.catalog.PageLabelSource;
import com.personallibrary.catalog.PageLabels;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.internal.PrintedPageFitter.PageCandidates;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Decides the printed page labels of a book and stores them in {@code book_page}: the PDF's own {@code /PageLabels}
 * when it has them, otherwise numbers inferred from headers and footers ({@link PrintedPageFitter}), otherwise none.
 * The source is kept per page and per book ({@code book_text.label_source}); a page without a label stays null.
 */
@Component
class PageLabelsStage implements Stage {

    private final PageLabelService pdfLabels;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;

    PageLabelsStage(PageLabelService pdfLabels, JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.pdfLabels = pdfLabels;
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    @Override
    public StageKey key() {
        return StageKey.PAGE_LABELS;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.EXTRACT_TEXT);
    }

    @Override
    public StageOutcome runOnline(StageContext context) {
        BookId id = context.bookId();
        PageLabels fromPdf = pdfLabels.pdfLabels(id);
        List<String> labels;
        PageLabelSource source;
        if (fromPdf.source() == PageLabelSource.PDF_PAGE_LABELS) {
            labels = fromPdf.labels();
            source = PageLabelSource.PDF_PAGE_LABELS;
        } else {
            List<PageCandidates> candidates = jdbc.query("""
                    SELECT page_no, header_token, footer_token FROM book_page
                    WHERE book_id = ? AND (header_token IS NOT NULL OR footer_token IS NOT NULL) ORDER BY page_no""",
                    (rs, n) -> {
                        List<String> tokens = new ArrayList<>(2);
                        for (String column : new String[] {"header_token", "footer_token"}) {
                            if (rs.getString(column) != null) {
                                tokens.add(rs.getString(column));
                            }
                        }
                        return new PageCandidates(rs.getInt("page_no"), tokens);
                    }, id.value());
            labels = PrintedPageFitter.fit(candidates, fromPdf.labels().size());
            source = labels.stream().anyMatch(l -> l != null) ? PageLabelSource.HEADER_FOOTER : PageLabelSource.NONE;
        }
        List<String> finalLabels = labels;
        PageLabelSource finalSource = source;
        long labelled = labels.stream().filter(l -> l != null).count();
        transaction.executeWithoutResult(tx -> store(id, finalLabels, finalSource));
        return StageOutcome.done(switch (source) {
            case PDF_PAGE_LABELS -> String.format(Locale.ROOT, "%d labels from the PDF page labels", labelled);
            case HEADER_FOOTER -> String.format(Locale.ROOT, "%d labels inferred from page headers and footers",
                    labelled);
            case NONE -> "No printed page numbers found";
        });
    }

    private void store(BookId id, List<String> labels, PageLabelSource source) {
        int updated = jdbc.update("UPDATE book_text SET label_source = ? WHERE book_id = ?", source.name(),
                id.value());
        if (updated == 0) {
            throw new IllegalStateException("The text of book " + id + " was not extracted");
        }
        jdbc.update("UPDATE book_page SET printed_label = NULL, label_source = 'NONE' WHERE book_id = ?", id.value());
        List<Object[]> batch = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            if (labels.get(i) != null) {
                batch.add(new Object[] {labels.get(i), source.name(), id.value(), i + 1});
            }
        }
        jdbc.batchUpdate("UPDATE book_page SET printed_label = ?, label_source = ? WHERE book_id = ? AND page_no = ?",
                batch);
    }
}
