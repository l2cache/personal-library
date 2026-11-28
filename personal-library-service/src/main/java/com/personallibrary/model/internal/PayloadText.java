package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.node.StringNode;

/**
 * Makes text storable in PostgreSQL. {@code jsonb} and {@code text} reject the NUL character, which text extracted from
 * PDFs does contain, and a failed insert would lose the whole call row. NUL is written as a backslash followed by
 * {@code u0000}. To keep that reversible, a run of k backslashes that already stands in front of NUL or of the text
 * {@code u0000} is written as 2k backslashes, so an odd run before {@code u0000} always means NUL and an even run means
 * the literal text. {@link #unescape(String)} restores the original exactly.
 */
final class PayloadText {

    private static final String NUL = String.valueOf((char) 0);
    private static final String MARK = "u0000";
    private static final String BACKSLASH = String.valueOf((char) 92);
    private static final Pattern HAZARD = Pattern.compile("(" + Pattern.quote(BACKSLASH) + "*)(u0000|" + Pattern.quote(NUL) + ")");
    private static final Pattern MARKED = Pattern.compile("(" + Pattern.quote(BACKSLASH) + "+)u0000");

    private PayloadText() {
    }

    static String escape(String text) {
        if (text == null || !(text.contains(NUL) || text.contains(MARK))) {
            return text;
        }
        return HAZARD.matcher(text).replaceAll(m -> {
            String run = m.group(1);
            String doubled = run + run;
            String out = m.group(2).equals(NUL) ? doubled + BACKSLASH + MARK : doubled + MARK;
            return Matcher.quoteReplacement(out);
        });
    }

    static String unescape(String text) {
        if (text == null || !text.contains(MARK)) {
            return text;
        }
        return MARKED.matcher(text).replaceAll(m -> {
            int run = m.group(1).length();
            String out = BACKSLASH.repeat(run / 2) + (run % 2 == 1 ? NUL : MARK);
            return Matcher.quoteReplacement(out);
        });
    }

    /** The tree with every string value (and field name) escaped. */
    static JsonNode clean(JsonNode node) {
        if (node instanceof ObjectNode object) {
            ObjectNode copy = object.objectNode();
            for (String name : List.copyOf(object.propertyNames())) {
                copy.set(escape(name), clean(object.get(name)));
            }
            return copy;
        }
        if (node instanceof ArrayNode array) {
            ArrayNode copy = array.arrayNode();
            List<JsonNode> items = new ArrayList<>();
            array.forEach(items::add);
            items.forEach(item -> copy.add(clean(item)));
            return copy;
        }
        if (node != null && node.isString()) {
            String value = node.asString();
            String escaped = escape(value);
            return escaped.equals(value) ? node : StringNode.valueOf(escaped);
        }
        return node;
    }
}
