package com.personallibrary.knowledge.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.model.ModelException;
import com.personallibrary.model.StubDecider;
import com.personallibrary.model.StubResponder;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import com.personallibrary.shared.SafeText;

/**
 * The offline answers of the knowledge files, so tests and the e2e stack run without a key.
 *
 * <ul>
 *   <li>{@code knowledge/extract-knowledge}: the concepts of a part are its (up to) three most frequent words of seven
 *       letters or more, in title case; each is mentioned in the first chunk that has it, with the sentence as the
 *       statement (kind {@code CRITIQUES} when the sentence has "however" or "limitation", {@code APPLIES} for "use" or
 *       "using", otherwise {@code EXPLAINS}). The first two concepts are related ({@code PREREQUISITE_OF}) when one chunk
 *       has both. A work is referenced wherever the text says {@code see "Title" by Author Name (1999).}; the quote is
 *       that sentence part.</li>
 *   <li>{@code knowledge/merge-concepts}: every concept is new, unless {@link Controls#sameAs} names the library concept
 *       it is the same as.</li>
 *   <li>{@code knowledge/resolve-reference}: the candidate whose title equals, contains or is contained in the title of
 *       the reference; none otherwise.</li>
 *   <li>{@code knowledge/section-overlap}: the level follows the share of words the two passages have in common
 *       (at least 60 %: near-duplicate, 30 %: overlapping, 10 %: same topic); the topic is the first listed concept.</li>
 * </ul>
 *
 * A test switches what it needs through {@link Controls}; {@link Controls#reset} restores the defaults.
 */
@Configuration
class KnowledgeStubs {

    /** What a test can switch in the offline answers. */
    static final class Controls {
        final AtomicInteger extractRequests = new AtomicInteger();
        final AtomicInteger mergeQuestions = new AtomicInteger();
        final AtomicInteger referenceQuestions = new AtomicInteger();
        final AtomicInteger overlapQuestions = new AtomicInteger();
        /** The extraction vendor is down (the stage waits). */
        volatile boolean fail;
        /** The extraction vendor rejects every request (a call that fails and is not worth waiting for). */
        volatile boolean reject;
        /** Every decision of the knowledge files is refused (a model that gives no answer at all). */
        volatile boolean refuse;
        /** A part whose title contains this gets an answer that violates the schema (a model that gives nothing usable). */
        volatile String invalidFor;
        /** Folded name of a concept of a book to the name of the library concept the merge decision says it is. */
        final Map<String, String> sameAs = new ConcurrentHashMap<>();
        /** Folded names whose merge answer is below the threshold (0.55, above half of the options but below the threshold). */
        final Set<String> unsure = ConcurrentHashMap.newKeySet();
        /**
         * Folded names whose candidate is a related concept, not the same one ("lambda with receiver" and "implicit
         * receiver"): the answer leans to it at 0.7, what a model that is not sure gives, which the threshold of the
         * decision file (0.75) does not accept.
         */
        final Set<String> related = ConcurrentHashMap.newKeySet();
        /** Titles (lower case) of references the resolve decision finds in no book. */
        final Set<String> unresolved = ConcurrentHashMap.newKeySet();
        /** The overlap decision names no topic. */
        volatile boolean noTopic;
        /** The level (0 to 3) the overlap decision gives every pair, whatever the passages say; null: by the passages. */
        volatile Integer overlapLevel;

        void reset() {
            extractRequests.set(0);
            mergeQuestions.set(0);
            referenceQuestions.set(0);
            overlapQuestions.set(0);
            fail = false;
            reject = false;
            refuse = false;
            invalidFor = null;
            sameAs.clear();
            unsure.clear();
            related.clear();
            unresolved.clear();
            noTopic = false;
            overlapLevel = null;
        }
    }

    @Bean
    Controls knowledgeStubControls() {
        return new Controls();
    }

    // ------------------------------------------------------------------------------------------- extraction

    private static final Pattern WORD = Pattern.compile("\\p{L}{7,}");
    private static final Pattern REFERENCE = Pattern.compile(
            "see \"([^\"]+)\" by ([\\p{Lu}][\\p{L}.' -]*?)(?: \\((\\d{4})\\))?(?=[.,;])");
    private static final Set<String> COMMON = Set.of("because", "between", "chapter", "however", "section", "through",
            "without", "another", "several", "example", "following", "whether", "although", "sample");

    @Bean
    StubResponder extractKnowledgeStubResponder(JsonMapper json, Controls controls) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return ExtractKnowledgeStage.PROMPT;
            }

            @Override
            public String respond(Request request) {
                controls.extractRequests.incrementAndGet();
                if (controls.fail) {
                    throw ModelException.unavailable("The stub vendor is switched off");
                }
                if (controls.reject) {
                    throw new ModelException(org.springframework.http.HttpStatus.BAD_GATEWAY, "MODEL_REQUEST_REJECTED",
                            "The stub vendor rejects the request");
                }
                Map<String, Object> v = request.variables();
                String part = String.valueOf(v.get("partTitle"));
                if (controls.invalidFor != null && part.contains(controls.invalidFor)) {
                    return "{\"concepts\":\"nothing usable\"}";
                }
                List<String[]> chunks = new ArrayList<>();
                if (v.get("chunks") instanceof List<?> list) {
                    for (Object item : list) {
                        if (item instanceof Map<?, ?> m) {
                            chunks.add(new String[] {String.valueOf(m.get("label")), String.valueOf(m.get("text"))});
                        }
                    }
                }
                Map<String, Integer> counts = new LinkedHashMap<>();
                for (String[] chunk : chunks) {
                    Matcher words = WORD.matcher(chunk[1]);
                    while (words.find()) {
                        String word = words.group().toLowerCase(Locale.ROOT);
                        if (!COMMON.contains(word)) {
                            counts.merge(word, 1, Integer::sum);
                        }
                    }
                }
                List<String> top = counts.entrySet().stream()
                        .sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(3)
                        .map(Map.Entry::getKey).toList();
                List<Map<String, Object>> concepts = new ArrayList<>();
                for (String word : top) {
                    String name = Character.toUpperCase(word.charAt(0)) + word.substring(1);
                    for (String[] chunk : chunks) {
                        String sentence = sentenceWith(chunk[1], word);
                        if (sentence != null) {
                            String lower = sentence.toLowerCase(Locale.ROOT);
                            String kind = lower.contains("however") || lower.contains("limitation") ? "CRITIQUES"
                                    : lower.contains(" use ") || lower.contains("using") ? "APPLIES" : "EXPLAINS";
                            concepts.add(Map.of("name", name, "description", name + " as the book uses the term",
                                    "mentions", List.of(Map.of("label", chunk[0], "kind", kind, "statement",
                                            sentence))));
                            break;
                        }
                    }
                }
                List<Map<String, Object>> relations = new ArrayList<>();
                if (top.size() >= 2) {
                    for (String[] chunk : chunks) {
                        String lower = chunk[1].toLowerCase(Locale.ROOT);
                        if (lower.contains(top.get(0)) && lower.contains(top.get(1))) {
                            relations.add(Map.of("from", cap(top.get(0)), "to", cap(top.get(1)), "type",
                                    "PREREQUISITE_OF", "label", chunk[0]));
                            break;
                        }
                    }
                }
                List<Map<String, Object>> references = new ArrayList<>();
                for (String[] chunk : chunks) {
                    Matcher m = REFERENCE.matcher(chunk[1]);
                    while (m.find()) {
                        Map<String, Object> reference = new LinkedHashMap<>();
                        reference.put("title", m.group(1));
                        reference.put("authors", List.of(m.group(2).strip()));
                        reference.put("year", m.group(3) == null ? null : Integer.valueOf(m.group(3)));
                        reference.put("label", chunk[0]);
                        reference.put("quote", m.group());
                        references.add(reference);
                    }
                }
                return json.writeValueAsString(Map.of("concepts", concepts, "relations", relations, "references",
                        references));
            }
        };
    }

    private static String cap(String word) {
        return Character.toUpperCase(word.charAt(0)) + word.substring(1);
    }

    /** The sentence of the text that holds the word, cut to 300 characters; null when no sentence has it. */
    private static String sentenceWith(String text, String word) {
        for (String sentence : text.split("(?<=[.!?])\\s+")) {
            if (sentence.toLowerCase(Locale.ROOT).contains(word)) {
                String flat = sentence.strip();
                return SafeText.cut(flat, 300);
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------- decisions

    private static final Pattern LINE = Pattern.compile("^- (\\w+): <[^>]+>(.*?)</[^>]+>\\s*$", Pattern.MULTILINE);

    /** The option of a question whose listed line (name and description) starts with {@code name}, folded. */
    private static String optionNamed(String text, String name) {
        Matcher m = LINE.matcher(text);
        while (m.find()) {
            String listed = Concepts.normalize(m.group(2).split(" - ")[0]);
            if (listed.equals(Concepts.normalize(name))) {
                return m.group(1);
            }
        }
        return null;
    }

    @Bean
    StubDecider mergeConceptsStubDecider(Controls controls) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return ConceptLinker.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    controls.mergeQuestions.incrementAndGet();
                    if (controls.refuse) {
                        verdicts.put(question.key(), new StubDecider.RefusalVerdict("the stub refuses"));
                        continue;
                    }
                    String item = question.key().substring(question.key().indexOf('#') + 1);
                    String target = controls.sameAs.get(item);
                    String option = target == null ? null : optionNamed(question.text(), target);
                    double p = controls.unsure.contains(item) ? 0.55 : controls.related.contains(item) ? 0.7 : 0.9;
                    verdicts.put(question.key(), StubDecider.choose(question.options(), option == null ? "NEW"
                            : option, p));
                }
                return verdicts;
            }
        };
    }

    @Bean
    StubDecider resolveReferenceStubDecider(Controls controls) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return ReferenceResolver.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                Pattern given = Pattern.compile("Title given: <[^>]+>(.*?)</[^>]+>");
                for (Question question : request.questions()) {
                    controls.referenceQuestions.incrementAndGet();
                    if (controls.refuse) {
                        verdicts.put(question.key(), new StubDecider.RefusalVerdict("the stub refuses"));
                        continue;
                    }
                    Matcher m = given.matcher(question.text());
                    String title = m.find() ? Concepts.normalize(m.group(1)) : "";
                    String option = null;
                    if (!title.isEmpty() && !controls.unresolved.contains(title)) {
                        Matcher line = LINE.matcher(question.text());
                        while (line.find() && option == null) {
                            String listed = Concepts.normalize(line.group(2).split(" - ")[0]);
                            if (!listed.isEmpty() && (listed.equals(title) || listed.contains(title)
                                    || title.contains(listed))) {
                                option = line.group(1);
                            }
                        }
                    }
                    verdicts.put(question.key(), StubDecider.choose(question.options(), option == null ? "NONE"
                            : option, 0.9));
                }
                return verdicts;
            }
        };
    }

    private static final Pattern BLOCK = Pattern.compile("<(\\S+?)>\\n(.*?)\\n</\\1>", Pattern.DOTALL);

    @Bean
    StubDecider sectionOverlapStubDecider(Controls controls) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return OverlapStage.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    controls.overlapQuestions.incrementAndGet();
                    if (controls.refuse) {
                        verdicts.put(question.key(), new StubDecider.RefusalVerdict("the stub refuses"));
                        continue;
                    }
                    if ("score".equals(question.type())) {
                        List<String> blocks = new ArrayList<>();
                        Matcher m = BLOCK.matcher(question.text());
                        while (m.find()) {
                            blocks.add(m.group(2));
                        }
                        double share = blocks.size() < 2 ? 0 : jaccard(blocks.get(0), blocks.get(1));
                        int level = controls.overlapLevel != null ? controls.overlapLevel
                                : share >= 0.6 ? 3 : share >= 0.3 ? 2 : share >= 0.1 ? 1 : 0;
                        List<Double> probabilities = new ArrayList<>(List.of(0.05, 0.05, 0.05, 0.05));
                        probabilities.set(level, 0.85);
                        verdicts.put(question.key(), StubDecider.score(probabilities));
                    } else {
                        List<String> options = question.options();
                        String option = controls.noTopic || options.size() < 2 ? "OTHER" : options.get(0);
                        verdicts.put(question.key(), StubDecider.choose(options, option, 0.9));
                    }
                }
                return verdicts;
            }
        };
    }

    private static double jaccard(String a, String b) {
        java.util.Set<String> left = words(a);
        java.util.Set<String> right = words(b);
        if (left.isEmpty() || right.isEmpty()) {
            return 0;
        }
        long common = left.stream().filter(right::contains).count();
        return (double) common / (left.size() + right.size() - common);
    }

    private static java.util.Set<String> words(String text) {
        java.util.Set<String> words = new java.util.HashSet<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!w.isEmpty()) {
                words.add(w);
            }
        }
        return words;
    }
}
