package com.personallibrary.model.internal;

import java.util.List;

/** Decision file texts and helpers shared by the decision unit tests. */
final class DecisionFiles {

    /** Every key a decision file knows. */
    static final String FULL = """
            ---
            id: test/full
            version: 3
            role: classification
            vendor: typesafe
            model: jev-1.14.0
            variables: [book, candidates, entries, proposals]
            questions:
              applies:
                type: yes-no
                for-each: candidates
                criteria:
                  yes: The book treats {{item.name}} substantially.
                  no: Only mentioned in passing.
                accept-at: 0.70
                accept-at-by-vendor: { openai: 0.75 }
              kind:
                type: choice
                for-each: entries
                options:
                  CHAPTER: A numbered chapter
                  BACK_MATTER: Index or bibliography
                accept-at: 0.6
              same-as:
                type: choice
                for-each: proposals
                options-from: item.candidates
                option-name: "{{key}}"
                option-description: "{{name}} - {{description}}"
                options: { NEW: None of the listed tags means the same thing }
                abstain: NEW
                accept-at: 0.6
              overlap:
                type: score
                levels:
                  - { label: unrelated, description: Different subjects }
                  - { label: same-topic, description: Same subject }
                  - { label: overlapping, description: Substantially the same }
                  - { label: near-duplicate, description: A close paraphrase }
                min-level: 2
                accept-at: 0.5
            ---
            ## State
            Title: {{book.title}}

            ## Question applies
            Does this book cover "{{item.name}}"? {{item.description}}

            ## Question kind
            What kind of entry is "{{item.title}}"?

            ## Question same-as
            Which existing tag means "{{item.name}}"?

            ## Question overlap
            How much do the two texts overlap?
            """;

    private DecisionFiles() {
    }

    static DecisionSpecParser.Result parse(String file) {
        // PromptFileParser splits frontmatter and body exactly as the repository does.
        var parsed = PromptFileParser.parse(file);
        return DecisionSpecParser.parse(parsed.frontmatter(), parsed.body());
    }

    static DecisionSpec spec(String file) {
        var result = parse(file);
        if (result.spec() == null) {
            throw new AssertionError(result.problems().toString());
        }
        return result.spec();
    }

    static List<String> problems(String file) {
        return parse(file).problems();
    }

    /** A file with the core keys, the given extra frontmatter and body. */
    static String file(String extraFrontmatter, String body) {
        return "---\nversion: 1\nrole: classification\nvendor: typesafe\nmodel: jev-1.14.0\nvariables: []\n"
                + extraFrontmatter + "---\n" + body;
    }
}
