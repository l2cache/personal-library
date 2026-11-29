package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Cuts text into sentences, keeping their positions. Line breaks always end a sentence; a full stop ends one when it is
 * followed by white space or the end, except after the usual abbreviations. Citation markers and closing brackets or
 * quotes that follow the full stop stay with the sentence they close ({@code "... boundary. [P1] Next"}).
 */
final class Sentences {

    /** A sentence as the range {@code [start, end)} of the text; the text between ranges is white space. */
    record Span(int start, int end) {
        String of(String text) {
            return text.substring(start, end);
        }
    }

    private static final Set<String> ABBREVIATIONS = Set.of("e.g", "i.e", "cf", "vs", "etc", "dr", "mr", "mrs", "ms",
            "prof", "fig", "figs", "no", "nos", "pp", "p", "ch", "sec", "eq", "al", "st", "inc", "ltd", "approx");
    private static final Pattern TRAILING = Pattern
            .compile("^(?:[\"'\\u201d\\u2019)\\]]|\\s*\\[P\\d+\\]|</gk>|<gk>|</app>|<app>)*");
    private static final Pattern LIST_MARKER = Pattern.compile("^(?:[•▪◦*\\u2013\\u2014-]\\s|\\d{1,3}[.)]\\s|[a-z][.)]\\s)");
    private static final Pattern LETTER = Pattern.compile("\\p{L}");

    private Sentences() {
    }

    static List<Span> split(String text) {
        return split(text, false);
    }

    /**
     * Sentences of text from a book, where lines are cut by the page layout and not by the author: a line break ends a
     * sentence only at a blank line, after a heading-like line (a few words that start with a capital and end without
     * punctuation) or before a list marker; otherwise the sentence goes on in the next line.
     */
    static List<Span> splitBookText(String text) {
        return split(text, true);
    }

    private static List<Span> split(String text, boolean joinLines) {
        List<Span> spans = new ArrayList<>();
        int length = text.length();
        int start = -1;
        int i = 0;
        while (i < length) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                if (start >= 0 && joinLines && !endsAtLineBreak(text, start, i)) {
                    i++;
                    continue;
                }
                if (start >= 0) {
                    spans.add(new Span(start, trimEnd(text, start, i)));
                    start = -1;
                }
                i++;
                continue;
            }
            if (start < 0) {
                if (Character.isWhitespace(c)) {
                    i++;
                    continue;
                }
                start = i;
            }
            if ((c == '.' || c == '!' || c == '?' || c == '…') && endsSentence(text, start, i)) {
                Matcher m = TRAILING.matcher(text.substring(i + 1));
                int end = i + 1 + (m.find() ? m.end() : 0);
                if ((end >= length || Character.isWhitespace(text.charAt(end))) && !continuesAfterEllipsis(text, i, end)) {
                    spans.add(new Span(start, end));
                    start = -1;
                    i = end;
                    continue;
                }
            }
            i++;
        }
        if (start >= 0) {
            int end = trimEnd(text, start, length);
            if (end > start) {
                spans.add(new Span(start, end));
            }
        }
        return spans;
    }

    /** Whether the line break at {@code at} ends the sentence that began at {@code start} (book text). */
    private static boolean endsAtLineBreak(String text, int start, int at) {
        int next = at;
        int breaks = 0;
        while (next < text.length() && Character.isWhitespace(text.charAt(next))) {
            if (text.charAt(next) == '\n') {
                breaks++;
            }
            next++;
        }
        if (next >= text.length() || breaks > 1) {
            return true;
        }
        if (LIST_MARKER.matcher(text.substring(next, Math.min(text.length(), next + 6))).find()) {
            return true;
        }
        int lineStart = Math.max(start, text.lastIndexOf('\n', at - 1) + 1);
        String line = text.substring(lineStart, at).strip();
        if (line.isEmpty()) {
            return true;
        }
        char last = line.charAt(line.length() - 1);
        boolean headingLike = line.split("\\s+").length <= 4 && (Character.isUpperCase(line.codePointAt(0))
                || Character.isDigit(line.charAt(0))) && Character.isLetterOrDigit(last)
                && Character.isUpperCase(text.codePointAt(next));
        return headingLike;
    }

    private static int trimEnd(String text, int start, int end) {
        int e = end;
        while (e > start && Character.isWhitespace(text.charAt(e - 1))) {
            e--;
        }
        return e;
    }

    /**
     * An ellipsis ("...", "…") that stands for something left out inside the text ("build { ... } example",
     * "f(a, ..., z)") does not end the sentence: what follows it does not start with a capital letter, a digit or a
     * marker. An ellipsis before a capital letter ends a sentence as before.
     */
    private static boolean continuesAfterEllipsis(String text, int at, int end) {
        boolean ellipsis = text.charAt(at) == '…' || (at > 0 && text.charAt(at - 1) == '.' && text.charAt(at) == '.');
        if (!ellipsis) {
            return false;
        }
        int next = end;
        while (next < text.length() && (text.charAt(next) == ' ' || text.charAt(next) == '\t')) {
            next++;
        }
        if (next >= text.length() || text.charAt(next) == '\n' || text.charAt(next) == '\r') {
            return false;
        }
        char c = text.charAt(next);
        return !(Character.isUpperCase(c) || Character.isDigit(c) || c == '[' || c == '*' || c == '<' || c == '"'
                || c == '“' || c == '-' || c == '–' || c == '—');
    }

    /** A full stop after an abbreviation or a single letter inside a sentence does not end it. */
    private static boolean endsSentence(String text, int start, int dot) {
        if (text.charAt(dot) != '.') {
            return true;
        }
        int from = dot;
        while (from > start && (Character.isLetter(text.charAt(from - 1)) || text.charAt(from - 1) == '.')) {
            from--;
        }
        // the number of a numbered heading or list line ("## 1. Title", "2. Step") is not the end of a sentence
        if (text.substring(start, dot).replaceFirst("^(?:[#>*+-]+\\s*)+", "").matches("\\d{1,3}")) {
            return false;
        }
        String word = text.substring(from, dot).toLowerCase(java.util.Locale.ROOT);
        if (word.length() == 1 && Character.isLetter(word.charAt(0)) && from > start) {
            return false;
        }
        return !ABBREVIATIONS.contains(word);
    }

    /** Whether the text holds any letter: a line of dashes or a table rule is not a sentence. */
    static boolean hasLetters(String text) {
        return LETTER.matcher(text).find();
    }
}
