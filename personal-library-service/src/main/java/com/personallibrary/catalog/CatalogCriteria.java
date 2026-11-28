package com.personallibrary.catalog;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.personallibrary.shared.ApiException;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;

/**
 * What a catalog search asks for: the one value object behind {@code GET /api/books} and, serialised as JSON, the
 * saved criteria of a smart collection. Every component narrows the result; an absent or empty one does not filter.
 * Sets are kept sorted and without duplicates, so equal criteria serialise to equal JSON.
 *
 * <p>Semantics: within {@code authorIds}, {@code categoryIds}, {@code readingStatuses}, {@code languages} and
 * {@code indexingStatuses} a book matches if it has <em>any</em> of the values; {@code tagIds} must <em>all</em> be on
 * the book. A category matches the books assigned to it or to any of its subcategories. {@code text} is a search of
 * title, subtitle and authors (whole words and word beginnings, accents and case ignored, tolerant of typos in the
 * title and author names).
 *
 * @param text            free text, at most {@value #TEXT_MAX} characters; blank means none
 * @param languages       primary language subtags in lower case ({@code en} also matches {@code en-GB})
 * @param yearFrom        first publication year to include
 * @param yearTo          last publication year to include
 * @param indexingStatuses the readiness of the book's indexing
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record CatalogCriteria(
        @Schema(nullable = true) String text,
        Set<UUID> authorIds,
        Set<UUID> tagIds,
        Set<UUID> categoryIds,
        Set<ReadingStatus> readingStatuses,
        @Schema(nullable = true) Boolean favorite,
        Set<String> languages,
        @Schema(nullable = true) Integer yearFrom,
        @Schema(nullable = true) Integer yearTo,
        Set<IndexingStatus> indexingStatuses) {

    public static final int TEXT_MAX = 200;
    public static final int SET_MAX = 50;
    public static final CatalogCriteria NONE = new CatalogCriteria(null, null, null, null, null, null, null, null,
            null, null);

    private static final Pattern LANGUAGE = Pattern.compile("[a-z]{2,3}");

    public CatalogCriteria {
        text = text == null || text.isBlank() ? null : text.strip().replaceAll("\\s+", " ");
        if (text != null && text.length() > TEXT_MAX) {
            throw invalid("The search text has at most " + TEXT_MAX + " characters");
        }
        authorIds = sorted(authorIds, "authors");
        tagIds = sorted(tagIds, "tags");
        categoryIds = sorted(categoryIds, "categories");
        readingStatuses = sorted(readingStatuses, "reading statuses");
        indexingStatuses = sorted(indexingStatuses, "indexing statuses");
        languages = sorted(languages == null ? null : languages.stream().map(CatalogCriteria::language).toList(),
                "languages");
        if (yearFrom != null && yearTo != null && yearFrom > yearTo) {
            throw invalid("The first year must not be after the last year");
        }
    }

    /** True when nothing filters: the criteria match every catalog-ready book. */
    @JsonIgnore
    public boolean isEmpty() {
        return equals(NONE);
    }

    private static <T extends Comparable<T>> Set<T> sorted(Collection<T> values, String what) {
        if (values == null) {
            return Collections.emptySortedSet();
        }
        TreeSet<T> set = new TreeSet<>(values);
        if (set.size() > SET_MAX) {
            throw invalid("At most " + SET_MAX + " " + what + " can be given");
        }
        return Collections.unmodifiableSortedSet(set);
    }

    private static String language(String code) {
        String primary = code == null ? "" : code.strip().toLowerCase(Locale.ROOT).split("[-_]")[0];
        if (!LANGUAGE.matcher(primary).matches()) {
            throw invalid("'" + code + "' is not a language code such as en or pt-BR");
        }
        return primary;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "CRITERIA_INVALID", message);
    }
}
