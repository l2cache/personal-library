package com.personallibrary.discovery.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

/** Which pairs of statements are judged when there are more than the decision takes: every voice before any repeats. */
class PairSelectionTest {

    /** Every pair of voices on one concept, in the order the finder sorts them (concept, rank, left, right). */
    private static List<ApproachesFinder.Candidate> allPairs(int voices) {
        List<ApproachesFinder.Candidate> pairs = new ArrayList<>();
        for (int left = 0; left < voices; left++) {
            for (int right = left + 1; right < voices; right++) {
                pairs.add(new ApproachesFinder.Candidate(0, 0, left, right, null, null));
            }
        }
        return pairs;
    }

    private static Set<Integer> voicesOf(List<ApproachesFinder.Candidate> pairs) {
        Set<Integer> voices = new TreeSet<>();
        pairs.forEach(c -> {
            voices.add(c.left());
            voices.add(c.right());
        });
        return voices;
    }

    @Test
    void theFirstPairsInOrderLeaveTheLastVoicesOutAndTheSelectionDoesNot() {
        List<ApproachesFinder.Candidate> pairs = allPairs(22);
        // the order alone compares voice 0 with the others: 21 pairs, 20 of them fit
        assertThat(voicesOf(pairs.subList(0, 20))).hasSize(21).doesNotContain(21);

        List<ApproachesFinder.Candidate> chosen = ApproachesFinder.diverse(pairs, 20);

        assertThat(chosen).hasSize(20).doesNotHaveDuplicates();
        assertThat(voicesOf(chosen)).hasSize(22);
    }

    @Test
    void everyVoiceAppearsBeforeAnyRepeatsWhenThereIsRoomForOnlyOnePairEach() {
        List<ApproachesFinder.Candidate> chosen = ApproachesFinder.diverse(allPairs(8), 4);

        assertThat(chosen).hasSize(4);
        assertThat(voicesOf(chosen)).hasSize(8);
    }

    @Test
    void whenThereIsRoomTheRestFollowsInTheOrderOfPreference() {
        List<ApproachesFinder.Candidate> pairs = allPairs(4);

        assertThat(ApproachesFinder.diverse(pairs, 20)).containsExactlyElementsOf(pairs);
    }
}
