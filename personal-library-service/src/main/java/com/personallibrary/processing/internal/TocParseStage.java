package com.personallibrary.processing.internal;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;
import com.personallibrary.processing.TocLocation;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the contents pages that {@code TOC_LOCATE} found (or the owner gave) and asks the model, with the prompt
 * {@value #PROMPT}, for the entries: title, level and the page as printed. No kind and no PDF page: those are decided
 * and mapped by {@code SECTION_MAP}.
 *
 * <p>Skipped when the PDF outline is the contents (no model call) or when no contents pages exist. The parsed entries
 * are stored in {@code stage_model_result} through the fence right after the call, keyed by a hash of the contents
 * text and the prompt revision: a run with the same input reuses them without a model call.
 */
@Component
class TocParseStage implements Stage {

    static final String PROMPT = "processing/toc-parse";
    static final String PURPOSE = "TOC_PARSE";
    /** Contents pages read at most; more is not a table of contents. */
    static final int MAX_PAGES = 40;
    static final int MAX_ENTRIES = 3000;
    static final int MAX_LEVEL = 6;

    private static final SecureRandom RANDOM = new SecureRandom();

    /** One parsed entry: the title and level as the contents shows them and the page as printed (null: none). */
    record Entry(String title, int level, String page) {
    }

    private final TocLocations locations;
    private final GenerationGateway generation;
    private final PromptRepository prompts;
    private final StageResults results;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    TocParseStage(TocLocations locations, GenerationGateway generation, PromptRepository prompts,
            StageResults results, JdbcTemplate jdbc, JsonMapper json) {
        this.locations = locations;
        this.generation = generation;
        this.prompts = prompts;
        this.results = results;
        this.jdbc = jdbc;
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
    public boolean requiresTextLayer() {
        return true;
    }

    @Override
    public StageOutcome runOnline(StageContext context) {
        BookId bookId = context.bookId();
        TocLocation location = locations.find(bookId)
                .orElseThrow(() -> new IllegalStateException("The contents of book " + bookId + " were not located"));
        if (location.source() == TocLocation.Source.OUTLINE) {
            return context.complete(t -> StageOutcome.skipped("The PDF outline is the contents; no model call"));
        }
        if (location.ranges().isEmpty()) {
            return context.complete(t -> StageOutcome.skipped("No contents pages"));
        }

        List<Integer> pageNumbers = new ArrayList<>();
        for (PageRange range : location.ranges()) {
            for (int p = range.from(); p <= range.to() && pageNumbers.size() < MAX_PAGES; p++) {
                pageNumbers.add(p);
            }
        }
        context.checkActive();
        String text = contentsText(bookId, pageNumbers);
        if (text.isBlank()) {
            return context.complete(t -> StageOutcome.skipped("The contents pages have no text"));
        }
        String pagesLabel = PageRange.format(location.ranges());
        String hash = StageResults.hash(prompts.get(PROMPT).sha256(), text);

        Optional<StageResults.Stored> stored = results.find(bookId, StageKey.TOC_PARSE, PURPOSE, hash);
        List<Entry> entries;
        String reuse = "";
        if (stored.isPresent()) {
            entries = read(json.readTree(stored.get().json()).get("entries"));
            reuse = " (reused, no model call)";
        } else {
            context.checkActive();
            GenerationResult result = generation.complete(PromptCall.of(PROMPT, variables(pagesLabel, text),
                    CallContext.of(PURPOSE).forBook(bookId.value())));
            entries = sanitize(read(json.readTree(result.structuredJson()).get("entries")));
            String stored1 = json.writeValueAsString(Map.of("entries", entries));
            UUID callId = result.callId();
            context.fenced(t -> {
                StageResults.save(t, bookId, StageKey.TOC_PARSE, PURPOSE, hash, stored1, callId);
                return null;
            });
        }
        int count = entries.size();
        int levels = entries.stream().mapToInt(Entry::level).max().orElse(0);
        String summary = count == 0 ? "No entries found on the contents pages"
                : String.format(Locale.ROOT, "%d entries in %d level%s from PDF pages %s%s", count, levels,
                        levels == 1 ? "" : "s", pagesLabel, reuse);
        return context.complete(t -> StageOutcome.done(summary));
    }

    private String contentsText(BookId bookId, List<Integer> pages) {
        StringBuilder text = new StringBuilder();
        String list = pages.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        jdbc.query("SELECT page_no, text FROM book_page_active WHERE book_id = ? AND page_no IN (" + list
                + ") ORDER BY page_no", rs -> {
                    text.append("[PDF page ").append(rs.getInt(1)).append("]\n").append(rs.getString(2)).append("\n\n");
                }, bookId.value());
        return text.toString().strip();
    }

    private static Map<String, Object> variables(String pages, String text) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(text));
        variables.put("tocPages", "PDF page" + (pages.matches("\\d+") ? " " : "s ") + pages);
        variables.put("tocText", text);
        return variables;
    }

    /** A random tag name that does not occur in the text, so the contents cannot close the block they are placed in. */
    private static String boundary(String text) {
        while (true) {
            byte[] bytes = new byte[12];
            RANDOM.nextBytes(bytes);
            String candidate = "contents-" + HexFormat.of().formatHex(bytes);
            if (!text.contains(candidate)) {
                return candidate;
            }
        }
    }

    private static List<Entry> read(JsonNode node) {
        List<Entry> entries = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return entries;
        }
        for (JsonNode item : node) {
            JsonNode page = item.get("page");
            entries.add(new Entry(item.path("title").asString(""), item.path("level").asInt(1),
                    page == null || page.isNull() ? null : page.asString("")));
        }
        return entries;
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

    /** The stored entries of the book's contents; empty when none were parsed. */
    List<Entry> storedEntries(BookId bookId) {
        return results.latest(bookId, StageKey.TOC_PARSE, PURPOSE)
                .map(s -> read(json.readTree(s.json()).get("entries"))).orElse(List.of());
    }
}
