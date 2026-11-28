package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.processing.SectionTree;

import org.apache.pdfbox.pdmodel.common.PDPageLabelRange;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.ActiveProfiles;

/**
 * Opt-in check against the real vendors ({@code .\gradlew.bat liveTest --tests "*TocLiveTest"}): generation by
 * Anthropic, decisions by TypeSafe Jev, on generated books. It prints each section tree, how the pages were placed and
 * the model calls with their tokens. The keys are read from the process environment and never printed.
 */
@Tag("live")
@ActiveProfiles(profiles = {}, inheritProfiles = false)
@EnabledIfEnvironmentVariable(named = "PL_ANTHROPIC_API_KEY", matches = ".+")
class TocLiveTest extends AbstractSectionIT {

    private static final String[] TITLES = {"Memory", "Attention", "Language", "Reasoning", "Emotion", "Learning"};

    /** Chapters of {@code span} printed pages with two sections each; entries as contents lines. */
    private record Plan(List<String> brief, List<String> detailed, List<String[]> headings) {
    }

    private static Plan plan(int chapters, int span, int offset) {
        List<String> brief = new ArrayList<>();
        List<String> detailed = new ArrayList<>();
        List<String[]> headings = new ArrayList<>();
        for (int c = 0; c < chapters; c++) {
            int start = 1 + c * span;
            String title = (c + 1) + " " + TITLES[c % TITLES.length];
            brief.add(TocBooks.entry(title, Integer.toString(start)));
            detailed.add(TocBooks.entry(title, Integer.toString(start)));
            headings.add(new String[] {title, Integer.toString(start + offset), "18"});
            for (int s = 1; s <= 2; s++) {
                String sub = (c + 1) + "." + s + " " + TITLES[(c + s) % TITLES.length] + " in context";
                int page = start + s * 3;
                detailed.add(TocBooks.entry(sub, Integer.toString(page)));
                headings.add(new String[] {sub, Integer.toString(page + offset), "14"});
            }
        }
        return new Plan(brief, detailed, headings);
    }

    private static List<List<TocBooks.Line>> bodyPages(int total, Plan plan) {
        List<List<TocBooks.Line>> pages = new ArrayList<>();
        for (int p = 1; p <= total; p++) {
            pages.add(TocBooks.prose(p));
        }
        for (String[] h : plan.headings()) {
            int pdf = Integer.parseInt(h[1]);
            pages.set(pdf - 1, TocBooks.chapter(pdf, Integer.parseInt(h[2]), h[0]));
        }
        return pages;
    }

    private void report(String name, UUID id) {
        SectionTree tree = tree(id);
        System.out.println("LIVE ==== " + name + " ====");
        System.out.println("LIVE stages " + jobStatuses(id));
        System.out.println("LIVE TOC_LOCATE: " + stageSummary(id, "TOC_LOCATE"));
        System.out.println("LIVE TOC_PARSE: " + stageSummary(id, "TOC_PARSE"));
        System.out.println("LIVE SECTION_MAP: " + stageSummary(id, "SECTION_MAP"));
        System.out.println("LIVE tree source=" + tree.source() + " sections=" + tree.sections().size());
        for (SectionTree.Section s : tree.sections()) {
            System.out.printf("LIVE   %s%s [%s/%s] printed=%s pdf=%s-%s (%s)%n", "  ".repeat(s.level() - 1), s.title(),
                    s.kind(), s.kindBasis(), s.printedPageLabel(), s.pdfPageStart(), s.pdfPageEnd(), s.pageBasis());
        }
        long in = 0;
        long out = 0;
        for (Map<String, Object> call : jdbc.queryForList("""
                SELECT purpose, mode, vendor, model, status, input_tokens, output_tokens
                FROM llm_call WHERE book_id = ? ORDER BY started_at""", id)) {
            System.out.println("LIVE   call " + call);
            in += call.get("input_tokens") == null ? 0 : ((Number) call.get("input_tokens")).longValue();
            out += call.get("output_tokens") == null ? 0 : ((Number) call.get("output_tokens")).longValue();
        }
        System.out.println("LIVE   tokens in=" + in + " out=" + out);
    }

    @Test
    void liveFrontTocBackTocOutlineUserPagesAndBriefPlusDetailed() throws Exception {
        // 1. contents at the front: pages 2-3, chapters from PDF page 5 (printed page 1), decimal labels
        Plan front = plan(4, 9, 4);
        List<List<TocBooks.Line>> pages = bodyPages(44, front);
        pages.set(1, TocBooks.contents(true, front.detailed().subList(0, 6).toArray(String[]::new)));
        pages.set(2, TocBooks.contents(false, front.detailed().subList(6, 12).toArray(String[]::new)));
        UUID frontBook = upload(TocBooks.build("live-front-" + System.nanoTime(), pages, List.of(),
                List.of(new TocBooks.Labels(4, PDPageLabelRange.STYLE_DECIMAL, 1))));

        // 2. contents at the back: the last two pages
        Plan back = plan(4, 9, 2);
        pages = bodyPages(40, back);
        pages.add(TocBooks.contents(true, back.detailed().subList(0, 6).toArray(String[]::new)));
        pages.add(TocBooks.contents(false, back.detailed().subList(6, 12).toArray(String[]::new)));
        byte[] backPdf = TocBooks.build("live-back-" + System.nanoTime(), pages, List.of(),
                List.of(new TocBooks.Labels(2, PDPageLabelRange.STYLE_DECIMAL, 1)));
        UUID backBook = upload(backPdf);

        // 3. a PDF outline and no contents pages
        pages = bodyPages(40, back);
        List<TocBooks.Bookmark> bookmarks = new ArrayList<>();
        for (String[] h : back.headings()) {
            bookmarks.add(new TocBooks.Bookmark(h[0], h[2].equals("18") ? 1 : 2, Integer.parseInt(h[1])));
        }
        UUID outlineBook = upload(TocBooks.build("live-outline-" + System.nanoTime(), pages, bookmarks,
                List.of(new TocBooks.Labels(2, PDPageLabelRange.STYLE_DECIMAL, 1))));

        // 4. the owner gives the contents pages: the model is not asked where they are
        pages = bodyPages(40, back);
        pages.add(TocBooks.contents(true, back.detailed().subList(0, 6).toArray(String[]::new)));
        pages.add(TocBooks.contents(false, back.detailed().subList(6, 12).toArray(String[]::new)));
        UUID userBook = upload(TocBooks.build("live-user-" + System.nanoTime(), pages, List.of(),
                List.of(new TocBooks.Labels(2, PDPageLabelRange.STYLE_DECIMAL, 1))), "\"tocPages\":\"41-42\"");

        // 5. a brief contents (page 2) and a detailed one (pages 3-4) at the front
        Plan both = plan(4, 9, 5);
        pages = bodyPages(46, both);
        pages.set(1, TocBooks.contents(false, concat("Contents in Brief", both.brief())));
        pages.set(2, TocBooks.contents(false, concat("Detailed Contents", both.detailed().subList(0, 6))));
        pages.set(3, TocBooks.contents(false, both.detailed().subList(6, 12).toArray(String[]::new)));
        UUID bothBook = upload(TocBooks.build("live-both-" + System.nanoTime(), pages, List.of(),
                List.of(new TocBooks.Labels(5, PDPageLabelRange.STYLE_DECIMAL, 1))));

        // 6. two contents-like pages at equal strength: the scorer is not decisive, the decision chooses
        Plan twin = plan(4, 9, 2);
        pages = bodyPages(60, new Plan(List.of(), List.of(), List.of()));
        int[] scrambled = {57, 9, 33, 4, 48, 21, 12, 40, 6, 30, 51, 18};
        String[] fake = new String[12];
        for (int i = 0; i < 12; i++) {
            fake[i] = TocBooks.entry("Chapter " + (i + 1) + " Some chapter title", Integer.toString(scrambled[i]));
        }
        pages.set(2, TocBooks.contents(true, fake));
        pages.set(57, TocBooks.contents(true, twin.detailed().toArray(String[]::new)));
        UUID twinBook = upload(TocBooks.build("live-twin-" + System.nanoTime(), pages, List.of(), List.of()));

        engine.runUntilIdle();

        report("front contents", frontBook);
        report("contents at the back", backBook);
        report("PDF outline", outlineBook);
        report("owner-supplied contents pages 41-42", userBook);
        report("brief and detailed contents", bothBook);
        report("two contents-like runs (decision)", twinBook);
        System.out.println("LIVE twin location " + jdbc.queryForMap(
                "SELECT source, page_ranges, ambiguous, candidates::text AS candidates, decision_call_id FROM toc_location WHERE book_id = ?",
                twinBook));

        assertThat(tree(frontBook).source()).isEqualTo(SectionTree.Source.TOC);
        assertThat(tree(backBook).source()).isEqualTo(SectionTree.Source.TOC);
        assertThat(tree(outlineBook).source()).isEqualTo(SectionTree.Source.OUTLINE);
        assertThat(tree(userBook).source()).isEqualTo(SectionTree.Source.TOC);
        assertThat(calls(userBook, "TOC_PAGE")).isZero();
        assertThat(calls(outlineBook, "TOC_PARSE")).isZero();
        assertThat(tree(bothBook).sections()).hasSizeGreaterThanOrEqualTo(12);
    }

    @Test
    void liveLongContentsAndTwinContentsPages() throws Exception {
        // 600 entries on 20 pages given by the owner: more than one answer holds, so the parse goes in batches
        UUID longBook = upload(TocBooks.longContents("live-long-" + System.nanoTime(), 600, 30), "\"tocPages\":\"2-21\"");
        // two pages that look like a contents: one with the heading and a list that does not fit the book, one
        // with the real chapters; the stage reads the next candidate when the first cannot be placed
        UUID twinBook = upload(TocBooks.twinContents("live-twins-" + System.nanoTime()));
        engine.runUntilIdle();

        System.out.println("LIVE ==== long contents ====");
        System.out.println("LIVE stages " + jobStatuses(longBook));
        System.out.println("LIVE TOC_PARSE: " + stageSummary(longBook, "TOC_PARSE"));
        System.out.println("LIVE SECTION_MAP: " + stageSummary(longBook, "SECTION_MAP"));
        for (Map<String, Object> call : jdbc.queryForList("""
                SELECT purpose, status, input_tokens, output_tokens, latency_ms FROM llm_call WHERE book_id = ?
                ORDER BY started_at""", longBook)) {
            System.out.println("LIVE   call " + call);
        }
        report("twin contents pages", twinBook);
        System.out.println("LIVE twin location " + jdbc.queryForMap(
                "SELECT source, page_ranges, ambiguous, candidates::text AS candidates, decision_call_id "
                        + "FROM toc_location WHERE book_id = ?", twinBook));

        assertThat(stageStatus(longBook, "TOC_PARSE")).isEqualTo("DONE");
        assertThat(stageStatus(longBook, "SECTION_MAP")).isEqualTo("DONE");
        assertThat(tree(twinBook).source()).isEqualTo(SectionTree.Source.TOC);
    }

    @Test
    void liveKindDecisionOfAnOutlineOfTwoHundredEntries() throws Exception {
        OutlineLayoutIT.Layout layout = OutlineLayoutIT.book("live-outline200-" + System.nanoTime(), 68, true, false);
        UUID id = upload(layout.pdf());
        engine.runUntilIdle();

        System.out.println("LIVE ==== outline of " + layout.entries() + " entries ====");
        System.out.println("LIVE stages " + jobStatuses(id));
        System.out.println("LIVE SECTION_MAP: " + stageSummary(id, "SECTION_MAP"));
        SectionTree tree = tree(id);
        long unresolved = tree.sections().stream().filter(s -> s.pageBasis() == SectionTree.PageBasis.UNRESOLVED).count();
        System.out.println("LIVE tree source=" + tree.source() + " sections=" + tree.sections().size()
                + " unresolved=" + unresolved);
        System.out.println("LIVE kinds by basis " + jdbc.queryForList("""
                SELECT kind_basis, count(*) AS n FROM section WHERE book_id = ? GROUP BY kind_basis""", id));
        long in = 0;
        long out = 0;
        int requests = 0;
        for (Map<String, Object> call : jdbc.queryForList("""
                SELECT purpose, mode, vendor, model, status, input_tokens, output_tokens
                FROM llm_call WHERE book_id = ? AND purpose = 'SECTION_KIND' ORDER BY started_at""", id)) {
            System.out.println("LIVE   call " + call);
            requests++;
            in += call.get("input_tokens") == null ? 0 : ((Number) call.get("input_tokens")).longValue();
            out += call.get("output_tokens") == null ? 0 : ((Number) call.get("output_tokens")).longValue();
        }
        System.out.println("LIVE   kind decision requests=" + requests + " tokens in=" + in + " out=" + out);
        assertThat(tree.source()).isEqualTo(SectionTree.Source.OUTLINE);
        assertThat(unresolved).isZero();
    }

    private static String[] concat(String heading, List<String> entries) {
        List<String> lines = new ArrayList<>();
        lines.add(heading);
        lines.addAll(entries);
        return lines.toArray(String[]::new);
    }
}
