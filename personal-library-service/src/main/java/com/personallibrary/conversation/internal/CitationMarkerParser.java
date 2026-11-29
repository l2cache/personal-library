package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the output contract of an answer: Markdown with inline markers {@code [P3]} (one or several per claim, also
 * written {@code [P1, P3]}) and {@code <gk>...</gk>} spans of general knowledge.
 *
 * <ul>
 *   <li>A marker whose label was not given to the model is dropped (and reported): a citation always points at a passage
 *       the model really saw. A group keeps its known labels, each as its own marker.</li>
 *   <li>{@code <gk>} tags are balanced (a second opening tag, a stray closing tag are dropped, an open span is closed at
 *       the end); where general knowledge is not allowed (strict grounding) the tags are removed and the text stays an
 *       ordinary claim that the claim check looks at.</li>
 * </ul>
 */
final class CitationMarkerParser {

    private static final Pattern GROUP = Pattern.compile("\\[\\s*([Pp]\\d+(?:\\s*[,;]\\s*[Pp]\\d+)*)\\s*\\]");
    private static final Pattern ONE = Pattern.compile("\\[P(\\d+)\\]");
    private static final Pattern TAG = Pattern.compile("(?i)</?gk>");
    private static final Pattern MARKER_AND_SPACE = Pattern.compile("\\s*\\[P\\d+\\]");

    private CitationMarkerParser() {
    }

    static ParsedAnswer parse(String raw, Set<String> knownLabels, boolean allowGeneralKnowledge) {
        String balanced = balanceTags(raw == null ? "" : raw, allowGeneralKnowledge);
        List<String> unknown = new ArrayList<>();
        String text = dropUnknown(balanced, knownLabels, unknown);

        List<Sentences.Span> spans = Sentences.split(text);
        Mask mask = Mask.of(text);
        List<ParsedAnswer.AnswerSentence> sentences = new ArrayList<>();
        for (Sentences.Span span : spans) {
            String sentenceText = span.of(text);
            sentences.add(new ParsedAnswer.AnswerSentence(sentences.size(), span.start(), span.end(), sentenceText,
                    claim(sentenceText), labels(sentenceText), insideGk(text, span, mask)));
        }
        List<ParsedAnswer.Marker> markers = new ArrayList<>();
        Matcher m = ONE.matcher(text);
        while (m.find()) {
            int sentence = sentenceAt(spans, m.start());
            markers.add(new ParsedAnswer.Marker(markers.size() + 1, "P" + m.group(1), m.start(), sentence));
        }
        return new ParsedAnswer(text, markers, sentences, unknown);
    }

    /** The text of a sentence without markers and tags, white space collapsed. */
    static String claim(String sentence) {
        String plain = TAG.matcher(MARKER_AND_SPACE.matcher(sentence).replaceAll("")).replaceAll("");
        return plain.replaceAll("\\s+", " ").strip();
    }

    private static List<String> labels(String sentence) {
        Set<String> labels = new LinkedHashSet<>();
        Matcher m = ONE.matcher(sentence);
        while (m.find()) {
            labels.add("P" + m.group(1));
        }
        return List.copyOf(labels);
    }

    private static String balanceTags(String raw, boolean allow) {
        Matcher m = TAG.matcher(raw);
        StringBuilder out = new StringBuilder();
        boolean open = false;
        int last = 0;
        while (m.find()) {
            out.append(raw, last, m.start());
            last = m.end();
            boolean opening = m.group().charAt(1) != '/';
            if (!allow) {
                continue;
            }
            if (opening && !open) {
                out.append("<gk>");
                open = true;
            } else if (!opening && open) {
                out.append("</gk>");
                open = false;
            }
        }
        out.append(raw, last, raw.length());
        if (open) {
            out.append("</gk>");
        }
        return out.toString();
    }

    private static String dropUnknown(String text, Set<String> known, List<String> unknown) {
        Matcher m = GROUP.matcher(text);
        StringBuilder out = new StringBuilder();
        int last = 0;
        while (m.find()) {
            out.append(text, last, m.start());
            Set<String> kept = new LinkedHashSet<>();
            for (String label : m.group(1).split("\\s*[,;]\\s*")) {
                String normal = label.toUpperCase(Locale.ROOT).strip();
                if (known.contains(normal)) {
                    kept.add(normal);
                } else {
                    unknown.add(normal);
                }
            }
            if (kept.isEmpty()) {
                // "word [P9]." and "word [P9] next": the space before the marker goes with it
                boolean spaceBefore = out.length() > 0 && out.charAt(out.length() - 1) == ' ';
                boolean spaceOrEndAfter = m.end() >= text.length() || !Character.isLetterOrDigit(text.charAt(m.end()));
                if (spaceBefore && spaceOrEndAfter) {
                    out.setLength(out.length() - 1);
                }
            } else {
                kept.forEach(label -> out.append('[').append(label).append(']'));
            }
            last = m.end();
        }
        out.append(text, last, text.length());
        return out.toString();
    }

    /** Per character of the text: inside a {@code <gk>} span, and part of a tag or a marker. One pass over the text. */
    private record Mask(boolean[] insideGk, boolean[] tagOrMarker) {
        static Mask of(String text) {
            boolean[] gk = new boolean[text.length()];
            boolean[] skip = new boolean[text.length()];
            Matcher tags = TAG.matcher(text);
            int open = -1;
            while (tags.find()) {
                java.util.Arrays.fill(skip, tags.start(), tags.end(), true);
                if (tags.group().charAt(1) != '/') {
                    open = tags.end();
                } else if (open >= 0) {
                    java.util.Arrays.fill(gk, open, tags.start(), true);
                    open = -1;
                }
            }
            Matcher markers = ONE.matcher(text);
            while (markers.find()) {
                java.util.Arrays.fill(skip, markers.start(), markers.end(), true);
            }
            return new Mask(gk, skip);
        }
    }

    /**
     * True when every letter of the sentence that is not part of a marker or a tag lies inside a gk span (letters of
     * "gk" in a tag and the P of a marker are not words of the sentence).
     */
    private static boolean insideGk(String text, Sentences.Span span, Mask mask) {
        boolean any = false;
        for (int i = span.start(); i < span.end(); i++) {
            if (mask.tagOrMarker()[i]) {
                continue;
            }
            if (!Character.isLetter(text.charAt(i))) {
                continue;
            }
            any = true;
            if (!mask.insideGk()[i]) {
                return false;
            }
        }
        return any;
    }

    private static int sentenceAt(List<Sentences.Span> spans, int position) {
        int before = -1;
        for (int i = 0; i < spans.size(); i++) {
            Sentences.Span span = spans.get(i);
            if (position >= span.start() && position < span.end()) {
                return i;
            }
            if (span.start() <= position) {
                before = i;
            }
        }
        // a marker on a line of its own belongs to the sentence before it
        return before;
    }
}
