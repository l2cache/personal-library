package com.personallibrary.model.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Where prompt files come from: the prompts directory ({@code personal-library.prompts.directory}) first, the copy
 * packaged in the application second. Files are read again on every use, so an edit takes effect immediately.
 */
final class PromptSources {

    private static final Pattern SAFE_PATH = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_\\-./]*");
    private static final String CLASSPATH_ROOT = "prompts/";

    /**
     * @param origin       {@code file} or {@code classpath}
     * @param lastModified file modification time in epoch milliseconds, 0 for the packaged copy
     */
    record Raw(byte[] bytes, String origin, long lastModified) {
        String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    /**
     * A markdown file that is a prompt.
     *
     * @param problem null for a usable id; otherwise why the file name cannot be a prompt id
     */
    record Entry(String id, String problem) {
    }

    private final Path directory;

    PromptSources(String directory) {
        this.directory = directory == null || directory.isBlank() ? null : Path.of(directory).toAbsolutePath();
    }

    static boolean safeId(String id) {
        return SAFE_PATH.matcher(id).matches() && !id.contains("..") && !id.endsWith("/") && !id.contains("//");
    }

    Optional<Raw> readPrompt(String id) {
        return read(id + ".md");
    }

    /** The packaged copy of a prompt, used when the file in the prompts directory was never valid. */
    Optional<Raw> readPackaged(String id) {
        return readClasspath(id + ".md");
    }

    /** A file below the prompts root, for example a JSON schema referenced by a prompt. */
    Optional<Raw> read(String relativePath) {
        if (!safeId(relativePath)) {
            return Optional.empty();
        }
        try {
            if (directory != null) {
                Path file = directory.resolve(relativePath).normalize();
                if (file.startsWith(directory) && Files.isRegularFile(file)) {
                    return Optional.of(new Raw(Files.readAllBytes(file), "file",
                            Files.getLastModifiedTime(file).toMillis()));
                }
            }
            return readClasspath(relativePath);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private Optional<Raw> readClasspath(String relativePath) {
        if (!safeId(relativePath)) {
            return Optional.empty();
        }
        try {
            ClassPathResource resource = new ClassPathResource(CLASSPATH_ROOT + relativePath);
            if (resource.exists()) {
                try (var in = resource.getInputStream()) {
                    return Optional.of(new Raw(in.readAllBytes(), "classpath", 0));
                }
            }
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Prompt files of both locations, by id. A prompt lives in a sub-directory of the root ({@code <area>/<name>.md}).
     * Markdown files that are not prompts are ignored: files directly in the root (README.md and the like), files
     * whose name starts with {@code .} or {@code _}, and any {@code README.md}. A prompt file whose path cannot be a
     * prompt id (spaces, other characters) is listed with the reason instead of being dropped.
     */
    Map<String, Entry> listEntries() {
        Map<String, Entry> entries = new TreeMap<>();
        try {
            if (directory != null && Files.isDirectory(directory)) {
                try (Stream<Path> walk = Files.walk(directory)) {
                    walk.filter(p -> p.toString().endsWith(".md") && Files.isRegularFile(p))
                            .map(p -> directory.relativize(p).toString().replace('\\', '/'))
                            .forEach(rel -> addEntry(entries, rel));
                }
            }
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:" + CLASSPATH_ROOT + "**/*.md");
            for (Resource resource : resources) {
                String url = resource.getURL().toString();
                int at = url.lastIndexOf("/" + CLASSPATH_ROOT);
                if (at >= 0) {
                    addEntry(entries, url.substring(at + 1 + CLASSPATH_ROOT.length()));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return entries;
    }

    private static void addEntry(Map<String, Entry> entries, String relativePath) {
        String name = relativePath.substring(relativePath.lastIndexOf('/') + 1);
        if (!relativePath.contains("/") || name.startsWith(".") || name.startsWith("_")
                || name.equalsIgnoreCase("README.md")) {
            return;
        }
        String id = relativePath.substring(0, relativePath.length() - ".md".length());
        if (safeId(id)) {
            entries.putIfAbsent(id, new Entry(id, null));
        } else {
            entries.put(id, new Entry(id, "The file name '" + relativePath + "' cannot be a prompt id: use letters, "
                    + "digits, '_', '-', '.' and '/' only, starting with a letter or digit"));
        }
    }
}
