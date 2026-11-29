package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.personallibrary.processing.BookIndex.ChunkText;
import com.personallibrary.processing.SectionTree;
import com.personallibrary.processing.SectionTree.Kind;

import org.junit.jupiter.api.Test;

/** What the stage summarises: which sections are units, which are chapters, which are top. */
class SummaryPlanTest {

    private final List<SectionTree.Section> sections = new ArrayList<>();
    private final List<ChunkText> chunks = new ArrayList<>();
    private long offset;

    /** Adds a section with {@code chars} characters of own text; returns its id. */
    private UUID add(UUID parent, int level, Kind kind, String title, int chars) {
        UUID id = UUID.randomUUID();
        long start = offset;
        offset += chars;
        sections.add(new SectionTree.Section(id, parent, sections.size(), level, kind, null, title, null, 1, 1, start,
                offset, null, null));
        if (chars > 0) {
            chunks.add(new ChunkText(UUID.randomUUID(), id, chunks.size(), 1, 1, "x".repeat(chars), "h" + chunks.size()));
        }
        return id;
    }

    private SummaryPlan.Plan plan() {
        // a parent's range must include its children: widen the ranges the way the section mapper does
        List<SectionTree.Section> widened = new ArrayList<>();
        for (SectionTree.Section s : sections) {
            long end = s.charEnd();
            for (SectionTree.Section c : sections) {
                if (s.id().equals(c.parentId()) || isBelow(c, s)) {
                    end = Math.max(end, c.charEnd());
                }
            }
            widened.add(new SectionTree.Section(s.id(), s.parentId(), s.ordinal(), s.level(), s.kind(), null, s.title(),
                    null, 1, 1, s.charStart(), end, null, null));
        }
        return SummaryPlan.of(new SectionTree(SectionTree.Source.TOC, 1, "t", widened), chunks);
    }

    private boolean isBelow(SectionTree.Section c, SectionTree.Section ancestor) {
        UUID p = c.parentId();
        while (p != null) {
            if (p.equals(ancestor.id())) {
                return true;
            }
            UUID current = p;
            p = sections.stream().filter(s -> s.id().equals(current)).findFirst().get().parentId();
        }
        return false;
    }

    @Test
    void aChapterWithoutSubsectionsIsOneTopLeaf() {
        add(null, 1, Kind.CHAPTER, "One", 3000);

        SummaryPlan.Plan plan = plan();

        assertThat(plan.leaves()).hasSize(1);
        assertThat(plan.leaves().get(0).top()).isTrue();
        assertThat(plan.chapters()).isEmpty();
        assertThat(plan.tops()).hasSize(1);
    }

    @Test
    void aChapterWithSubsectionsIsSummarisedFromItsLeavesAndOnlyTheChapterIsTop() {
        UUID chapter = add(null, 1, Kind.CHAPTER, "One", 500);
        UUID a = add(chapter, 2, Kind.SECTION, "A", 3000);
        UUID b = add(chapter, 2, Kind.SECTION, "B", 3000);

        SummaryPlan.Plan plan = plan();

        assertThat(plan.leaves()).extracting(SummaryPlan.Unit::sectionId).containsExactly(a, b);
        assertThat(plan.leaves()).noneMatch(SummaryPlan.Unit::top);
        assertThat(plan.chapters()).hasSize(1);
        assertThat(plan.chapters().get(0).sectionId()).isEqualTo(chapter);
        assertThat(plan.chapters().get(0).leafIds()).containsExactly(a, b);
        assertThat(plan.tops()).extracting(SummaryPlan.Unit::sectionId).containsExactly(chapter);
    }

    @Test
    void aSmallLeafIsNotSummarisedOnItsOwnButItsTextGoesToTheChapter() {
        UUID chapter = add(null, 1, Kind.CHAPTER, "One", 100);
        UUID big = add(chapter, 2, Kind.SECTION, "Big", 3000);
        UUID small = add(chapter, 2, Kind.SECTION, "Small", 300);

        SummaryPlan.Plan plan = plan();

        assertThat(plan.leaves()).extracting(SummaryPlan.Unit::sectionId).containsExactly(big);
        assertThat(plan.chapters().get(0).ownSections()).contains(chapter, small).doesNotContain(big);
    }

    @Test
    void aPartIsNeverSummarisedItsChaptersAreTop() {
        UUID part = add(null, 1, Kind.PART, "Part I", 0);
        UUID c1 = add(part, 2, Kind.CHAPTER, "One", 3000);
        UUID c2 = add(part, 2, Kind.CHAPTER, "Two", 3000);

        SummaryPlan.Plan plan = plan();

        assertThat(plan.chapters()).isEmpty();
        assertThat(plan.tops()).extracting(SummaryPlan.Unit::sectionId).containsExactly(c1, c2);
    }

    @Test
    void matterAtTheEndsAndTooLittleTextGiveNoUnit() {
        add(null, 1, Kind.FRONT_MATTER, "Preface", 5000);
        add(null, 1, Kind.BIBLIOGRAPHY, "References", 5000);
        add(null, 1, Kind.CHAPTER, "Tiny", 400);

        assertThat(plan().empty()).isTrue();
    }
}
