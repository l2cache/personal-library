package com.personallibrary.model.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.PromptDocument;

/** The variables a caller passes to a prompt must be exactly the ones the prompt file declares. */
final class PromptVariables {

    private PromptVariables() {
    }

    /** @throws ModelException {@code PROMPT_VARIABLES_MISMATCH} naming the missing and the undeclared variables */
    static void check(PromptDocument doc, Map<String, Object> given) {
        Set<String> declared = Set.copyOf(doc.variables());
        List<String> problems = new ArrayList<>();
        declared.stream().filter(v -> !given.containsKey(v)).sorted().forEach(v -> problems.add("missing " + v));
        given.keySet().stream().filter(v -> !declared.contains(v)).sorted()
                .forEach(v -> problems.add("undeclared " + v));
        if (!problems.isEmpty()) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "PROMPT_VARIABLES_MISMATCH",
                    "Variables of " + doc.id() + " do not match its declaration: " + String.join(", ", problems));
        }
    }
}
