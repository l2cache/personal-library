package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import com.personallibrary.processing.internal.GlyphAlignment.Rect;
import com.personallibrary.processing.internal.PdfTextExtractor.Glyph;
import com.personallibrary.processing.internal.PdfTextExtractor.PageGeometry;

import org.junit.jupiter.api.Test;

/** The aligner on hand-made pages: a glyph per character, 6 x 12 pt, on a 600 x 800 pt page. */
class GlyphAlignmentTest {

    /** Glyphs of {@code text} laid out left to right from (x, y); white space leaves a gap and draws nothing. */
    private static void line(List<Glyph> glyphs, String text, double x, double y) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != ' ') {
                glyphs.add(new Glyph(String.valueOf(text.charAt(i)), x + 6 * i, y, 6, 12));
            }
        }
    }

    private static PageGeometry page(String text, List<Glyph> glyphs) {
        return new PageGeometry(1, text, 600, 800, glyphs);
    }

    @Test
    void aHyphenatedWordIsMatchedAcrossTwoLinesAndGivesTwoRectangles() {
        List<Glyph> glyphs = new ArrayList<>();
        line(glyphs, "an inter-", 50, 100);
        line(glyphs, "national word", 50, 120);
        String stored = "an international word"; // the extraction joined the word and dropped the hyphen
        GlyphAlignment alignment = GlyphAlignment.of(page(stored, glyphs));

        assertThat(alignment.quality()).isEqualTo(1.0);
        List<Rect> rects = alignment.rectangles(stored.indexOf("international"), stored.length());
        assertThat(rects).hasSize(2);
        assertThat(rects.get(1).y()).isGreaterThan(rects.get(0).y());
    }

    @Test
    void aLigatureGlyphStandsForSeveralCharacters() {
        List<Glyph> glyphs = new ArrayList<>();
        glyphs.add(new Glyph("\uFB01", 50, 100, 8, 12)); // fi
        line(glyphs, "nd it", 58, 100);
        String stored = "find it";
        GlyphAlignment alignment = GlyphAlignment.of(page(stored, glyphs));

        assertThat(alignment.quality()).isEqualTo(1.0);
        assertThat(alignment.rectangles(0, 4)).hasSize(1);
        assertThat(alignment.usable(0, stored.length(), 0.9)).isTrue();
    }

    @Test
    void aRunningHeaderInsideTheRangeIsMarkedByTheAlignerItselfAndLeftOutByTheService() {
        List<Glyph> glyphs = new ArrayList<>();
        line(glyphs, "Summary 21", 50, 40);
        line(glyphs, "first body line", 50, 100);
        line(glyphs, "second body line", 50, 120);
        String stored = "Summary 21\nfirst body line\nsecond body line";
        GlyphAlignment alignment = GlyphAlignment.of(page(stored, glyphs));

        assertThat(alignment.rectangles(0, stored.length())).hasSize(3);
        // the sub-range after the header, which the service computes from the furniture lines
        assertThat(alignment.rectangles(stored.indexOf("first"), stored.length())).hasSize(2);
    }

    @Test
    void twoColumnsGiveRectanglesInTheirOwnColumn() {
        List<Glyph> glyphs = new ArrayList<>();
        line(glyphs, "left column one", 40, 100);
        line(glyphs, "left column two", 40, 120);
        line(glyphs, "right column one", 340, 100);
        line(glyphs, "right column two", 340, 120);
        String stored = "left column one\nleft column two\nright column one\nright column two"; // reading order
        GlyphAlignment alignment = GlyphAlignment.of(page(stored, glyphs));

        List<Rect> right = alignment.rectangles(stored.indexOf("right"), stored.length());

        assertThat(right).hasSize(2);
        assertThat(right).allSatisfy(r -> assertThat(r.x()).isGreaterThan(0.5));
        List<Rect> left = alignment.rectangles(0, stored.indexOf("right"));
        assertThat(left).allSatisfy(r -> assertThat(r.x() + r.width()).isLessThan(0.5));
    }

    @Test
    void textThatThePageDoesNotDrawIsNotMatched() {
        List<Glyph> glyphs = new ArrayList<>();
        line(glyphs, "completely different words here", 50, 100);
        GlyphAlignment alignment = GlyphAlignment.of(page("zzz qqq xxx www yyy vvv uuu ttt", glyphs));

        assertThat(alignment.quality()).isLessThan(0.5);
        assertThat(alignment.usable(0, 31, 0.9)).isFalse();
    }

    @Test
    void theQualityIsMeasuredOverTheRangeNotOverThePage() {
        // a clean sentence, then a figure page worth of characters that were extracted but are not drawn as glyphs
        List<Glyph> glyphs = new ArrayList<>();
        line(glyphs, "A clean sentence of ordinary words.", 50, 100);
        String clean = "A clean sentence of ordinary words.";
        String figure = "\n#### ???? #### ???? #### ???? #### ???? #### ???? #### ???? #### ???? #### ????";
        GlyphAlignment alignment = GlyphAlignment.of(page(clean + figure, glyphs));

        assertThat(alignment.quality()).isLessThan(0.9); // the whole page is not good
        assertThat(alignment.usable(0, clean.length(), 0.9)).isTrue(); // the range is
        assertThat(alignment.usable(clean.length(), clean.length() + figure.length(), 0.9)).isFalse();
    }

    @Test
    void aRangeWhoseFirstOrLastCharacterHasNoGlyphIsNotUsable() {
        List<Glyph> glyphs = new ArrayList<>();
        line(glyphs, "middle part of the range is fine", 50, 100);
        String stored = "@@ middle part of the range is fine @@";
        GlyphAlignment alignment = GlyphAlignment.of(page(stored, glyphs));

        assertThat(alignment.usable(0, stored.length(), 0.5)).isFalse();
        assertThat(alignment.usable(3, stored.length() - 3, 0.9)).isTrue();
    }

    @Test
    void textTurnedAgainstThePageIsAFewRunsNotOneRectanglePerGlyph() {
        List<Glyph> glyphs = new ArrayList<>();
        String word = "verticaltext";
        for (int i = 0; i < word.length(); i++) {
            glyphs.add(new Glyph(String.valueOf(word.charAt(i)), 100, 100 + 6 * i, 12, 6)); // 12 wide, 6 high, stacked
        }
        GlyphAlignment alignment = GlyphAlignment.of(page(word, glyphs));

        assertThat(alignment.rectangles(0, word.length())).hasSizeLessThanOrEqualTo(2);
    }
}
