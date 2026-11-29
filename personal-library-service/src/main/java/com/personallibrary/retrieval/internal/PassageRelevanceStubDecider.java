package com.personallibrary.retrieval.internal;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.model.StubDecider;

import org.springframework.stereotype.Component;

/**
 * Offline answers of {@code answer/passage-relevance}: the probability that a passage is relevant is the share of the
 * question's words (four letters or more) that occur in the passage, spread over 0.10 to 0.95. Deterministic, so tests
 * and the e2e stack get stable relevance verdicts.
 */
@Component
class PassageRelevanceStubDecider implements StubDecider {

    private static final Pattern FENCED = Pattern.compile("<([a-z0-9]+)>\\s*(.*?)\\s*</\\1>", Pattern.DOTALL);

    @Override
    public String decisionId() {
        return RelevanceFilter.DECISION;
    }

    @Override
    public Map<String, Verdict> decide(Request request) {
        Set<String> wanted = words(fenced(request.state()));
        Map<String, Verdict> verdicts = new LinkedHashMap<>();
        for (Question question : request.questions()) {
            String block = fenced(question.text());
            // the first line names the section: it is not part of the passage
            int newline = block.indexOf((char) 10);
            Set<String> have = words(block.startsWith("Section: ") && newline >= 0 ? block.substring(newline + 1) : block);
            double share = wanted.isEmpty() ? 0 : wanted.stream().filter(have::contains).count() / (double) wanted.size();
            verdicts.put(question.key(), StubDecider.yes(0.10 + 0.85 * share));
        }
        return verdicts;
    }

    private static String fenced(String text) {
        Matcher m = FENCED.matcher(text == null ? "" : text);
        String last = "";
        while (m.find()) {
            last = m.group(2);
        }
        return last;
    }

    private static Set<String> words(String text) {
        Set<String> words = new LinkedHashSet<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 4) {
                words.add(w);
            }
        }
        return words;
    }
}
