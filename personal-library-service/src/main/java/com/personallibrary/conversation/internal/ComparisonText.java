package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Comparison.ComparedItem;
import com.personallibrary.conversation.Comparison.ItemCategory;

/**
 * The text of a comparison: Markdown with one line per statement and {@code [Pn]} markers after it, stored as the content of
 * the answer. It is the form that the parts of the conversation which know nothing of the structure read (the history a
 * follow-up question sees, the search of conversations and their snippets, the title), and the markers in it are what the
 * citations of the answer are made from, so the n-th marker of this text is citation n.
 *
 * <p>The text carries no words of its own except where it must say that something is missing: the topic, the relation note
 * and the statements are in the language of the answer, the headings are the names of the authors, the categories of a
 * statement are not written (the structure holds them), and a statement that the claim check doubted is prefixed
 * "(⚠ not supported by its passage)". The fixed English sentences are those of an outcome without a comparison
 * ({@code NOTHING_FOUND}, {@code INCOMPLETE}). A snippet taken from the text therefore shows statements, not boilerplate.
 */
final class ComparisonText {

    /** The marker written for a label of an item; the n-th one is citation n. */
    record MarkerRef(String itemId, String label) {
    }

    record Rendered(String text, List<MarkerRef> markers) {
    }

    /** What a plain-text reader reads in front of a statement that the claim check doubted. */
    static final String UNSUPPORTED_MARK = "(⚠ not supported by its passage) ";

    private static final String NL = "\n";

    private ComparisonText() {
    }

    static Rendered render(Comparison c) {
        StringBuilder text = new StringBuilder();
        List<MarkerRef> markers = new ArrayList<>();
        if (c.outcome() == Comparison.ComparisonOutcome.NOTHING_FOUND) {
            text.append("The selected sources contain nothing that bears on this question, so there is nothing to compare.");
            return new Rendered(text.toString(), markers);
        }
        text.append("## ").append(c.topic() == null ? "—" : c.topic()).append(NL).append(NL);
        if (c.outcome() == Comparison.ComparisonOutcome.INCOMPLETE) {
            text.append("No comparison could be made: fewer than two authors have statements that cite their own passages.")
                    .append(NL).append(NL);
        } else if (c.relationNote() != null) {
            text.append(c.relationNote()).append(NL).append(NL);
        }
        for (Comparison.ComparedVoice voice : c.authors()) {
            text.append("### ").append(voice.name()).append(NL).append(NL);
            if (!voice.hasItems()) {
                text.append("—").append(NL).append(NL);
                continue;
            }
            for (ItemCategory category : ItemCategory.values()) {
                for (ComparedItem item : voice.items(category)) {
                    text.append("- ");
                    if (item.support() == Comparison.ItemSupport.UNSUPPORTED) {
                        text.append(UNSUPPORTED_MARK);
                    }
                    if (item.term() != null) {
                        text.append(item.term()).append(": ");
                    }
                    text.append(terminated(item.text()));
                    for (String label : item.labels()) {
                        text.append('[').append(label).append(']');
                        markers.add(new MarkerRef(item.id(), label));
                    }
                    text.append(NL);
                }
            }
            text.append(NL);
        }
        if (!c.disagreements().isEmpty()) {
            text.append("---").append(NL).append(NL);
            for (Comparison.ComparedDisagreement d : c.disagreements()) {
                text.append("- ").append(d.topic().isEmpty() ? "" : d.topic() + ": ")
                        .append(terminated(d.summary().isEmpty() ? d.left().authorName() + " / " + d.right().authorName()
                                : d.summary())).append(NL);
            }
            text.append(NL);
        }
        return new Rendered(text.toString().stripTrailing(), markers);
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
        Map<String, List<Integer>> byItem = new LinkedHashMap<>();
        for (int i = 0; i < markers.size(); i++) {
            byItem.computeIfAbsent(markers.get(i).itemId(), k -> new ArrayList<>()).add(i + 1);
        }
        return byItem;
    }
}
