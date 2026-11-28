package com.personallibrary.catalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Translates {@link CatalogCriteria} into a SQL condition over {@code book_card} (alias {@code c}) with named
 * parameters. Only identifiers fixed here and bound parameters reach the statement: no criteria value is concatenated
 * into SQL (search words are bound as one text parameter and quoted for {@code to_tsquery} inside it).
 *
 * <p>The condition uses the indexes of {@code book_card}: GIN on the tsvector, on the trigram columns and on the id
 * arrays; {@code unaccent} and {@code lower} are applied to the bound text, never to the columns.
 */
final class CatalogCriteriaSql {

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");

    /**
     * @param where  conditions joined with {@code AND}, {@code TRUE} when the criteria do not filter
     * @param score  an expression (double precision) ranking the match of the text, null without text
     * @param params the bound parameters of both
     */
    record Fragment(String where, String score, Map<String, Object> params) {
    }

    private CatalogCriteriaSql() {
    }

    static Fragment of(CatalogCriteria criteria) {
        List<String> conditions = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        String score = null;

        String tsquery = tsquery(criteria.text());
        if (tsquery != null) {
            String query = "to_tsquery('simple', unaccent(:tsq))";
            String folded = "lower(unaccent(:text))";
            // words and word beginnings, or a title that is nearly the text (typos), or the text nearly a word run of
            // the title or authors; "%" and "<%" use the trigram indexes, the similarity check tightens "%"
            conditions.add("(c.search_tsv @@ " + query + " OR (c.title_search % " + folded
                    + " AND similarity(c.title_search, " + folded + ") >= 0.5) OR (" + folded
                    + " <% c.title_search AND word_similarity(" + folded + ", c.title_search) >= 0.7) OR " + folded
                    + " <% c.authors_search)");
            score = "CAST(2.0 * ts_rank(c.search_tsv, " + query + ") + greatest(similarity(c.title_search, " + folded
                    + "), word_similarity(" + folded + ", c.title_search), word_similarity(" + folded
                    + ", c.authors_search)) AS double precision)";
            params.put("tsq", tsquery);
            params.put("text", criteria.text());
        }
        if (!criteria.authorIds().isEmpty()) {
            conditions.add("c.author_ids && CAST(:authors AS uuid[])");
            params.put("authors", SqlArrays.uuids(criteria.authorIds()));
        }
        if (!criteria.tagIds().isEmpty()) {
            conditions.add("c.tag_ids @> CAST(:tags AS uuid[])");
            params.put("tags", SqlArrays.uuids(criteria.tagIds()));
        }
        if (!criteria.categoryIds().isEmpty()) {
            conditions.add("c.category_ids && CAST(:categories AS uuid[])");
            params.put("categories", SqlArrays.uuids(criteria.categoryIds()));
        }
        if (!criteria.readingStatuses().isEmpty()) {
            conditions.add("c.reading_status = ANY (CAST(:statuses AS text[]))");
            params.put("statuses", SqlArrays.texts(
                    criteria.readingStatuses().stream().map(Enum::name).collect(Collectors.toList())));
        }
        if (criteria.favorite() != null) {
            conditions.add("c.favorite = :favorite");
            params.put("favorite", criteria.favorite());
        }
        if (!criteria.languages().isEmpty()) {
            conditions.add("lower(split_part(c.language, '-', 1)) = ANY (CAST(:languages AS text[]))");
            params.put("languages", SqlArrays.texts(criteria.languages()));
        }
        if (criteria.yearFrom() != null) {
            conditions.add("c.published_year >= :yearFrom");
            params.put("yearFrom", criteria.yearFrom());
        }
        if (criteria.yearTo() != null) {
            conditions.add("c.published_year <= :yearTo");
            params.put("yearTo", criteria.yearTo());
        }
        if (!criteria.indexingStatuses().isEmpty()) {
            conditions.add("c.status = ANY (CAST(:indexing AS text[]))");
            params.put("indexing", SqlArrays.texts(
                    criteria.indexingStatuses().stream().map(Enum::name).collect(Collectors.toList())));
        }
        return new Fragment(conditions.isEmpty() ? "TRUE" : String.join(" AND ", conditions), score, params);
    }

    /**
     * The words of {@code text} as a {@code to_tsquery} string in which every word is quoted and a prefix match
     * ({@code 'dom':* & 'des':*}), so the search works while typing; null when the text has no word.
     */
    static String tsquery(String text) {
        if (text == null) {
            return null;
        }
        List<String> words = new ArrayList<>();
        Matcher matcher = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (matcher.find()) {
            words.add("'" + matcher.group() + "':*");
        }
        return words.isEmpty() ? null : String.join(" & ", words);
    }
}
