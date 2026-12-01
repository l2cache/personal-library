package com.personallibrary.conversation.internal;

import java.util.Arrays;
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
 * language is worse than the model's own reading. It reads the question without quoted text and code spans.
 * <ul>
 * <li>Latin script (at least 95% of the letters): at least {@value #MIN_HITS} hits of the frequent function words of one
 * language (plus words holding a letter that only that language uses, counted only beside a function word of that language) that make up at least a third of the words
 * (ordinary sentences are full of content words on no list, so the share is a floor against a few stray words, not a
 * majority), and a clear margin over the next language. Close languages (Danish and Norwegian) abstain unless words
 * tell them apart.</li>
 * <li>Cyrillic: the function words of Russian, Ukrainian and Bulgarian, counted over the Cyrillic words only, so an
 * English title or phrase inside the question does not count; two hits and a lead over the next language.</li>
 * <li>Greek: two function words among the Greek words. Japanese, Chinese, Korean and Hebrew: the script is at least half
 * of the letters.</li>
 * </ul>
 * Anything else gives {@code null} and the prompt then asks for the language of the question's own words, whatever
 * quoted titles, foreign phrases and passages are in.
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
                    "kan", "zegt"),
            "Polish", Set.of("jak", "co", "dlaczego", "który", "która", "które", "którzy", "kto", "gdzie", "kiedy", "w",
                    "we", "z", "ze", "na", "do", "dla", "od", "po", "nie", "się", "jest", "są", "to", "ta", "ten", "te",
                    "książka", "książki", "książce", "książkę", "autor", "autorze", "rozdział", "mówi", "wyjaśnia",
                    "wyjaśnij", "porównaj", "streść", "podsumuj", "między", "mi", "mogę", "czy", "lub", "oraz", "jaki",
                    "jakie", "jaka", "przez", "czym", "działa"),
            "Czech", Set.of("jak", "co", "proč", "který", "která", "které", "kdo", "kde", "kdy", "a", "v", "ve", "na",
                    "do", "pro", "od", "po", "se", "ze", "ne", "není", "je", "jsou", "to", "tato", "tento", "tyto",
                    "kniha", "knihy", "knize", "knihu", "autor", "autora", "kapitola", "říká", "vysvětluje", "vysvětli",
                    "porovnej", "shrň", "mezi", "mi", "mohu", "nebo", "jaký", "jaké", "jaká", "čím", "funguje"),
            "Turkish", Set.of("ne", "nasıl", "neden", "niçin", "hangi", "kim", "nerede", "ve", "bir", "bu", "şu", "için",
                    "ile", "hakkında", "kitap", "kitabı", "kitapta", "yazar", "yazarın", "bölüm", "söylüyor",
                    "anlatıyor", "açıklıyor", "açıkla", "özetle", "karşılaştır", "arasında", "mi", "mı", "mu", "mü",
                    "nedir", "değil", "var", "olarak", "veya", "bana", "benim", "çalışıyor", "çalışır"));

    /** The Scandinavian languages share most of their words, so they are scored together with the others. */
    private static final Map<String, Set<String>> SCANDINAVIAN = Map.of(
            "Swedish", Set.of("och", "är", "att", "vad", "hur", "varför", "som", "en", "ett", "det", "på", "för", "med",
                    "om", "boken", "bok", "sammanfatta", "förklara", "kapitel", "författaren", "säger", "inte", "jag",
                    "mig", "av", "vilka", "vilken", "vem", "enligt"),
            "Danish", Set.of("og", "er", "at", "hvad", "hvordan", "hvorfor", "som", "en", "et", "det", "på", "for", "med",
                    "om", "bogen", "bog", "opsummer", "forklar", "kapitel", "forfatteren", "siger", "ikke", "jeg", "mig",
                    "af", "hvilke", "hvilken", "hvem"),
            "Norwegian", Set.of("og", "er", "å", "hva", "hvordan", "hvorfor", "som", "en", "et", "det", "på", "for",
                    "med", "om", "boken", "bok", "oppsummer", "forklar", "kapittel", "forfatteren", "sier", "ikke",
                    "jeg", "meg", "av", "hvilke", "hvilken", "hvem"));

    /** Letters that mark a language among the Latin ones: a word holding one counts as a hit of that language. */
    private static final Map<String, String> EXCLUSIVE_LETTERS = Map.of(
            "Turkish", "ışğ", "Polish", "łąęśźżćń", "Czech", "ěřů");

    /** Function words of the languages of the Cyrillic script (words of one letter are not counted). */
    private static final Map<String, Set<String>> CYRILLIC_WORDS = Map.of(
            "Russian", Set.of("что", "как", "почему", "какие", "какой", "какая", "какое", "кто", "где", "когда", "об",
                    "по", "для", "из", "со", "не", "ли", "это", "эта", "эту", "этой", "этот", "эти", "книга", "книге",
                    "книги", "книгу", "автор", "автора", "авторы", "глава", "говорит", "говорят", "объясняет", "объясни",
                    "расскажи", "опиши", "сравни", "кратко", "суммируй", "резюмируй", "между", "чем", "мне", "можно",
                    "есть", "является", "или", "от", "при"),
            "Ukrainian", Set.of("що", "як", "чому", "які", "який", "яка", "яке", "хто", "де", "коли", "та", "про", "по",
                    "для", "із", "до", "не", "чи", "це", "ця", "цю", "цей", "ці", "книга", "книзі", "книги", "книгу",
                    "автор", "автора", "розділ", "говорить", "пояснює", "поясни", "розкажи", "опиши", "порівняй",
                    "коротко", "між", "мені", "можна", "або", "від", "при"),
            "Bulgarian", Set.of("какво", "как", "защо", "кои", "кой", "коя", "кое", "къде", "кога", "във", "на", "за",
                    "от", "със", "се", "не", "ли", "това", "тази", "този", "тези", "книга", "книгата", "автор",
                    "авторът", "авторите", "глава", "главата", "казва", "обяснява", "обясни", "разкажи", "опиши",
                    "сравни", "накратко", "между", "мен", "може", "или", "при", "са", "да", "като"));
    private static final Map<String, String> CYRILLIC_EXCLUSIVE = Map.of("Russian", "ыэё", "Ukrainian", "іїєґ");

    private static final Set<String> GREEK_WORDS = Set.of("τι", "πώς", "πως", "γιατί", "ποιος", "ποια", "ποιο", "ποιοι",
            "που", "πού", "το", "τα", "οι", "και", "για", "με", "από", "σε", "στο", "στη", "στην", "στον", "της", "του",
            "των", "ένα", "μια", "βιβλίο", "βιβλίου", "συγγραφέας", "κεφάλαιο", "λέει", "εξηγεί", "εξήγησε", "σύγκρινε",
            "περίληψη", "συνόψισε", "είναι", "δεν", "μου", "μπορώ", "αυτό", "αυτή", "αυτός", "αυτά", "μεταξύ");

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
        if (letters == 0) {
            return null;
        }
        String[] tokens = Arrays.stream(text.split("[^\\p{L}]+")).filter(t -> !t.isEmpty()).toArray(String[]::new);
        if (countScript(text, Character.UnicodeScript.LATIN) >= letters * LATIN_SHARE) {
            return detectLatin(tokens);
        }
        return detectOtherScript(text, letters, tokens);
    }

    private static String detectLatin(String[] tokens) {
        Map<String, Set<String>> languages = new java.util.HashMap<>(WORDS);
        languages.putAll(SCANDINAVIAN);
        return best(languages, EXCLUSIVE_LETTERS, tokens, 1, MIN_HITS, 2, 2, tokens.length);
    }

    /**
     * The language with the most hits when it is sure: at least {@code minHits}, a share of {@code shareOf} words of at
     * least a third, {@code margin} hits over the next language and {@code ratio} times its hits.
     */
    private static String best(Map<String, Set<String>> languages, Map<String, String> exclusive, String[] tokens,
            int minLength, int minHits, int margin, int ratio, int shareOf) {
        String best = null;
        int bestScore = 0;
        int second = 0;
        for (Map.Entry<String, Set<String>> language : languages.entrySet()) {
            String letters = exclusive.getOrDefault(language.getKey(), "");
            int words = 0;
            int marked = 0;
            for (String token : tokens) {
                if (token.codePointCount(0, token.length()) < minLength) {
                    continue;
                }
                if (language.getValue().contains(token)) {
                    words++;
                } else if (hasAny(token, letters)) {
                    marked++;
                }
            }
            // words holding a marking letter count only beside a real function word: names alone never decide
            int score = words + (words > 0 ? marked : 0);
            if (score > bestScore) {
                second = bestScore;
                best = language.getKey();
                bestScore = score;
            } else if (score > second) {
                second = score;
            }
        }
        boolean sure = bestScore >= minHits && bestScore * 3 >= shareOf && bestScore - second >= margin
                && bestScore >= ratio * second;
        return sure ? best : null;
    }

    /**
     * A question not written in the Latin script is named by its script, inside Cyrillic by the function words of the
     * language. The words counted are the ones in that script: the question's own sentence is in it and an English title
     * or phrase inside the question does not count. Two function words are the floor, so a Cyrillic or Greek title inside
     * an English sentence does not name a language.
     */
    private static String detectOtherScript(String text, long letters, String[] tokens) {
        long cyrillic = countScript(text, Character.UnicodeScript.CYRILLIC);
        long greek = countScript(text, Character.UnicodeScript.GREEK);
        if (cyrillic > 0 && cyrillic >= greek) {
            String[] own = inScript(tokens, Character.UnicodeScript.CYRILLIC);
            return best(CYRILLIC_WORDS, CYRILLIC_EXCLUSIVE, own, 2, 2, 1, 1, own.length);
        }
        if (greek > 0) {
            String[] own = inScript(tokens, Character.UnicodeScript.GREEK);
            return best(Map.of("Greek", GREEK_WORDS), Map.of(), own, 2, 2, 1, 1, own.length);
        }
        // scripts without spaces, or of one language: named when the script is most of what is written
        long kana = countScript(text, Character.UnicodeScript.HIRAGANA) + countScript(text, Character.UnicodeScript.KATAKANA);
        long han = countScript(text, Character.UnicodeScript.HAN);
        long hangul = countScript(text, Character.UnicodeScript.HANGUL);
        long hebrew = countScript(text, Character.UnicodeScript.HEBREW);
        if (kana >= 2 && kana + han >= 4 && (kana + han) * 2 >= letters) {
            return "Japanese";
        }
        if (han >= 4 && han * 2 >= letters && kana == 0 && hangul == 0) {
            return "Chinese";
        }
        if (hangul >= 4 && hangul * 2 >= letters) {
            return "Korean";
        }
        if (hebrew >= 4 && hebrew * 2 >= letters) {
            return "Hebrew";
        }
        return null;
    }

    private static String[] inScript(String[] tokens, Character.UnicodeScript script) {
        return Arrays.stream(tokens).filter(t -> t.codePoints().allMatch(c -> Character.UnicodeScript.of(c) == script))
                .toArray(String[]::new);
    }

    private static long countScript(String text, Character.UnicodeScript script) {
        return text.codePoints().filter(c -> Character.isLetter(c) && Character.UnicodeScript.of(c) == script).count();
    }

    private static boolean hasAny(String token, String letters) {
        return !letters.isEmpty() && token.codePoints().anyMatch(c -> letters.indexOf(c) >= 0);
    }

    /**
     * The block the answer prompts render as {@code answerLanguage}: the language as data, or, when the detector
     * abstains, the plain rule that leaves the reading to the model.
     */
    public static String directive(String language) {
        return language == null
                ? "Write the answer in the language of the question's own words: the language of its grammar and its"
                        + " ordinary words, the language the question itself is written in. Ignore quoted text, titles,"
                        + " names, code and any foreign phrase inside the question, and ignore the language of the passages;"
                        + " a question in one language that holds English phrases is answered in its own language, and an"
                        + " English question is answered in English."
                : "Language of the answer: " + language + ". The question is written in " + language
                        + "; write every sentence of the answer in " + language + ", also when the passages are in another"
                        + " language.";
    }
}
