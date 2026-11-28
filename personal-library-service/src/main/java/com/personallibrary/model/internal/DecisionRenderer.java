package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;

/**
 * Turns a decision spec and the caller's variables into concrete questions: renders the templates, expands
 * {@code for-each} questions over their list and {@code options-from} over their data, and keeps the mapping between
 * the names sent to the vendor and the caller's item keys.
 */
final class DecisionRenderer {

    /** One question as sent to a vendor. */
    record RenderedQuestion(String name, String itemKey, String vendorName, DecisionSpec.Type type,
            String instructions, String whenYes, String whenNo, Map<String, String> options,
            List<DecisionSpec.Level> levels, DecisionSpec.Question spec) {

        /** {@code name} or {@code name#itemKey}: how the caller addresses the answer. */
        String key() {
            return itemKey == null ? name : name + "#" + itemKey;
        }

        /**
         * A choice with fewer than two options cannot be put to a vendor (every vendor needs at least two); the
         * gateway answers it itself, see {@link DecisionAcceptance#local}.
         */
        boolean decidedLocally() {
            return type == DecisionSpec.Type.CHOICE && options.size() < DecisionSpecParser.MIN_CHOICES;
        }

        List<String> optionNames() {
            return type == DecisionSpec.Type.CHOICE ? List.copyOf(options.keySet())
                    : type == DecisionSpec.Type.SCORE ? levels.stream().map(DecisionSpec.Level::label).toList()
                    : List.of();
        }
    }

    /** @param itemKeys the item keys of each {@code for-each} question, in list order */
    record Rendered(String state, List<RenderedQuestion> questions, Map<String, List<String>> itemKeys) {
    }

    private DecisionRenderer() {
    }

    static Rendered render(DecisionSpec spec, Map<String, Object> variables) {
        String state = PromptTemplates.render(spec.state(), variables);
        List<RenderedQuestion> questions = new ArrayList<>();
        Map<String, List<String>> itemKeys = new LinkedHashMap<>();
        for (DecisionSpec.Question q : spec.questions().values()) {
            if (q.forEach() == null) {
                questions.add(one(q, variables, null, null, q.name()));
                continue;
            }
            Object list = resolve(variables, q.forEach());
            if (!(list instanceof Collection<?> items)) {
                throw invalid("Variable " + q.forEach() + " of question " + q.name() + " must be a list");
            }
            List<String> keys = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            int index = 0;
            for (Object item : items) {
                String key = itemKey(item, index);
                if (!seen.add(key)) {
                    throw invalid("Question " + q.name() + " has two items with the key " + key);
                }
                Map<String, Object> context = new LinkedHashMap<>(variables);
                context.put("item", item);
                context.put("index", index);
                questions.add(one(q, context, item, key, q.name() + "_" + index));
                keys.add(key);
                index++;
            }
            itemKeys.put(q.name(), List.copyOf(keys));
        }
        return new Rendered(state, List.copyOf(questions), itemKeys);
    }

    private static RenderedQuestion one(DecisionSpec.Question q, Map<String, Object> context, Object item,
            String itemKey, String vendorName) {
        String instructions = PromptTemplates.render(q.instructions(), context);
        String yes = q.criteriaYes() == null ? null : PromptTemplates.render(q.criteriaYes(), context);
        String no = q.criteriaNo() == null ? null : PromptTemplates.render(q.criteriaNo(), context);
        Map<String, String> options = new LinkedHashMap<>();
        if (q.type() == DecisionSpec.Type.CHOICE) {
            if (q.optionsFrom() != null) {
                Object source = resolve(context, q.optionsFrom());
                if (!(source instanceof Collection<?> entries)) {
                    throw invalid("Option source " + q.optionsFrom() + " of question " + q.name()
                            + " must be a list");
                }
                int index = 0;
                for (Object entry : entries) {
                    Map<String, Object> optionContext = new LinkedHashMap<>(context);
                    if (entry instanceof Map<?, ?> m) {
                        m.forEach((k, v) -> optionContext.put(String.valueOf(k), v));
                    } else {
                        optionContext.put("key", String.valueOf(entry));
                        optionContext.put("value", entry);
                    }
                    optionContext.put("index", index++);
                    String name = normalise(q.optionName() != null
                            ? PromptTemplates.render(q.optionName(), optionContext)
                            : String.valueOf(optionContext.get("key")), q);
                    String description = q.optionDescription() == null ? ""
                            : PromptTemplates.render(q.optionDescription(), optionContext);
                    if (options.put(name, description) != null) {
                        throw invalid("Question " + q.name() + " has two options named " + name);
                    }
                }
            }
            for (Map.Entry<String, String> e : q.options().entrySet()) {
                if (options.put(normalise(e.getKey(), q), PromptTemplates.render(e.getValue(), context)) != null) {
                    throw invalid("Question " + q.name() + " has two options named " + e.getKey());
                }
            }
            if (options.size() > DecisionSpecParser.MAX_CHOICES) {
                throw new ModelException(HttpStatus.BAD_REQUEST, "DECISION_TOO_MANY_OPTIONS",
                        "Question " + q.name() + " has " + options.size() + " options, the limit is "
                                + DecisionSpecParser.MAX_CHOICES + "; shortlist them first");
            }
        }
        List<DecisionSpec.Level> levels = new ArrayList<>();
        for (DecisionSpec.Level l : q.levels()) {
            levels.add(new DecisionSpec.Level(PromptTemplates.render(l.label(), context),
                    PromptTemplates.render(l.description(), context)));
        }
        return new RenderedQuestion(q.name(), itemKey, vendorName, q.type(), instructions, yes, no,
                java.util.Collections.unmodifiableMap(options), List.copyOf(levels), q);
    }

    /**
     * An option name as the vendor will see it: Unicode NFC and no surrounding whitespace, so two names that a
     * vendor would treat as one are caught here instead of producing an ambiguous answer.
     */
    private static String normalise(String name, DecisionSpec.Question q) {
        String normalised = java.text.Normalizer.normalize(name == null ? "" : name, java.text.Normalizer.Form.NFC)
                .strip();
        if (normalised.isEmpty()) {
            throw invalid("Question " + q.name() + " has an option with an empty name");
        }
        return normalised;
    }

    /** The key of a list item: its {@code key} entry when it is a map, otherwise the item itself or its position. */
    private static String itemKey(Object item, int index) {
        if (item instanceof Map<?, ?> m && m.get("key") != null) {
            return String.valueOf(m.get("key"));
        }
        if (item instanceof CharSequence || item instanceof Number) {
            return String.valueOf(item);
        }
        return String.valueOf(index);
    }

    /** Follows a dotted path through maps, for example {@code item.candidates}. */
    static Object resolve(Map<String, Object> context, String path) {
        Object current = context;
        for (String part : path.split("\\.")) {
            if (current instanceof Map<?, ?> m && m.containsKey(part)) {
                current = m.get(part);
            } else {
                throw invalid("The variable path " + path + " does not resolve (missing " + part + ")");
            }
        }
        return current;
    }

    private static ModelException invalid(String message) {
        return new ModelException(HttpStatus.BAD_REQUEST, "DECISION_REQUEST_INVALID", message);
    }
}
