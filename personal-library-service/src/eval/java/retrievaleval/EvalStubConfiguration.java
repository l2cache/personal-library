package retrievaleval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.personallibrary.model.StubResponder;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Offline answers of the evaluation's prompts for the stub vendor, so the harness runs end to end without a key: a
 * question made of words of its passage (some are planted to fail the checks: a leak, an unanswerable one, a paraphrase
 * that reuses the passage's terms), a lexical validator, a lexical judge, a context and generated questions made of the
 * passage's own words. Deterministic.
 */
@Configuration
public class EvalStubConfiguration {

    static final String UNANSWERABLE_MARK = "zzqxunanswerable";
    static final String LEAKY_MARK = "zzqxleaky";
    static final String BOGUS_MARK = "zzqxbogus";

    @Bean
    StubResponder evalQuestionResponder() {
        return new Responder("eval/question", EvalStubConfiguration::question);
    }

    @Bean
    StubResponder evalValidateResponder() {
        return new Responder("eval/validate-question", EvalStubConfiguration::validate);
    }

    @Bean
    StubResponder evalJudgeResponder() {
        return new Responder("eval/judge", EvalStubConfiguration::judge);
    }

    @Bean
    StubResponder evalContextResponder() {
        return new Responder("eval/context", EvalStubConfiguration::context);
    }

    @Bean
    StubResponder evalDoc2QueryResponder() {
        return new Responder("eval/doc2query", EvalStubConfiguration::doc2query);
    }

    private record Responder(String promptId, java.util.function.Function<Map<String, Object>, String> function)
            implements StubResponder {
        @Override
        public String respond(Request request) {
            return function.apply(request.variables());
        }
    }

    // ----- answers

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> passages(Map<String, Object> vars) {
        return (List<Map<String, Object>>) vars.get("passages");
    }

    /** Words of 7 letters or more of a text, distinct, in order of appearance. */
    static List<String> words(String text, int max) {
        Set<String> found = new LinkedHashSet<>();
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}]+")) {
            if (w.length() >= 7) {
                found.add(w);
            }
            if (found.size() >= max) {
                break;
            }
        }
        return new ArrayList<>(found);
    }

    private static String question(Map<String, Object> vars) {
        List<Map<String, Object>> passages = passages(vars);
        String first = String.valueOf(passages.get(0).get("text"));
        List<String> w = words(first, 6);
        if (w.size() < 3) {
            w = new ArrayList<>(List.of("alpha", "beta", "gamma"));
        }
        int h = Math.abs(first.hashCode());
        String text;
        if (flag(vars, "unanswerable")) {
            text = "What about " + w.get(0) + " " + w.get(1) + " regarding " + (h % 5 == 0 ? LEAKY_MARK : UNANSWERABLE_MARK) + "?";
        } else if (flag(vars, "paraphrase")) {
            boolean retry = !String.valueOf(vars.get("bannedInstruction")).isEmpty();
            if (!retry && h % 2 == 0) {
                text = "Explain " + w.get(0) + " " + w.get(1) + " " + w.get(2) + " in detail";
            } else {
                text = "How would a person describe quuxalpha " + h % 997 + " fluxwidget nonsense";
            }
        } else if (flag(vars, "keyword")) {
            text = w.get(0) + " " + w.get(1);
        } else if (flag(vars, "multi") || flag(vars, "cross")) {
            List<String> other = words(String.valueOf(passages.get(passages.size() - 1).get("text")), 3);
            text = "How do " + w.get(0) + " and " + (other.isEmpty() ? w.get(1) : other.get(0)) + " relate to " + w.get(2) + "?";
        } else if (flag(vars, "conceptual")) {
            text = "Why does " + w.get(0) + " matter for " + w.get(1) + "?";
        } else if (flag(vars, "howto")) {
            text = "How do you handle " + w.get(0) + " together with " + w.get(1) + "?";
        } else {
            text = "What is " + w.get(0) + " in relation to " + w.get(1) + "?";
        }
        if (flag(vars, "factual") && h % 7 == 0) {
            text += " " + BOGUS_MARK;
        }
        if (flag(vars, "conceptual") && h % 11 == 0) {
            text = "According to this passage, " + text;
        }
        return Json.write(Map.of("question", text));
    }

    private static boolean flag(Map<String, Object> vars, String name) {
        return Boolean.TRUE.equals(vars.get(name));
    }

    private static String validate(Map<String, Object> vars) {
        String question = String.valueOf(vars.get("question"));
        boolean unanswerableType = flag(vars, "unanswerableType");
        boolean marked = question.contains(UNANSWERABLE_MARK) || question.contains(LEAKY_MARK) || question.contains(BOGUS_MARK);
        boolean answerable = unanswerableType ? !marked : !question.contains(BOGUS_MARK);
        return Json.write(Map.of("answerable", answerable, "selfContained", true, "leak", false, "reason", "stub"));
    }

    /**
     * Passages (by their text) whose judgments the stub judge leaves out of its answer, so that they never get a grade: the
     * tests use it to make a share of the judgments fail. Empty in every other use.
     */
    static volatile java.util.function.Predicate<String> omitJudgmentOf = text -> false;

    private static String judge(Map<String, Object> vars) {
        String question = String.valueOf(vars.get("question")).toLowerCase(Locale.ROOT);
        List<String> terms = words(question, 8);
        boolean unanswerable = question.contains(UNANSWERABLE_MARK);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> p : passages(vars)) {
            if (omitJudgmentOf.test(String.valueOf(p.get("text")))) {
                continue;
            }
            String text = String.valueOf(p.get("text")).toLowerCase(Locale.ROOT);
            long hit = terms.stream().filter(t -> !t.startsWith("zzqx") && text.contains(t)).count();
            double share = terms.isEmpty() ? 0 : hit / (double) terms.size();
            int grade = share >= 0.5 ? 2 : share > 0 ? 1 : 0;
            if (unanswerable) {
                grade = Math.min(grade, 1);
            }
            out.add(Map.of("label", p.get("label"), "grade", grade, "rationale", "stub: shares " + hit + " terms"));
        }
        return Json.write(Map.of("judgments", out));
    }

    private static String context(Map<String, Object> vars) {
        return Json.write(Map.of("context", "This passage is from " + vars.get("bookTitle") + ", in " + vars.get("headingPath") + "."));
    }

    private static String doc2query(Map<String, Object> vars) {
        List<String> w = words(String.valueOf(vars.get("passage")), 8);
        List<String> questions = new ArrayList<>();
        for (int i = 0; i + 1 < w.size() && questions.size() < 4; i += 2) {
            questions.add("What is said about " + w.get(i) + " and " + w.get(i + 1) + "?");
        }
        if (questions.size() < 3) {
            questions.add("What is this about " + vars.get("bookTitle") + "?");
            questions.add("Why does it matter in " + vars.get("bookTitle") + "?");
            questions.add("How does it work in " + vars.get("bookTitle") + "?");
        }
        return Json.write(Map.of("questions", questions));
    }
}
