package com.personallibrary.knowledge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.ModelException;
import com.personallibrary.shared.UuidV7;

import org.springframework.stereotype.Component;

/**
 * How two authors' statements on one topic stand to each other: the decision {@code knowledge/position-stance}, a choice
 * per pair among {@code conflicting}, {@code alternative}, {@code agreeing} and {@code unrelated}. The input is what the
 * question is about and nothing of a screen: a topic and pairs, each pair two statements with the passages they rest on.
 * Whoever compares positions (the comparison of authors, a search for alternative or conflicting approaches) asks it the
 * same way.
 *
 * <p>The answer says what the decision chose and whether it was sure enough ({@link Verdict#accepted}, the file's
 * threshold); a pair the decision could not answer has {@link Verdict#problem} and no stance. Nothing here treats "could
 * not decide" as "agreeing" or as "conflicting": the caller sees the difference.
 */
@Component
public class PositionStances {

    public static final String DECISION = "knowledge/position-stance";
    /** Most pairs one call takes; a caller with more asks again. */
    public static final int MAX_PAIRS = 20;
    /** Most characters of one passage the decision is given. */
    public static final int PASSAGE_CHARS = 1500;
    /** Most passages of one statement the decision is given. */
    public static final int MAX_PASSAGES = 3;
    /** Most characters of a statement and of a topic. */
    public static final int TEXT_CHARS = 800;

    public enum Stance { CONFLICTING, ALTERNATIVE, AGREEING, UNRELATED }

    /** A passage a statement rests on; {@code heading} says where in which book it is. */
    public record Passage(String label, String heading, String text) {
    }

    /** What one author states, with the passages of that author's books it rests on. */
    public record Statement(String author, String text, List<Passage> passages) {
        public Statement {
            passages = List.copyOf(passages);
        }
    }

    /** @param key identifies the pair in the verdicts; unique in one call */
    public record Pair(String key, Statement left, Statement right) {
    }

    /**
     * @param stance     what the decision chose; null when it gave no usable answer
     * @param confidence its confidence in that stance; null without an answer
     * @param accepted   the stance was chosen with at least the file's confidence
     * @param problem    why there is no answer; null with one
     */
    public record Verdict(String key, Stance stance, Double confidence, boolean accepted, String problem) {
        /** The pair is a disagreement the decision stands behind. */
        public boolean conflicting() {
            return accepted && stance == Stance.CONFLICTING;
        }
    }

    private final ClassificationGateway classification;

    PositionStances(ClassificationGateway classification) {
        this.classification = classification;
    }

    /**
     * One verdict per pair, in the order of the pairs, from one decision (interactive: someone is waiting).
     *
     * @throws ModelException when the decision cannot be made at all (vendor unavailable, key rejected, more than
     *                        {@value #MAX_PAIRS} pairs); a prompt file error ({@code PROMPT_*}) is a bug and also thrown
     */
    public List<Verdict> judge(String topic, List<Pair> pairs, CallContext context) {
        if (pairs.isEmpty()) {
            return List.of();
        }
        if (pairs.size() > MAX_PAIRS) {
            throw new IllegalArgumentException("At most " + MAX_PAIRS + " pairs in one call");
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (Pair pair : pairs) {
            items.add(Map.of("key", pair.key(), "leftAuthor", pair.left().author(), "leftText", cut(pair.left().text()),
                    "leftPassages", passages(pair.left()), "rightAuthor", pair.right().author(),
                    "rightText", cut(pair.right().text()), "rightPassages", passages(pair.right())));
        }
        String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
        DecisionOutcome outcome = classification.decide(DecisionCall.of(DECISION,
                Map.of("boundary", boundary, "topic", cut(topic), "pairs", items), context)
                .withPriority(DecisionPriority.INTERACTIVE));
        List<Verdict> verdicts = new ArrayList<>();
        for (Pair pair : pairs) {
            DecisionAnswer answer = outcome.answer("stance", pair.key());
            if (answer instanceof DecisionAnswer.Choice choice) {
                verdicts.add(new Verdict(pair.key(), Stance.valueOf(choice.option().toUpperCase(Locale.ROOT)),
                        choice.confidence(), choice.accepted(), null));
            } else {
                verdicts.add(new Verdict(pair.key(), null, null, false, answer.problem()));
            }
        }
        return verdicts;
    }

    private static String passages(Statement statement) {
        StringBuilder text = new StringBuilder();
        statement.passages().stream().limit(MAX_PASSAGES).forEach(p -> {
            String body = p.text() == null ? "" : p.text();
            text.append('[').append(p.label()).append("] ").append(p.heading()).append('\n')
                    .append(body.length() > PASSAGE_CHARS ? body.substring(0, PASSAGE_CHARS) : body).append("\n\n");
        });
        return text.isEmpty() ? "(no passage)" : text.toString().strip();
    }

    private static String cut(String text) {
        String flat = text == null ? "" : text.strip();
        return flat.length() > TEXT_CHARS ? flat.substring(0, TEXT_CHARS) : flat;
    }
}
