package com.personallibrary.conversation.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.ExcerptPolicy;
import com.personallibrary.conversation.Citation;
import com.personallibrary.conversation.CitationAnchor;
import com.personallibrary.conversation.CitationGap;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.shared.UuidV7;

import org.springframework.stereotype.Component;

/**
 * Makes the citations of an answer: one per valid marker, in the order of the markers. A citation is a snapshot of the
 * passage's book, place and pages, narrowed to the sentence that supports the claim ({@link SpanNarrower}); the excerpt is
 * what the book's {@link ExcerptPolicy} permits of that sentence. Whatever the passage could not say stays a gap.
 */
@Component
class CitationBuilder {

    private final BookIndex index;

    CitationBuilder(BookIndex index) {
        this.index = index;
    }

    List<Citation> build(UUID messageId, ParsedAnswer answer, Map<String, FoundPassage> passages,
            Map<UUID, ExcerptPolicy> policies) {
        List<Citation> citations = new ArrayList<>();
        Instant now = Instant.now();
        for (ParsedAnswer.Marker marker : answer.markers()) {
            FoundPassage passage = passages.get(marker.label());
            if (passage == null) {
                continue; // the parser only keeps labels that exist
            }
            String claim = marker.sentence() < 0 ? "" : answer.sentences().get(marker.sentence()).claim();
            ExcerptPolicy policy = policies.getOrDefault(passage.book().id(), ExcerptPolicy.SHORT);
            citations.add(build(messageId, marker, claim, passage, policy, now));
        }
        return citations;
    }

    private Citation build(UUID messageId, ParsedAnswer.Marker marker, String claim, FoundPassage passage,
            ExcerptPolicy policy, Instant now) {
        String core = coreText(passage);
        SpanNarrower.Range range = SpanNarrower.narrow(claim, core);
        String span = core.substring(range.start(), range.end());
        long charStart = passage.coreStart() + core.codePointCount(0, range.start());
        long charEnd = passage.coreStart() + core.codePointCount(0, range.end());
        boolean whole = range.start() == 0 && range.end() == core.length();

        int pdfPage = passage.pdfPageStart();
        int pdfPageEnd = passage.pdfPageEnd();
        String printed = passage.printedPageStart();
        String printedEnd = passage.printedPageEnd();
        if (!whole) {
            Optional<BookIndex.PageSpan> pages = index.pageSpan(passage.book().id(), passage.textGeneration(),
                    charStart, charEnd);
            if (pages.isPresent()) {
                pdfPage = pages.get().startPage();
                pdfPageEnd = pages.get().endPage();
                printed = pages.get().startLabel();
                printedEnd = pages.get().endLabel();
            }
        }
        // the lines of the PDF are cut by the page layout: in the quotation they are one running text
        String excerpt = policy.apply(span.replaceAll("\\s*\\n\\s*", " "));
        CitationAnchor anchor = new CitationAnchor(span,
                Texts.tail(core.substring(0, range.start()), CitationAnchor.CONTEXT_CHARS),
                Texts.cut(core.substring(range.end()), CitationAnchor.CONTEXT_CHARS), sha256(span));
        return new Citation(UuidV7.generate(), messageId, marker.ordinal(), marker.label(), marker.position(),
                passage.chunkId(),
                passage.book().id(), passage.place().sectionId(), passage.book().title(), passage.book().authors(),
                passage.book().edition(), passage.place().chapterTitle(), passage.place().sectionTitle(),
                passage.place().headingPath(), printed, printedEnd, pdfPage, pdfPageEnd, passage.textGeneration(),
                charStart, charEnd, claim, excerpt, gaps(passage, printed, policy), null, anchor, now, null);
    }

    private static String sha256(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The passage's own text: what the chunk adds, without the overlap it repeats from the chunk before. */
    static String coreText(FoundPassage passage) {
        String text = passage.text();
        long skip = Math.max(0, passage.coreStart() - passage.charStart());
        int codePoints = text.codePointCount(0, text.length());
        int from = text.offsetByCodePoints(0, (int) Math.min(skip, codePoints));
        return text.substring(from);
    }

    /**
     * What the citation cannot say: the gaps of the passage, the missing printed page of the cited page (the passage may
     * have one for another page) and an excerpt the book's policy does not permit.
     */
    static List<CitationGap> gaps(FoundPassage passage, String printedPage, ExcerptPolicy policy) {
        Set<CitationGap> gaps = EnumSet.noneOf(CitationGap.class);
        passage.gaps().forEach(g -> gaps.add(CitationGap.of(g)));
        gaps.remove(CitationGap.NO_PRINTED_PAGE);
        if (printedPage == null) {
            gaps.add(CitationGap.NO_PRINTED_PAGE);
        }
        if (policy == ExcerptPolicy.NONE) {
            gaps.add(CitationGap.EXCERPT_NOT_PERMITTED);
        }
        return List.copyOf(gaps);
    }
}
