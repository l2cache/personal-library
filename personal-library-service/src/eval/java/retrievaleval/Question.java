package retrievaleval;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One test question.
 *
 * @param sources      the passage(s) it was written from: one (types a-e, h), two or three (f), one per book (g)
 * @param overlap      IDF-weighted lexical overlap with the text of its sources (0 to 1)
 * @param overlapPlain the plain share of the question's terms found in its sources
 * @param attempts     how many generations it took (paraphrases are regenerated when they reuse the passage's terms)
 */
record Question(String id, QuestionType type, String text, List<UUID> sources, double overlap, double overlapPlain,
        int attempts) {

    /** What became of the candidates of one type: the numbers of the shortfall and drop-rate tables. */
    record TypeReport(QuestionType type, int target, int minimum, int candidates, Map<String, Integer> dropped,
            int validated, int delivered) {

        int droppedTotal() {
            return dropped.values().stream().mapToInt(Integer::intValue).sum();
        }

        double dropRate() {
            return candidates == 0 ? 0 : droppedTotal() / (double) candidates;
        }

        /** OK, BELOW_TARGET (delivered under the target, at or over the minimum) or BELOW_MINIMUM. */
        String status() {
            return delivered >= target ? "OK" : delivered >= minimum ? "BELOW_TARGET" : "BELOW_MINIMUM";
        }
    }
}
