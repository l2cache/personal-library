package com.personallibrary.knowledge;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.knowledge.SectionSummaries.Level;
import com.personallibrary.knowledge.SectionSummaries.Stored;
import com.personallibrary.processing.BookIndex;
import com.personallibrary.processing.ProcessingService;
import com.personallibrary.processing.ProcessingView;
import com.personallibrary.processing.SectionService;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.BookId;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The reading view of the summaries of a book: the section tree in reading order with what the {@code SUMMARIZE} stage
 * made for each node, and the state of the stage so that an absence can be explained. Nothing here asks a model.
 *
 * <p>The overview carries no summary text except the book's own: the nodes only say whether they have a summary, how long
 * it is and how it was made, so its size grows with the number of sections, not with the text. The text of a section
 * (with the passages it rests on) is read with {@link #branch}.
 */
@Service
public class BookSummaries {

    /** The most sections of the tree the overview lists; {@code SummaryOverview.nodesTruncated} says when more exist. */
    public static final int MAX_NODES = 2000;
    /** The most sections {@link #branch} returns. */
    public static final int MAX_BRANCH = 200;

    /** The kinds of section that hold the book's own text; the same the stage summarises. */
    private static final Set<Kind> OWN_TEXT = Set.of(Kind.PART, Kind.CHAPTER, Kind.SECTION, Kind.APPENDIX);

    /**
     * What the stage did for the book: {@code NOT_RUN} (no job: the book predates the stage), {@code QUEUED} (waits to
     * start), {@code RUNNING} (including a wait for a model batch), {@code DONE}, {@code SKIPPED} (the book has nothing
     * to summarise; the reason is in {@code detail}) or {@code FAILED}.
     */
    public enum SummaryState { NOT_RUN, QUEUED, RUNNING, DONE, SKIPPED, FAILED }

    /**
     * How a node stands: {@code SUMMARIZED} (own summary), {@code GAP} (the model gave none), {@code PART} (a part is
     * never summarised itself), {@code FOLDED} (too little text for a summary of its own; it is read in the summary of the
     * chapter above) or {@code NONE} (no summary, and none above it covers it).
     */
    public enum SummaryCoverage { SUMMARIZED, GAP, PART, FOLDED, NONE }

    /**
     * A passage a summary rests on. {@code pdfPage} is 1-based; {@code readerPath} opens the reader at the passage with it
     * marked ({@code /books/{id}/read?page=..&hl=..&gen=..}).
     */
    public record SummarySupport(UUID chunkId, int pdfPage, String readerPath) {
    }

    /**
     * A summary with the passages it rests on. {@code level} is LEAF, CHAPTER or BOOK; {@code words} counts the text;
     * {@code sampled}: the model saw {@code chunksGiven} of the section's {@code chunksTotal} passages only;
     * {@code supports} are the passages that still exist, most important first.
     */
    public record SummaryText(Level level, String text, int words, @Schema(nullable = true) String model,
            Instant createdAt, boolean sampled, int chunksGiven, int chunksTotal, List<SummarySupport> supports) {
        public SummaryText {
            supports = List.copyOf(supports);
        }
    }

    /**
     * A section of the book. {@code parentId} is the nearest listed section above it (null at the top); {@code depth}
     * counts from 0. {@code pdfPage} (1-based) is null when the section's start could not be placed; {@code pdfPageEnd} is the page of its last character.
     * {@code summaryLevel}, {@code words}, {@code sampled}, {@code chunksGiven}, {@code chunksTotal},
     * {@code supportCount} and {@code createdAt} describe its own summary and are null or zero without one;
     * {@code gapReason} says why the model gave none.
     */
    public record SummaryNode(UUID sectionId, @Schema(nullable = true) UUID parentId, int ordinal, int depth, Kind kind,
            String title, @Schema(nullable = true) String printedPage, @Schema(nullable = true) Integer pdfPage,
            @Schema(nullable = true) Integer pdfPageEnd, SummaryCoverage coverage, @Schema(nullable = true) Level summaryLevel,
            int words, boolean sampled, int chunksGiven, int chunksTotal, int supportCount,
            @Schema(nullable = true) String gapReason) {
    }

    /** A section the stage could not summarise that is not in the section tree as it is now. */
    public record SummaryStrayGap(String title, String headingPath, String reason) {
    }

    /**
     * The overview. {@code state} and {@code detail} (the stage's result line, skip reason or error) explain what is there
     * or why nothing is; {@code waiting}: the stage waits for a model batch or for the owner's decision, so it changes
     * slowly; {@code book} is the summary of the whole book; {@code nodes} are the parts of the book that hold
     * its own text in reading order (at most {@link #MAX_NODES}); {@code summarised} counts the nodes with a summary of
     * their own and {@code gaps} those without one because the model gave none; {@code strayGaps} are gaps whose section
     * is not in the tree now; {@code unplacedSummaries} counts stored summaries whose section is not in the tree now
     * (the tree was rebuilt and the stage has not yet run again).
     */
    public record SummaryOverview(SummaryState state, @Schema(nullable = true) String detail, boolean waiting,
            @Schema(nullable = true) SummaryText book,
            List<SummaryNode> nodes, boolean nodesTruncated, int summarised, int gaps, List<SummaryStrayGap> strayGaps,
            int unplacedSummaries) {
        public SummaryOverview {
            nodes = List.copyOf(nodes);
            strayGaps = List.copyOf(strayGaps);
        }
    }

    /** The summary (or gap) of one section of a {@link SummaryBranch}. */
    public record SummaryBranchItem(UUID sectionId, @Schema(nullable = true) SummaryText summary,
            @Schema(nullable = true) String gapReason) {
    }

    /** The summaries of a section and of the sections below it in reading order; {@code truncated} when over the limit. */
    public record SummaryBranch(UUID sectionId, List<SummaryBranchItem> items, boolean truncated) {
        public SummaryBranch {
            items = List.copyOf(items);
        }
    }

    private final SectionService sections;
    private final SectionSummaries stored;
    private final ProcessingService processing;
    private final BookIndex index;

    BookSummaries(SectionService sections, SectionSummaries stored, ProcessingService processing, BookIndex index) {
        this.sections = sections;
        this.stored = stored;
        this.processing = processing;
        this.index = index;
    }

    /**
     * @throws ApiException {@code BOOK_NOT_FOUND} (404)
     */
    public SummaryOverview overview(BookId bookId) {
        Optional<SectionTree> tree = sections.tree(bookId); // 404 for an unknown book
        List<SectionTree.Section> listed = tree.map(t -> t.sections().stream().filter(s -> OWN_TEXT.contains(s.kind()))
                .toList()).orElse(List.of());
        List<Stored> rows = stored.stored(bookId);
        Map<UUID, SectionSummaries.Gap> gaps = new HashMap<>();
        List<SectionSummaries.Gap> allGaps = stored.gaps(bookId);
        for (SectionSummaries.Gap gap : allGaps) {
            gaps.put(gap.sectionId(), gap);
        }
        Map<UUID, Stored> bySection = new HashMap<>();
        Stored bookRow = null;
        for (Stored row : rows) {
            if (row.summary().level() == Level.BOOK) {
                bookRow = row;
            } else if (row.summary().sectionId() != null) {
                bySection.putIfAbsent(row.summary().sectionId(), row);
            }
        }
        long generation = index.chunkGeneration(bookId).orElse(-1L);

        Map<UUID, SectionTree.Section> byId = new HashMap<>();
        listed.forEach(s -> byId.put(s.id(), s));
        Map<UUID, Integer> depth = new HashMap<>();
        Map<UUID, Boolean> insideChapterSummary = new HashMap<>();
        Map<UUID, SectionTree.Section> all = new HashMap<>();
        tree.ifPresent(t -> t.sections().forEach(x -> all.put(x.id(), x)));
        List<SummaryNode> nodes = new ArrayList<>();
        int summarised = 0;
        int gapCount = 0;
        for (SectionTree.Section s : listed) {
            UUID parent = nearestListed(s, byId, all);
            int d = parent == null ? 0 : depth.get(parent) + 1;
            depth.put(s.id(), d);
            Stored own = bySection.get(s.id());
            boolean coveredAbove = parent != null && (insideChapterSummary.get(parent)
                    || (bySection.get(parent) != null && bySection.get(parent).summary().level() == Level.CHAPTER));
            insideChapterSummary.put(s.id(), coveredAbove);
            SectionSummaries.Gap gap = own == null ? gaps.get(s.id()) : null;
            SummaryCoverage coverage;
            if (own != null) {
                coverage = SummaryCoverage.SUMMARIZED;
                summarised++;
            } else if (gap != null) {
                coverage = SummaryCoverage.GAP;
                gapCount++;
            } else if (s.kind() == Kind.PART) {
                coverage = SummaryCoverage.PART;
            } else if (coveredAbove) {
                coverage = SummaryCoverage.FOLDED;
            } else {
                coverage = SummaryCoverage.NONE;
            }
            if (nodes.size() < MAX_NODES) {
                nodes.add(node(bookId, s, parent, d, coverage, own, gap));
            }
        }
        Set<UUID> inTree = new HashSet<>();
        if (tree.isPresent()) {
            tree.get().sections().forEach(s -> inTree.add(s.id()));
        }
        int unplaced = (int) bySection.keySet().stream().filter(id -> !inTree.contains(id)).count();
        List<SummaryStrayGap> stray = allGaps.stream().filter(g -> !inTree.contains(g.sectionId()))
                .map(g -> new SummaryStrayGap(g.title(), g.headingPath(), g.reason())).limit(50).toList();
        SummaryText book = bookRow == null ? null : texts(bookId, generation, List.of(bookRow)).get(0);
        StageState stage = stageState(bookId);
        return new SummaryOverview(stage.state(), stage.detail(), stage.waiting(), book, nodes, listed.size() > MAX_NODES, summarised, gapCount,
                stray, unplaced);
    }

    /**
     * The summary of a section and, unless {@code subtree} is false, of the sections below it, with the passages they
     * rest on, in reading order, at most {@link #MAX_BRANCH} sections.
     *
     * @throws ApiException {@code BOOK_NOT_FOUND} (404), {@code SECTION_NOT_FOUND} (404) when the section is not in the
     *                      book's section tree now
     */
    public SummaryBranch branch(BookId bookId, UUID sectionId, boolean subtree) {
        Optional<SectionTree> tree = sections.tree(bookId);
        SectionTree.Section root = tree.flatMap(t -> t.sections().stream().filter(s -> s.id().equals(sectionId))
                .findFirst()).orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "SECTION_NOT_FOUND",
                "The book has no section " + sectionId));
        Set<UUID> wanted = new LinkedHashSet<>();
        wanted.add(root.id());
        if (subtree) {
            Set<UUID> below = new HashSet<>(wanted);
            for (SectionTree.Section s : tree.get().sections()) { // pre-order: a parent comes before its children
                if (s.parentId() != null && below.contains(s.parentId())) {
                    below.add(s.id());
                    wanted.add(s.id());
                }
            }
        }
        Map<UUID, Stored> bySection = new HashMap<>();
        for (Stored row : stored.stored(bookId)) {
            if (row.summary().level() != Level.BOOK && row.summary().sectionId() != null
                    && wanted.contains(row.summary().sectionId())) {
                bySection.putIfAbsent(row.summary().sectionId(), row);
            }
        }
        Map<UUID, SectionSummaries.Gap> gaps = new HashMap<>();
        stored.gaps(bookId).stream().filter(g -> wanted.contains(g.sectionId())).forEach(g -> gaps.put(g.sectionId(), g));
        List<UUID> ids = new ArrayList<>();
        for (UUID id : wanted) {
            if (bySection.containsKey(id) || gaps.containsKey(id)) {
                ids.add(id);
            }
        }
        boolean truncated = ids.size() > MAX_BRANCH;
        if (truncated) {
            ids = ids.subList(0, MAX_BRANCH);
        }
        long generation = index.chunkGeneration(bookId).orElse(-1L);
        List<Stored> rows = ids.stream().map(bySection::get).filter(java.util.Objects::nonNull).toList();
        List<SummaryText> texts = texts(bookId, generation, rows);
        Map<UUID, SummaryText> textOf = new HashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            textOf.put(rows.get(i).summary().sectionId(), texts.get(i));
        }
        List<SummaryBranchItem> items = new ArrayList<>();
        for (UUID id : ids) {
            SectionSummaries.Gap gap = gaps.get(id);
            items.add(new SummaryBranchItem(id, textOf.get(id), textOf.containsKey(id) || gap == null ? null : gap.reason()));
        }
        return new SummaryBranch(sectionId, items, truncated);
    }

    private SummaryNode node(BookId bookId, SectionTree.Section s, UUID parent, int depth, SummaryCoverage coverage, Stored own,
            SectionSummaries.Gap gap) {
        if (own == null) {
            return new SummaryNode(s.id(), parent, s.ordinal(), depth, s.kind(), s.title(), s.printedPageLabel(),
                    s.pdfPageStart(), s.pdfPageEnd(), coverage, null, 0, false, 0, 0, 0, gap == null ? null : gap.reason());
        }
        SectionSummaries.SectionSummary m = own.summary();
        return new SummaryNode(s.id(), parent, s.ordinal(), depth, s.kind(), s.title(), s.printedPageLabel(), s.pdfPageStart(),
                s.pdfPageEnd(), coverage, m.level(), words(m.text()), m.sampled(), m.chunksGiven(), m.chunksTotal(),
                m.supportingChunkIds().size(), null);
    }

    /** The nearest section above {@code s} that the overview lists. */
    private static UUID nearestListed(SectionTree.Section s, Map<UUID, SectionTree.Section> listed,
            Map<UUID, SectionTree.Section> all) {
        UUID parent = s.parentId();
        int guard = 0;
        while (parent != null && !listed.containsKey(parent) && guard++ < 64) {
            SectionTree.Section up = all.get(parent);
            parent = up == null ? null : up.parentId();
        }
        return parent != null && listed.containsKey(parent) ? parent : null;
    }

    private List<SummaryText> texts(BookId bookId, long generation, List<Stored> rows) {
        Set<UUID> chunkIds = new LinkedHashSet<>();
        rows.forEach(r -> chunkIds.addAll(r.summary().supportingChunkIds()));
        Map<UUID, BookIndex.ChunkPlace> places = new HashMap<>();
        index.chunkPlaces(bookId, chunkIds).forEach(p -> places.put(p.id(), p));
        List<SummaryText> result = new ArrayList<>();
        for (Stored row : rows) {
            SectionSummaries.SectionSummary m = row.summary();
            List<SummarySupport> supports = new ArrayList<>();
            for (UUID id : m.supportingChunkIds()) {
                BookIndex.ChunkPlace place = places.get(id);
                if (place != null) {
                    supports.add(new SummarySupport(id, place.pageStart(), KnowledgeGraph.readerPath(bookId.value(),
                            place.pageStart(), place.coreStart(), place.charEnd(), generation)));
                }
            }
            result.add(new SummaryText(m.level(), m.text(), words(m.text()), row.model(), row.createdAt(), m.sampled(),
                    m.chunksGiven(), m.chunksTotal(), supports));
        }
        return result;
    }

    private record StageState(SummaryState state, String detail, boolean waiting) {
        StageState(SummaryState state, String detail) {
            this(state, detail, false);
        }
    }

    private StageState stageState(BookId bookId) {
        for (ProcessingView.StageView v : processing.view(bookId).stages()) {
            if (!v.stage().equals(SectionSummaries.STAGE)) {
                continue;
            }
            return switch (v.status()) {
                case "PENDING" -> v.waitingForOwner()
                        ? new StageState(SummaryState.QUEUED, "Waiting for your decision about batch indexing", true)
                        : new StageState(SummaryState.QUEUED, null);
                case "RUNNING" -> new StageState(SummaryState.RUNNING, null);
                case "AWAITING_BATCH" -> new StageState(SummaryState.RUNNING, "Waiting for the model vendor's batch", true);
                case "DONE" -> new StageState(SummaryState.DONE, v.summary());
                case "SKIPPED" -> new StageState(SummaryState.SKIPPED, v.summary());
                case "FAILED" -> new StageState(SummaryState.FAILED, v.error());
                default -> new StageState(SummaryState.NOT_RUN, null);
            };
        }
        return new StageState(SummaryState.NOT_RUN, null);
    }

    private static int words(String text) {
        String trimmed = text == null ? "" : text.strip();
        return trimmed.isEmpty() ? 0 : trimmed.split("\\s+").length;
    }
}
