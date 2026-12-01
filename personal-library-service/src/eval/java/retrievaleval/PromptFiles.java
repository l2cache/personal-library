package retrievaleval;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The prompt files of the evaluation, installed into {@code <out>/prompts} (the application's prompts directory for the
 * run). A file that already exists is kept, so the owner can edit the judge rubric; the hash of each file is part of the
 * cache key of its phase, so an edit invalidates exactly the results that file produced.
 */
final class PromptFiles {

    static final List<String> FILES = List.of("eval/question.md", "eval/validate-question.md", "eval/judge.md",
            "eval/context.md", "eval/doc2query.md", "schemas/eval-question.json", "schemas/eval-validation.json",
            "schemas/eval-judgments.json", "schemas/eval-context.json", "schemas/eval-doc2query.json");

    private final Path directory;

    PromptFiles(Path directory) {
        this.directory = directory;
    }

    Path directory() {
        return directory;
    }

    /** Copies the packaged files that are missing; returns the files that differ from the packaged copy (edited). */
    List<String> install() {
        List<String> edited = new ArrayList<>();
        try {
            for (String name : FILES) {
                String packaged = packaged(name);
                Path target = directory.resolve(name);
                Files.createDirectories(target.getParent());
                if (!Files.exists(target)) {
                    Files.writeString(target, packaged, StandardCharsets.UTF_8);
                } else if (!Files.readString(target, StandardCharsets.UTF_8).equals(packaged)) {
                    edited.add(name);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return edited;
    }

    /** Text of an installed prompt file. */
    String text(String promptId) {
        try {
            return Files.readString(directory.resolve(promptId + ".md"), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String sha(String promptId) {
        return Json.sha256(text(promptId));
    }

    private static String packaged(String name) throws IOException {
        try (InputStream in = PromptFiles.class.getResourceAsStream("/eval-prompts/" + name)) {
            if (in == null) {
                throw new IllegalStateException("Packaged prompt file missing: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
