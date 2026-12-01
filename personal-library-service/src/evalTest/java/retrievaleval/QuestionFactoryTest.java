package retrievaleval;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import com.personallibrary.model.PromptCall;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The test-set builder: overlap filter, regeneration, validation drops, duplicates, quotas and shortfalls. */
class QuestionFactoryTest {

    @TempDir
    Path out;

    @SuppressWarnings("unchecked")
    private static String firstPassage(PromptCall call) {
        return String.valueOf(((List<Map<String, Object>>) call.variables().get("passages")).get(0).get("text"));
    }

    private static List<String> tokens(String text, int n) {
        return java.util.Arrays.stream(text.split(" ")).limit(n).toList();
    }

    private static String json(String question) {
        return Json.write(Map.of("question", question));
    }

    /** A validator that accepts what each type needs: answerable for the answerable types, not answerable for (h). */
    private static String valid(PromptCall call) {
        return Json.write(Map.of("answerable", !Boolean.TRUE.equals(call.variables().get("unanswerableType")), "selfContained", true,
                "leak", false, "reason", "ok"));
    }

    private static final String VALID = Json.write(Map.of("answerable", true, "selfContained", true, "leak", false, "reason", "ok"));

    /** Answers questions with the function and validates everything as good unless the validator function says otherwise. */
    private QuestionFactory.Result build(Corpus corpus, EvalConfig config, Function<PromptCall, String> question,
            Function<PromptCall, String> validation, TestSupport.FakeGateway[] gatewayOut) {
        TestSupport.FakeGateway gateway = new TestSupport.FakeGateway(call -> call.promptId().equals("eval/question")
                ? question.apply(call) : validation.apply(call));
        gatewayOut[0] = gateway;
        Llm llm = TestSupport.llm(out, gateway, config, new Budget(0), new Ledger());
        return new QuestionFactory(corpus, llm, config).build();
    }

    private QuestionFactory.Result build(Corpus corpus, EvalConfig config, Function<PromptCall, String> question,
            Function<PromptCall, String> validation) {
        return build(corpus, config, question, validation, new TestSupport.FakeGateway[1]);
    }

    private QuestionFactory.Result build(Corpus corpus, EvalConfig config, Function<PromptCall, String> question) {
        return build(corpus, config, question, QuestionFactoryTest::valid, new TestSupport.FakeGateway[1]);
    }

    @Test
    void everyTypeIsTaggedAndEveryQuestionRecordsItsOverlap() {
        EvalConfig config = TestSupport.smallConfig();
        for (QuestionType t : QuestionType.values()) {
            TestSupport.quota(config, t, 3, 2);
        }
        Corpus corpus = TestSupport.corpus(12, 12, 12);

        QuestionFactory.Result result = build(corpus, config, call -> json(!String.valueOf(call.variables().get("bannedInstruction")).isEmpty()
                ? "an idea for newcomers " + firstPassage(call).hashCode()
                : "What is " + tokens(firstPassage(call), 2).get(0) + " about " + call.variables().get("variation") + "?"));

        assertThat(result.questions()).extracting(Question::type).containsOnly(QuestionType.values());
        assertThat(result.questions()).allSatisfy(q -> {
            assertThat(q.overlap()).isBetween(0.0, 1.0);
            assertThat(q.overlapPlain()).isBetween(0.0, 1.0);
            assertThat(q.sources()).isNotEmpty();
        });
        assertThat(result.questions().stream().filter(q -> q.type() == QuestionType.FACTUAL).findFirst().orElseThrow().overlap()).isGreaterThan(0);
        assertThat(result.reports().values()).allSatisfy(r -> assertThat(r.delivered()).isGreaterThanOrEqualTo(r.minimum()));
    }

    @Test
    void multiPassageQuestionsUseNonAdjacentPassagesOfOneBookAndCrossBookQuestionsTwoBooks() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.MULTI, 6, 3);
        TestSupport.quota(config, QuestionType.CROSS, 6, 3);
        Corpus corpus = TestSupport.corpus(12, 12, 12);

        QuestionFactory.Result result = build(corpus, config, call -> json("Q " + firstPassage(call).hashCode() + " " + call.variables().get("variation")));

        List<Question> multi = result.questions().stream().filter(q -> q.type() == QuestionType.MULTI).toList();
        List<Question> cross = result.questions().stream().filter(q -> q.type() == QuestionType.CROSS).toList();
        assertThat(multi).isNotEmpty();
        assertThat(cross).isNotEmpty();
        for (Question q : multi) {
            assertThat(q.sources()).hasSizeBetween(2, 3);
            assertThat(q.sources().stream().map(id -> corpus.byId.get(id).bookId()).distinct()).hasSize(1);
            int a = corpus.byId.get(q.sources().get(0)).ordinal();
            int b = corpus.byId.get(q.sources().get(1)).ordinal();
            assertThat(Math.abs(a - b)).isGreaterThan(1);
        }
        for (Question q : cross) {
            assertThat(q.sources()).hasSize(2);
            assertThat(q.sources().stream().map(id -> corpus.byId.get(id).bookId()).distinct()).hasSize(2);
        }
    }

    @Test
    void aParaphraseThatReusesThePassagesTermsIsAskedAgainWithTheTermsForbidden() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.PARAPHRASE, 4, 2);
        Corpus corpus = TestSupport.corpus(10, 10);
        TestSupport.FakeGateway[] gateway = new TestSupport.FakeGateway[1];

        QuestionFactory.Result result = build(corpus, config, call -> {
            if (!String.valueOf(call.variables().get("bannedInstruction")).isEmpty()) {
                return json("what would a newcomer call this idea " + firstPassage(call).hashCode() + " " + call.variables().get("variation"));
            }
            return json(String.join(" ", tokens(firstPassage(call), 6)));
        }, call -> VALID, gateway);

        List<Question> delivered = result.questions();
        assertThat(delivered).hasSize(4);
        assertThat(delivered).allSatisfy(q -> {
            assertThat(q.overlap()).isLessThanOrEqualTo(config.paraphraseOverlapMax);
            assertThat(q.attempts()).isEqualTo(2);
        });
        assertThat(gateway[0].seen).filteredOn(c -> c.promptId().equals("eval/question") && !String.valueOf(c.variables().get("bannedInstruction")).isEmpty())
                .allSatisfy(c -> assertThat(String.valueOf(c.variables().get("bannedInstruction"))).contains("topic"));
    }

    @Test
    void aParaphraseThatNeverLeavesThePassagesTermsIsDroppedAndCounted() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.PARAPHRASE, 4, 2);
        TestSupport.FakeGateway[] gateway = new TestSupport.FakeGateway[1];

        QuestionFactory.Result result = build(TestSupport.corpus(10, 10), config, call -> json(String.join(" ", tokens(firstPassage(call), 6))),
                call -> VALID, gateway);

        Question.TypeReport report = result.reports().get(QuestionType.PARAPHRASE);
        assertThat(result.questions()).isEmpty();
        assertThat(report.dropped()).containsEntry("OVERLAP_TOO_HIGH", report.candidates());
        assertThat(report.status()).isEqualTo("BELOW_MINIMUM");
        assertThat(gateway[0].count("eval/question")).isEqualTo(report.candidates() * (1 + config.regenerateAttempts));
        assertThat(gateway[0].count("eval/validate-question")).as("a dropped paraphrase is not validated").isZero();
    }

    @Test
    void leaksAndValidatorRefusalsAreDroppedByReasonAndEveryCandidateIsAccountedFor() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.FACTUAL, 6, 3);
        Corpus corpus = TestSupport.corpus(14, 14);
        TestSupport.FakeGateway[] gateway = new TestSupport.FakeGateway[1];

        QuestionFactory.Result result = build(corpus, config, call -> {
            int n = Math.abs(firstPassage(call).hashCode()) % 4;
            return json(switch (n) {
                case 0 -> "According to this passage, what is " + call.variables().get("variation") + "?";
                case 1 -> "What does the author say about " + tokens(firstPassage(call), 1).get(0) + "?";
                default -> "What is " + tokens(firstPassage(call), 1).get(0) + " " + call.variables().get("variation") + "?";
            });
        }, call -> {
            String question = String.valueOf(call.variables().get("question"));
            boolean refuse = Math.abs(question.hashCode()) % 3 == 0;
            return Json.write(Map.of("answerable", !refuse, "selfContained", Math.abs(question.hashCode()) % 5 != 0, "leak", false, "reason", "r"));
        }, gateway);

        Question.TypeReport report = result.reports().get(QuestionType.FACTUAL);
        assertThat(report.dropped()).containsKey("LEAKS_SOURCE");
        assertThat(report.droppedTotal()).isPositive();
        assertThat(report.dropRate()).isBetween(0.0, 1.0);
        assertThat(report.candidates()).isEqualTo(report.delivered() + report.droppedTotal());
        assertThat(result.all()).filteredOn(c -> "LEAKS_SOURCE".equals(c.dropped())).allSatisfy(c ->
                assertThat(QuestionFactory.LEAK.matcher(c.text()).find()).isTrue());
        assertThat(result.questions()).allSatisfy(q -> assertThat(QuestionFactory.LEAK.matcher(q.text()).find()).isFalse());
    }

    @Test
    void duplicateQuestionsAreDropped() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.FACTUAL, 5, 2);

        QuestionFactory.Result result = build(TestSupport.corpus(10, 10), config, call -> json("What is the same question?"));

        assertThat(result.questions()).hasSize(1);
        assertThat(result.reports().get(QuestionType.FACTUAL).dropped()).containsEntry("DUPLICATE", result.reports().get(QuestionType.FACTUAL).candidates() - 1);
    }

    @Test
    void aGeneratorThatUnderDeliversIsReportedAsAShortfallNotPassedSilently() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.FACTUAL, 10, 8);
        TestSupport.FakeGateway[] gateway = new TestSupport.FakeGateway[1];

        // the validator refuses three of four: far fewer than the target survive
        QuestionFactory.Result result = build(TestSupport.corpus(12, 12), config, call -> json("Fact " + firstPassage(call).hashCode() + " " + call.variables().get("variation")),
                call -> {
                    boolean refuse = Math.abs(String.valueOf(call.variables().get("question")).hashCode()) % 4 != 0;
                    return Json.write(Map.of("answerable", !refuse, "selfContained", true, "leak", false, "reason", "r"));
                }, gateway);

        Question.TypeReport report = result.reports().get(QuestionType.FACTUAL);
        assertThat(report.delivered()).isLessThan(report.target());
        assertThat(report.status()).isIn("BELOW_TARGET", "BELOW_MINIMUM");
        assertThat(report.dropped()).containsKey("NOT_ANSWERABLE");
        assertThat(result.questions()).hasSize(report.delivered());
    }

    @Test
    void aLibraryWithOneBookCannotBuildCrossBookQuestionsAndSaysSo() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.CROSS, 4, 3);

        QuestionFactory.Result result = build(TestSupport.corpus(12), config, call -> json("Cross " + call.variables().get("variation")));

        Question.TypeReport report = result.reports().get(QuestionType.CROSS);
        assertThat(result.questions()).isEmpty();
        assertThat(report.dropped()).containsKey("NO_PARTNER_PASSAGE");
        assertThat(report.status()).isEqualTo("BELOW_MINIMUM");
    }

    @Test
    void unanswerableCandidatesNeedTheValidatorToSayTheSourceDoesNotAnswerThem() {
        EvalConfig config = TestSupport.smallConfig();
        TestSupport.quota(config, QuestionType.UNANSWERABLE, 4, 2);

        QuestionFactory.Result result = build(TestSupport.corpus(10, 10), config, call -> json("Unanswerable " + firstPassage(call).hashCode() + " " + call.variables().get("variation")),
                call -> Json.write(Map.of("answerable", Boolean.FALSE.equals(call.variables().get("unanswerableType")), "selfContained", true,
                        "leak", false, "reason", "r")));

        assertThat(result.reports().get(QuestionType.UNANSWERABLE).delivered()).isGreaterThanOrEqualTo(4);
        assertThat(result.questions()).extracting(Question::type).containsOnly(QuestionType.UNANSWERABLE);
    }

    @Test
    void theSampleIsStratifiedBySeedAcrossBooksKindsAndPositions() {
        Corpus corpus = TestSupport.corpus(40, 40, 40);
        List<Corpus.Passage> order = Sampler.order(corpus, 7);
        List<Corpus.Passage> first = order.subList(0, 18);

        assertThat(first.stream().map(Corpus.Passage::bookId).distinct()).hasSize(3);
        // 3 books x 3 thirds of the book: the first nine cover every stratum once
        assertThat(order.subList(0, 9).stream().map(Sampler::stratum).distinct().count()).isEqualTo(9);
        assertThat(Sampler.order(corpus, 7)).isEqualTo(order);
        assertThat(Sampler.order(corpus, 8)).isNotEqualTo(order);
        assertThat(order.stream().map(Corpus.Passage::id).distinct()).hasSameSizeAs(order);
    }
}
