package com.personallibrary.conversation.internal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.personallibrary.catalog.AuthorUnits;
import com.personallibrary.conversation.Intent;
import com.personallibrary.conversation.MessageSnapshot;
import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.ModelException;
import com.personallibrary.retrieval.ScopeKind;
import com.personallibrary.retrieval.ScopeResolution;
import com.personallibrary.shared.UuidV7;

import org.springframework.stereotype.Component;

/**
 * Chooses the intent of a question the owner left on "Auto": the decision {@code answer/route-intent} (a choice among the
 * intents the scope allows). A choice below the decision file's threshold, and a decision that cannot be made, give
 * {@code ANSWER}; the routing record says which of the two it was, so that nothing is hidden.
 *
 * <p>The options are {@link #options(ScopeKind)}: every intent that {@link Intent#fits fits} the scope. A new intent is one
 * more enum value, and shows up here and in the decision's options by itself.
 */
@Component
public class IntentRouter {

    static final String DECISION = "answer/route-intent";
    /** The most characters of the question the decision reads. */
    static final int QUESTION_CHARS = 2000;

    private final ClassificationGateway classification;
    private final AuthorUnits authors;

    IntentRouter(ClassificationGateway classification, AuthorUnits authors) {
        this.classification = classification;
        this.authors = authors;
    }

    /** The intents a question about a scope of this kind can be routed to. */
    public static List<Intent> options(ScopeKind scope) {
        return java.util.Arrays.stream(Intent.values()).filter(i -> i.fits(scope)).toList();
    }

    /**
     * The intents a question about this resolved scope can be routed to: those of its kind, and a comparison only when the
     * books consulted have at least two different authors (see {@link #hasSeveralAuthors}).
     */
    public List<Intent> options(ScopeResolution resolution) {
        List<Intent> options = options(resolution.scope().kind());
        if (!hasSeveralAuthors(resolution)) {
            options = options.stream().filter(i -> i != Intent.COMPARE).toList();
        }
        return options;
    }

    /**
     * Whether the books of the scope belong to at least two author units ({@link AuthorUnits}: books with exactly the same
     * authors are one). Decided over all the books the scope consults, not only the {@value ScopeResolution#LISTED_BOOKS}
     * the resolution lists, with one counting query; a scope that cannot be used has no books and no authors.
     */
    public boolean hasSeveralAuthors(ScopeResolution resolution) {
        return resolution.usable() && authors.countUnits(resolution.bookIds(), 2) >= 2;
    }

    /** What the owner reads in the decision about what the question is asked about. */
    public static String describe(ScopeResolution resolution) {
        if (resolution.section() != null) {
            return "one " + (resolution.section().kind() == null ? "section" : resolution.section().kind().name()
                    .toLowerCase(java.util.Locale.ROOT)) + " of one book, \"" + resolution.section().title() + "\"";
        }
        ScopeKind kind = resolution.scope().kind();
        return switch (kind) {
            case BOOK -> "one whole book" + (resolution.books().isEmpty() ? "" : ", \"" + resolution.books().get(0)
                    .title() + "\"");
            case SELECTED_BOOKS -> "several selected books";
            case COLLECTION -> "the books of a collection";
            case LIBRARY -> "the whole library";
            case SECTION -> "one section of one book";
        };
    }

    /** The routing and the intent to use. */
    public record Routed(Intent intent, MessageSnapshot.Routing routing) {
    }

    public Routed route(String question, ScopeResolution resolution, CallContext context) {
        List<Intent> options = options(resolution);
        String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
        List<Map<String, Object>> items = new ArrayList<>();
        for (Intent intent : options) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", intent.name());
            item.put("name", intent.name());
            item.put("label", intent.routingHint());
            items.add(item);
        }
        DecisionOutcome outcome;
        try {
            outcome = classification.decide(DecisionCall.of(DECISION, Map.of("boundary", boundary, "question",
                    Texts.cut(question, QUESTION_CHARS), "scope", describe(resolution), "intents", items), context)
                    .withPriority(DecisionPriority.INTERACTIVE));
        } catch (ModelException e) {
            if (e.code() != null && e.code().startsWith("PROMPT_")) {
                throw e; // the decision file is wrong: a bug, not an outage
            }
            return new Routed(Intent.ANSWER, new MessageSnapshot.Routing(options, null, null, false,
                    e.code() + ": " + e.getMessage(), null));
        }
        DecisionAnswer answer = outcome.answer("intent", null);
        if (answer instanceof DecisionAnswer.Choice choice) {
            Intent chosen = options.stream().filter(i -> i.name().equals(choice.option())).findFirst().orElse(null);
            boolean accepted = choice.accepted() && chosen != null;
            return new Routed(accepted ? chosen : Intent.ANSWER, new MessageSnapshot.Routing(options, chosen,
                    choice.confidence(), accepted, null, outcome.callId()));
        }
        return new Routed(Intent.ANSWER, new MessageSnapshot.Routing(options, null, null, false, answer.problem(),
                outcome.callId()));
    }
}
