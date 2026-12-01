package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationTool;
import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.retrieval.FoundPassage;
import com.personallibrary.retrieval.PassageRetriever;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.shared.BookId;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tools of a {@code RESEARCH} answer: {@code search_passages}, {@code get_outline} and {@code read_passage}, bound to
 * the scope of the question. The scope is enforced here and again by the retriever: a book handle that is not one of the
 * consulted books, a section handle that no outline of this answer showed, and a section outside a section scope are
 * refused with a text that starts with {@code Error:}, which the model reads and the answer goes on. Every passage a tool
 * returns gets a label ({@code P1}, {@code P2}, ... in the order first returned; the same chunk keeps its label) and is
 * kept, so the answer can cite it like any retrieved passage.
 *
 * <p>An instance belongs to one answer and is used by one thread at a time (the calls of one round are sequential).
 */
public final class ResearchTools {

    /** Passages one answer can label. */
    static final int MAX_PASSAGES = 40;
    static final int PASSAGES_PER_CALL = 6;
    /** A passage found by a search is shown short; {@code read_passage} shows it as the other intents' answers see it. */
    public static final int SEARCH_PASSAGE_CHARS = 1500;
    public static final int READ_PASSAGE_CHARS = AnswerComposer.PASSAGE_PROMPT_CHARS;
    /**
     * Tool calls one answer may make, whatever the rounds: the call after the last is refused with an {@code Error:}
     * result and the answer records that it stopped at its limit.
     */
    public static final int MAX_TOOL_CALLS = 24;
    /**
     * Characters of passage text all tool results of one answer show together: what the claim check can hold without
     * cutting a passage ({@link ClaimSupport#STATE_CHARS}).
     */
    static final int SHOWN_BUDGET_CHARS = ClaimSupport.STATE_CHARS;
    static final int MAX_SECTIONS = 120;
    static final int MAX_BOOKS = 50;
    static final int MAX_OUTLINE_LEVEL = 3;
    static final int READ_LIMIT = 4;
    static final int MAX_QUERY_CHARS = 500;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ScopeResolution resolution;
    private final PassageRetriever retriever;
    private final SectionService sections;
    private final RetrievalSettings settings;
    private final CallContext context;
    private final List<AnswerComposer.Labelled> labelled = new ArrayList<>();
    private final Map<UUID, String> labelOfChunk = new HashMap<>();
    private final Map<String, SectionTree.Section> sectionOfHandle = new LinkedHashMap<>();
    private final Map<String, UUID> bookOfSection = new HashMap<>();
    private int calls;
    private int refused;
    private int shownChars;
    private boolean limitReached;

    public ResearchTools(ScopeResolution resolution, PassageRetriever retriever, SectionService sections,
            RetrievalSettings settings, CallContext context) {
        this.resolution = resolution;
        this.retriever = retriever;
        this.sections = sections;
        this.settings = withoutFilter(settings);
        this.context = context;
    }

    /** One passage and no relevance filter per tool search (the model judges what it reads). */
    private static RetrievalSettings withoutFilter(RetrievalSettings s) {
        return new RetrievalSettings(s.version(), s.mode(), PASSAGES_PER_CALL, s.candidates(), s.vectorWeight(),
                s.textWeight(), s.rrfK(), s.diversify(), s.perBookMin(), s.perBookMax(), s.neighbours(),
                s.maxMergedChunks(), s.includeBibliography(), s.includePublisherMatter(), s.perBookFloor(),
                RetrievalSettings.Relevance.off(), false, s.rerank());
    }

    public List<GenerationTool> tools() {
        return List.of(
                new GenerationTool("search_passages",
                        "Searches the books in scope for passages that bear on a query. Optional: book (a handle B1, B2, ... "
                                + "from get_outline) to look in one book only.",
                        """
                        {"type":"object","properties":{"query":{"type":"string"},"book":{"type":"string"}},
                         "required":["query"]}""", args -> guarded(() -> search(args))),
                new GenerationTool("get_outline",
                        "Without arguments: the books in scope with handles B1, B2, ... With book: the sections of that "
                                + "book with handles S1, S2, ... to read.",
                        """
                        {"type":"object","properties":{"book":{"type":"string"}}}""", args -> guarded(() -> outline(args))),
                new GenerationTool("read_passage",
                        "Reads the passages of one section, in reading order, by its handle from get_outline. Optional: "
                                + "offset to continue where an earlier read stopped.",
                        """
                        {"type":"object","properties":{"section":{"type":"string"},"offset":{"type":"integer"}},
                         "required":["section"]}""", args -> guarded(() -> read(args))));
    }

    /** The passages returned so far, labelled. */
    public synchronized List<AnswerComposer.Labelled> passages() {
        return List.copyOf(labelled);
    }

    public synchronized int calls() {
        return calls;
    }

    public synchronized int refused() {
        return refused;
    }

    /** A budget (tool calls, passages, shown text) ran out: the model was told and the answer may be incomplete. */
    public synchronized boolean stoppedAtLimit() {
        return limitReached;
    }

    private interface Body {
        String run();
    }

    /** A refused or failed request is a result the model reads, never an exception that ends the answer. */
    private synchronized String guarded(Body body) {
        if (calls >= MAX_TOOL_CALLS) {
            refused++;
            limitReached = true;
            return "Error: the budget of " + MAX_TOOL_CALLS + " tool calls is used up; write the answer from the passages"
                    + " you have.";
        }
        calls++;
        try {
            return body.run();
        } catch (Refusal e) {
            refused++;
            return "Error: " + e.getMessage();
        } catch (com.personallibrary.shared.ApiException e) {
            refused++;
            return "Error: " + e.code() + " " + e.getMessage();
        } catch (RuntimeException e) {
            refused++;
            return "Error: the request could not be handled (" + e.getClass().getSimpleName() + ")";
        }
    }

    private static final class Refusal extends RuntimeException {
        Refusal(String message) {
            super(message);
        }
    }

    private static JsonNode parse(String args) {
        try {
            JsonNode node = JSON.readTree(args == null || args.isBlank() ? "{}" : args);
            if (!node.isObject()) {
                throw new Refusal("the arguments must be a JSON object");
            }
            return node;
        } catch (tools.jackson.core.JacksonException e) {
            throw new Refusal("the arguments are not valid JSON");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asString();
    }

    private ScopeResolution.ConsultedBook book(String handle) {
        if (handle != null && handle.matches("B\\d{1,4}")) {
            int index = Integer.parseInt(handle.substring(1)) - 1;
            if (index >= 0 && index < resolution.books().size()) {
                return resolution.books().get(index);
            }
        }
        throw new Refusal("no book " + handle + " in the scope of this question; get_outline lists the books");
    }

    private String search(String args) {
        JsonNode node = parse(args);
        String query = text(node, "query");
        if (query == null || query.isBlank()) {
            throw new Refusal("query is required");
        }
        UUID only = node.has("book") && !node.get("book").isNull() ? book(text(node, "book")).bookId() : null;
        var result = retriever.retrieve(Texts.cut(query.strip(), MAX_QUERY_CHARS), resolution, settings, context);
        List<FoundPassage> found = result.passages().stream().filter(p -> only == null || p.book().id().equals(only))
                .limit(PASSAGES_PER_CALL).toList();
        return format(found, "No passage in the scope matches this query.", SEARCH_PASSAGE_CHARS);
    }

    private String outline(String args) {
        JsonNode node = parse(args);
        if (!node.has("book") || node.get("book").isNull()) {
            StringBuilder out = new StringBuilder("Books in scope (" + resolution.bookCount() + "):\n");
            List<ScopeResolution.ConsultedBook> books = resolution.books();
            for (int i = 0; i < Math.min(books.size(), MAX_BOOKS); i++) {
                out.append('B').append(i + 1).append(' ').append(books.get(i).title());
                if (!books.get(i).authors().isEmpty()) {
                    out.append(" — ").append(String.join(", ", books.get(i).authors()));
                }
                out.append('\n');
            }
            if (resolution.bookCount() > MAX_BOOKS) {
                out.append("... and ").append(resolution.bookCount() - MAX_BOOKS)
                        .append(" more; search_passages finds them without a handle.\n");
            }
            return out.toString();
        }
        ScopeResolution.ConsultedBook book = book(text(node, "book"));
        SectionTree tree = sections.tree(new BookId(book.bookId())).orElse(null);
        if (tree == null) {
            return "This book has no section outline; use search_passages.";
        }
        ScopeResolution.SectionSpan span = resolution.section();
        StringBuilder out = new StringBuilder("Sections of " + book.title() + ":\n");
        int shown = 0;
        for (SectionTree.Section s : tree.sections()) {
            if (!s.resolved() || s.level() > MAX_OUTLINE_LEVEL || s.charEnd() <= s.charStart()) {
                continue;
            }
            if (span != null && (s.charStart() < span.charStart() || s.charEnd() > span.charEnd())) {
                continue;
            }
            if (shown == MAX_SECTIONS) {
                out.append("... more sections are not listed; search_passages finds them.\n");
                break;
            }
            String handle = handleOf(s, book.bookId());
            out.append(handle).append("  ").append("  ".repeat(s.level() - 1)).append(s.title());
            if (s.printedPageLabel() != null) {
                out.append(" (p. ").append(s.printedPageLabel()).append(')');
            }
            out.append('\n');
            shown++;
        }
        return out.toString();
    }

    private String handleOf(SectionTree.Section section, UUID bookId) {
        for (Map.Entry<String, SectionTree.Section> e : sectionOfHandle.entrySet()) {
            if (e.getValue().id().equals(section.id())) {
                return e.getKey();
            }
        }
        String handle = "S" + (sectionOfHandle.size() + 1);
        sectionOfHandle.put(handle, section);
        bookOfSection.put(handle, bookId);
        return handle;
    }

    private String read(String args) {
        JsonNode node = parse(args);
        String handle = text(node, "section");
        SectionTree.Section section = handle == null ? null : sectionOfHandle.get(handle);
        if (section == null) {
            throw new Refusal("no section " + handle + " in the outlines you have seen; call get_outline with a book first");
        }
        int offset = node.has("offset") && node.get("offset").isNumber() ? Math.max(0, node.get("offset").asInt()) : 0;
        List<FoundPassage> found = retriever.readSpan(resolution, bookOfSection.get(handle), section.charStart(),
                section.charEnd(), offset, READ_LIMIT);
        return format(found, "This section has no (more) passages.", READ_PASSAGE_CHARS);
    }

    /**
     * The passages as the model sees them, each cut to {@code maxChars} of its own text. A passage that was labelled
     * before is shown longer when this call shows more of it (a read after a search); the label keeps the longest
     * text shown, which is what the claim check judges against.
     */
    private String format(List<FoundPassage> found, String none, int maxChars) {
        if (found.isEmpty()) {
            return none;
        }
        StringBuilder out = new StringBuilder();
        for (FoundPassage p : found) {
            String core = CitationBuilder.coreText(p);
            int want = Math.min(maxChars, core.length());
            String label = labelOfChunk.get(p.chunkId());
            int shown = maxChars;
            if (label == null) {
                if (labelled.size() >= MAX_PASSAGES) {
                    limitReached = true;
                    out.append("(passage limit reached: no further passage can be cited)\n");
                    break;
                }
                if (shownChars + want > SHOWN_BUDGET_CHARS) {
                    limitReached = true;
                    out.append("(reading budget reached: no further passage can be shown)\n");
                    break;
                }
                label = "P" + (labelled.size() + 1);
                labelOfChunk.put(p.chunkId(), label);
                labelled.add(new AnswerComposer.Labelled(label, p, maxChars));
                shownChars += want;
            } else {
                int index = Integer.parseInt(label.substring(1)) - 1;
                AnswerComposer.Labelled current = labelled.get(index);
                int before = Math.min(current.shownChars(), core.length());
                if (want > before) {
                    if (shownChars - before + want > SHOWN_BUDGET_CHARS) {
                        limitReached = true;
                        shown = current.shownChars(); // no more of it can be shown: it stays as it was
                    } else {
                        labelled.set(index, new AnswerComposer.Labelled(label, p, maxChars));
                        shownChars += want - before;
                    }
                }
            }
            out.append('[').append(label).append("] ").append(AnswerComposer.header(p)).append('\n')
                    .append(Texts.cut(core, shown).replaceAll("\\s+", " ").strip()).append("\n\n");
        }
        return out.toString();
    }
}
