package com.personallibrary.processing.internal;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.catalog.PageRange;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.LlmCallFilter;
import com.personallibrary.model.LlmCallQueries;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.internal.TocParseStage.Entry;
import com.personallibrary.shared.BookId;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the entries of a contents from its pages with the prompt {@value #PROMPT}, in bounded batches of pages so that
 * no answer outgrows the model's output limit however long the contents is. A batch overlaps the previous one by a
 * page (an entry that wraps over a page break is seen whole) and the overlap is merged away. A batch whose answer is
 * cut off or invalid is split in two and both halves are asked again; a single page that still fails is reported, not
 * retried forever.
 *
 * <p>Every batch answer is stored right after the call ({@code stage_model_result}, one row per page range, keyed by
 * a hash of the prompt revision and the pages' text), so a run that repeats pays only for batches that are new.
 */
@Component
class TocParser {

    static final String PROMPT = "processing/toc-parse";
    /** Prefix of the purpose of a batch answer: the page range follows. */
    static final String BATCH_PURPOSE = "TOC_PARSE:";
    /** Contents pages read at most; more is not a table of contents. */
    static final int MAX_PAGES = 40;
    /** Pages a batch starts with. */
    static final int BATCH_PAGES = 6;
    /** Pages two consecutive batches share. */
    static final int OVERLAP_PAGES = 1;

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * @param entries  the merged entries in reading order
     * @param calls    model calls made
     * @param reused   batches answered from the stored result
     * @param failures why pages could not be read (empty when all could)
     */
    record Parsed(List<Entry> entries, int pages, int calls, int reused, List<String> failures) {
    }

    private final GenerationGateway generation;
    private final PromptRepository prompts;
    private final StageResults results;
    private final LlmCallQueries callLog;
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    TocParser(GenerationGateway generation, PromptRepository prompts, StageResults results, LlmCallQueries callLog,
            JdbcTemplate jdbc, JsonMapper json) {
        this.generation = generation;
        this.prompts = prompts;
        this.results = results;
        this.callLog = callLog;
        this.jdbc = jdbc;
        this.json = json;
    }

    /** The pages of the ranges in order, at most {@value #MAX_PAGES}. */
    static List<Integer> pagesOf(List<PageRange> ranges) {
        List<Integer> pages = new ArrayList<>();
        for (PageRange range : ranges) {
            for (int p = range.from(); p <= range.to() && pages.size() < MAX_PAGES; p++) {
                pages.add(p);
            }
        }
        return pages;
    }

    /** Parses the contents on these pages. Throws what the model layer throws for an unavailable vendor. */
    Parsed parse(StageContext context, BookId bookId, List<PageRange> ranges) {
        List<Integer> pages = pagesOf(ranges);
        Run run = new Run(context, bookId);
        List<Entry> merged = new ArrayList<>();
        int start = 0;
        while (start < pages.size()) {
            int end = Math.min(pages.size(), start + BATCH_PAGES);
            merged = merge(merged, run.window(pages.subList(start, end)));
            if (end == pages.size()) {
                break;
            }
            start = Math.max(start + 1, end - OVERLAP_PAGES);
        }
        return new Parsed(merged, pages.size(), run.calls, run.reused, run.failures);
    }

    /** One parse: the counters and the failures of its batches. */
    private final class Run {
        final StageContext context;
        final BookId bookId;
        int calls;
        int reused;
        final List<String> failures = new ArrayList<>();

        Run(StageContext context, BookId bookId) {
            this.context = context;
            this.bookId = bookId;
        }

        /** The entries of these pages, asked as one batch and split in two when the answer is cut off or invalid. */
        List<Entry> window(List<Integer> pages) {
            String text = contentsText(bookId, pages);
            if (text.isBlank()) {
                return List.of();
            }
            String label = pages.get(0) + "-" + pages.get(pages.size() - 1);
            String purpose = BATCH_PURPOSE + label;
            String hash = StageResults.hash(prompts.get(PROMPT).sha256(), text);
            Optional<StageResults.Stored> stored = results.find(bookId, StageKey.TOC_PARSE, purpose, hash);
            if (stored.isPresent()) {
                JsonNode answer = json.readTree(stored.get().json());
                if (answer.path("split").asBoolean(false) && pages.size() > 1) {
                    return split(pages); // this window was cut off before: do not pay for the same failure again
                }
                reused++;
                return read(answer.get("entries"));
            }
            context.checkActive();
            try {
                calls++;
                GenerationResult result = generation.complete(PromptCall.of(PROMPT,
                        variables(pages.size() == 1 ? "PDF page " + pages.get(0) : "PDF pages " + label, text),
                        CallContext.of("TOC_PARSE").forBook(bookId.value())));
                List<Entry> entries = TocParseStage.sanitize(read(json.readTree(result.structuredJson())
                        .get("entries")));
                String answer = json.writeValueAsString(Map.of("entries", entries));
                UUID callId = result.callId();
                context.fenced(t -> {
                    StageResults.save(t, bookId, StageKey.TOC_PARSE, purpose, hash, answer, callId);
                    return null;
                });
                return entries;
            } catch (ModelException e) {
                if (!"MODEL_OUTPUT_INVALID".equals(e.code())) {
                    throw e;
                }
                String why = finishReason(context).map(r -> "the answer ended with " + r).orElse("invalid answer");
                if (pages.size() == 1) {
                    failures.add("PDF page " + pages.get(0) + ": " + why);
                    return List.of();
                }
                String marker = json.writeValueAsString(Map.of("split", true, "entries", List.of()));
                context.fenced(t -> {
                    StageResults.save(t, bookId, StageKey.TOC_PARSE, purpose, hash, marker, null);
                    return null;
                });
                return split(pages);
            }
        }

        /** Asks for the two halves of a window that did not fit in one answer; they share a page when long enough. */
        private List<Entry> split(List<Integer> pages) {
            int middle = pages.size() / 2;
            boolean overlap = pages.size() > 2;
            List<Entry> first = window(pages.subList(0, overlap ? middle + 1 : middle));
            List<Entry> second = window(pages.subList(middle, pages.size()));
            return merge(first, second);
        }

    }

    /** The finish reason of the newest call of this execution, when the call log has one. */
    private Optional<String> finishReason(StageContext context) {
        try {
            var page = callLog.list(new LlmCallFilter("TOC_PARSE", null, null, null, null, context.bookId().value(),
                    null, context.traceId(), null, null, null), null, 1);
            if (page.items().isEmpty()) {
                return Optional.empty();
            }
            return callLog.find(page.items().get(0).id()).map(d -> d.result()).map(r -> r.get("finishReason"))
                    .map(Object::toString);
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /**
     * Appends {@code next} to {@code previous}: the leading entries of {@code next} that repeat the trailing entries
     * of {@code previous} (the overlap) are dropped, and so is an entry that repeats the one right before it.
     */
    static List<Entry> merge(List<Entry> previous, List<Entry> next) {
        int overlap = 0;
        for (int k = Math.min(previous.size(), next.size()); k > 0 && overlap == 0; k--) {
            boolean same = true;
            for (int i = 0; i < k && same; i++) {
                same = key(previous.get(previous.size() - k + i)).equals(key(next.get(i)));
            }
            if (same) {
                overlap = k;
            }
        }
        List<Entry> merged = new ArrayList<>(previous);
        for (int i = overlap; i < next.size(); i++) {
            Entry entry = next.get(i);
            if (merged.isEmpty() || !key(merged.get(merged.size() - 1)).equals(key(entry))) {
                merged.add(entry);
            }
        }
        return merged;
    }

    private static String key(Entry entry) {
        return SectionMapper.normalise(entry.title()) + "|" + (entry.page() == null ? "" : entry.page().strip());
    }

    private String contentsText(BookId bookId, List<Integer> pages) {
        StringBuilder text = new StringBuilder();
        String list = pages.stream().map(String::valueOf).collect(Collectors.joining(","));
        jdbc.query("SELECT page_no, text FROM book_page_active WHERE book_id = ? AND page_no IN (" + list
                + ") ORDER BY page_no", rs -> {
                    text.append("[PDF page ").append(rs.getInt(1)).append("]\n").append(rs.getString(2)).append("\n\n");
                }, bookId.value());
        return text.toString().strip();
    }

    private static Map<String, Object> variables(String pages, String text) {
        Map<String, Object> variables = new LinkedHashMap<>();
        variables.put("boundary", boundary(text));
        variables.put("tocPages", pages);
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

    static List<Entry> read(JsonNode node) {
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
}
