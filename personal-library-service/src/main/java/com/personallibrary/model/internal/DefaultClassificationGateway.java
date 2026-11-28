package com.personallibrary.model.internal;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.ClassificationGateway;
import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionCall;
import com.personallibrary.model.DecisionOutcome;
import com.personallibrary.model.ModelException;
import com.personallibrary.model.ModelResolver;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.PromptDocument;
import com.personallibrary.model.PromptRepository;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.TokenUsage;

/**
 * Renders the decision file, resolves the vendor, splits the questions into requests the vendor accepts, applies the
 * thresholds of the file and logs one {@code DECISION} row per vendor request. Like the generation gateway, a call that
 * fails before any vendor request still leaves a row.
 */
@Component
class DefaultClassificationGateway implements ClassificationGateway {

    private static final Logger log = LoggerFactory.getLogger(DefaultClassificationGateway.class);

    private final PromptRepository prompts;
    private final ModelResolver resolver;
    private final VendorRegistry vendors;
    private final LlmCallLog callLog;
    /** Parsed structure by stored revision: a revision never changes, so parsing happens once. */
    private final Map<UUID, DecisionSpec> specs = new ConcurrentHashMap<>();

    DefaultClassificationGateway(PromptRepository prompts, ModelResolver resolver, VendorRegistry vendors,
            LlmCallLog callLog) {
        this.prompts = prompts;
        this.resolver = resolver;
        this.vendors = vendors;
        this.callLog = callLog;
    }

    /** What has been logged so far for one decision. */
    private static final class Progress {
        final List<UUID> rows = new ArrayList<>();
        boolean anyLogged;
    }

    @Override
    public DecisionOutcome decide(DecisionCall call) {
        Instant started = Instant.now();
        String vendorName = call.overrides().vendor() != null ? call.overrides().vendor() : "unknown";
        String modelName = call.overrides().model() != null ? call.overrides().model() : "unknown";
        LlmCallEntry entry = new LlmCallEntry(call.context(), ModelRole.CLASSIFICATION, "DECISION",
                new ResolvedModel(vendorName, modelName, vendorName, modelName, "unresolved", null));
        entry.startedAt = started;
        entry.request.put("decisionId", call.decisionId());
        entry.request.put("variables", new TreeSet<>(call.variables().keySet()));
        Progress progress = new Progress();
        try {
            return execute(call, entry, started, progress);
        } catch (RuntimeException e) {
            if (progress.anyLogged) {
                throw e;
            }
            ModelException failure = DecisionErrors.translate(e);
            entry.timing(started, Instant.now()).failed(LlmCallEntry.describe(failure));
            record(entry, progress);
            log.warn("Decision call {} failed before reaching a vendor: {}", entry.id, failure.getMessage());
            throw failure;
        }
    }

    private DecisionOutcome execute(DecisionCall call, LlmCallEntry base, Instant started, Progress progress) {
        PromptDocument doc = prompts.get(call.decisionId());
        base.prompt(doc);
        base.model = new ResolvedModel(doc.vendor(), doc.model(), doc.vendor(), doc.model(), "unresolved", null);
        if (doc.role() != ModelRole.CLASSIFICATION) {
            throw new ModelException(HttpStatus.BAD_REQUEST, "PROMPT_WRONG_ROLE",
                    "Prompt " + doc.id() + " has role " + doc.role().key() + ", not classification");
        }
        DefaultGenerationGateway.checkVariables(doc, call.variables());
        DecisionSpec spec = specs.computeIfAbsent(doc.revisionId(), id -> parse(doc));
        DecisionRenderer.Rendered rendered;
        try {
            rendered = DecisionRenderer.render(spec, call.variables());
        } catch (ModelException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_RENDER_FAILED",
                    "Decision " + doc.id() + " could not be rendered: " + e.getMessage());
        }
        base.request.put("state", rendered.state());

        ResolvedModel resolved = resolver.resolve(ModelRole.CLASSIFICATION, doc.vendor(), doc.model(),
                call.overrides());
        base.model = resolved;
        DecisionVendor vendor = vendors.decisions(resolved.vendor());
        // A stub answers for the vendor that was asked for, so the thresholds calibrated for it apply.
        String calibration = "stub".equals(resolved.vendor()) ? resolved.vendorRequested() : resolved.vendor();
        base.parameter("source", resolved.source()).parameter("priority", call.priority().name());
        if (resolved.substituted()) {
            base.parameter("substitution", resolved.substitutionReason());
        }

        List<List<DecisionRenderer.RenderedQuestion>> batches = DecisionSplitter.split(rendered.state(),
                rendered.questions(), vendor.limits());
        if (batches.isEmpty()) {
            base.request.put("questions", List.of());
            base.parameter("split", "0/0");
            base.timing(started, Instant.now()).succeeded(Map.of(), Map.of("answers", Map.of()), null,
                    TokenUsage.NONE, null);
            UUID id = record(base, progress);
            return new DecisionOutcome(id, progress.rows, resolved, resolved.model(), doc.version(),
                    doc.revisionId(), TokenUsage.NONE, 0, Map.of(), rendered.itemKeys());
        }

        Deque<List<DecisionRenderer.RenderedQuestion>> pending = new ArrayDeque<>(batches);
        Map<String, DecisionAnswer> answers = new LinkedHashMap<>();
        TokenUsage usage = TokenUsage.NONE;
        String answeringModel = null;
        int total = batches.size();
        int sent = 0;
        while (!pending.isEmpty()) {
            List<DecisionRenderer.RenderedQuestion> batch = pending.pollFirst();
            sent++;
            CallContext context = progress.rows.isEmpty() ? call.context()
                    : call.context().withParent(progress.rows.get(0));
            LlmCallEntry entry = new LlmCallEntry(context, ModelRole.CLASSIFICATION, "DECISION", resolved);
            entry.prompt(doc);
            entry.parameters.putAll(base.parameters);
            entry.parameter("split", sent + "/" + total);
            entry.parameter("thresholds", thresholds(batch, calibration));
            entry.request.put("decisionId", doc.id());
            entry.request.put("variables", base.request.get("variables"));
            entry.request.put("state", rendered.state());
            entry.request.put("questions", batch.stream().map(DefaultClassificationGateway::describe).toList());
            Instant requestStarted = Instant.now();
            entry.startedAt = requestStarted;

            DecisionVendor.Response response;
            try {
                response = vendor.call(new DecisionVendor.Request(doc.id(), resolved.model(), rendered.state(),
                        batch, call.priority()));
            } catch (RuntimeException e) {
                ModelException failure = DecisionErrors.translate(e);
                entry.timing(requestStarted, Instant.now()).failed(LlmCallEntry.describe(failure));
                record(entry, progress);
                log.warn("Decision request {} failed: {}", entry.id, failure.getMessage(), failure.getCause());
                if ("DECISION_TOO_LARGE".equals(failure.code()) && batch.size() > 1) {
                    List<List<DecisionRenderer.RenderedQuestion>> halves = DecisionSplitter.halve(batch);
                    pending.addFirst(halves.get(1));
                    pending.addFirst(halves.get(0));
                    total++;
                    continue;
                }
                throw failure;
            }

            Map<String, Object> result = new LinkedHashMap<>();
            Map<String, DecisionAnswer> requestAnswers = new LinkedHashMap<>();
            try {
                for (DecisionRenderer.RenderedQuestion q : batch) {
                    DecisionAnswer answer = DecisionAcceptance.apply(q, response.answers().get(q.vendorName()),
                            calibration);
                    requestAnswers.put(q.key(), answer);
                    result.put(q.key(), resultOf(q, answer));
                }
            } catch (ModelException e) {
                entry.timing(requestStarted, Instant.now()).succeeded(response.raw(), Map.of("answers", result), null,
                        response.usage(), response.answeringModel());
                entry.failed(LlmCallEntry.describe(e));
                record(entry, progress);
                throw e;
            }
            entry.timing(requestStarted, Instant.now()).succeeded(response.raw(), Map.of("answers", result), null,
                    response.usage(), response.answeringModel());
            record(entry, progress);
            answers.putAll(requestAnswers);
            usage = usage.plus(response.usage());
            if (answeringModel == null) {
                answeringModel = response.answeringModel();
            }
        }

        Map<String, DecisionAnswer> ordered = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : rendered.questions()) {
            ordered.put(q.key(), answers.get(q.key()));
        }
        long latency = Instant.now().toEpochMilli() - started.toEpochMilli();
        return new DecisionOutcome(progress.rows.get(0), progress.rows, resolved,
                answeringModel != null ? answeringModel : resolved.model(), doc.version(), doc.revisionId(), usage,
                latency, ordered, rendered.itemKeys());
    }

    private static DecisionSpec parse(PromptDocument doc) {
        DecisionSpecParser.Result parsed = DecisionSpecParser.parse(doc.frontmatter(), doc.body());
        if (parsed.spec() == null) {
            throw new ModelException(HttpStatus.INTERNAL_SERVER_ERROR, "PROMPT_INVALID",
                    "Decision " + doc.id() + " is invalid: " + String.join("; ", parsed.problems()));
        }
        return parsed.spec();
    }

    private static Map<String, Object> thresholds(List<DecisionRenderer.RenderedQuestion> batch, String vendor) {
        Map<String, Object> thresholds = new LinkedHashMap<>();
        for (DecisionRenderer.RenderedQuestion q : batch) {
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("acceptAt", q.spec().acceptAtFor(vendor));
            if (q.spec().minLevel() != null) {
                t.put("minLevel", q.spec().minLevel());
            }
            if (q.spec().abstain() != null) {
                t.put("abstain", q.spec().abstain());
            }
            thresholds.put(q.key(), t);
        }
        return thresholds;
    }

    /** The question as stored in the call log: vendor-neutral, without vendor naming rules. */
    private static Map<String, Object> describe(DecisionRenderer.RenderedQuestion q) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", q.key());
        m.put("name", q.name());
        if (q.itemKey() != null) {
            m.put("itemKey", q.itemKey());
        }
        m.put("vendorName", q.vendorName());
        m.put("type", q.type().key);
        m.put("instructions", q.instructions());
        if (q.whenYes() != null || q.whenNo() != null) {
            Map<String, Object> criteria = new LinkedHashMap<>();
            criteria.put("yes", q.whenYes());
            criteria.put("no", q.whenNo());
            m.put("criteria", criteria);
        }
        if (!q.options().isEmpty()) {
            m.put("options", q.options());
        }
        if (!q.levels().isEmpty()) {
            m.put("levels", q.levels().stream().map(l -> Map.of("label", l.label(), "description", l.description()))
                    .toList());
        }
        return m;
    }

    private static Map<String, Object> resultOf(DecisionRenderer.RenderedQuestion q, DecisionAnswer answer) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", q.type().key);
        if (q.itemKey() != null) {
            m.put("itemKey", q.itemKey());
        }
        switch (answer) {
            case DecisionAnswer.YesNo y -> m.put("probability", y.probability());
            case DecisionAnswer.Choice c -> {
                m.put("option", c.option());
                m.put("confidence", c.confidence());
                m.put("probabilities", c.probabilities());
                m.put("abstained", c.abstained());
            }
            case DecisionAnswer.Score s -> {
                m.put("value", s.value());
                m.put("nearestLevel", s.nearestLevel());
                m.put("levelLabel", s.levelLabel());
                m.put("confidence", s.confidence());
                m.put("probabilities", s.probabilities());
            }
            case DecisionAnswer.Refused r -> {
                m.put("refused", true);
                m.put("reason", r.reason());
            }
        }
        m.put("accepted", answer.accepted());
        return m;
    }

    /** Hands the row to the call log once; a failure to store it is logged there and never thrown. */
    private UUID record(LlmCallEntry entry, Progress progress) {
        entry.logged = true;
        progress.anyLogged = true;
        UUID id = callLog.writeQuietly(entry);
        progress.rows.add(id != null ? id : entry.id);
        return id;
    }
}
