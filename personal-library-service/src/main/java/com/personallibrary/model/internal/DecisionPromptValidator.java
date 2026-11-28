package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptValidator;

/**
 * Checks decision files ({@code role: classification}): question structure and the portable limits, that every
 * template compiles, that the vendor serves the classification role, and that declared and used variables agree.
 */
@Component
class DecisionPromptValidator implements PromptValidator {

    /** Names every question template can use besides the declared variables. */
    private static final Set<String> IMPLICIT = Set.of("item", "index");

    private final VendorRegistry vendors;

    DecisionPromptValidator(VendorRegistry vendors) {
        this.vendors = vendors;
    }

    @Override
    public ModelRole role() {
        return ModelRole.CLASSIFICATION;
    }

    @Override
    public List<String> problems(Draft draft) {
        List<String> problems = new ArrayList<>();
        Object vendor = draft.frontmatter().get("vendor");
        if (vendor instanceof String v && (!vendors.known(v) || !vendors.serves(v, ModelRole.CLASSIFICATION))) {
            problems.add("vendor '" + v + "' does not serve the classification role");
        }
        DecisionSpecParser.Result parsed = DecisionSpecParser.parse(draft.frontmatter(), draft.body());
        if (parsed.spec() == null) {
            problems.addAll(parsed.problems());
            return problems;
        }
        DecisionSpec spec = parsed.spec();
        Set<String> declared = new LinkedHashSet<>(draft.variables());
        Set<String> used = new LinkedHashSet<>();
        boolean compiles = compile("## State", spec.state(), used, problems);
        for (String name : IMPLICIT) {
            if (used.contains(name)) {
                problems.add("## State cannot use {{" + name + "}}: it is rendered once, not per item");
            }
        }
        for (DecisionSpec.Question q : spec.questions().values()) {
            String where = "question " + q.name();
            compiles &= compile(where, q.instructions(), used, problems);
            compiles &= compile(where + " criteria", q.criteriaYes(), used, problems);
            compiles &= compile(where + " criteria", q.criteriaNo(), used, problems);
            for (String d : q.options().values()) {
                compiles &= compile(where + " option", d, used, problems);
            }
            for (DecisionSpec.Level l : q.levels()) {
                compiles &= compile(where + " level", l.label(), used, problems);
                compiles &= compile(where + " level", l.description(), used, problems);
            }
            // option-name and option-description see the fields of each option (key, name, ...) as well as the
            // variables: a name that is declared counts as used, any other is a field of the option.
            Set<String> inOptions = new LinkedHashSet<>();
            compiles &= compile(where + " option-name", q.optionName(), inOptions, problems);
            compiles &= compile(where + " option-description", q.optionDescription(), inOptions, problems);
            inOptions.stream().filter(n -> declared.contains(n) || IMPLICIT.contains(n)).forEach(used::add);
            if (q.forEach() != null) {
                used.add(root(q.forEach()));
            }
            if (q.optionsFrom() != null) {
                used.add(root(q.optionsFrom()));
            }
            if (q.forEach() == null && q.optionsFrom() != null && root(q.optionsFrom()).equals("item")) {
                problems.add(where + ": options-from uses item but the question has no for-each");
            }
        }
        if (compiles) {
            for (String name : used) {
                if (!IMPLICIT.contains(name) && !declared.contains(name)) {
                    problems.add("the file uses {{" + name + "}} which is not declared in variables");
                }
                if (IMPLICIT.contains(name)
                        && spec.questions().values().stream().noneMatch(q -> q.forEach() != null)) {
                    problems.add("the file uses {{" + name + "}} but no question has for-each");
                }
            }
            for (String name : declared) {
                if (!used.contains(name)) {
                    problems.add("variable '" + name + "' is declared but the file does not use it");
                }
            }
        }
        return problems;
    }

    private static boolean compile(String where, String template, Set<String> used, List<String> problems) {
        if (template == null) {
            return true;
        }
        try {
            PromptTemplates.compile(template);
        } catch (RuntimeException e) {
            problems.add(where + ": the template does not compile: " + e.getMessage());
            return false;
        }
        used.addAll(PromptTemplates.variablesUsed(template));
        return true;
    }

    private static String root(String path) {
        int dot = path.indexOf('.');
        return dot < 0 ? path : path.substring(0, dot);
    }
}
