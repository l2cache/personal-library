package com.personallibrary.model;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** A temporary prompts directory for tests that create or edit prompt files. */
final class PromptDirectory {

    final Path root;

    PromptDirectory() {
        try {
            root = Files.createTempDirectory("pl-prompts");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void write(String relativePath, String content) {
        try {
            Path file = root.resolve(relativePath);
            Files.createDirectories(file.getParent());
            Files.writeString(file, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String prompt(int version, String variables, String body) {
        return "---\nversion: " + version + "\nrole: generation\nvendor: anthropic\nmodel: claude-haiku-5-5\n"
                + "effort: low\nmax-tokens: 100\nvariables: " + variables + "\n---\n" + body;
    }
}
