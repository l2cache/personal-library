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
import com.personallibrary.model.BatchGateway;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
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
 * cut off at the model's output limit is split in two and both halves are asked again; a single page that still is cut
 * off is reported. A batch whose answer is invalid for another reason (the model does not follow the schema) is asked
 * once more and then reported as not read: splitting cannot fix it and every split is a paid call. A run makes at most
 * {@link #maxCalls} calls (a little more than two per page, which is what splitting every batch down to single pages
 * costs); the batches that are left are reported as not read.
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
    /** Calls a parse may make beyond two per page. */
    private static final int EXTRA_CALLS = 8;

    /** The most model calls a parse of this many pages makes, whatever the answers. */
    static int maxCalls(int pages) {
        return 2 * pages + EXTRA_CALLS;
    }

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
    private final JdbcTemplate jdbc;
    private final JsonMapper json;

    TocParser(GenerationGateway generation, PromptRepository prompts, StageResults results, JdbcTemplate jdbc,
            JsonMapper json) {
        this.generation = generation;
        this.prompts = prompts;
        this.results = results;
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Stores what vendor batches answered for windows ({@link Missing#key()} is the key of the work), the way an online
     * answer is stored: a valid answer as its entries, an answer cut off at the output limit as a split marker (or, for
     * one page, a final failure), an answer that is invalid for another reason as a first strike (asked again) and then
     * a final failure. A request the vendor did not answer is not stored: the next round asks again.
     */
    void apply(StageContext context, BookId bookId, List<BatchGateway.Item> items) {
        for (BatchGateway.Item item : items) {
            context.checkActive();
            String[] key = item.key().split("\\|");
            if (key.length != 3 || !item.answered() || item.generation() == null) {
                continue;
            }
            String purpose = key[0];
            String hash = key[1];
            int pages = Integer.parseInt(key[2]);
            BatchGateway.GenerationAnswer answer = item.generation();
            String label = purpose.substring(BATCH_PURPOSE.length());
            String stored;
            if (item.status() == BatchGateway.ItemStatus.SUCCEEDED) {
                stored = json.writeValueAsString(Map.of("entries", TocParseStage.sanitize(
                        read(json.readTree(answer.structuredJson()).get("entries")))));
            } else if (answer.truncated()) {
                stored = pages > 1 ? json.writeValueAsString(Map.of("split", true, "entries", List.of()))
                        : failed("PDF page " + label + ": the answer ended at the output limit");
            } else {
                boolean again = results.find(bookId, StageKey.TOC_PARSE, purpose, hash)
                        .map(s -> json.readTree(s.json()).has("invalid")).orElse(false);
                stored = again ? failed("PDF pages " + label + ": the answer was invalid twice (finish reason "
                        + (answer.finishReason() == null ? "unknown" : answer.finishReason()) + ")")
                        : json.writeValueAsString(Map.of("invalid", 1, "entries", List.of()));
            }
            UUID callId = answer.callId();
            context.fenced(t -> {
                StageResults.save(t, bookId, StageKey.TOC_PARSE, purpose, hash, stored, callId);
                return null;
            });
        }
    }

    private String failed(String reason) {
        return json.writeValueAsString(Map.of("failed", reason, "entries", List.of()));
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

    /**
     * A batch the parse needs: the page window that has no stored answer. {@code key} correlates the vendor's answer
     * with the window ({@code purpose|hash|pages}).
     */
    record Missing(String key, PromptCall call) {
    }

    /** Parses the contents on these pages. Throws what the model layer throws for an unavailable vendor. */
    Parsed parse(StageContext context, BookId bookId, List<PageRange> ranges) {
        return parse(context, bookId, ranges, null);
    }

    /**
     * As {@link #parse(StageContext, BookId, List)}; with a {@code collector} no model is called: the windows without a
     * stored answer are added to it (as vendor batch work) and contribute no entries.
     */
    Parsed parse(StageContext context, BookId bookId, List<PageRange> ranges, List<Missing> collector) {
        List<Integer> pages = pagesOf(ranges);
        Run run = new Run(context, bookId, maxCalls(pages.size()), collector);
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
        final int maxCalls;
        int calls;
        int reused;
        final List<String> failures = new ArrayList<>();

        final List<Missing> collector;

        Run(StageContext context, BookId bookId, int maxCalls, List<Missing> collector) {
            this.collector = collector;
            this.maxCalls = maxCalls;
            this.context = context;
            this.bookId = bookId;
        }

        /** The entries of these pages, asked as one batch and split in two when the answer is cut off. */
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
                if (answer.has("failed")) {
                    failures.add(answer.path("failed").asString("")); // a batch answer that was final and unusable
                    return List.of();
                }
                if (!answer.has("invalid")) {
                    reused++;
                    return read(answer.get("entries"));
                }
                // an invalid answer from a batch: ask again (a second invalid answer is final)
            }
            if (collector != null) {
                if (calls >= maxCalls) {
                    failures.add("PDF pages " + label + ": not asked, the limit of " + maxCalls
                            + " model calls for one parse was reached");
                    return List.of();
                }
                calls++;
                collector.add(new Missing(purpose + "|" + hash + "|" + pages.size(), PromptCall.of(PROMPT,
                        variables(pages.size() == 1 ? "PDF page " + pages.get(0) : "PDF pages " + label, text),
                        CallContext.of("TOC_PARSE").forBook(bookId.value()))));
                return List.of();
            }
            boolean retried = false;
            while (true) {
                if (calls >= maxCalls) {
                    failures.add("PDF pages " + label + ": not asked, the limit of " + maxCalls
                            + " model calls for one parse was reached");
                    return List.of();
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
                    if (!e.truncated()) {
                        // Not a length problem: a smaller batch would not help. Ask once more, then give the batch up.
                        if (!retried) {
                            retried = true;
                            continue;
                        }
                        failures.add("PDF pages " + label + ": the answer was invalid twice (finish reason "
                                + (e.finishReason() == null ? "unknown" : e.finishReason()) + ")");
                        return List.of();
                    }
                    if (pages.size() == 1) {
                        failures.add("PDF page " + pages.get(0) + ": the answer ended at the output limit");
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

    /**
     * Appends {@code next} to {@code previous}: the leading entries of {@code next} that repeat the trailing entries
     * of {@code previous} (the overlap) are dropped, and so is an entry that repeats the one right before it.
     */
    static List<Entry> merge(List<Entry> previous, List<Entry> next) {
        int overlap = 0;
        for (int k = Math.min(previous.size(), next.size()); k > 0 && overlap == 0; k--) {
            boolean same = true;
            for (int i = 0; i < k && same; i++) {
                same = same(previous.get(previous.size() - k + i), next.get(i));
            }
            if (same) {
                overlap = k;
            }
        }
        List<Entry> merged = new ArrayList<>(previous);
        for (int i = 0; i < overlap; i++) {
            // An entry that wraps over a page break was seen without its page on the first page: keep the page.
            int at = previous.size() - overlap + i;
            if (merged.get(at).page() == null && next.get(i).page() != null) {
                merged.set(at, next.get(i));
            }
        }
        for (int i = overlap; i < next.size(); i++) {
            Entry entry = next.get(i);
            if (merged.isEmpty() || !same(merged.get(merged.size() - 1), entry)) {
                merged.add(entry);
            } else if (merged.get(merged.size() - 1).page() == null && entry.page() != null) {
                merged.set(merged.size() - 1, entry);
            }
        }
        return merged;
    }

    /** The same title, and the same page unless one of them has none (an entry cut by a page break has none). */
    private static boolean same(Entry a, Entry b) {
        if (!SectionMapper.normalise(a.title()).equals(SectionMapper.normalise(b.title()))) {
            return false;
        }
        String pa = a.page() == null ? "" : a.page().strip();
        String pb = b.page() == null ? "" : b.page().strip();
        return pa.equals(pb) || pa.isEmpty() || pb.isEmpty();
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
