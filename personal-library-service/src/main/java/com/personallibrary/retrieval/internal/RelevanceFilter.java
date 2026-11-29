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
import com.personallibrary.model.ModelOverride;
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
 * <p>Verdicts are remembered (in memory, at most {@value #MEMO_SIZE}): the same question about the same passage text
 * with the same decision file revision, vendor and model is not asked twice, which makes regenerating an answer or
 * repeating a search free. Only usable answers are remembered.
 */
@Component
class RelevanceFilter {

    static final String DECISION = "answer/passage-relevance";
    static final int MAX_PASSAGE_CHARS = 4000;
    static final int MEMO_SIZE = 5000;

    /** @param probability null when the decision gave no usable answer for this passage */
    record Verdict(UUID chunkId, Double probability, boolean relevant) {
    }

    record Judgement(List<Verdict> verdicts, int judged, int memoised, List<UUID> callIds, String model) {
    }

    private record Remembered(double probability, boolean acceptedByFile) {
    }

    private final ClassificationGateway classification;
    private final PromptRepository prompts;
    private final Map<String, Remembered> memo = java.util.Collections.synchronizedMap(
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Remembered> eldest) {
                    return size() > MEMO_SIZE;
                }
            });

    RelevanceFilter(ClassificationGateway classification, PromptRepository prompts) {
        this.classification = classification;
        this.prompts = prompts;
    }

    /** One verdict per candidate, in the order given. */
    Judgement judge(String question, List<Passage> candidates, RetrievalSettings.Relevance settings,
            CallContext context) {
        String revision = prompts.get(DECISION).sha256();
        String prefix = revision + "|" + settings.vendor() + "|" + sha(question.strip().toLowerCase()) + "|";
        Map<UUID, Remembered> known = new LinkedHashMap<>();
        List<Passage> toAsk = new ArrayList<>();
        for (Passage p : candidates) {
            Remembered r = memo.get(prefix + sha(p.text()));
            if (r != null) {
                known.put(p.chunkId(), r);
            } else {
                toAsk.add(p);
            }
        }
        List<UUID> callIds = new ArrayList<>();
        String model = null;
        if (!toAsk.isEmpty()) {
            String boundary = "b" + UuidV7.generate().toString().replace("-", "").substring(20);
            List<Map<String, Object>> items = new ArrayList<>();
            for (Passage p : toAsk) {
                String text = p.text().length() > MAX_PASSAGE_CHARS ? p.text().substring(0, MAX_PASSAGE_CHARS)
                        : p.text();
                items.add(Map.of("key", p.chunkId().toString(), "heading", p.headingPath(), "text", text));
            }
            DecisionCall call = DecisionCall.of(DECISION,
                    Map.of("boundary", boundary, "question", question, "passages", items), context)
                    .withPriority(DecisionPriority.INTERACTIVE);
            if (settings.vendor() != null) {
                call = call.withOverrides(ModelOverride.model(settings.vendor(), null));
            }
            DecisionOutcome outcome = classification.decide(call);
            callIds.addAll(outcome.callIds());
            model = outcome.model();
            for (Passage p : toAsk) {
                DecisionAnswer answer = outcome.answer("relevant", p.chunkId().toString());
                if (answer instanceof DecisionAnswer.YesNo yes) {
                    Remembered r = new Remembered(yes.probability(), yes.accepted());
                    memo.put(prefix + sha(p.text()), r);
                    known.put(p.chunkId(), r);
                }
            }
        }
        List<Verdict> verdicts = new ArrayList<>();
        for (Passage p : candidates) {
            Remembered r = known.get(p.chunkId());
            if (r == null) {
                verdicts.add(new Verdict(p.chunkId(), null, false));
            } else {
                boolean relevant = settings.threshold() != null ? r.probability() >= settings.threshold()
                        : r.acceptedByFile();
                verdicts.add(new Verdict(p.chunkId(), r.probability(), relevant));
            }
        }
        return new Judgement(verdicts, toAsk.size(), candidates.size() - toAsk.size(), callIds, model);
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
