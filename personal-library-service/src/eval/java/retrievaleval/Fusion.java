package retrievaleval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Reciprocal rank fusion of any number of legs, the generalisation of the production {@code RrfFusion} to a third leg:
 * a passage's score is the sum over the legs it is in of {@code weight / (k + rank)}, rank from 1. Ties keep the order of
 * first appearance reading the legs in the order given (so with two legs the result is the production one).
 */
final class Fusion {

    /** A passage with the score of the leg or fusion that ranked it. */
    record Ranked(UUID chunkId, double score) {
    }

    /** One hit of a question index: the question's own row and the passage it belongs to. */
    record QuestionHit(UUID chunkId, String questionId, double score) {
    }

    private Fusion() {
    }

    static List<Ranked> rrf(List<List<Ranked>> legs, double[] weights, int k, int limit) {
        Map<UUID, Double> score = new LinkedHashMap<>();
        for (int leg = 0; leg < legs.size(); leg++) {
            List<Ranked> hits = legs.get(leg);
            java.util.Set<UUID> seen = new java.util.HashSet<>();
            int rank = 0;
            for (Ranked hit : hits) {
                if (!seen.add(hit.chunkId())) {
                    continue; // a passage twice in one leg counts at its first place
                }
                rank++;
                score.merge(hit.chunkId(), weights[leg] / (k + rank), Double::sum);
            }
        }
        List<Ranked> fused = new ArrayList<>();
        score.forEach((id, s) -> fused.add(new Ranked(id, s)));
        fused.sort((a, b) -> Double.compare(b.score(), a.score())); // stable: ties stay in first-seen order
        return fused.size() > limit ? new ArrayList<>(fused.subList(0, limit)) : fused;
    }

    static List<Ranked> rrf(List<List<Ranked>> legs, int k, int limit) {
        double[] weights = new double[legs.size()];
        java.util.Arrays.fill(weights, 1.0);
        return rrf(legs, weights, k, limit);
    }

    /**
     * The passages of a list of question hits: a passage is as close as its closest question (the maximum over its
     * questions), in descending score; equal scores keep the order of the hits.
     */
    static List<Ranked> maxPerPassage(List<QuestionHit> hits, int limit) {
        Map<UUID, Double> best = new LinkedHashMap<>();
        for (QuestionHit hit : hits) {
            best.merge(hit.chunkId(), hit.score(), Math::max);
        }
        List<Ranked> ranked = new ArrayList<>();
        best.forEach((id, s) -> ranked.add(new Ranked(id, s)));
        ranked.sort((a, b) -> Double.compare(b.score(), a.score()));
        return ranked.size() > limit ? new ArrayList<>(ranked.subList(0, limit)) : ranked;
    }
}
