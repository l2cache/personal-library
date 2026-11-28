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
 * parameters. Only identifiers fixed here and bound parameters reach the statement.
 *
 * <p>Text search never builds a {@code to_tsquery} string from user input. The words are folded in SQL
 * ({@code unaccent}, then quotes and backslashes replaced by spaces, because {@code unaccent} can turn modifier
 * letters into quotes), parsed by {@code plainto_tsquery}, which cannot fail, and only then turned into prefix terms
 * by rewriting its output; so no input can cause a tsquery syntax error. Terms with symbols ({@code C++}, {@code C#},
 * {@code .NET}, {@code F#}) cannot be words of a full-text or trigram index; they are matched exactly as written
 * against {@code book_card.symbol_terms}, the lower-case unaccented symbol terms of title, subtitle and authors that
 * the catalog projector stores (GIN indexed; see {@link #parse} for what counts as a symbol term).
 *
 * <p>The condition uses the indexes of {@code book_card}: GIN on the tsvector, on the trigram columns and on the id
 * arrays; {@code unaccent} and {@code lower} are applied to the bound text, never to the columns.
 */
final class CatalogCriteriaSql {

    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");
    private static final String SYMBOLS = "+#@&";

    /**
     * The text of a search split into words (prefix-matched through the full-text index) and literal terms (matched as
     * written because they contain symbols).
     */
    record ParsedText(List<String> words, List<String> literals) {

        boolean isEmpty() {
            return words.isEmpty() && literals.isEmpty();
        }
    }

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
        return of(criteria, "");
    }

    private static final java.util.regex.Pattern PARAM = java.util.regex.Pattern.compile("(?<![:\\w]):(\\w+)");

    /**
     * The same fragment with every bound parameter name prefixed, so several fragments (a collection scope next to a
     * text search) can share one statement.
     */
    static Fragment of(CatalogCriteria criteria, String prefix) {
        Fragment plain = build(criteria);
        if (prefix.isEmpty()) {
            return plain;
        }
        Map<String, Object> renamed = new LinkedHashMap<>();
        plain.params().forEach((name, value) -> renamed.put(prefix + name, value));
        return new Fragment(rename(plain.where(), prefix), plain.score() == null ? null : rename(plain.score(), prefix),
                renamed);
    }

    private static String rename(String sql, String prefix) {
        return PARAM.matcher(sql).replaceAll(m -> java.util.regex.Matcher.quoteReplacement(":" + prefix + m.group(1)));
    }

    private static Fragment build(CatalogCriteria criteria) {
        List<String> conditions = new ArrayList<>();
        Map<String, Object> params = new LinkedHashMap<>();
        String score = null;

        ParsedText parsed = parse(criteria.text());
        if (!parsed.isEmpty()) {
            String folded = "lower(unaccent(:words))";
            String query = null;
            List<String> exact = new ArrayList<>();
            if (!parsed.words().isEmpty()) {
                // plainto_tsquery cannot fail; its output ('a' & 'b') becomes prefix terms ('a':* & 'b':*)
                query = "to_tsquery('simple', regexp_replace(plainto_tsquery('simple', lower(translate("
                        + "unaccent(:words), '''\"\\', '   ')))::text, '''( &|$)', ''':*\\1', 'g'))";
                exact.add("c.search_tsv @@ " + query);
                params.put("words", String.join(" ", parsed.words()));
            }
            for (int i = 0; i < parsed.literals().size(); i++) {
                exact.add("c.symbol_terms @> ARRAY[lower(unaccent(:lit" + i + "))]");
                params.put("lit" + i, parsed.literals().get(i));
            }
            if (parsed.literals().isEmpty()) {
                // every word (as a prefix), or a text that is nearly a run of words of the title or the authors
                // (typos); "<%" is answered by the trigram indexes, the similarity check tightens it for titles
                conditions.add("(" + exact.get(0) + " OR (" + folded + " <% c.title_search AND word_similarity("
                        + folded + ", c.title_search) >= 0.7) OR " + folded + " <% c.authors_search)");
                score = "CAST(2.0 * ts_rank(c.search_tsv, " + query + ") + greatest(similarity(c.title_search, "
                        + folded + "), word_similarity(" + folded + ", c.title_search), word_similarity(" + folded
                        + ", c.authors_search)) AS double precision)";
            } else {
                // terms with symbols are matched exactly as written, together with the words
                conditions.add("(" + String.join(" AND ", exact) + ")");
                score = query == null ? "CAST(1.0 AS double precision)"
                        : "CAST(2.0 * ts_rank(c.search_tsv, " + query + ") + 1.0 AS double precision)";
            }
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
            conditions.add("split_part(c.language, '-', 1) = ANY (CAST(:languages AS text[]))");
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
     * Splits the text at whitespace. A term containing one of {@code + # @ &}, or starting with a dot, is a literal
     * (lower case, trailing punctuation removed); every other term contributes its runs of letters, marks and digits
     * as words. Text without any word character parses to nothing: such a search does not filter.
     */
    static ParsedText parse(String text) {
        List<String> words = new ArrayList<>();
        List<String> literals = new ArrayList<>();
        if (text == null) {
            return new ParsedText(words, literals);
        }
        for (String raw : text.toLowerCase(Locale.ROOT).split("\\s+")) {
            String term = raw.replaceAll("[,;:!?)\\]}\"']+$", "").replaceAll("^[(\\[{\"']+", "");
            Matcher matcher = WORD.matcher(term);
            if (!matcher.find()) {
                continue;
            }
            boolean literal = term.chars().anyMatch(ch -> SYMBOLS.indexOf(ch) >= 0)
                    || (term.length() > 1 && term.charAt(0) == '.');
            if (literal) {
                literals.add(term);
                continue;
            }
            matcher.reset();
            while (matcher.find()) {
                words.add(matcher.group());
            }
        }
        return new ParsedText(words, literals);
    }
}
