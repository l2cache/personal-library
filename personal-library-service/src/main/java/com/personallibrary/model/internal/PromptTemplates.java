package com.personallibrary.model.internal;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.samskivert.mustache.Mustache;
import com.personallibrary.shared.SafeText;

/** Prompt bodies: the {@code ## System} / {@code ## User} sections and Mustache rendering. */
final class PromptTemplates {

    private static final Pattern SECTION = Pattern.compile("(?m)^##\\s+(System|User)\\s*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern TAG = Pattern.compile("\\{\\{\\{?\\s*([#^/!>&]?)\\s*([^\\s}]*)\\s*}?}}");
    private static final Mustache.Compiler COMPILER = Mustache.compiler().escapeHTML(false);

    /** @param system rendered separately from the user message; empty when the body has no system section */
    record Sections(String system, String user) {
    }

    private PromptTemplates() {
    }

    /**
     * A body without headings is one user message. With headings, {@code ## User} is required and
     * {@code ## System} optional; text before the first heading is ignored.
     */
    static Sections sections(String body) {
        Matcher m = SECTION.matcher(body);
        String system = null;
        String user = null;
        String currentName = null;
        int currentStart = -1;
        boolean any = false;
        while (m.find()) {
            any = true;
            if (currentName != null) {
                String text = body.substring(currentStart, m.start()).strip();
                if (currentName.equals("system")) {
                    system = text;
                } else {
                    user = text;
                }
            }
            currentName = m.group(1).toLowerCase();
            currentStart = m.end();
        }
        if (!any) {
            return new Sections("", body.strip());
        }
        String text = body.substring(currentStart).strip();
        if (currentName.equals("system")) {
            system = text;
        } else {
            user = text;
        }
        if (user == null || user.isEmpty()) {
            throw new IllegalArgumentException("The body has section headings but no non-empty '## User' section");
        }
        return new Sections(system == null ? "" : system, user);
    }

    /**
     * Names of the top-level variables a template reads. Names inside a section ({@code {{#items}}...{{/items}}})
     * refer to the section's items and are not counted, except the section name itself.
     */
    static Set<String> variablesUsed(String template) {
        Set<String> names = new LinkedHashSet<>();
        Deque<String> open = new ArrayDeque<>();
        Matcher m = TAG.matcher(template);
        while (m.find()) {
            String kind = m.group(1);
            String name = m.group(2);
            if (kind.equals("!") || kind.equals(">")) {
                continue;
            }
            if (kind.equals("/")) {
                if (!open.isEmpty()) {
                    open.pop();
                }
                continue;
            }
            if (name.isEmpty() || name.equals(".") || name.equals("this")) {
                continue;
            }
            String root = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
            if (open.isEmpty()) {
                names.add(root);
            }
            if (kind.equals("#") || kind.equals("^")) {
                open.push(root);
            }
        }
        return names;
    }

    /** @throws RuntimeException when the template is not valid Mustache (for example an unclosed section) */
    static void compile(String template) {
        COMPILER.compile(template);
    }

    /** Renders with exactly the given variables; a variable the template reads but the map lacks fails. */
    static String render(String template, Map<String, Object> variables) {
        // the last line of defence: whatever a caller put into a variable, the text a vendor receives is valid Unicode
        return SafeText.forVendor(COMPILER.compile(template).execute(variables));
    }
}
