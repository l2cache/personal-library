package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.personallibrary.processing.BookIndex.ChunkText;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.processing.SectionTree.Section;

/**
 * What the stage summarises, worked out from the section tree and the sizes of the chunks (no model, no database).
 *
 * <ul>
 *   <li>A <b>leaf unit</b> is a section of the book's own text (part, chapter, section, appendix; never the contents,
 *       index, bibliography, glossary or matter at the ends) that has no such section below it and holds at least
 *       {@link SummaryRules#MIN_LEAF_CHARS} characters. Smaller leaves are not summarised on their own; their text goes to
 *       the chapter above.</li>
 *   <li>A <b>chapter unit</b> is the outermost section that is not a part and has such sections below it. It is summarised
 *       from the summaries of the leaf units below and from the text of the sections in between and of the small
 *       leaves.</li>
 *   <li>A leaf unit that is not inside a chapter unit is <b>top</b> as well (a chapter without subsections).</li>
 * </ul>
 *
 * A part is never summarised itself; its chapters are its content. The book's summary is made from the top units.
 */
final class SummaryPlan {

    private static final Set<Kind> KINDS = EnumSet.of(Kind.PART, Kind.CHAPTER, Kind.SECTION, Kind.APPENDIX);

    /**
     * @param sectionId  the section the summary is about
     * @param ownSections the sections whose chunks are the unit's own text: the section itself and, for a chapter, every
     *                   section below it that is not a leaf unit
     * @param leafIds    for a chapter, the leaf units whose summaries it is made from, in reading order
     */
    record Unit(boolean chapter, UUID sectionId, int ordinal, String title, String headingPath, long charStart,
            long charEnd, boolean top, List<UUID> ownSections, List<UUID> leafIds) {
    }

    /** Leaf units and chapter units, each in reading order. */
    record Plan(List<Unit> leaves, List<Unit> chapters) {

        boolean empty() {
            return leaves.isEmpty() && chapters.isEmpty();
        }

        /** The units the book's summary is made from, in reading order. */
        List<Unit> tops() {
            List<Unit> tops = new ArrayList<>();
            leaves.stream().filter(Unit::top).forEach(tops::add);
            chapters.stream().filter(Unit::top).forEach(tops::add);
            tops.sort(java.util.Comparator.comparingInt(Unit::ordinal));
            return tops;
        }
    }

    private final SectionTree tree;
    private final Map<UUID, Integer> chars;
    private final List<Unit> leaves = new ArrayList<>();
    private final List<Unit> chapters = new ArrayList<>();

    private SummaryPlan(SectionTree tree, Map<UUID, Integer> chars) {
        this.tree = tree;
        this.chars = chars;
    }

    /** @param chunks the chunks of the book (any order) */
    static Plan of(SectionTree tree, List<ChunkText> chunks) {
        Map<UUID, Integer> chars = new java.util.HashMap<>();
        chunks.forEach(c -> chars.merge(c.sectionId(), c.text().length(), Integer::sum));
        SummaryPlan plan = new SummaryPlan(tree, chars);
        for (Section root : plan.below(null)) {
            plan.visit(root, false);
        }
        plan.leaves.sort(java.util.Comparator.comparingInt(Unit::ordinal));
        plan.chapters.sort(java.util.Comparator.comparingInt(Unit::ordinal));
        return new Plan(List.copyOf(plan.leaves), List.copyOf(plan.chapters));
    }

    private boolean isConsidered(Section s) {
        return s.resolved() && KINDS.contains(s.kind());
    }

    /** The sections of the book's own text directly below {@code parent} (null: the top), looking through unresolved ones. */
    private List<Section> below(UUID parent) {
        List<Section> result = new ArrayList<>();
        for (Section s : tree.sections()) {
            if (java.util.Objects.equals(s.parentId(), parent)) {
                if (isConsidered(s)) {
                    result.add(s);
                } else if (!s.resolved()) {
                    result.addAll(below(s.id()));
                }
            }
        }
        return result;
    }

    private int charsOf(UUID section) {
        return chars.getOrDefault(section, 0);
    }

    /** What the sections below {@code s} gave: the leaf units and the sections whose text no leaf unit covers. */
    private record Below(List<UUID> leafIds, List<UUID> otherSections) {
    }

    private Below visit(Section s, boolean insideChapter) {
        List<Section> kids = below(s.id());
        if (kids.isEmpty()) {
            if (charsOf(s.id()) >= SummaryRules.MIN_LEAF_CHARS) {
                leaves.add(new Unit(false, s.id(), s.ordinal(), s.title(), path(s), s.charStart(), s.charEnd(),
                        !insideChapter, List.of(s.id()), List.of()));
                return new Below(List.of(s.id()), List.of());
            }
            return new Below(List.of(), List.of(s.id()));
        }
        boolean chapter = s.kind() != Kind.PART && !insideChapter;
        List<UUID> leafIds = new ArrayList<>();
        List<UUID> others = new ArrayList<>();
        for (Section kid : kids) {
            Below below = visit(kid, insideChapter || chapter);
            leafIds.addAll(below.leafIds());
            others.addAll(below.otherSections());
        }
        if (s.kind() == Kind.PART) {
            return new Below(leafIds, others);
        }
        others.add(0, s.id());
        if (chapter && (!leafIds.isEmpty() || others.stream().mapToInt(this::charsOf).sum()
                >= SummaryRules.MIN_LEAF_CHARS)) {
            chapters.add(new Unit(true, s.id(), s.ordinal(), s.title(), path(s), s.charStart(), s.charEnd(), true,
                    List.copyOf(others), List.copyOf(leafIds)));
        }
        return new Below(leafIds, others);
    }

    private String path(Section s) {
        List<String> titles = new ArrayList<>();
        Section current = s;
        while (current != null) {
            titles.add(0, current.title());
            UUID parent = current.parentId();
            current = parent == null ? null : tree.sections().stream().filter(x -> x.id().equals(parent)).findFirst()
                    .orElse(null);
        }
        return String.join(" > ", titles);
    }
}
