package com.personallibrary.retrieval.internal;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.DecisionPriority;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelOverride;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.retrieval.Passage;
import com.personallibrary.retrieval.RetrievalSettings;
import com.personallibrary.shared.UuidV7;

import org.springframework.stereotype.Component;

/**
 * The relevance filter: the classification decision {@code answer/passage-relevance} asks, per passage, whether it bears
 * on the question. The state is the question, one yes-no question per passage (the text of the best chunk, cut to
 * {@value #MAX_PASSAGE_CHARS} characters). A passage is relevant when its probability reaches the threshold of the
 * settings, or the decision file's own {@code accept-at} when the settings give none.
 *
 * <p>Three outcomes per passage: relevant, judged not relevant (with its probability) and <em>not judged</em> (the
 * decision refused or gave an invalid answer for it; the reason is kept). A failure of the whole decision (vendor
 * unavailable, key rejected, request too large) is reported as {@code failure} with every passage not judged; the
 * caller decides what that means. A passage that could not be judged is never reported as "not relevant".
 *
 * <p>Verdicts are remembered (in memory, at most {@value #MEMO_SIZE}): the same question about the same section and
 * passage text with the same decision file revision and the vendor and model that really answer is not asked twice,
 * which makes regenerating an answer or repeating a search free. Only usable answers are remembered.
 */
@Component
class RelevanceFilter {

    static final String DECISION = "answer/passage-relevance";
    static final int MAX_PASSAGE_CHARS = 4000;
    static final int MEMO_SIZE = 5000;

    /**
     * @param probability null when the passage was not judged
     * @param notJudged   why the decision gave no usable answer for this passage; null when it was judged
     */
    record Verdict(UUID chunkId, Double probability, boolean relevant, String notJudged) {
        boolean judged() {
            return notJudged == null;
        }
    }

    /** @param failure why the decision could not be asked at all (every verdict is then not judged); null otherwise */
    record Judgement(List<Verdict> verdicts, int judged, int memoised, List<UUID> callIds, String model,
            String failure) {
    }

    private record Remembered(double probability, boolean acceptedByFile) {
    }

    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final ModelResolver resolver;
    private final Map<String, Remembered> memo = java.util.Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Remembered> eldest) {
                    return size() > MEMO_SIZE;
                }
            });

    RelevanceFilter(ClassificationGateway classification, PromptRepository prompts, ModelResolver resolver) {
        this.classification = classification;
        this.prompts = prompts;
        this.resolver = resolver;
    }

    /** One verdict per candidate, in the order given. */
    Judgement judge(String question, List<Passage> candidates, RetrievalSettings.Relevance settings,
            CallContext context) {
        PromptDocument doc = prompts.get(DECISION);
        ModelOverride override = settings.vendor() == null ? ModelOverride.NONE
                : ModelOverride.model(settings.vendor(), null);
        ResolvedModel resolved;
        try {
            resolved = resolver.resolve(ModelRole.CLASSIFICATION, doc.vendor(), doc.model(), override);
        } catch (ModelException e) {
            return failed(candidates, e);
        }
        // what really answers (vendor and model after any substitution) and the decision file revision are part of
        // the key: another model or another prompt never reuses a verdict
        String prefix = doc.sha256() + "|" + resolved.vendorRequested() + "|" + resolved.vendor() + "|" + resolved.model() + "|"
                + sha(question.strip().toLowerCase()) + "|";
        Map<UUID, Remembered> known = new LinkedHashMap<>();
        List<Passage> toAsk = new ArrayList<>();
        for (Passage p : candidates) {
            Remembered r = memo.get(prefix + key(p));
            if (r != null) {
                known.put(p.chunkId(), r);
            } else {
                toAsk.add(p);
            }
        }
        List<UUID> callIds = new ArrayList<>();
        String model = null;
        Map<UUID, String> refusals = new LinkedHashMap<>();
        if (!toAsk.isEmpty()) {
            String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
            List<Map<String, Object>> items = new ArrayList<>();
            for (Passage p : toAsk) {
                String text = p.text().length() > MAX_PASSAGE_CHARS ? p.text().substring(0, MAX_PASSAGE_CHARS)
                        : p.text();
                items.add(Map.of("key", p.chunkId().toString(), "heading", flat(p.headingPath()), "text", text));
            }
            DecisionCall call = DecisionCall.of(DECISION,
                    Map.of("boundary", boundary, "question", question, "passages", items), context)
                    .withPriority(DecisionPriority.INTERACTIVE);
            if (settings.vendor() != null) {
                call = call.withOverrides(override);
            }
            DecisionOutcome outcome;
            try {
                outcome = classification.decide(call);
            } catch (ModelException e) {
                if (e.code() != null && e.code().startsWith("PROMPT_")) {
                    throw e; // the decision file is wrong: a bug, not an outage
                }
                return failed(candidates, e);
            }
            callIds.addAll(outcome.callIds());
            model = outcome.model();
            for (Passage p : toAsk) {
                DecisionAnswer answer = outcome.answer("relevant", p.chunkId().toString());
                if (answer instanceof DecisionAnswer.YesNo yes) {
                    Remembered r = new Remembered(yes.probability(), yes.accepted());
                    memo.put(prefix + key(p), r);
                    known.put(p.chunkId(), r);
                } else {
                    refusals.put(p.chunkId(), answer == null ? "the decision gave no answer for this passage"
                            : answer.problem());
                }
            }
        }
        List<Verdict> verdicts = new ArrayList<>();
        for (Passage p : candidates) {
            Remembered r = known.get(p.chunkId());
            if (r == null) {
                verdicts.add(new Verdict(p.chunkId(), null, false, refusals.getOrDefault(p.chunkId(),
                        "the decision gave no answer for this passage")));
            } else {
                boolean relevant = settings.threshold() != null ? r.probability() >= settings.threshold()
                        : r.acceptedByFile();
                verdicts.add(new Verdict(p.chunkId(), r.probability(), relevant, null));
            }
        }
        return new Judgement(verdicts, toAsk.size(), candidates.size() - toAsk.size(), callIds, model, null);
    }

    private static Judgement failed(List<Passage> candidates, ModelException e) {
        String reason = e.code() + ": " + e.getMessage();
        List<Verdict> verdicts = new ArrayList<>();
        candidates.forEach(p -> verdicts.add(new Verdict(p.chunkId(), null, false, reason)));
        return new Judgement(verdicts, 0, 0, List.of(), null, reason);
    }

    private static String key(Passage p) {
        return sha(flat(p.headingPath())) + "|" + sha(p.text());
    }

    private static String flat(String text) {
        return text == null ? "" : text.replaceAll("\\s+", " ").strip();
    }

    int memoSize() {
        return memo.size();
    }

    private static String sha(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
