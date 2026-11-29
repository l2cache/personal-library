package com.personallibrary.conversation.internal;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;

import com.personallibrary.conversation.Comparison;

/**
 * The unit of a comparison: the author. Books whose authors are the same people (names compared without case,
 * diacritics and punctuation, order ignored) are one unit, so two books by one author are one voice and a book with other
 * authors, also one that shares one of them, is another. A book without recorded authors is a unit of its own named after
 * its title, because nothing says whose voice it is.
 *
 * <p>Each book belongs to exactly one unit, so each passage does: that is what makes "an item cites only passages of its
 * own author" a rule that can be checked. An edited volume is attributed to the authors the catalog records for it (its
 * editors, or the contributors that were entered); the catalog has no per-chapter authors, so a chapter by another
 * contributor is not told apart.
 */
final class CompareUnits {

    /** A book as far as grouping needs it. */
    record BookInfo(UUID id, String title, List<String> authors) {
    }

    /** @param identity the grouping key; @param name what the owner reads */
    record Unit(String identity, String name, List<BookInfo> books) {
        List<Comparison.ComparedBook> refs() {
            return books.stream().map(b -> new Comparison.ComparedBook(b.id(), b.title())).toList();
        }
    }

    private CompareUnits() {
    }

    /** The units of the books, in the order their first book appears. */
    static List<Unit> of(List<BookInfo> books) {
        Map<String, List<BookInfo>> grouped = new LinkedHashMap<>();
        for (BookInfo book : books) {
            List<BookInfo> members = grouped.computeIfAbsent(identity(book), k -> new ArrayList<>());
            if (members.stream().noneMatch(b -> b.id().equals(book.id()))) {
                members.add(book);
            }
        }
        List<Unit> units = new ArrayList<>();
        grouped.forEach((identity, members) -> units.add(new Unit(identity, name(members.get(0)), List.copyOf(members))));
        return units;
    }

    static String identity(BookInfo book) {
        TreeSet<String> names = new TreeSet<>();
        for (String author : book.authors()) {
            String normal = normalise(author);
            if (!normal.isEmpty()) {
                names.add(normal);
            }
        }
        return names.isEmpty() ? "book:" + book.id() : String.join("|", names);
    }

    private static String name(BookInfo book) {
        List<String> authors = book.authors().stream().map(String::strip).filter(a -> !a.isEmpty()).toList();
        return authors.isEmpty() ? book.title() : String.join(", ", authors);
    }

    static String normalise(String name) {
        if (name == null) {
            return "";
        }
        String plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return plain.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
}
