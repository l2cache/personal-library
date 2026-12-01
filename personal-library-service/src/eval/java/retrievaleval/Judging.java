package retrievaleval;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import tools.jackson.databind.JsonNode;

/**
 * Pooling and graded judgments. The pool of a question is the union of the top passages of every variant plus its
 * source passages (as in TREC). A judge model grades each (question, passage) pair 0, 1 or 2 with the rubric of the prompt
 * file; the passages go to the judge a batch at a time in an order shuffled by the seed, so the position in the list
 * carries no information about which variant ranked a passage first.
 */
final class Judging {

    /** Grade -1 means the judge never gave a usable grade for the passage after the retries. */
    record Judgment(int grade, String rationale) {
    }

    private final Corpus corpus;
    private final Llm llm;
    private final EvalConfig config;

    Judging(Corpus corpus, Llm llm, EvalConfig config) {
        this.corpus = corpus;
        this.llm = llm;
        this.config = config;
    }

    /** Pool: top {@code depth} of every list plus the sources, in a stable order. */
    static Set<UUID> pool(Question question, Map<String, List<Fusion.Ranked>> listsOfQuestion, int depth) {
        Set<UUID> pool = new LinkedHashSet<>(question.sources());
        for (List<Fusion.Ranked> list : listsOfQuestion.values()) {
            list.stream().limit(depth).forEach(r -> pool.add(r.chunkId()));
        }
        return pool;
    }

    Map<UUID, Judgment> judge(String phase, String vendor, String model, Question question, Set<UUID> pool) {
        List<UUID> ids = new ArrayList<>(pool);
        ids.sort(java.util.Comparator.comparing(UUID::toString));
        Collections.shuffle(ids, new Random(config.seed ^ question.id().hashCode()));
        Map<UUID, Judgment> result = new LinkedHashMap<>();
        for (int from = 0; from < ids.size(); from += config.judgeBatch) {
            List<UUID> batch = ids.subList(from, Math.min(ids.size(), from + config.judgeBatch));
            result.putAll(judgeBatch(phase, vendor, model, question, batch));
        }
        return result;
    }

    private Map<UUID, Judgment> judgeBatch(String phase, String vendor, String model, Question question, List<UUID> batch) {
        Map<UUID, Judgment> got = new HashMap<>();
        for (int attempt = 0; attempt < 3 && got.size() < batch.size(); attempt++) {
            List<UUID> todo = batch.stream().filter(id -> !got.containsKey(id)).toList();
            List<Map<String, Object>> passages = new ArrayList<>();
            Map<String, UUID> labels = new HashMap<>();
            for (int i = 0; i < todo.size(); i++) {
                Corpus.Passage p = corpus.byId.get(todo.get(i));
                String label = "J" + (i + 1);
                labels.put(label, p.id());
                String text = p.text().length() > config.maxPassageChars ? p.text().substring(0, config.maxPassageChars) : p.text();
                passages.add(Map.of("label", label, "path", p.prefix(), "text", text));
            }
            Map<String, Object> vars = new LinkedHashMap<>();
            vars.put("question", question.text());
            vars.put("passages", passages);
            vars.put("attempt", attempt);
            JsonNode json;
            try {
                json = Json.tree(llm.call(phase, "eval/judge", vars, vendor, model,
                        config.judgeOutputTokensPerPassage * todo.size() + 100).text());
            } catch (com.personallibrary.model.ModelException e) {
                Llm.failIfPromptDefect(e);
                continue;
            }
            for (JsonNode item : json.get("judgments")) {
                UUID id = labels.get(item.get("label").asString());
                int grade = item.get("grade").asInt(-1);
                if (id != null && grade >= 0 && grade <= 2 && !got.containsKey(id)) {
                    got.put(id, new Judgment(grade, item.get("rationale").asString()));
                }
            }
        }
        for (UUID id : batch) {
            got.putIfAbsent(id, new Judgment(-1, "no usable grade"));
        }
        Map<UUID, Judgment> ordered = new LinkedHashMap<>();
        batch.forEach(id -> ordered.put(id, got.get(id)));
        return ordered;
    }

    /** Questions for the second judge: a seeded random share, at least one. */
    static List<Question> secondJudgeSample(List<Question> questions, double fraction, long seed) {
        List<Question> shuffled = new ArrayList<>(questions);
        Collections.shuffle(shuffled, new Random(seed ^ 0x2D1CEL));
        int n = (int) Math.max(1, Math.round(questions.size() * fraction));
        return shuffled.subList(0, Math.min(n, shuffled.size()));
    }
}
