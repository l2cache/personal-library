package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.StubResponder;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The offline answers of the two summary prompts, so tests and the e2e stack run without a key. A section summary is
 * "Summary of <title>: <the first words of its first passage>" that rests on the first passage ("C1") or, for a chapter,
 * on its first summary ("S1"); the book summary names its title and the number of chapters. A test counts the requests
 * and switches the vendor off or makes one section's answer empty through {@link Controls}.
 */
@Configuration
class SummaryStubs {

    /** What a test can switch in the offline answers. {@link #reset} restores the defaults. */
    static final class Controls {
        final AtomicInteger sectionRequests = new AtomicInteger();
        final AtomicInteger bookRequests = new AtomicInteger();
        volatile boolean fail;
        /** A section with this title gets an answer without a summary (a model that gives no usable summary). */
        volatile String emptyFor;

        void reset() {
            emptyFor = null;
            sectionRequests.set(0);
            bookRequests.set(0);
            fail = false;
        }
    }

    @Bean
    Controls summaryStubControls() {
        return new Controls();
    }

    @Bean
    StubResponder summarizeSectionStubResponder(JsonMapper json, Controls controls) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return SummarizeStage.SECTION;
            }

            @Override
            public String respond(Request request) {
                controls.sectionRequests.incrementAndGet();
                if (controls.fail) {
                    throw ModelException.unavailable("The stub vendor is switched off");
                }
                Map<String, Object> v = request.variables();
                if (v.get("sectionTitle").equals(controls.emptyFor)) {
                    return json.writeValueAsString(Map.of("summary", " ", "supports", List.of()));
                }
                String lead = firstWords(first(v.get("chunks"), "text"), 12);
                if (lead.isEmpty()) {
                    lead = firstWords(first(v.get("parts"), "summary"), 12);
                }
                String label = first(v.get("chunks"), "label");
                if (label.isEmpty()) {
                    label = first(v.get("parts"), "label");
                }
                List<String> supports = label.isEmpty() ? List.of() : List.of(label);
                return json.writeValueAsString(Map.of("summary", "Summary of " + v.get("sectionTitle") + ": " + lead
                        + ".", "supports", supports));
            }
        };
    }

    @Bean
    StubResponder summarizeBookStubResponder(JsonMapper json, Controls controls) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return SummarizeStage.BOOK;
            }

            @Override
            public String respond(Request request) {
                controls.bookRequests.incrementAndGet();
                if (controls.fail) {
                    throw ModelException.unavailable("The stub vendor is switched off");
                }
                Map<String, Object> v = request.variables();
                String label = first(v.get("parts"), "label");
                return json.writeValueAsString(Map.of("summary", "Summary of the book " + v.get("bookTitle") + ": "
                        + firstWords(first(v.get("parts"), "summary"), 14) + ".", "supports",
                        label.isEmpty() ? List.of() : List.of(label)));
            }
        };
    }

    /** The field of the first item of a list variable; empty when there is none. */
    private static String first(Object list, String field) {
        if (list instanceof List<?> items && !items.isEmpty() && items.get(0) instanceof Map<?, ?> item) {
            Object value = item.get(field);
            return value == null ? "" : String.valueOf(value);
        }
        return "";
    }

    private static String firstWords(String text, int words) {
        List<String> taken = new ArrayList<>();
        for (String word : text.strip().split("\\s+")) {
            if (!word.isEmpty() && taken.size() < words) {
                taken.add(word);
            }
        }
        return String.join(" ", taken).replaceAll("[.]+$", "");
    }
}
