package com.personallibrary.conversation.internal;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Names the language a question is written in from its common words, without a model call. Short imperative questions
 * ("Summarise this book.") give a model little to go on and a prompt that only says "the language of the question" has
 * been answered in another language, so the answer prompts are told the language as data.
 *
 * <p>Each language is a list of frequent function words and question verbs; the language with the most hits wins, a tie
 * or no hit gives {@code null} and the prompt then falls back to saying "the language of the question".
 */
public final class QuestionLanguage {

    private static final Map<String, Set<String>> WORDS = Map.of(
            "English", Set.of("the", "this", "that", "what", "how", "why", "which", "who", "does", "do", "is", "are", "of",
                    "and", "to", "in", "for", "with", "about", "summarise", "summarize", "explain", "book", "chapter",
                    "me", "my", "can", "should", "apply", "ideas", "say", "says", "from"),
            "German", Set.of("der", "die", "das", "und", "ist", "sind", "was", "wie", "warum", "welche", "wer", "ein", "eine",
                    "zu", "von", "mit", "für", "über", "dieses", "buch", "fasse", "zusammen", "erkläre",
                    "kapitel", "mir", "ich", "kann", "nicht", "sagt", "den", "dem", "im"),
            "French", Set.of("le", "la", "les", "des", "est", "sont", "que", "quoi", "comment", "pourquoi", "quel", "quelle",
                    "qui", "un", "une", "et", "de", "du", "pour", "avec", "sur", "ce", "cette", "livre", "résume",
                    "resume", "explique", "chapitre", "moi", "je", "peut", "dit"),
            "Spanish", Set.of("el", "la", "los", "las", "es", "son", "qué", "que", "cómo", "como", "por", "cuál", "quién",
                    "un", "una", "y", "de", "del", "para", "con", "sobre", "este", "esta", "libro", "resume",
                    "resumen", "explica", "capítulo", "mi", "puedo", "dice"),
            "Italian", Set.of("il", "lo", "la", "gli", "le", "è", "sono", "che", "cosa", "come", "perché", "quale", "chi",
                    "un", "una", "e", "di", "del", "per", "con", "su", "questo", "questa", "libro", "riassumi",
                    "spiega", "capitolo", "mi", "posso", "dice"),
            "Portuguese", Set.of("o", "os", "as", "é", "são", "que", "como", "porquê", "qual", "quem", "um", "uma", "e",
                    "de", "do", "da", "para", "com", "sobre", "este", "esta", "livro", "resuma", "explique", "capítulo",
                    "meu", "posso", "diz"),
            "Dutch", Set.of("de", "het", "een", "en", "is", "zijn", "wat", "hoe", "waarom", "welke", "wie", "van", "voor",
                    "met", "over", "dit", "deze", "boek", "vat", "samen", "leg", "uit", "hoofdstuk", "mij", "ik",
                    "kan", "zegt"));

    private QuestionLanguage() {
    }

    /** The English name of the language of {@code question}, or null when it cannot be told from the words. */
    public static String detect(String question) {
        if (question == null) {
            return null;
        }
        String[] tokens = question.toLowerCase(Locale.ROOT).split("[^\\p{L}]+");
        String best = null;
        int bestScore = 0;
        boolean tie = false;
        for (Map.Entry<String, Set<String>> language : WORDS.entrySet()) {
            int score = 0;
            for (String token : tokens) {
                if (language.getValue().contains(token)) {
                    score++;
                }
            }
            if (score > bestScore) {
                best = language.getKey();
                bestScore = score;
                tie = false;
            } else if (score == bestScore && score > 0) {
                tie = true;
            }
        }
        return tie ? null : best;
    }

    /** The line that is appended to the grounding block: the language as data, or the plain rule when it is unknown. */
    public static String note(String language) {
        return language == null ? "Write the answer in the language of the question."
                : "Language of the answer: " + language + ". The question is written in " + language
                        + "; write every sentence of the answer in " + language + ", also when the passages are in another"
                        + " language.";
    }
}
