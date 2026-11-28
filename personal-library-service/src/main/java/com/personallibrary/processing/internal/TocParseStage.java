package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.model.BatchGateway;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.TocLocation;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the contents pages that {@code TOC_LOCATE} found (or the owner gave) and, through {@link TocParser}, asks the
 * model for the entries: title, level and the page as printed. No kind and no PDF page: those are decided and mapped
 * by {@code SECTION_MAP}.
 *
 * <p>Skipped when the PDF outline is the contents (no model call) or when no contents pages exist; the entries stored
 * by an earlier run are removed then, so a later stage never reads stale ones. The merged entries are stored with the
 * pages they were read from; {@link TocParser} stores every batch answer through the fence right after its call.
 *
 * <p>A contents that cannot be read at all fails the stage (after the engine's retries), which shows in the
 * processing panel; {@code SECTION_MAP} does not wait on its success and falls back to the outline, the headings or
 * fixed blocks.
 */
@Component
class TocParseStage implements Stage {

    static final String PROMPT = TocParser.PROMPT;
    static final String PURPOSE = "TOC_PARSE";
    static final int MAX_ENTRIES = 3000;
    static final int MAX_LEVEL = 6;

    /** One parsed entry: the title and level as the contents shows them and the page as printed (null: none). */
    record Entry(String title, int level, String page) {
    }

    /** The entries stored for the contents on {@code pages}. */
    record Stored(String pages, List<Entry> entries) {
    }

    private final TocLocations locations;
    private final TocParser parser;
    private final StageResults results;
    private final JsonMapper json;
    private final JdbcTemplate jdbc;

    TocParseStage(TocLocations locations, TocParser parser, StageResults results, JsonMapper json,
            JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        this.locations = locations;
        this.parser = parser;
        this.results = results;
        this.json = json;
    }

    @Override
    public StageKey key() {
        return StageKey.TOC_PARSE;
    }

    @Override
    public Set<StageKey> after() {
        return Set.of(StageKey.TOC_LOCATE);
    }

    @Override
    public int version() {
        return 2;
    }

    @Override
    public boolean requiresTextLayer() {
        return true;
    }

    @Override
    public boolean supportsBatch() {
        return true;
    }

    /** The windows of the contents that have no stored answer yet; none when the contents need no model. */
    @Override
    public List<BatchGateway.Work> toBatchRequests(StageContext context) {
        BookId bookId = context.bookId();
        TocLocation location = locations.find(bookId).orElse(null);
        if (location == null || location.source() == TocLocation.Source.OUTLINE || location.ranges().isEmpty()) {
            return List.of();
        }
        List<TocParser.Missing> missing = new ArrayList<>();
        parser.parse(context, bookId, location.ranges(), missing);
        return missing.stream().<BatchGateway.Work>map(m -> new BatchGateway.GenerationWork(m.key(), m.call()))
                .toList();
    }

    @Override
    public void applyBatchResults(StageContext context, List<BatchGateway.Item> items) {
        parser.apply(context, context.bookId(), items);
    }

    @Override
    public StageOutcome runOnline(StageContext context) {
        BookId bookId = context.bookId();
        TocLocation location = locations.find(bookId)
                .orElseThrow(() -> new IllegalStateException("The contents of book " + bookId + " were not located"));
        if (location.source() == TocLocation.Source.OUTLINE) {
            return skip(context, "The PDF outline is the contents; no model call");
        }
        if (location.ranges().isEmpty()) {
            return skip(context, "No contents pages");
        }
        context.checkActive();
        String pagesLabel = PageRange.format(location.ranges());
        // The result of an earlier run must not stand in for this one when this one fails: the merged result is
        // stored again only when the run completes.
        context.fenced(t -> {
            StageResults.clear(t, bookId, StageKey.TOC_PARSE, PURPOSE);
            return null;
        });
        TocParser.Parsed parsed = parser.parse(context, bookId, location.ranges());
        if (parsed.entries().isEmpty() && !parsed.failures().isEmpty()) {
            throw new IllegalStateException("The contents on PDF pages " + pagesLabel + " could not be read: "
                    + String.join("; ", parsed.failures()));
        }
        List<Entry> entries = parsed.entries();
        int levels = entries.stream().mapToInt(Entry::level).max().orElse(0);
        String effort = (parsed.calls() > 0 ? parsed.calls() + " model call" + (parsed.calls() == 1 ? "" : "s") : "no model call")
                + (parsed.reused() > 0 ? ", " + parsed.reused() + " batch" + (parsed.reused() == 1 ? "" : "es") + " reused" : "");
        if (parsed.calls() == 0 && parsed.reused() > 0 && viaVendorBatch(bookId)) {
            effort = parsed.reused() + " answer" + (parsed.reused() == 1 ? "" : "s") + " through the vendor's batch API";
        }
        String summary = entries.isEmpty() ? "No entries found on the contents pages"
                : String.format(Locale.ROOT, "%d entries in %d level%s from PDF pages %s (%s)", entries.size(), levels,
                        levels == 1 ? "" : "s", pagesLabel, effort);
        if (!parsed.failures().isEmpty()) {
            summary += "; not read: " + String.join("; ", parsed.failures());
        }
        String stored = json.writeValueAsString(Map.of("pages", pagesLabel, "entries", entries));
        String finalSummary = summary;
        return context.complete(t -> {
            StageResults.save(t, bookId, StageKey.TOC_PARSE, PURPOSE, StageResults.hash(pagesLabel, stored), stored,
                    null);
            return StageOutcome.done(finalSummary);
        });
    }

    /** Whether the stored answers of this stage were obtained through vendor batches. */
    private boolean viaVendorBatch(BookId bookId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM llm_call WHERE book_id = ? AND purpose = 'TOC_PARSE' AND mode = 'BATCH'
                    AND status = 'SUCCEEDED'""", Integer.class, bookId.value()) > 0;
    }

    private StageOutcome skip(StageContext context, String reason) {
        BookId bookId = context.bookId();
        return context.complete(t -> {
            StageResults.clear(t, bookId, StageKey.TOC_PARSE);
            return StageOutcome.skipped(reason);
        });
    }

    /** Trims, drops entries without a title, bounds the level and the count; a blank page is no page. */
    static List<Entry> sanitize(List<Entry> raw) {
        List<Entry> entries = new ArrayList<>();
        for (Entry entry : raw) {
            String title = entry.title() == null ? "" : entry.title().strip().replaceAll("\\s+", " ");
            if (title.isEmpty() || entries.size() >= MAX_ENTRIES) {
                continue;
            }
            String page = entry.page() == null ? null : entry.page().strip();
            entries.add(new Entry(title, Math.max(1, Math.min(MAX_LEVEL, entry.level())),
                    page == null || page.isEmpty() ? null : page));
        }
        return entries;
    }

    /**
     * The merged entries stored for the contents on exactly these pages; empty when none were stored, when the
     * contents are elsewhere now, or when the stage did not succeed.
     */
    Optional<Stored> stored(BookId bookId, List<PageRange> ranges) {
        return results.latest(bookId, StageKey.TOC_PARSE, PURPOSE).map(s -> {
            var node = json.readTree(s.json());
            return new Stored(node.path("pages").asString(""), TocParser.read(node.get("entries")));
        }).filter(s -> s.pages().equals(PageRange.format(ranges)));
    }
}
