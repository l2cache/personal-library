package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.StubDecider;
import com.personallibrary.model.StubResponder;
import com.personallibrary.shared.TextFolding;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The offline answers of the five model files of the classification, so tests and the e2e stack run without a key.
 *
 * <ul>
 *   <li>{@code organization/propose-tags} proposes up to three words of the title (title case) and the shelf
 *       "Computing / Software engineering".</li>
 *   <li>{@code organization/tag-canonical} says "the same" when the folded labels are equal apart from a plural "s".</li>
 *   <li>{@code organization/book-tags} says yes when a word of the tag (four letters or more) is in the profile.</li>
 *   <li>{@code organization/book-category} and {@code book-subcategory} choose the option whose name is in the
 *       profile, otherwise "none of these".</li>
 * </ul>
 *
 * A test scripts what it needs through {@link Controls}; everything is off by default.
 */
@Configuration
class ClassifyStubs {

    /** What a test can switch in the offline answers. {@link #reset} restores the defaults. */
    static final class Controls {
        /** Labels the proposal prompt answers with; null: words of the title. */
        volatile List<String> labels;
        /** The shelf the proposal prompt answers with; null: "Computing", "Software engineering"; empty: none. */
        volatile List<String> categoryPath;
        /** Folded proposed label to the name of the existing tag it is the same as, or "NONE_OF_THESE". */
        final Map<String, String> sameAs = new ConcurrentHashMap<>();
        /** Folded tag name to the probability the book-tags decision gives it (overrides the profile rule). */
        final Map<String, Double> applies = new ConcurrentHashMap<>();
        /** The category and subcategory names the decisions choose ("NONE_OF_THESE" for none); null: by profile. */
        volatile String category;
        volatile String subcategory;
        /** Run during the first decision request of a run: what the owner does while the models are being asked. */
        volatile Runnable duringDecision;
        volatile boolean failPropose;
        volatile boolean failDecisions;
        /** Number of proposal requests and decision requests made, to see that a repeated run asks nothing. */
        final java.util.concurrent.atomic.AtomicInteger proposeRequests = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicInteger decisionRequests = new java.util.concurrent.atomic.AtomicInteger();

        void reset() {
            labels = null;
            categoryPath = null;
            sameAs.clear();
            applies.clear();
            category = null;
            subcategory = null;
            duringDecision = null;
            failPropose = false;
            failDecisions = false;
            proposeRequests.set(0);
            decisionRequests.set(0);
        }
    }

    @Bean
    Controls classifyStubControls() {
        return new Controls();
    }

    @Bean
    StubResponder proposeTagsStubResponder(JsonMapper json, Controls controls) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return ClassifyStage.PROPOSE;
            }

            @Override
            public String respond(Request request) {
                controls.proposeRequests.incrementAndGet();
                if (controls.failPropose) {
                    throw ModelException.unavailable("The stub vendor is switched off");
                }
                List<String> labels = controls.labels != null ? controls.labels
                        : fromTitle(String.valueOf(request.variables().get("profile")));
                List<Map<String, Object>> tags = new ArrayList<>();
                for (String label : labels) {
                    Map<String, Object> tag = new LinkedHashMap<>();
                    tag.put("label", label);
                    tag.put("description", "About " + label.toLowerCase(Locale.ROOT));
                    tags.add(tag);
                }
                List<String> path = controls.categoryPath != null ? controls.categoryPath
                        : List.of("Computing", "Software engineering");
                return json.writeValueAsString(Map.of("tags", tags, "categoryPath", path));
            }
        };
    }

    /** Up to three distinct words of the title of four letters or more, in title case. */
    static List<String> fromTitle(String profile) {
        String title = "";
        for (String line : profile.split("\n")) {
            if (line.startsWith("Title: ")) {
                title = line.substring("Title: ".length());
                break;
            }
        }
        Set<String> words = new LinkedHashSet<>();
        for (String word : title.split("[^\\p{L}\\p{N}]+")) {
            if (word.length() >= 4) {
                words.add(word.substring(0, 1).toUpperCase(Locale.ROOT) + word.substring(1).toLowerCase(Locale.ROOT));
            }
            if (words.size() == 3) {
                break;
            }
        }
        return List.copyOf(words);
    }

    private static void failIfSwitchedOff(Controls controls) {
        Runnable owner = controls.duringDecision;
        if (owner != null) {
            controls.duringDecision = null;
            owner.run();
        }
        controls.decisionRequests.incrementAndGet();
        if (controls.failDecisions) {
            throw ModelException.unavailable("The stub vendor is switched off");
        }
    }

    private static String fold(String text) {
        return TextFolding.key(text);
    }

    private static String singular(String folded) {
        return folded.endsWith("s") && folded.length() > 3 ? folded.substring(0, folded.length() - 1) : folded;
    }

    @Bean
    StubDecider tagCanonicalStubDecider(Controls controls) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return ClassifyStage.CANONICAL;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                failIfSwitchedOff(controls);
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    String label = framed(question.text());
                    String wanted = controls.sameAs.get(fold(label));
                    String chosen = ClassifyStage.NONE;
                    for (String option : question.options()) {
                        if (option.equals(ClassifyStage.NONE)) {
                            continue;
                        }
                        boolean same = wanted != null ? option.equals(wanted)
                                : singular(fold(option)).equals(singular(fold(label)));
                        if (same) {
                            chosen = option;
                            break;
                        }
                    }
                    verdicts.put(question.key(), StubDecider.choose(question.options(), chosen, 0.9));
                }
                return verdicts;
            }
        };
    }

    @Bean
    StubDecider bookTagsStubDecider(Controls controls) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return ClassifyStage.BOOK_TAGS;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                failIfSwitchedOff(controls);
                String state = request.state().toLowerCase(Locale.ROOT);
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    String name = framed(question.text());
                    Double forced = controls.applies.get(fold(name));
                    double p;
                    if (forced != null) {
                        p = forced;
                    } else {
                        boolean found = false;
                        for (String word : name.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
                            found |= word.length() >= 4 && state.contains(word);
                        }
                        p = found ? 0.9 : 0.1;
                    }
                    verdicts.put(question.key(), StubDecider.yes(p));
                }
                return verdicts;
            }
        };
    }

    @Bean
    StubDecider bookCategoryStubDecider(Controls controls) {
        return choiceByProfile(ClassifyStage.BOOK_CATEGORY, controls, () -> controls.category);
    }

    @Bean
    StubDecider bookSubcategoryStubDecider(Controls controls) {
        return choiceByProfile(ClassifyStage.BOOK_SUBCATEGORY, controls, () -> controls.subcategory);
    }

    private static StubDecider choiceByProfile(String id, Controls controls,
            java.util.function.Supplier<String> forced) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return id;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                failIfSwitchedOff(controls);
                String state = request.state().toLowerCase(Locale.ROOT);
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    String chosen = forced.get();
                    if (chosen == null) {
                        chosen = ClassifyStage.NONE;
                        for (String option : question.options()) {
                            if (!option.equals(ClassifyStage.NONE) && state.contains(option.toLowerCase(Locale.ROOT))) {
                                chosen = option;
                                break;
                            }
                        }
                    }
                    verdicts.put(question.key(), StubDecider.choose(question.options(), chosen, 0.9));
                }
                return verdicts;
            }
        };
    }

    /** The first piece of data the question frames between the boundary tags of the request. */
    private static String framed(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<(data-[0-9a-f]+)>(.*?)</\\1>",
                java.util.regex.Pattern.DOTALL).matcher(text);
        return m.find() ? m.group(2) : "";
    }

    private static String between(String text, String from, String to) {
        int start = text.indexOf(from);
        if (start < 0) {
            return "";
        }
        start += from.length();
        int end = text.indexOf(to, start);
        return end < 0 ? text.substring(start) : text.substring(start, end);
    }
}
