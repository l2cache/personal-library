package com.personallibrary.model.internal;

import java.util.LinkedHashMap;
import java.util.Map;

import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

/**
 * Splits a prompt file into its YAML frontmatter and its Markdown body. The frontmatter is read as YAML 1.2 with the
 * core schema (snakeyaml-engine), so {@code yes}, {@code no}, {@code on}, {@code off}, {@code 1:30}, dates and
 * {@code 1_0} stay text; duplicate keys are rejected and every mapping key must be text (a key such as {@code 007},
 * {@code ~} or {@code true} is an error, quote it).
 */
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
            loaded = new Load(LoadSettings.builder().setAllowDuplicateKeys(false).build()).loadFromString(yamlText);
        } catch (RuntimeException e) {
            throw new FormatException("The frontmatter is not valid YAML: " + firstLine(e.getMessage()));
        }
        if (!(loaded instanceof Map<?, ?> map)) {
            throw new FormatException("The frontmatter must be a YAML mapping");
        }
        Map<String, Object> frontmatter = new LinkedHashMap<>();
        checkKeys(map, "the frontmatter");
        map.forEach((k, v) -> frontmatter.put((String) k, v));
        return new Parsed(frontmatter, text.substring(bodyStart));
    }

    /** Every mapping key, at any depth, must be text: YAML would otherwise turn {@code 007} into 7 and {@code ~} into null. */
    private static void checkKeys(Object node, String where) {
        if (node instanceof Map<?, ?> m) {
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!(e.getKey() instanceof String)) {
                    throw new FormatException("A mapping key in " + where + " is read as "
                            + (e.getKey() == null ? "null" : e.getKey().getClass().getSimpleName() + " " + e.getKey())
                            + " instead of text; put it in quotes");
                }
                checkKeys(e.getValue(), where + " > " + e.getKey());
            }
        } else if (node instanceof java.util.List<?> l) {
            l.forEach(x -> checkKeys(x, where));
        }
    }

    private static String firstLine(String message) {
        return message == null ? "" : message.lines().findFirst().orElse("");
    }
}
