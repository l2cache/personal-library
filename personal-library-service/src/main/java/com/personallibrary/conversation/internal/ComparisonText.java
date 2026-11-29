package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Comparison.Category;
import com.personallibrary.conversation.Comparison.Item;

/**
 * The text of a comparison: Markdown with one line per item and {@code [Pn]} markers after it, stored as the content of the
 * answer. It is the form every other part of the conversation reads (the history a follow-up question sees, the search of
 * conversations, a reader that cannot show the structure), and the markers in it are what the citations of the answer are
 * made from, so the n-th marker of this text is citation n. The headings are English structure words; the items and the
 * names are in the language of the answer.
 */
final class ComparisonText {

    /** The marker written for a label of an item; the n-th one is citation n. */
    record MarkerRef(String itemId, String label) {
    }

    record Rendered(String text, List<MarkerRef> markers) {
    }

    private ComparisonText() {
    }

    static Rendered render(Comparison c) {
        StringBuilder text = new StringBuilder();
        List<MarkerRef> markers = new ArrayList<>();
        if (c.outcome() == Comparison.Outcome.NOTHING_FOUND) {
            text.append("The selected sources contain nothing that bears on this question, so there is nothing to compare.");
            appendAbsent(text, c);
            return new Rendered(text.toString(), markers);
        }
        text.append("## ").append(c.topic() == null ? "Comparison" : c.topic()).append("\n\n");
        if (c.relationNote() != null) {
            text.append(c.relationNote()).append("\n\n");
        }
        for (Comparison.Voice voice : c.authors()) {
            text.append("### ").append(voice.name()).append("\n\n");
            if (!voice.hasEvidence()) {
                text.append("No relevant passage was found in the books of this author.\n\n");
                continue;
            }
            for (Category category : Category.values()) {
                List<Item> items = voice.items(category);
                if (items.isEmpty()) {
                    continue;
                }
                text.append("#### ").append(heading(category)).append("\n\n");
                for (Item item : items) {
                    text.append("- ");
                    if (item.term() != null) {
                        text.append(item.term()).append(": ");
                    }
                    text.append(terminated(item.text()));
                    for (String label : item.labels()) {
                        text.append('[').append(label).append(']');
                        markers.add(new MarkerRef(item.id(), label));
                    }
                    text.append('\n');
                }
                text.append('\n');
            }
        }
        if (!c.disagreements().isEmpty()) {
            text.append("### Disagreements\n\n");
            for (Comparison.ProposedDisagreement d : c.disagreements()) {
                text.append("- ").append(d.topic().isEmpty() ? "" : d.topic() + ": ")
                        .append(terminated(d.summary().isEmpty() ? d.left().authorName() + " and " + d.right().authorName()
                                : d.summary())).append('\n');
            }
            text.append('\n');
        }
        appendAbsent(text, c);
        return new Rendered(text.toString().stripTrailing(), markers);
    }

    private static void appendAbsent(StringBuilder text, Comparison c) {
        Comparison.Coverage coverage = c.coverage();
        if (coverage.withoutEvidenceCount() > 0) {
            text.append("\n\nNo relevant passage was found in the books of: ")
                    .append(String.join("; ", coverage.withoutEvidence()));
            if (coverage.withoutEvidenceCount() > coverage.withoutEvidence().size()) {
                text.append("; and ").append(coverage.withoutEvidenceCount() - coverage.withoutEvidence().size())
                        .append(" more");
            }
            text.append('.');
        }
        if (coverage.omittedCount() > 0) {
            text.append("\n\nNot compared, because a comparison holds at most ").append(coverage.maxAuthors())
                    .append(" authors: ").append(String.join("; ", coverage.omitted()));
            if (coverage.omittedCount() > coverage.omitted().size()) {
                text.append("; and ").append(coverage.omittedCount() - coverage.omitted().size()).append(" more");
            }
            text.append('.');
        }
    }

    static String heading(Category category) {
        return switch (category) {
            case DEFINITION -> "Definitions";
            case ASSUMPTION -> "Assumptions";
            case LIMITATION -> "Limitations";
            case POSITION -> "Positions";
        };
    }

    /** The text ends in a sentence end, so that the marker after it cites this sentence. */
    private static String terminated(String text) {
        String t = text.strip();
        if (t.isEmpty()) {
            return t;
        }
        char last = t.charAt(t.length() - 1);
        return ".!?…:;\"”)".indexOf(last) >= 0 ? t : t + ".";
    }

    /** Item ids to the ordinals of the citations made from the markers (marker n is citation n). */
    static Map<String, List<Integer>> ordinals(List<MarkerRef> markers) {
        Map<String, List<Integer>> byItem = new java.util.LinkedHashMap<>();
        for (int i = 0; i < markers.size(); i++) {
            byItem.computeIfAbsent(markers.get(i).itemId(), k -> new ArrayList<>()).add(i + 1);
        }
        return byItem;
    }
}
