package retrievaleval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The library as the evaluation sees it: the retrievable passages (chunks of the books that are ready in the active
 * embedding space, in the section kinds production searches) with their books, heading paths, section summaries and the
 * stored vectors of the active space.
 */
final class Corpus {

    /** @param position 0 (start of the book) to 1 (end), by ordinal among the book's chunks */
    record Passage(UUID id, UUID bookId, String bookTitle, int ordinal, UUID sectionId, String kind, String headingPath,
            String text, double position, String sectionSummary) {

        /** "Book title › Part › Chapter › Section": the prefix of the variants that embed passages with their context. */
        String prefix() {
            return headingPath == null || headingPath.isBlank() ? bookTitle : bookTitle + " › " + headingPath;
        }
    }

    final String spaceKey;
    final String vendor;
    final String model;
    final int dimensions;
    final List<Passage> passages;
    final Map<UUID, Passage> byId = new LinkedHashMap<>();
    final Map<UUID, List<Passage>> byBook = new LinkedHashMap<>();
    final Map<UUID, float[]> vectors;
    final Map<UUID, Integer> index = new HashMap<>();

    Corpus(String spaceKey, String vendor, String model, int dimensions, List<Passage> passages, Map<UUID, float[]> vectors) {
        this.spaceKey = spaceKey;
        this.vendor = vendor;
        this.model = model;
        this.dimensions = dimensions;
        this.passages = List.copyOf(passages);
        this.vectors = vectors;
        for (int i = 0; i < this.passages.size(); i++) {
            Passage p = this.passages.get(i);
            byId.put(p.id(), p);
            index.put(p.id(), i);
            byBook.computeIfAbsent(p.bookId(), b -> new ArrayList<>()).add(p);
        }
    }

    List<UUID> books() {
        return List.copyOf(byBook.keySet());
    }

    String bookTitle(UUID bookId) {
        return byBook.get(bookId).get(0).bookTitle();
    }

    /** A short label of a book for tables: "B1 Title". */
    String bookLabel(UUID bookId) {
        int n = books().indexOf(bookId) + 1;
        String title = bookTitle(bookId);
        return "B" + n + " " + (title.length() > 40 ? title.substring(0, 40) + "…" : title);
    }

    /** The passage before and after {@code p} in its book (retrievable passages only), as many as exist. */
    List<Passage> neighbours(Passage p) {
        List<Passage> book = byBook.get(p.bookId());
        int at = book.indexOf(p);
        List<Passage> result = new ArrayList<>();
        if (at > 0) {
            result.add(book.get(at - 1));
        }
        if (at >= 0 && at + 1 < book.size()) {
            result.add(book.get(at + 1));
        }
        return result;
    }

    static double cosine(float[] a, float[] b) {
        double dot = 0;
        double na = 0;
        double nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return na == 0 || nb == 0 ? 0 : dot / Math.sqrt(na * nb);
    }
}
