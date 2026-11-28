package com.personallibrary.model.internal;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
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

    /** @param origin {@code file} or {@code classpath} */
    record Raw(byte[] bytes, String origin) {
        String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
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

    /** A file below the prompts root, for example a JSON schema referenced by a prompt. */
    Optional<Raw> read(String relativePath) {
        if (!safeId(relativePath)) {
            return Optional.empty();
        }
        try {
            if (directory != null) {
                Path file = directory.resolve(relativePath).normalize();
                if (file.startsWith(directory) && Files.isRegularFile(file)) {
                    return Optional.of(new Raw(Files.readAllBytes(file), "file"));
                }
            }
            ClassPathResource resource = new ClassPathResource(CLASSPATH_ROOT + relativePath);
            if (resource.exists()) {
                try (var in = resource.getInputStream()) {
                    return Optional.of(new Raw(in.readAllBytes(), "classpath"));
                }
            }
            return Optional.empty();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Ids of all prompt files in both locations. */
    Set<String> listIds() {
        Set<String> ids = new TreeSet<>();
        try {
            if (directory != null && Files.isDirectory(directory)) {
                try (Stream<Path> walk = Files.walk(directory)) {
                    walk.filter(p -> p.toString().endsWith(".md") && Files.isRegularFile(p))
                            .map(p -> directory.relativize(p).toString().replace('\\', '/'))
                            .map(PromptSources::stripExtension).forEach(ids::add);
                }
            }
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:" + CLASSPATH_ROOT + "**/*.md");
            for (Resource resource : resources) {
                String url = resource.getURL().toString();
                int at = url.lastIndexOf("/" + CLASSPATH_ROOT);
                if (at >= 0) {
                    ids.add(stripExtension(url.substring(at + 1 + CLASSPATH_ROOT.length())));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return ids;
    }

    private static String stripExtension(String path) {
        return path.substring(0, path.length() - ".md".length());
    }
}
