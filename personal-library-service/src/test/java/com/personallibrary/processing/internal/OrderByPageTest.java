package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import com.personallibrary.processing.internal.SectionMapper.Entry;

import org.junit.jupiter.api.Test;

class OrderByPageTest {

    private static Entry e(String title, int level, Integer page) {
        return new Entry(title, level, null, page);
    }

    @Test
    void aBookmarkListedJustBelowItsPageMovesUp() {
        List<Entry> sorted = SectionMapper.orderByPage(List.of(e("Preface", 1, 5), e("Copyright", 1, 3),
                e("One", 1, 9)));
        assertThat(sorted).extracting(Entry::title).containsExactly("Copyright", "Preface", "One");
    }

    @Test
    void aBogusEarlyPageInTheMiddleOfAListIsUnplacedNotMovedToTheFront() {
        List<Entry> sorted = SectionMapper.orderByPage(List.of(e("One", 1, 10), e("Two", 1, 40), e("Three", 1, 80),
                e("Four", 1, 120), e("Bogus", 1, 1), e("Five", 1, 160)));
        assertThat(sorted).extracting(Entry::title).containsExactly("One", "Two", "Three", "Four", "Bogus", "Five");
        assertThat(sorted.get(4).pdfPage()).isNull();
        assertThat(sorted).filteredOn(x -> !x.title().equals("Bogus")).extracting(Entry::pdfPage)
                .containsExactly(10, 40, 80, 120, 160);
    }

    @Test
    void outlinePagesComeOutInOrderWhateverTheListedOrder() {
        Random random = new Random(11);
        for (int round = 0; round < 200; round++) {
            List<Entry> entries = new ArrayList<>();
            int chapters = 4 + random.nextInt(12);
            int page = 1;
            for (int c = 0; c < chapters; c++) {
                page += 1 + random.nextInt(30);
                entries.add(e("C" + c, 1, page));
                int sections = random.nextInt(4);
                int inner = page;
                for (int s = 0; s < sections; s++) {
                    inner += random.nextInt(4);
                    entries.add(e("C" + c + "." + s, 2, inner));
                }
            }
            // move a few chapters (with their sections) up or down by one place, as a sloppy outline does
            List<Entry> shuffled = new ArrayList<>(entries);
            for (int k = 0; k < 2; k++) {
                int i = random.nextInt(shuffled.size() - 1);
                if (shuffled.get(i).level() == 1 && shuffled.get(i + 1).level() == 1) {
                    java.util.Collections.swap(shuffled, i, i + 1);
                }
            }
            List<Entry> sorted = SectionMapper.orderByPage(shuffled);
            assertThat(sorted).hasSameSizeAs(shuffled);
            assertThat(sorted).extracting(Entry::title).containsExactlyInAnyOrderElementsOf(
                    shuffled.stream().map(Entry::title).toList());
            List<Integer> chapterPages = sorted.stream().filter(x -> x.level() == 1).map(Entry::pdfPage).toList();
            assertThat(chapterPages).isSorted();
        }
    }
}
