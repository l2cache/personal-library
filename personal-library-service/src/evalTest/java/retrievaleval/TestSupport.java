package retrievaleval;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.GenerationTool;
import com.personallibrary.model.PromptCall;
import com.personallibrary.model.ResolvedModel;
import com.personallibrary.model.TokenUsage;

/** Fakes of the unit tests: a generation gateway that counts calls and a corpus that needs no database. */
final class TestSupport {

    private TestSupport() {
    }

    /** Answers every prompt with the text the function returns for the call; counts the calls per prompt id. */
    static class FakeGateway implements GenerationGateway {
        final Map<String, AtomicInteger> calls = new java.util.concurrent.ConcurrentHashMap<>();
        final List<PromptCall> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        private final Function<PromptCall, String> answer;
        private final int inputTokens;
        private final int outputTokens;

        FakeGateway(Function<PromptCall, String> answer) {
            this(answer, 1000, 100);
        }

        FakeGateway(Function<PromptCall, String> answer, int inputTokens, int outputTokens) {
            this.answer = answer;
            this.inputTokens = inputTokens;
            this.outputTokens = outputTokens;
        }

        int total() {
            return calls.values().stream().mapToInt(AtomicInteger::get).sum();
        }

        int count(String promptId) {
            AtomicInteger n = calls.get(promptId);
            return n == null ? 0 : n.get();
        }

        @Override
        public GenerationResult complete(PromptCall call) {
            calls.computeIfAbsent(call.promptId(), k -> new AtomicInteger()).incrementAndGet();
            seen.add(call);
            String text = answer.apply(call);
            String vendor = call.overrides().vendor();
            return new GenerationResult(UUID.randomUUID(), text, text, TokenUsage.of(inputTokens, outputTokens),
                    new ResolvedModel(vendor, call.overrides().model(), vendor, call.overrides().model(), "override", null),
                    call.overrides().model(), 1, UUID.randomUUID(), 1, "stop");
        }

        @Override
        public GenerationResult stream(PromptCall call, java.util.function.Consumer<String> sink) {
            throw new UnsupportedOperationException();
        }

        @Override
        public GenerationResult withTools(PromptCall call, List<GenerationTool> tools, int maxRounds) {
            throw new UnsupportedOperationException();
        }
    }

    /** Passages of one book: long enough to be sources, with their own distinctive words. */
    static List<Corpus.Passage> book(String title, int passages, long seed, int firstOrdinal) {
        UUID bookId = UUID.nameUUIDFromBytes(title.getBytes());
        List<Corpus.Passage> list = new ArrayList<>();
        Random random = new Random(seed);
        for (int i = 0; i < passages; i++) {
            StringBuilder text = new StringBuilder();
            for (int w = 0; w < 40; w++) {
                text.append(title.toLowerCase().replace(" ", "")).append(random.nextInt(30)).append("topic ");
            }
            UUID id = UUID.nameUUIDFromBytes((title + i).getBytes());
            list.add(new Corpus.Passage(id, bookId, title, firstOrdinal + i, UUID.randomUUID(), i % 4 == 3 ? "SECTION" : "CHAPTER",
                    "Part " + (i / 4) + " › Chapter " + i, text.toString().strip(), i / (double) Math.max(1, passages - 1), null));
        }
        return list;
    }

    /** A corpus of books with random 8-dimensional vectors, no database. */
    static Corpus corpus(int... passagesPerBook) {
        List<Corpus.Passage> all = new ArrayList<>();
        Map<UUID, float[]> vectors = new HashMap<>();
        Random random = new Random(5);
        for (int b = 0; b < passagesPerBook.length; b++) {
            for (Corpus.Passage p : book("Book " + (char) ('A' + b), passagesPerBook[b], 100 + b, 0)) {
                all.add(p);
                float[] v = new float[8];
                for (int d = 0; d < v.length; d++) {
                    v[d] = random.nextFloat();
                }
                vectors.put(p.id(), v);
            }
        }
        return new Corpus("test/space", "test", "model", 8, all, vectors);
    }

    static EvalConfig smallConfig() {
        EvalConfig config = new EvalConfig();
        config.concurrency = 2;
        config.bootstrapResamples = 500;
        config.permutations = 500;
        config.quotas.replaceAll((k, v) -> new EvalConfig.Quota(0, 0));
        return config;
    }

    static void quota(EvalConfig config, QuestionType type, int target, int minimum) {
        config.quotas.put(type.letter, new EvalConfig.Quota(target, minimum));
    }

    static Llm llm(Path out, FakeGateway gateway, EvalConfig config, Budget budget, Ledger ledger) {
        PromptFiles prompts = new PromptFiles(out.resolve("prompts"));
        prompts.install();
        return new Llm(gateway, prompts, new FileCache(out.resolve("cache")), ledger, budget, config, false);
    }
}
