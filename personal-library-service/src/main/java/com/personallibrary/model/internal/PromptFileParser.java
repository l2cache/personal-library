package com.personallibrary.model.internal;

import java.util.LinkedHashMap;
import java.util.Map;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Splits a prompt file into its YAML frontmatter and its Markdown body. */
final class PromptFileParser {

    /** @param frontmatter keys in file order, values as parsed by YAML */
    record Parsed(Map<String, Object> frontmatter, String body) {
    }

    /** The file is malformed; the message is shown in the prompt registry. */
    static class FormatException extends RuntimeException {
        FormatException(String message) {
            super(message);
        }
    }

    private PromptFileParser() {
    }

    static Parsed parse(String content) {
        String text = content.startsWith("﻿") ? content.substring(1) : content;
        text = text.replace("\r\n", "\n");
        if (!text.startsWith("---\n")) {
            throw new FormatException("The file must start with a '---' frontmatter block");
        }
        // The block is closed by the first line that is exactly "---".
        int lineStart = 4;
        int closing = -1;
        int bodyStart = text.length();
        while (lineStart <= text.length()) {
            int newline = text.indexOf('\n', lineStart);
            String line = newline < 0 ? text.substring(lineStart) : text.substring(lineStart, newline);
            if (line.equals("---")) {
                closing = lineStart;
                bodyStart = newline < 0 ? text.length() : newline + 1;
                break;
            }
            if (newline < 0) {
                break;
            }
            lineStart = newline + 1;
        }
        if (closing < 0) {
            throw new FormatException("The frontmatter block is not closed by a line that is exactly '---'");
        }
        String yamlText = text.substring(4, closing);
        Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yamlText);
        } catch (RuntimeException e) {
            throw new FormatException("The frontmatter is not valid YAML: " + firstLine(e.getMessage()));
        }
        if (!(loaded instanceof Map<?, ?> map)) {
            throw new FormatException("The frontmatter must be a YAML mapping");
        }
        Map<String, Object> frontmatter = new LinkedHashMap<>();
        map.forEach((k, v) -> frontmatter.put(String.valueOf(k), v));
        return new Parsed(frontmatter, text.substring(bodyStart));
    }

    private static String firstLine(String message) {
        return message == null ? "" : message.lines().findFirst().orElse("");
    }
}
