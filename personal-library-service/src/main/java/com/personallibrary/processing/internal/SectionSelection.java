package com.personallibrary.processing.internal;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.personallibrary.processing.SectionTree.Source;

/**
 * Chooses between the trees the strategies produced for one book.
 *
 * <p><b>Rule.</b> A tree is eligible when it has at least {@value #MIN_ENTRIES} listed entries and at least half of
 * them were placed in the book. Its score is {@code placed * (1 + share) / 2}, where {@code share} is the placed
 * fraction: richness (how many entries got a place) weighted by placement quality (how many of those listed did). A
 * coarse outline of 3 entries scores at most 3 and loses to a printed contents that places 40 entries; a rich outline
 * of 80 placed entries scores 80 and beats a half-mapped contents (60 listed, 33 placed: 25.6). The highest score
 * wins; scores within {@value #TIE_PERCENT} percent of the best are a tie, which the more trustworthy source wins
 * (contents, then outline, then headings), because it carries the author's own titles and printed pages. No eligible
 * tree: the caller falls back to fixed blocks of pages.
 */
final class SectionSelection {

    static final int MIN_ENTRIES = 3;
    static final double MIN_PLACED_SHARE = 0.5;
    static final int TIE_PERCENT = 5;

    /** One strategy's tree, as the mapper placed it. */
    record Attempt(Source source, String label, int entries, int placed, SectionMapper.Result result) {

        double share() {
            return entries == 0 ? 0 : (double) placed / entries;
        }

        boolean eligible() {
            return entries >= MIN_ENTRIES && placed >= Math.ceil(entries * MIN_PLACED_SHARE);
        }

        double score() {
            return eligible() ? placed * (1 + share()) / 2 : 0;
        }

        /** For the stage summary: what was tried and how it did. */
        String describe() {
            return String.format(Locale.ROOT, "%s: %d of %d entries placed%s", label, placed, entries,
                    eligible() ? String.format(Locale.ROOT, ", score %.1f", score()) : ", not usable");
        }
    }

    private SectionSelection() {
    }

    static Optional<Attempt> choose(List<Attempt> attempts) {
        List<Attempt> eligible = attempts.stream().filter(Attempt::eligible).toList();
        if (eligible.isEmpty()) {
            return Optional.empty();
        }
        double best = eligible.stream().mapToDouble(Attempt::score).max().orElse(0);
        return eligible.stream().filter(a -> a.score() >= best * (100 - TIE_PERCENT) / 100.0)
                .min(Comparator.comparingInt((Attempt a) -> a.source().ordinal())
                        .thenComparing(Comparator.comparingDouble(Attempt::score).reversed()));
    }

    /** Why the winner won, for the stage summary. */
    static String reason(List<Attempt> attempts, Attempt winner) {
        long others = attempts.stream().filter(a -> a != winner && a.eligible()).count();
        if (others == 0) {
            return attempts.size() == 1 ? "the only candidate" : "the only usable candidate";
        }
        double best = attempts.stream().filter(Attempt::eligible).mapToDouble(Attempt::score).max().orElse(0);
        return winner.score() >= best ? "highest score" : "within " + TIE_PERCENT
                + " percent of the highest score, and the more trustworthy source";
    }
}
