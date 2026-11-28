package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the structure of a decision file: the {@code questions} frontmatter key and the {@code ## State} /
 * {@code ## Question <name>} body sections, and checks everything that does not need a template engine or a vendor.
 */
final class DecisionSpecParser {

    static final int MIN_CHOICES = 2;
    static final int MAX_CHOICES = 255;
    static final int MIN_LEVELS = 2;
    static final int MAX_LEVELS = 10;
    static final double DEFAULT_ACCEPT_AT = 0.5;

    private static final Pattern SECTION = Pattern.compile("(?m)^##[ \\t]+(State|Question[ \\t]+(\\S+))[ \\t]*$");
    private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9-]*");
    private static final Pattern PATH = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    /** @param spec null when {@code problems} is not empty */
    record Result(DecisionSpec spec, List<String> problems) {
    }

    private DecisionSpecParser() {
    }

    static Result parse(Map<String, Object> frontmatter, String body) {
        List<String> problems = new ArrayList<>();
        Map<String, String> sections = new LinkedHashMap<>();
        String state = sections(body, sections, problems);

        Object declared = frontmatter.get("questions");
        Map<String, DecisionSpec.Question> questions = new LinkedHashMap<>();
        if (!(declared instanceof Map<?, ?> map) || map.isEmpty()) {
            problems.add("questions must be a mapping with at least one question");
        } else {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String name = String.valueOf(e.getKey());
                if (!NAME.matcher(name).matches() || name.matches(".*-\\d+$") || name.matches(".*_\\d+$")) {
                    problems.add("question name '" + name + "' must be letters, digits and '-', start with a letter "
                            + "and not end in a number suffix");
                    continue;
                }
                if (!(e.getValue() instanceof Map<?, ?> q)) {
                    problems.add("question '" + name + "' must be a mapping");
                    continue;
                }
                String instructions = sections.get(name);
                if (instructions == null || instructions.isBlank()) {
                    problems.add("question '" + name + "' has no '## Question " + name + "' section in the body");
                }
                DecisionSpec.Question parsed = question(name, q, instructions, problems);
                if (parsed != null) {
                    questions.put(name, parsed);
                }
            }
            for (String section : sections.keySet()) {
                if (!questions.containsKey(section) && !(map.containsKey(section))) {
                    problems.add("the body has a '## Question " + section + "' section but no such question is declared");
                }
            }
        }
        if (!problems.isEmpty()) {
            return new Result(null, problems);
        }
        return new Result(new DecisionSpec(state, questions), problems);
    }

    /** Fills {@code questionBodies} and returns the state section. */
    private static String sections(String body, Map<String, String> questionBodies, List<String> problems) {
        Matcher m = SECTION.matcher(body);
        String currentName = null;
        boolean currentIsState = false;
        int start = -1;
        String state = null;
        while (true) {
            boolean found = m.find();
            if (currentName != null || currentIsState) {
                String text = body.substring(start, found ? m.start() : body.length()).strip();
                if (currentIsState) {
                    state = text;
                } else if (questionBodies.put(currentName, text) != null) {
                    problems.add("the body has two '## Question " + currentName + "' sections");
                }
            }
            if (!found) {
                break;
            }
            currentIsState = m.group(1).equals("State");
            currentName = currentIsState ? null : m.group(2);
            start = m.end();
        }
        if (state == null || state.isBlank()) {
            problems.add("the body needs a non-empty '## State' section");
            state = "";
        }
        return state;
    }

    private static DecisionSpec.Question question(String name, Map<?, ?> q, String instructions,
            List<String> problems) {
        String where = "question '" + name + "': ";
        int before = problems.size();
        DecisionSpec.Type type = DecisionSpec.Type.fromKey(String.valueOf(q.get("type")));
        if (type == null) {
            problems.add(where + "type must be one of yes-no, choice, score");
            return null;
        }
        String forEach = text(q.get("for-each"));
        if (q.get("for-each") != null && (forEach == null || !PATH.matcher(forEach).matches())) {
            problems.add(where + "for-each must name a variable");
        }

        String yes = null;
        String no = null;
        Object criteria = q.get("criteria");
        if (criteria != null) {
            if (type != DecisionSpec.Type.YES_NO) {
                problems.add(where + "criteria belongs to yes-no questions only");
            } else if (criteria instanceof Map<?, ?> c) {
                for (Map.Entry<?, ?> entry : c.entrySet()) {
                    String key = String.valueOf(entry.getKey());
                    if (key.equals("yes")) {
                        yes = text(entry.getValue());
                    } else if (key.equals("no")) {
                        no = text(entry.getValue());
                    } else {
                        problems.add(where + "criteria knows only yes and no");
                    }
                }
            } else {
                problems.add(where + "criteria must be a mapping with yes and/or no");
            }
        }

        Map<String, String> options = new LinkedHashMap<>();
        Object rawOptions = q.get("options");
        if (rawOptions != null) {
            if (type != DecisionSpec.Type.CHOICE) {
                problems.add(where + "options belongs to choice questions only");
            } else if (rawOptions instanceof Map<?, ?> o) {
                o.forEach((k, v) -> {
                    if (!(k instanceof String key) || key.isBlank()) {
                        problems.add(where + "option names must be non-empty text, got " + k);
                    } else {
                        options.put(key, v == null ? "" : String.valueOf(v));
                    }
                });
            } else {
                problems.add(where + "options must be a mapping of option name to description");
            }
        }
        String optionsFrom = text(q.get("options-from"));
        String optionName = text(q.get("option-name"));
        String optionDescription = text(q.get("option-description"));
        if (optionsFrom != null) {
            if (type != DecisionSpec.Type.CHOICE) {
                problems.add(where + "options-from belongs to choice questions only");
            } else if (!PATH.matcher(optionsFrom).matches()) {
                problems.add(where + "options-from must be a variable path such as item.candidates");
            }
        } else if (optionName != null || optionDescription != null) {
            problems.add(where + "option-name and option-description need options-from");
        }
        if (type == DecisionSpec.Type.CHOICE) {
            if (optionsFrom == null && (options.size() < MIN_CHOICES || options.size() > MAX_CHOICES)) {
                problems.add(where + "a choice needs " + MIN_CHOICES + " to " + MAX_CHOICES + " options, has "
                        + options.size());
            }
            if (optionsFrom != null && options.size() > MAX_CHOICES) {
                problems.add(where + "at most " + MAX_CHOICES + " options are allowed, has " + options.size());
            }
        }

        List<DecisionSpec.Level> levels = new ArrayList<>();
        Object rawLevels = q.get("levels");
        if (rawLevels != null && type != DecisionSpec.Type.SCORE) {
            problems.add(where + "levels belongs to score questions only");
        } else if (type == DecisionSpec.Type.SCORE) {
            if (rawLevels instanceof List<?> list) {
                for (Object l : list) {
                    if (l instanceof Map<?, ?> lm && lm.get("label") != null && !(lm.get("label") instanceof String)) {
                        problems.add(where + "a level label must be text, got " + lm.get("label"));
                    } else if (l instanceof Map<?, ?> lm && text(lm.get("label")) != null) {
                        String d = text(lm.get("description"));
                        levels.add(new DecisionSpec.Level(text(lm.get("label")), d == null ? "" : d));
                    } else if (l instanceof String s && !s.isBlank()) {
                        levels.add(new DecisionSpec.Level(s, ""));
                    } else {
                        problems.add(where + "each level needs a label");
                    }
                }
            } else {
                problems.add(where + "levels must be a list of {label, description}");
            }
            if (levels.size() < MIN_LEVELS || levels.size() > MAX_LEVELS) {
                problems.add(where + "a score needs " + MIN_LEVELS + " to " + MAX_LEVELS + " levels, has "
                        + levels.size());
            }
        }

        String abstain = text(q.get("abstain"));
        if (q.get("abstain") != null) {
            if (!(q.get("abstain") instanceof String)) {
                problems.add(where + "abstain must be the text of a static option, got " + q.get("abstain"));
            } else if (type != DecisionSpec.Type.CHOICE) {
                problems.add(where + "abstain belongs to choice questions only");
            } else if (abstain == null || !options.containsKey(abstain)) {
                problems.add(where + "abstain must name one of the static options");
            }
        }

        double acceptAt = threshold(q.get("accept-at"), DEFAULT_ACCEPT_AT, where + "accept-at", problems);
        Map<String, Double> byVendor = new LinkedHashMap<>();
        Object rawByVendor = q.get("accept-at-by-vendor");
        if (rawByVendor != null) {
            if (rawByVendor instanceof Map<?, ?> m) {
                m.forEach((k, v) -> byVendor.put(String.valueOf(k),
                        threshold(v, Double.NaN, where + "accept-at-by-vendor." + k, problems)));
            } else {
                problems.add(where + "accept-at-by-vendor must be a mapping of vendor to threshold");
            }
        }
        Double rejectAt = null;
        Map<String, Double> rejectByVendor = new LinkedHashMap<>();
        if (q.get("reject-at") != null || q.get("reject-at-by-vendor") != null) {
            if (type != DecisionSpec.Type.YES_NO) {
                problems.add(where + "reject-at belongs to yes-no questions only");
            } else {
                if (q.get("reject-at") != null) {
                    double r = threshold(q.get("reject-at"), Double.NaN, where + "reject-at", problems);
                    rejectAt = Double.isNaN(r) ? null : r;
                }
                if (q.get("reject-at-by-vendor") instanceof Map<?, ?> m) {
                    m.forEach((k, v) -> rejectByVendor.put(String.valueOf(k),
                            threshold(v, Double.NaN, where + "reject-at-by-vendor." + k, problems)));
                } else if (q.get("reject-at-by-vendor") != null) {
                    problems.add(where + "reject-at-by-vendor must be a mapping of vendor to threshold");
                }
            }
        }
        Integer minLevel = null;
        if (q.get("min-level") != null) {
            if (type != DecisionSpec.Type.SCORE) {
                problems.add(where + "min-level belongs to score questions only");
            } else if (q.get("min-level") instanceof Integer i && i >= 0 && i < Math.max(levels.size(), 1)) {
                minLevel = i;
            } else {
                problems.add(where + "min-level must be a level index between 0 and " + (levels.size() - 1));
            }
        }
        for (Object key : q.keySet()) {
            if (!java.util.Set.of("type", "for-each", "criteria", "options", "options-from", "option-name",
                    "option-description", "levels", "abstain", "accept-at", "accept-at-by-vendor", "min-level", "reject-at",
                    "reject-at-by-vendor")
                    .contains(String.valueOf(key))) {
                problems.add(where + "unknown key '" + key + "'");
            }
        }
        if (type == DecisionSpec.Type.YES_NO && problems.size() == before) {
            for (Map.Entry<String, Double> e : bandCheck(acceptAt, rejectAt, byVendor, rejectByVendor).entrySet()) {
                problems.add(where + "reject-at (" + e.getValue() + ") must be below accept-at for "
                        + (e.getKey().isEmpty() ? "the default" : "vendor " + e.getKey()));
            }
        }
        if (problems.size() > before) {
            return null;
        }
        return new DecisionSpec.Question(name, type, instructions, forEach, yes, no,
                java.util.Collections.unmodifiableMap(options), optionsFrom, optionName, optionDescription,
                List.copyOf(levels), abstain, acceptAt, Map.copyOf(byVendor), minLevel, rejectAt,
                Map.copyOf(rejectByVendor));
    }

    /** Vendors (and "" for the default) whose confident-no threshold is not below their acceptance threshold. */
    private static Map<String, Double> bandCheck(double acceptAt, Double rejectAt, Map<String, Double> acceptBy,
            Map<String, Double> rejectBy) {
        Map<String, Double> bad = new LinkedHashMap<>();
        if (rejectAt != null && rejectAt >= acceptAt) {
            bad.put("", rejectAt);
        }
        java.util.Set<String> vendors = new java.util.LinkedHashSet<>(acceptBy.keySet());
        vendors.addAll(rejectBy.keySet());
        for (String v : vendors) {
            double accept = acceptBy.getOrDefault(v, acceptAt);
            Double reject = rejectBy.get(v) != null ? rejectBy.get(v) : rejectAt;
            if (reject != null && reject >= accept) {
                bad.put(v, reject);
            }
        }
        return bad;
    }

    private static double threshold(Object value, double fallback, String what, List<String> problems) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number n && n.doubleValue() >= 0 && n.doubleValue() <= 1) {
            return n.doubleValue();
        }
        problems.add(what + " must be a number between 0 and 1");
        return fallback;
    }

    private static String text(Object value) {
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value);
        return s.isBlank() ? null : s;
    }
}
