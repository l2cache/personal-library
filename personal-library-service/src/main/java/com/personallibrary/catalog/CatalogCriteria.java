package com.personallibrary.catalog;

import java.util.Collection;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.personallibrary.shared.ApiException;
import com.personallibrary.shared.TextFolding;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.http.HttpStatus;

/**
 * What a catalog search asks for: the one value object behind {@code GET /api/books}, serialisable as JSON so any
 * feature can keep criteria and evaluate them later. Every component narrows the result; an absent or empty one does
 * not filter. Sets are kept sorted and without duplicates, so equal criteria serialise to equal JSON.
 *
 * <p>Schema: {@code version} (currently {@value #CURRENT_VERSION}) is written with every serialisation. The reader is
 * tolerant: a missing version is read as 1, properties it does not know are ignored, a missing component does not
 * filter. Criteria of a newer version than this code knows are rejected ({@code CRITERIA_INVALID}) because they could
 * not be evaluated faithfully. Ids of authors, tags and categories that no longer exist are <em>dangling</em>:
 * {@link CatalogSearch} ignores them when it evaluates the criteria and reports them with the result.
 *
 * <p>Semantics: within {@code authorIds}, {@code categoryIds}, {@code readingStatuses}, {@code languages} and
 * {@code indexingStatuses} a book matches if it has <em>any</em> of the values; {@code tagIds} must <em>all</em> be on
 * the book. A category matches the books assigned to it or to any of its subcategories. {@code text} is a search of
 * title, subtitle and authors (whole words and word beginnings, accents and case ignored, tolerant of typos in the
 * title and author names).
 *
 * @param version         schema version, null reads as 1
 * @param text            free text, at most {@value #TEXT_MAX} characters; blank means none
 * @param languages       primary language subtags in lower case ({@code en} also matches {@code en-GB})
 * @param yearFrom        first publication year to include
 * @param yearTo          last publication year to include
 * @param indexingStatuses the readiness of the book's indexing
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonIgnoreProperties(ignoreUnknown = true)
public record CatalogCriteria(
        @Schema(nullable = true) Integer version,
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
    public static final int CURRENT_VERSION = 1;
    public static final CatalogCriteria NONE = new CatalogCriteria(null, null, null, null, null, null, null, null,
            null, null);

    private static final Pattern LANGUAGE = Pattern.compile("[a-z]{2,3}");

    /** Criteria of the current schema version. */
    public CatalogCriteria(String text, Set<UUID> authorIds, Set<UUID> tagIds, Set<UUID> categoryIds,
            Set<ReadingStatus> readingStatuses, Boolean favorite, Set<String> languages, Integer yearFrom,
            Integer yearTo, Set<IndexingStatus> indexingStatuses) {
        this(CURRENT_VERSION, text, authorIds, tagIds, categoryIds, readingStatuses, favorite, languages, yearFrom,
                yearTo, indexingStatuses);
    }

    public CatalogCriteria {
        if (version == null) {
            version = 1;
        }
        if (version < 1 || version > CURRENT_VERSION) {
            throw invalid("The criteria have version " + version + "; this application reads versions 1 to "
                    + CURRENT_VERSION);
        }
        String cleaned = TextFolding.clean(text);
        text = cleaned.isEmpty() ? null : cleaned.replaceAll("\\s+", " ");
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
        TreeSet<T> set = new TreeSet<>(values.stream().filter(java.util.Objects::nonNull).toList());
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
