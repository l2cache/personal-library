package com.personallibrary.retrieval;

import java.util.List;

import com.personallibrary.processing.SectionTree.Kind;

import io.swagger.v3.oas.annotations.media.Schema;

/**
 * What identifies a section across a rebuild of the book's section tree. The id of a section is new every time the tree
 * is built (a new text generation, a re-run of the contents parsing), so a stored scope also keeps this: the titles of
 * the section and of its ancestors from the top, and which of the sections with exactly that path it is (0 for the first
 * in reading order; two chapters called "Exercises" under one part need the number). Titles are compared folded
 * (case, accents, white space). The kind is kept for display only: a re-run of the kind decision may change it and
 * does not make the section another one.
 *
 * @param path           titles from the top-level ancestor to the section itself, never empty
 * @param occurrence     0-based position among the sections of the tree with the same folded path
 * @param textGeneration the generation of the book text the section was chosen in; informational (the range is always
 *                       read from the current tree)
 */
public record SectionLocator(@Schema(nullable = true) Kind kind, List<String> path, int occurrence,
        long textGeneration) {

    public SectionLocator {
        path = path == null ? List.of() : List.copyOf(path);
        if (path.isEmpty() || occurrence < 0) {
            throw new com.personallibrary.shared.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "SCOPE_INVALID", "A section locator needs a path of titles and a non-negative occurrence");
        }
    }

    public String title() {
        return path.get(path.size() - 1);
    }
}
