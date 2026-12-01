package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.personallibrary.model.StubDecider;
import com.personallibrary.model.StubResponder;
import com.personallibrary.processing.SectionTree.Kind;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * The offline answers of the three model files of this step, so tests and the e2e stack run without a key:
 * {@code processing/toc-parse} (a regular expression over the contents text), {@code processing/toc-page} (a page is
 * contents when it lists entries whose page numbers rise) and {@code processing/section-kind} (the keyword and level
 * rule).
 */
@Configuration
class TocStubs {

    private static final Pattern ENTRY = Pattern.compile(
            "^(?<title>.*?\\S)[\\s.·…]*\\s(?<page>\\d{1,5}|[ivxlcdm]{1,7})$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBERING = Pattern.compile("^(\\d+(?:\\.\\d+)*)\\.?\\s");
    private static final Pattern PART = Pattern.compile("(?i)^part\\s+\\S+.*");
    private static final Pattern PAGE_MARK = Pattern.compile("^=== Page (\\d+) ===$", Pattern.MULTILINE);

    /**
     * What a test can switch in the offline answers: the longest answer of {@code processing/toc-parse} in characters
     * of JSON (a longer one is cut off and reported with the finish reason {@code length}, as a vendor does at its
     * output limit), whether that prompt answers something that is not the schema's JSON (finish reason {@code stop}),
     * and whether the prompt and the two decisions fail as an unavailable vendor does. Everything is off by default.
     */
    static final class Controls {
        volatile int outputCharacters = Integer.MAX_VALUE;
        volatile boolean failSectionKind;
        volatile boolean failTocPage;
        volatile boolean failTocParse;
        volatile boolean invalidTocParse;
        /** Every title of the parsed contents ends in U+0000, as a JSON escape in the answer. */
        volatile boolean nulInTocParse;

        void reset() {
            outputCharacters = Integer.MAX_VALUE;
            failSectionKind = false;
            failTocPage = false;
            failTocParse = false;
            invalidTocParse = false;
            nulInTocParse = false;
        }
    }

    @Bean
    Controls tocStubControls() {
        return new Controls();
    }

    @Bean
    StubResponder tocParseStubResponder(JsonMapper json, Controls controls) {
        return new StubResponder() {
            @Override
            public String promptId() {
                return TocParseStage.PROMPT;
            }

            @Override
            public String finishReason(Request request, String answer) {
                return !controls.invalidTocParse && answer.length() >= controls.outputCharacters ? "length" : "stop";
            }

            @Override
            public String respond(Request request) {
                if (controls.failTocParse) {
                    throw com.personallibrary.model.ModelException.unavailable("The stub vendor is switched off");
                }
                if (controls.invalidTocParse) {
                    return "I could not read this contents.";
                }
                String text = String.valueOf(request.variables().get("tocText"));
                List<Map<String, Object>> entries = new ArrayList<>();
                for (String raw : text.split("\n")) {
                    String line = raw.strip();
                    if (line.isEmpty() || line.startsWith("[PDF page")) {
                        continue;
                    }
                    Matcher m = ENTRY.matcher(line);
                    if (!m.matches()) {
                        continue;
                    }
                    String title = m.group("title").strip();
                    Matcher numbering = NUMBERING.matcher(title);
                    int level = PART.matcher(title).matches() ? 1
                            : numbering.find() ? numbering.group(1).split("\\.").length : 1;
                    Map<String, Object> entry = new LinkedHashMap<>();
                    entry.put("title", controls.nulInTocParse ? title + "\0" : title);
                    entry.put("level", level);
                    entry.put("page", m.group("page"));
                    entries.add(entry);
                }
                String answer = json.writeValueAsString(Map.of("entries", entries));
                int limit = controls.outputCharacters;
                return answer.length() > limit ? answer.substring(0, limit) : answer;
            }
        };
    }

    /** True when the page lists at least six entries and their page numbers rise (almost) throughout. */
    static boolean looksLikeContents(String pageText) {
        List<Integer> numbers = new ArrayList<>();
        for (String line : pageText.split("\n")) {
            Matcher m = ENTRY.matcher(line.strip());
            if (m.matches() && m.group("page").matches("\\d+")) {
                numbers.add(Integer.parseInt(m.group("page")));
            }
        }
        if (numbers.size() < 6) {
            return false;
        }
        int rising = 0;
        for (int i = 1; i < numbers.size(); i++) {
            rising += numbers.get(i) >= numbers.get(i - 1) ? 1 : 0;
        }
        return rising >= (numbers.size() - 1) * 0.85;
    }

    @Bean
    StubDecider tocPageStubDecider(Controls controls) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return TocPageDecision.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                if (controls.failTocPage) {
                    throw com.personallibrary.model.ModelException.unavailable("The stub vendor is switched off");
                }
                Map<String, String> pages = new LinkedHashMap<>();
                Matcher marks = PAGE_MARK.matcher(request.state());
                List<int[]> at = new ArrayList<>();
                while (marks.find()) {
                    at.add(new int[] {Integer.parseInt(marks.group(1)), marks.start(), marks.end()});
                }
                for (int i = 0; i < at.size(); i++) {
                    int end = i + 1 < at.size() ? at.get(i + 1)[1] : request.state().length();
                    pages.put(Integer.toString(at.get(i)[0]), request.state().substring(at.get(i)[2], end));
                }
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    String number = question.key().substring(question.key().indexOf('#') + 1);
                    boolean contents = looksLikeContents(pages.getOrDefault(number, ""));
                    verdicts.put(question.key(), StubDecider.yes(contents ? 0.9 : 0.1));
                }
                return verdicts;
            }
        };
    }

    @Bean
    StubDecider sectionKindStubDecider(Controls controls) {
        return new StubDecider() {
            @Override
            public String decisionId() {
                return SectionKinds.DECISION;
            }

            @Override
            public Map<String, Verdict> decide(Request request) {
                if (controls.failSectionKind) {
                    throw com.personallibrary.model.ModelException.unavailable("The stub vendor is switched off");
                }
                Map<String, Verdict> verdicts = new LinkedHashMap<>();
                for (Question question : request.questions()) {
                    String title = between(question.text(), "\"", "\" (level ");
                    String levelText = between(question.text(), "(level ", ")");
                    int level = levelText.matches("\\d{1,2}") ? Integer.parseInt(levelText) : 1;
                    Kind kind = SectionKindHeuristic.kind(title, level);
                    boolean sure = SectionKindHeuristic.recognised(title, level);
                    verdicts.put(question.key(),
                            StubDecider.choose(question.options(), kind.name(), sure ? 0.9 : 0.8));
                }
                return verdicts;
            }
        };
    }

    private static String between(String text, String from, String to) {
        int start = text.indexOf(from) + from.length();
        int end = text.lastIndexOf(to);
        return text.substring(start, Math.max(start, end));
    }
}
