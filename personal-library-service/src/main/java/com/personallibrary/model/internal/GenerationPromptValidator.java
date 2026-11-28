package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Component;

import com.personallibrary.model.Effort;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptValidator;

import tools.jackson.databind.json.JsonMapper;

/** Checks what only generation prompts use: sections, effort, token limit, output schema and the variable list. */
@Component
class GenerationPromptValidator implements PromptValidator {

    private final JsonMapper json;

    GenerationPromptValidator(JsonMapper json) {
        this.json = json;
    }

    @Override
    public ModelRole role() {
        return ModelRole.GENERATION;
    }

    @Override
    public List<String> problems(Draft draft) {
        List<String> problems = new ArrayList<>();
        Object effort = draft.frontmatter().get("effort");
        if (effort != null) {
            try {
                Effort.fromKey(String.valueOf(effort));
            } catch (IllegalArgumentException e) {
                problems.add("effort must be one of low, medium, high, xhigh, max");
            }
        }
        Object maxTokens = draft.frontmatter().get("max-tokens");
        if (maxTokens != null && !(maxTokens instanceof Integer i && i > 0)) {
            problems.add("max-tokens must be a positive integer");
        }
        Object schema = draft.frontmatter().get("output-schema");
        if (schema != null) {
            Optional<String> content = draft.resources().read(String.valueOf(schema));
            if (content.isEmpty()) {
                problems.add("output-schema file '" + schema + "' does not exist");
            } else {
                try {
                    json.readTree(content.get());
                } catch (RuntimeException e) {
                    problems.add("output-schema file '" + schema + "' is not valid JSON");
                }
            }
        }

        PromptTemplates.Sections sections = null;
        try {
            sections = PromptTemplates.sections(draft.body());
        } catch (IllegalArgumentException e) {
            problems.add(e.getMessage());
        }
        boolean compiles = true;
        if (sections != null) {
            for (String part : List.of(sections.system(), sections.user())) {
                try {
                    PromptTemplates.compile(part);
                } catch (RuntimeException e) {
                    problems.add("the template does not compile: " + e.getMessage());
                    compiles = false;
                    break;
                }
            }
        }
        if (sections != null && compiles) {
            Set<String> used = new LinkedHashSet<>(PromptTemplates.variablesUsed(sections.system()));
            used.addAll(PromptTemplates.variablesUsed(sections.user()));
            Set<String> declared = new LinkedHashSet<>(draft.variables());
            for (String name : used) {
                if (!declared.contains(name)) {
                    problems.add("the template uses {{" + name + "}} which is not declared in variables");
                }
            }
            for (String name : declared) {
                if (!used.contains(name)) {
                    problems.add("variable '" + name + "' is declared but the template does not use it");
                }
            }
        }
        return problems;
    }
}
