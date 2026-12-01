package retrievaleval;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.EmbeddingGateway;

import tools.jackson.databind.JsonNode;

/**
 * Builds the index-time artefacts of the variants and loads them into the evaluation's tables: the original text and
 * vectors (the control), V1 (passages embedded with their book and heading path), V2 (a generated context in front of
 * the prefix and the text, for the vectors and for the full-text leg) and V4 (generated questions per passage, each
 * embedded). Model results are cached per passage, so a crash or a second run costs nothing already paid.
 */
final class IndexBuilder {

    /** What was built, for the cost table. */
    record Summary(int passages, int contexts, int contextsMissing, int questions, int questionsMissing, long contextChars,
            long vectorBytesPerVector, double v0MeanCosine, double v0MinCosine, List<String> warnings) {
    }

    private final Corpus corpus;
    private final Llm llm;
    private final Embedder embedder;
    private final EvalIndex index;
    private final EvalConfig config;

    IndexBuilder(Corpus corpus, Llm llm, Embedder embedder, EvalIndex index, EvalConfig config) {
        this.corpus = corpus;
        this.llm = llm;
        this.embedder = embedder;
        this.index = index;
        this.config = config;
    }

    Summary build() {
        index.ensureSchema();
        List<String> warnings = new ArrayList<>();
        List<Corpus.Passage> passages = corpus.passages;
        String corpusHash = Json.hashOf(corpus.spaceKey, passages.stream().map(p -> p.id() + ":" + Json.sha256(p.text())).toList());

        index.load(Variants.ORIGINAL, Json.hashOf("orig", corpusHash), passages.stream()
                .map(p -> new EvalIndex.Doc(p.id().toString(), p.id(), p.bookId(), p.ordinal(), p.text(), corpus.vectors.get(p.id())))
                .toList());

        // V0: the original text embedded through the same gateway path as V1 and V2 (the stored vectors were made by the
        // processing pipeline: another batching, another request, possibly another truncation)
        List<String> v0Texts = passages.stream().map(Corpus.Passage::text).toList();
        List<float[]> v0 = embedder.embed("v0.embed", v0Texts, EmbeddingGateway.Purpose.DOCUMENT);
        List<EvalIndex.Doc> v0Docs = new ArrayList<>();
        double cosineSum = 0;
        double cosineMin = 1;
        for (int i = 0; i < passages.size(); i++) {
            Corpus.Passage p = passages.get(i);
            v0Docs.add(new EvalIndex.Doc(p.id().toString(), p.id(), p.bookId(), p.ordinal(), null, v0.get(i)));
            double cosine = Corpus.cosine(v0.get(i), corpus.vectors.get(p.id()));
            cosineSum += cosine;
            cosineMin = Math.min(cosineMin, cosine);
        }
        index.load(Variants.REEMBEDDED, Json.hashOf("v0", corpusHash, v0Texts), v0Docs);
        double cosineMean = passages.isEmpty() ? Double.NaN : cosineSum / passages.size();

        // V1: the prefix
        List<String> v1Texts = passages.stream().map(IndexBuilder::v1Text).toList();
        List<float[]> v1 = embedder.embed("v1.embed", v1Texts, EmbeddingGateway.Purpose.DOCUMENT);
        List<EvalIndex.Doc> v1Docs = new ArrayList<>();
        for (int i = 0; i < passages.size(); i++) {
            Corpus.Passage p = passages.get(i);
            v1Docs.add(new EvalIndex.Doc(p.id().toString(), p.id(), p.bookId(), p.ordinal(), null, v1.get(i)));
        }
        index.load(Variants.PREFIXED, Json.hashOf("v1", corpusHash, v1Texts), v1Docs);

        // V2: contextual retrieval
        List<String> contexts = Par.map(passages, config.concurrency, this::context);
        int missing = (int) contexts.stream().filter(c -> c == null).count();
        if (missing > 0) {
            warnings.add("V2: " + missing + " passage(s) got no context from the model and are indexed without one");
        }
        List<String> v2Texts = new ArrayList<>();
        long contextChars = 0;
        for (int i = 0; i < passages.size(); i++) {
            String context = contexts.get(i) == null ? "" : contexts.get(i);
            contextChars += context.length();
            Corpus.Passage p = passages.get(i);
            v2Texts.add(v2Text(p, context));
        }
        List<float[]> v2 = embedder.embed("v2.embed", v2Texts, EmbeddingGateway.Purpose.DOCUMENT);
        List<EvalIndex.Doc> v2Docs = new ArrayList<>();
        for (int i = 0; i < passages.size(); i++) {
            Corpus.Passage p = passages.get(i);
            v2Docs.add(new EvalIndex.Doc(p.id().toString(), p.id(), p.bookId(), p.ordinal(), v2Texts.get(i), v2.get(i)));
        }
        index.load(Variants.CONTEXTUAL, Json.hashOf("v2", corpusHash, v2Texts), v2Docs);

        // V4: generated questions
        List<List<String>> generated = Par.map(passages, config.concurrency, this::questions);
        int noQuestions = (int) generated.stream().filter(List::isEmpty).count();
        if (noQuestions > 0) {
            warnings.add("V4: " + noQuestions + " passage(s) got no questions from the model");
        }
        List<String> flat = new ArrayList<>();
        List<Integer> owner = new ArrayList<>();
        for (int i = 0; i < generated.size(); i++) {
            for (String q : generated.get(i)) {
                flat.add(q);
                owner.add(i);
            }
        }
        List<float[]> qv = embedder.embed("v4.embed", flat, EmbeddingGateway.Purpose.DOCUMENT);
        List<EvalIndex.Doc> qDocs = new ArrayList<>();
        int[] seq = new int[passages.size()];
        for (int n = 0; n < flat.size(); n++) {
            int i = owner.get(n);
            Corpus.Passage p = passages.get(i);
            qDocs.add(new EvalIndex.Doc(p.id() + "#" + (seq[i]++), p.id(), p.bookId(), p.ordinal(), flat.get(n), qv.get(n)));
        }
        index.load(Variants.QUESTIONS, Json.hashOf("v4", corpusHash, flat), qDocs);
        return new Summary(passages.size(), passages.size() - missing, missing, flat.size(), noQuestions, contextChars,
                (long) corpus.dimensions * 4 + 8, cosineMean, cosineMin, warnings);
    }

    /** The text V1 embeds: the passage with its book and heading path in front. */
    static String v1Text(Corpus.Passage p) {
        return p.prefix() + "\n\n" + p.text();
    }

    /** The text V2 embeds and indexes: the generated context (when there is one), the prefix and the passage. */
    static String v2Text(Corpus.Passage p, String context) {
        return (context == null || context.isEmpty() ? "" : context + "\n\n") + p.prefix() + "\n\n" + p.text();
    }

    /** The variables of the context prompt for a passage: the key of its cached result is a function of them. */
    static Map<String, Object> contextVariables(Corpus corpus, EvalConfig config, Corpus.Passage p) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("bookTitle", p.bookTitle());
        vars.put("headingPath", p.headingPath());
        vars.put("passage", cut(p.text(), config.maxPassageChars));
        boolean summary = p.sectionSummary() != null && !p.sectionSummary().isBlank();
        List<Corpus.Passage> neighbours = summary ? List.of() : corpus.neighbours(p);
        String before = "";
        String after = "";
        for (Corpus.Passage n : neighbours) {
            if (n.ordinal() < p.ordinal()) {
                before = tail(n.text(), config.neighbourChars);
            } else {
                after = cut(n.text(), config.neighbourChars);
            }
        }
        StringBuilder situation = new StringBuilder();
        if (summary) {
            situation.append("Summary of the section the passage is in:\n").append(p.sectionSummary()).append("\n\n");
        } else if (!neighbours.isEmpty()) {
            situation.append("Text just before the passage:\n").append(before).append("\n\nText just after the passage:\n")
                    .append(after).append("\n\n");
        }
        vars.put("situation", situation.toString());
        return vars;
    }

    /** The variables of the doc2query prompt for a passage. */
    static Map<String, Object> questionVariables(EvalConfig config, Corpus.Passage p) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("bookTitle", p.bookTitle());
        vars.put("headingPath", p.headingPath());
        vars.put("passage", cut(p.text(), config.maxPassageChars));
        vars.put("minQuestions", config.doc2queryMin);
        vars.put("maxQuestions", config.doc2queryMax);
        return vars;
    }

    /** One or two sentences that situate the passage; null when the model failed. */
    private String context(Corpus.Passage p) {
        try {
            JsonNode json = Json.tree(llm.call("v2.context", "eval/context", contextVariables(corpus, config, p), config.indexVendor,
                    config.indexModel, 300).text());
            String context = json.get("context").asString().strip();
            return context.isEmpty() ? null : context;
        } catch (com.personallibrary.model.ModelException e) {
            Llm.failIfPromptDefect(e);
            return null;
        }
    }

    /** 3 to 5 questions the passage answers; empty when the model failed. */
    private List<String> questions(Corpus.Passage p) {
        try {
            JsonNode json = Json.tree(llm.call("v4.questions", "eval/doc2query", questionVariables(config, p), config.indexVendor,
                    config.indexModel, 600).text());
            LinkedHashSet<String> unique = new LinkedHashSet<>();
            for (JsonNode q : json.get("questions")) {
                String text = q.asString().strip();
                if (!text.isEmpty() && unique.size() < config.doc2queryMax) {
                    unique.add(text);
                }
            }
            return new ArrayList<>(unique);
        } catch (com.personallibrary.model.ModelException e) {
            Llm.failIfPromptDefect(e);
            return List.of();
        }
    }

    private static String cut(String text, int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }

    private static String tail(String text, int max) {
        return text.length() > max ? text.substring(text.length() - max) : text;
    }
}
