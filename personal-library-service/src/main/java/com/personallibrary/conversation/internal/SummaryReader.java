package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.conversation.AnswerReport;
import com.personallibrary.knowledge.SectionSummaries;
import com.personallibrary.knowledge.SectionSummaries.SectionSummary;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * What a {@code SUMMARIZE} question reads: the summaries stored for the book or section the scope is, and the passages
 * those summaries rest on (their supporting chunks, read inside the scope, so a summary of one chapter can cite that
 * chapter only). A part with no stored summary is read from a sample of its passages, spread evenly over it, and the
 * answer is told so.
 */
@Component
public class SummaryReader {

    /** Passages one summary answer is given at most. */
    public static final int MAX_PASSAGES = 24;
    /** Characters of one stored summary shown to the answer, and of all of them together. */
    static final int SUMMARY_CHARS = 3000;
    static final int SUMMARIES_TOTAL_CHARS = 30_000;
    /** Passages of a part without summary that are read to choose the sample from. */
    static final int SAMPLE_POOL = 300;
    /** Passages added from parts the stage could not summarise, over all of them. */
    static final int GAP_PASSAGES = 4;

    /**
     * @param target    what is summarised, in words
     * @param summaries the stored summaries as prompt items ({@code label}, {@code title}, {@code text})
     * @param sampled   no stored summary was usable: the passages are a sample of the part
     * @param gaps      titles of parts inside the scope that have no summary because the model gave none; some of their
     *                  passages are among {@code passages}
     * @param scope     how many of the stored section summaries are shown when there are more than one answer is given;
     *                  null when all are
     */
    public record Reading(String target, List<FoundPassage> passages, List<Map<String, Object>> summaries,
            boolean sampled, List<String> gaps, AnswerReport.SummaryScope scope) {
    }

    private final SectionSummaries stored;
    private final PassageRetriever retriever;

    SummaryReader(SectionSummaries stored, PassageRetriever retriever) {
        this.stored = stored;
        this.retriever = retriever;
    }

    /**
     * @throws ApiException {@code SCOPE_UNUSABLE} (422) when the scope cannot be read, {@code INTENT_SCOPE_UNSUPPORTED}
     *                      (400) when it is not one book or one section
     */
    public Reading read(ScopeResolution resolution) {
        if (!resolution.usable()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "SCOPE_UNUSABLE", resolution.problem() == null
                    ? "The scope cannot be used" : resolution.problem().message());
        }
        UUID bookId;
        UUID sectionId = null;
        long start = 0;
        long end = Long.MAX_VALUE;
        String target;
        if (resolution.section() != null) {
            ScopeResolution.SectionSpan section = resolution.section();
            bookId = section.bookId();
            sectionId = section.sectionId();
            start = section.charStart();
            end = section.charEnd();
            target = "the " + section.kind().name().toLowerCase(java.util.Locale.ROOT) + " \"" + section.title()
                    + "\" of \"" + titleOf(resolution, bookId) + "\" (" + String.join(" > ", section.headingPath()) + ")";
        } else if (resolution.bookIds().size() == 1) {
            bookId = resolution.bookIds().get(0);
            target = "the whole book \"" + titleOf(resolution, bookId) + "\"";
        } else {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INTENT_SCOPE_UNSUPPORTED",
                    "A summary needs a scope of one book or one section");
        }
        SectionSummaries.Selection selection = stored.selection(new BookId(bookId), sectionId, start, end);
        List<SectionSummary> summaries = selection.summaries();
        List<UUID> chunkIds = supports(summaries);
        List<FoundPassage> passages = chunkIds.isEmpty() ? List.of()
                : retriever.readChunks(resolution, chunkIds);
        boolean sampled = passages.isEmpty();
        if (sampled) {
            passages = evenly(retriever.readSpan(resolution, bookId, start, end, 0, SAMPLE_POOL), MAX_PASSAGES);
        }
        List<SectionSummaries.Gap> gaps = stored.gaps(new BookId(bookId), start, end);
        if (!sampled && !gaps.isEmpty()) {
            passages = withGapPassages(resolution, bookId, passages, gaps);
        }
        return new Reading(target, passages, items(summaries), sampled,
                gaps.stream().map(SectionSummaries.Gap::title).limit(10).toList(),
                selection.capped() ? new AnswerReport.SummaryScope(selection.sectionsShown(), selection.sectionsTotal())
                        : null);
    }

    /** A few passages from the first gaps, so that a part without summary is not missing from the answer. */
    private List<FoundPassage> withGapPassages(ScopeResolution resolution, UUID bookId, List<FoundPassage> passages,
            List<SectionSummaries.Gap> gaps) {
        List<FoundPassage> all = new ArrayList<>(passages);
        Set<UUID> seen = new LinkedHashSet<>();
        passages.forEach(p -> seen.add(p.chunkId()));
        int units = Math.min(gaps.size(), GAP_PASSAGES);
        int each = Math.max(1, GAP_PASSAGES / units);
        for (int i = 0; i < units; i++) {
            SectionSummaries.Gap gap = gaps.get(i);
            List<FoundPassage> inGap = evenly(retriever.readSpan(resolution, bookId, gap.charStart(), gap.charEnd(), 0,
                    SAMPLE_POOL), each);
            for (FoundPassage p : inGap) {
                if (seen.add(p.chunkId())) {
                    all.add(p);
                }
            }
        }
        return all;
    }

    private static String titleOf(ScopeResolution resolution, UUID bookId) {
        return resolution.books().stream().filter(b -> b.bookId().equals(bookId)).map(
                ScopeResolution.ConsultedBook::title).findFirst().orElse("the book");
    }

    /** The chunks the summaries rest on, one from each in turn (the book's own summary first), at most {@value #MAX_PASSAGES}. */
    static List<UUID> supports(List<SectionSummary> summaries) {
        Set<UUID> chosen = new LinkedHashSet<>();
        for (int round = 0; chosen.size() < MAX_PASSAGES; round++) {
            boolean any = false;
            for (SectionSummary s : summaries) {
                if (round < s.supportingChunkIds().size()) {
                    any = true;
                    if (chosen.size() < MAX_PASSAGES) {
                        chosen.add(s.supportingChunkIds().get(round));
                    }
                }
            }
            if (!any) {
                break;
            }
        }
        return List.copyOf(chosen);
    }

    static List<FoundPassage> evenly(List<FoundPassage> all, int count) {
        if (all.size() <= count) {
            return all;
        }
        List<FoundPassage> picked = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            picked.add(all.get((int) ((long) i * all.size() / count)));
        }
        return picked;
    }

    private static List<Map<String, Object>> items(List<SectionSummary> summaries) {
        List<Map<String, Object>> items = new ArrayList<>();
        int each = summaries.isEmpty() ? 0 : Math.min(SUMMARY_CHARS, SUMMARIES_TOTAL_CHARS / summaries.size());
        for (int i = 0; i < summaries.size(); i++) {
            SectionSummary s = summaries.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("label", "S" + (i + 1));
            item.put("title", s.level() == SectionSummaries.Level.BOOK ? "the whole book" : s.title());
            item.put("text", Texts.cut(s.text(), each));
            items.add(item);
        }
        return items;
    }
}
