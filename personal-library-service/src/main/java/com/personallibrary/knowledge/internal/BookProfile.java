package com.personallibrary.knowledge.internal;

import java.util.List;

/**
 * What the model is shown of a book: its identification, the tags the owner gave, the outline of its contents and its
 * opening text, within a token budget. {@link #text} is the whole profile; {@link #summary} the part that is enough
 * to tell what a proposed tag means (no outline, no opening text); {@link #compact} is what each decision request
 * repeats of the book: the summary, the top levels of the outline and the beginning of the text, a few thousand tokens
 * instead of the whole profile.
 */
record BookProfile(String title, List<String> authors, String description, List<String> ownerTags, String outline,
        String opening, String text, String summary, String compact) {

    /** One entry of the outline of the contents. */
    record OutlineEntry(String title, int level) {
    }

    /** One passage of the opening of the book. */
    record Passage(String sectionTitle, String text) {
    }

    /** The inputs of {@link #assemble}. */
    record Inputs(String title, String subtitle, List<String> authors, String publisher, Integer year,
            String language, String description, List<String> ownerTags, List<OutlineEntry> outline,
            List<Passage> opening) {
    }

    /**
     * Assembles the profile within {@link ClassifyRules#PROFILE_TOKENS}: the description is cut to its limit, the
     * outline keeps the top levels first (deeper levels only while they fit, then "and N more entries"), the opening
     * text takes what is left of the budget.
     */
    static BookProfile assemble(Inputs in) {
        String title = clean(in.title());
        String description = cut(clean(in.description()), ClassifyRules.DESCRIPTION_CHARS);
        StringBuilder summary = new StringBuilder();
        summary.append("Title: ").append(title);
        if (!clean(in.subtitle()).isEmpty()) {
            summary.append("\nSubtitle: ").append(clean(in.subtitle()));
        }
        if (!in.authors().isEmpty()) {
            summary.append("\nAuthors: ").append(String.join("; ", in.authors()));
        }
        if (!clean(in.publisher()).isEmpty()) {
            summary.append("\nPublisher: ").append(clean(in.publisher()));
        }
        if (in.year() != null) {
            summary.append("\nYear: ").append(in.year());
        }
        if (!clean(in.language()).isEmpty()) {
            summary.append("\nLanguage: ").append(clean(in.language()));
        }
        if (!description.isEmpty()) {
            summary.append("\nDescription: ").append(description);
        }
        if (!in.ownerTags().isEmpty()) {
            summary.append("\nTags the owner gave: ").append(String.join("; ", in.ownerTags()));
        }
        String outline = outline(in.outline());
        StringBuilder text = new StringBuilder(summary);
        if (!outline.isEmpty()) {
            text.append("\n\nContents:\n").append(outline);
        }
        int room = Math.max(0, Math.min(ClassifyRules.OPENING_CHARS,
                ClassifyRules.PROFILE_TOKENS * 3 - text.length() - 200));
        String opening = opening(in.opening(), room);
        if (!opening.isEmpty()) {
            text.append("\n\nOpening of the book:\n").append(opening);
        }
        StringBuilder compact = new StringBuilder(summary);
        String shortOutline = outline(in.outline(), ClassifyRules.DECISION_OUTLINE_CHARS);
        if (!shortOutline.isEmpty()) {
            compact.append("\n\nContents:\n").append(shortOutline);
        }
        String shortOpening = cut(opening, ClassifyRules.DECISION_OPENING_CHARS);
        if (!shortOpening.isEmpty()) {
            compact.append("\n\nOpening of the book:\n").append(shortOpening);
        }
        return new BookProfile(title, List.copyOf(in.authors()), description, List.copyOf(in.ownerTags()), outline,
                opening, text.toString(), summary.toString(), compact.toString());
    }

    /** Whether there is enough to classify: a title and at least one more thing that says what the book is about. */
    boolean hasEvidence() {
        return !title.isEmpty()
                && (!description.isEmpty() || !outline.isEmpty() || !opening.isEmpty() || !ownerTags.isEmpty());
    }

    /** The outline, top levels first, within {@link ClassifyRules#OUTLINE_CHARS}. */
    static String outline(List<OutlineEntry> entries) {
        return outline(entries, ClassifyRules.OUTLINE_CHARS);
    }

    /**
     * The words of the book that say what it is about, as one lower-case text of words separated by single spaces and
     * padded with spaces: the title, the subtitle, the description, the owner's tags and the outline. Used to find the
     * tags of the vocabulary that the book names.
     */
    String evidenceWords() {
        String all = title + " " + description + " " + String.join(" ", ownerTags) + " " + outline;
        return " " + com.personallibrary.shared.TextFolding.key(all).replaceAll("[^\\p{L}\\p{N}+#]+", " ").strip() + " ";
    }

    static String outline(List<OutlineEntry> entries, int maxChars) {
        if (entries.isEmpty()) {
            return "";
        }
        int deepest = entries.stream().mapToInt(OutlineEntry::level).max().orElse(1);
        for (int level = deepest; level >= 1; level--) {
            int max = level;
            List<OutlineEntry> shown = entries.stream().filter(e -> e.level() <= max).toList();
            String rendered = render(shown, entries.size());
            if (rendered.length() <= maxChars) {
                return rendered;
            }
        }
        // even the top level is too long: the first entries of it that fit
        List<OutlineEntry> top = entries.stream().filter(e -> e.level() <= 1).toList();
        int count = top.size();
        while (count > 1 && render(top.subList(0, count), entries.size()).length() > maxChars) {
            count = count * 3 / 4;
        }
        return render(top.subList(0, Math.max(1, count)), entries.size());
    }

    private static String render(List<OutlineEntry> shown, int total) {
        StringBuilder out = new StringBuilder();
        for (OutlineEntry entry : shown) {
            out.append("  ".repeat(Math.max(0, entry.level() - 1))).append(clean(entry.title())).append('\n');
        }
        if (shown.size() < total) {
            out.append("... and ").append(total - shown.size()).append(" more entries\n");
        }
        return out.toString().stripTrailing();
    }

    private static String opening(List<Passage> passages, int room) {
        StringBuilder out = new StringBuilder();
        for (Passage passage : passages) {
            if (out.length() >= room) {
                break;
            }
            String head = clean(passage.sectionTitle());
            String text = clean(passage.text());
            String block = (head.isEmpty() ? "" : "[" + head + "]\n") + text;
            out.append(cut(block, room - out.length())).append("\n\n");
        }
        return out.toString().strip();
    }

    static String clean(String text) {
        return text == null ? "" : text.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", " ").replaceAll("[ \\t]+", " ").strip();
    }

    private static String cut(String text, int max) {
        if (text.length() <= max) {
            return text;
        }
        int end = Math.max(0, max);
        if (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }
}
