package retrievaleval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

/**
 * The stratified order of source passages. Strata are book x kind of section x third of the book (start, middle, end);
 * inside a stratum the passages are shuffled with the fixed seed, and the order takes one passage of each stratum in
 * turn, so any prefix of it is spread over the books, the kinds of section and the positions, and the same seed gives
 * the same order. Passages that are too short to carry a question are left out.
 */
final class Sampler {

    static final int MIN_CHARS = 200;

    private Sampler() {
    }

    static String stratum(Corpus.Passage p) {
        String kind = switch (p.kind()) {
            case "CHAPTER", "SECTION", "PART" -> "BODY";
            default -> p.kind();
        };
        int third = p.position() < 1.0 / 3 ? 0 : p.position() < 2.0 / 3 ? 1 : 2;
        return p.bookId() + "|" + kind + "|" + third;
    }

    static List<Corpus.Passage> order(Corpus corpus, long seed) {
        Map<String, List<Corpus.Passage>> strata = new TreeMap<>();
        for (Corpus.Passage p : corpus.passages) {
            if (p.text().length() >= MIN_CHARS) {
                strata.computeIfAbsent(stratum(p), k -> new ArrayList<>()).add(p);
            }
        }
        strata.forEach((key, list) -> {
            list.sort(Comparator.comparingInt(Corpus.Passage::ordinal));
            java.util.Collections.shuffle(list, new Random(seed ^ key.hashCode()));
        });
        List<Corpus.Passage> order = new ArrayList<>();
        for (int round = 0;; round++) {
            boolean any = false;
            for (List<Corpus.Passage> list : strata.values()) {
                if (round < list.size()) {
                    order.add(list.get(round));
                    any = true;
                }
            }
            if (!any) {
                return order;
            }
        }
    }
}
