package com.personallibrary.conversation.internal;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.Set;

/**
 * Names the language a question is written in from its common words, without a model call. Short imperative questions
 * ("Summarise this book.") give a model little to go on and a prompt that only says "the language of the question" has
 * been answered in another language, so the answer prompts are told the language as data.
 *
 * <p>The detector abstains unless it is sure, and abstaining is the common outcome for anything unusual: a wrong forced
 * language is worse than the model's own reading. It reads the question without quoted text and code spans, needs almost
 * only Latin letters (a Cyrillic, Greek or Arabic question is never named from the English words in it), at least
 * {@value #MIN_HITS} hits of the frequent function words of one language that make up at least a third of the words
 * (ordinary sentences are full of content words on no list, so the share is a floor against a few stray words, not a
 * majority), and a clear margin over the next language. Anything else gives {@code null} and the prompt then asks for the language
 * the question itself is written in.
 */
public final class QuestionLanguage {

    private static final Map<String, Set<String>> WORDS = Map.of(
            "English", Set.of("the", "this", "that", "what", "how", "why", "which", "who", "does", "do", "is", "are", "of",
                    "and", "to", "in", "for", "with", "about", "summarise", "summarize", "explain", "book", "chapter",
                    "me", "my", "can", "should", "apply", "ideas", "say", "says", "from", "these", "those", "their",
                    "they", "between", "on", "by", "as", "or", "not", "was", "were", "be", "when", "where", "there",
                    "an", "compare", "treat", "differ", "difference", "differences"),
            "German", Set.of("der", "die", "das", "und", "ist", "sind", "was", "wie", "warum", "welche", "wer", "ein", "eine",
                    "zu", "von", "mit", "für", "über", "dieses", "buch", "fasse", "zusammen", "erkläre",
                    "kapitel", "mir", "ich", "kann", "nicht", "sagt", "den", "dem", "im"),
            "French", Set.of("le", "la", "les", "des", "est", "sont", "que", "quoi", "comment", "pourquoi", "quel", "quelle",
                    "qui", "un", "une", "et", "de", "du", "pour", "avec", "sur", "ce", "cette", "livre", "résume",
                    "resume", "explique", "chapitre", "moi", "je", "peut", "dit", "ces", "ils", "elle", "dans", "par", "au", "aux", "ne", "pas"),
            "Spanish", Set.of("el", "la", "los", "las", "es", "son", "qué", "que", "cómo", "como", "por", "cuál", "quién",
                    "un", "una", "y", "de", "del", "para", "con", "sobre", "este", "esta", "libro", "resume",
                    "resumen", "explica", "capítulo", "mi", "puedo", "dice"),
            "Italian", Set.of("il", "lo", "la", "gli", "le", "è", "sono", "che", "cosa", "come", "perché", "quale", "chi",
                    "un", "una", "e", "di", "del", "per", "con", "su", "questo", "questa", "libro", "riassumi",
                    "spiega", "capitolo", "mi", "posso", "dice", "questi", "queste", "degli", "dei", "delle", "nel", "nella",
                    "nei", "alla", "dal"),
            "Portuguese", Set.of("o", "os", "as", "é", "são", "que", "como", "porquê", "qual", "quem", "um", "uma", "e",
                    "de", "do", "da", "para", "com", "sobre", "este", "esta", "livro", "resuma", "explique", "capítulo",
                    "meu", "posso", "diz", "estes", "estas", "dois", "duas", "das", "dos", "no", "na", "nos", "nas", "ao"),
            "Dutch", Set.of("de", "het", "een", "en", "is", "zijn", "wat", "hoe", "waarom", "welke", "wie", "van", "voor",
                    "met", "over", "dit", "deze", "boek", "vat", "samen", "leg", "uit", "hoofdstuk", "mij", "ik",
                    "kan", "zegt"));

    private static final int MIN_HITS = 3;
    /** Share of the letters that must be Latin. */
    private static final double LATIN_SHARE = 0.95;
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"|“[^”]*”|„[^“”]*[“”]|«[^»]*»|`[^`]*`");

    private QuestionLanguage() {
    }

    /** The English name of the language of {@code question}, or null when it cannot be told for sure. */
    public static String detect(String question) {
        if (question == null) {
            return null;
        }
        String text = QUOTED.matcher(question).replaceAll(" ").toLowerCase(Locale.ROOT);
        long letters = text.codePoints().filter(Character::isLetter).count();
        long latin = text.codePoints().filter(c -> Character.isLetter(c)
                && Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN).count();
        if (letters == 0 || latin < letters * LATIN_SHARE) {
            return null;
        }
        String[] tokens = java.util.Arrays.stream(text.split("[^\\p{L}]+")).filter(t -> !t.isEmpty())
                .toArray(String[]::new);
        String best = null;
        int bestScore = 0;
        int second = 0;
        for (Map.Entry<String, Set<String>> language : WORDS.entrySet()) {
            int score = 0;
            for (String token : tokens) {
                if (language.getValue().contains(token)) {
                    score++;
                }
            }
            if (score > bestScore) {
                second = bestScore;
                best = language.getKey();
                bestScore = score;
            } else if (score > second) {
                second = score;
            }
        }
        boolean sure = bestScore >= MIN_HITS && bestScore * 3 >= tokens.length && bestScore - second >= 2
                && bestScore >= 2 * second;
        return sure ? best : null;
    }

    /**
     * The block the answer prompts render as {@code answerLanguage}: the language as data, or, when the detector
     * abstains, the plain rule that leaves the reading to the model.
     */
    public static String directive(String language) {
        return language == null
                ? "Write the answer in the language the question itself is written in (the language of the question's own"
                        + " words, so an English question gets an English answer), not the language of quoted titles,"
                        + " names or passages."
                : "Language of the answer: " + language + ". The question is written in " + language
                        + "; write every sentence of the answer in " + language + ", also when the passages are in another"
                        + " language.";
    }
}
