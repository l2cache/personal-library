package retrievaleval;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Lexical overlap between a question and its source: the share of the question's content terms that occur in the
 * source, plain and weighted by inverse document frequency over the passages of the library (so a rare, distinctive term
 * of the passage counts more than a common one). A term is a lower-case, unaccented word of 3 or more letters or
 * digits, lightly stemmed, that is not a stop word; a term in more than {@value #COMMON_SHARE_PERCENT} percent of the
 * passages is a stop word too, whatever the language of the books.
 */
final class Lexical {

    static final int COMMON_SHARE_PERCENT = 30;

    private static final Set<String> STOP = Set.of("the", "and", "for", "are", "but", "not", "you", "all", "any", "can",
            "had", "her", "was", "one", "our", "out", "has", "have", "this", "that", "with", "from", "they", "will",
            "what", "when", "where", "which", "who", "whom", "why", "how", "does", "did", "its", "than", "then", "there",
            "their", "these", "those", "about", "into", "over", "such", "should", "would", "could", "been", "being",
            "also", "each", "other", "some", "more", "most", "very", "your", "between", "while", "after", "before");

    private final Map<String, Integer> documentFrequency = new HashMap<>();
    private final int documents;

    Lexical(List<String> corpusTexts) {
        this.documents = Math.max(1, corpusTexts.size());
        for (String text : corpusTexts) {
            for (String term : new HashSet<>(rawTerms(text))) {
                documentFrequency.merge(term, 1, Integer::sum);
            }
        }
    }

    /**
     * Terms of a text: normalised, stemmed, without stop words and without terms common to the library. A text made
     * only of common terms keeps them (its overlap is then measured on what it has, never silently 0).
     */
    Set<String> terms(String text) {
        Set<String> all = new LinkedHashSet<>(rawTerms(text));
        Set<String> result = new LinkedHashSet<>();
        for (String term : all) {
            if (!isCommon(term)) {
                result.add(term);
            }
        }
        return result.isEmpty() ? all : result;
    }

    /** What a source contains, common terms included: a question term is shared when the source has it at all. */
    private Set<String> contained(String source) {
        return new LinkedHashSet<>(rawTerms(source));
    }

    private boolean isCommon(String term) {
        int df = documentFrequency.getOrDefault(term, 0);
        return documents >= 20 && df * 100 > documents * COMMON_SHARE_PERCENT;
    }

    double idf(String term) {
        return Math.log((documents + 1.0) / (documentFrequency.getOrDefault(term, 0) + 1.0)) + 1.0;
    }

    /** Plain overlap: the share of the question's terms found in the source; 0 for a question without terms. */
    double overlap(String question, String source) {
        Set<String> q = terms(question);
        if (q.isEmpty()) {
            return 0;
        }
        Set<String> s = contained(source);
        long hit = q.stream().filter(s::contains).count();
        return hit / (double) q.size();
    }

    /** The same, each term weighted by its inverse document frequency: the measure the paraphrase filter uses. */
    double weightedOverlap(String question, String source) {
        Set<String> q = terms(question);
        if (q.isEmpty()) {
            return 0;
        }
        Set<String> s = contained(source);
        double total = 0;
        double hit = 0;
        for (String term : q) {
            double w = idf(term);
            total += w;
            if (s.contains(term)) {
                hit += w;
            }
        }
        return hit / total;
    }

    /** The most distinctive terms of a source, rarest first: what a paraphrase must not reuse. */
    List<String> distinctive(String source, int count) {
        List<String> terms = new ArrayList<>(terms(source));
        terms.sort((a, b) -> {
            int c = Double.compare(idf(b), idf(a));
            return c != 0 ? c : a.compareTo(b);
        });
        return terms.size() > count ? terms.subList(0, count) : terms;
    }

    /** Terms of the question that the source also has, for the retry instruction. */
    List<String> shared(String question, String source) {
        Set<String> s = contained(source);
        return terms(question).stream().filter(s::contains).toList();
    }

    static List<String> rawTerms(String text) {
        List<String> result = new ArrayList<>();
        if (text == null) {
            return result;
        }
        String plain = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        for (String word : plain.split("[^\\p{L}\\p{N}]+")) {
            if (word.length() < 3 || STOP.contains(word)) {
                continue;
            }
            result.add(stem(word));
        }
        return result;
    }

    /** A deliberately light stemmer (plural and common verb endings): equal forms of a word meet, nothing clever. */
    static String stem(String word) {
        String w = word;
        for (String suffix : new String[] {"ies", "ing", "ed", "es", "s"}) {
            if (w.length() - suffix.length() >= 4 && w.endsWith(suffix)) {
                return suffix.equals("ies") ? w.substring(0, w.length() - 3) + "y" : w.substring(0, w.length() - suffix.length());
            }
        }
        return w;
    }
}
