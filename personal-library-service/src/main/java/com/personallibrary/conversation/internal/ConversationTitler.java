package com.personallibrary.conversation.internal;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.model.CallContext;
import com.personallibrary.model.GenerationGateway;
import com.personallibrary.model.GenerationResult;
import com.personallibrary.model.PromptCall;
import com.personallibrary.shared.UuidV7;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Names a conversation after its first answer that found passages ({@code conversation/title}). Until then (and when the call
 * fails) the title is the first question, cut at a word. A title the owner typed is never replaced: the update applies only
 * while the title is still the one made from the question.
 */
@Component
public class ConversationTitler {

    public static final String PROMPT = "conversation/title";
    static final int MAX_TITLE_CHARS = 80;
    static final int ANSWER_CHARS = 1200;

    private static final Logger log = LoggerFactory.getLogger(ConversationTitler.class);

    private final GenerationGateway generation;
    private final ConversationStore store;

    ConversationTitler(GenerationGateway generation, ConversationStore store) {
        this.generation = generation;
        this.store = store;
    }

    /**
     * Titles the conversation after an answer with passages while its title is still the one cut from the question (a title
     * the owner gave, or one already generated, is never asked for again). Never fails the caller: a title that cannot be
     * made leaves the one from the question, and the next answer tries again.
     *
     * @return the title that was set, or null
     */
    public String titleAfterFirstAnswer(UUID conversationId, String question, String answerText, UUID trace,
            UUID answerId) {
        try {
            if (!store.titleIsFromQuestion(conversationId)) {
                return null;
            }
            Map<String, Object> variables = new LinkedHashMap<>();
            variables.put("boundary", "b" + UuidV7.generate().toString().replace("-", "").substring(20));
            variables.put("question", Texts.cut(question, 2000));
            variables.put("answer", Texts.cut(CitationMarkerParser.claim(answerText), ANSWER_CHARS));
            GenerationResult result = generation.complete(PromptCall.of(PROMPT, variables,
                    new CallContext(trace, "conversation.title", null, conversationId, answerId, null)));
            String title = clean(result.text());
            return !title.isEmpty() && store.setGeneratedTitle(conversationId, title) ? title : null;
        } catch (RuntimeException e) {
            log.warn("The conversation {} could not be titled, it keeps the title made from the question: {}",
                    conversationId, e.getMessage());
            return null;
        }
    }

    /** One line, without quotation marks or a final full stop, at most {@value #MAX_TITLE_CHARS} characters. */
    static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String line = raw.lines().map(String::strip).filter(l -> !l.isEmpty()).findFirst().orElse("");
        line = line.replaceAll("^(?i:title:\s*)", "").replaceAll("^[\"'`“‘*#\s]+|[\"'`”’*\s.]+$", "")
                .replaceAll("\s+", " ").strip();
        return Texts.cut(line, MAX_TITLE_CHARS).strip();
    }
}
