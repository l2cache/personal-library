package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** Running headers ("Summary 69") against the real heading line, and their removal from chunk text. */
class RunningHeaderTest {

    /** The layout of page 88 of a real handbook: the running header above the real heading "Summary". */
    @Test
    void aRunningHeaderIsNotTheHeadingWhenTheHeadingLineIsFurtherDown() {
        String page = "Summary 69\nthe end of the previous section continues here with more text\nand more text\n"
                + "and more text\nand more text\n\nSummary\nThis chapter showed how the parts fit together.\n";
        var found = SectionMapper.findDetailed(page, "Summary", false, 0, List.of());
        assertThat(found).isNotNull();
        assertThat(found.runningHeader()).isFalse();
        assertThat(found.offset()).isEqualTo(page.indexOf("\nSummary\nThis") + 1);
    }

    @Test
    void aRunningHeaderIsTheLastResortAndIsNotAHeading() {
        String page = "Summary 69\nThe text of the page goes on and on.\nMore text.\nMore text.\n";
        var found = SectionMapper.findDetailed(page, "Summary", false, 0, List.of());
        assertThat(found).isNotNull();
        assertThat(found.runningHeader()).isTrue();
        assertThat(found.offset()).isZero();
    }

    @Test
    void runningHeadersAndFootersAreLeftOutOfTheTextButNotOfTheOffsets() {
        String page = "Summary 69\nline one of the text\nline two of the text\nline three of the text\nline four\n69";
        var lines = PageFurniture.find(page, "69", 1000);
        assertThat(lines).hasSize(2);
        PageSpans spans = new PageSpans(List.of(new PageSpans.Page(1, 1000, 1000 + page.length(), "69")));
        PageFurniture furniture = new PageFurniture((s, e) -> page.substring((int) (s - 1000), (int) (e - 1000)),
                spans);
        String stripped = furniture.strip(1000, page);
        assertThat(stripped).doesNotContain("Summary 69").startsWith("line one").contains("line four");
        assertThat(stripped.strip()).doesNotEndWith("69");
    }

    @Test
    void aShortPageOrAPageWithoutLabelHasNoFurniture() {
        assertThat(PageFurniture.find("Summary 69\nbody\n69", "69", 0)).isEmpty();
        assertThat(PageFurniture.find("Summary 69\na\nb\nc\nd\n69", "", 0)).isEmpty();
    }
}
