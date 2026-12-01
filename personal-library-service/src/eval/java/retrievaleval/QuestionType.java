package retrievaleval;

/** The eight question types of the test set; the letter is the tag every question carries. */
enum QuestionType {
    FACTUAL("a", "factual lookup", true),
    CONCEPTUAL("b", "conceptual / why", true),
    HOWTO("c", "how-to / procedural", true),
    PARAPHRASE("d", "paraphrased (no distinctive terms of the passage)", true),
    KEYWORD("e", "short keyword query", true),
    MULTI("f", "multi-passage synthesis in one book", true),
    CROSS("g", "cross-book", true),
    UNANSWERABLE("h", "unanswerable from the library", false);

    final String letter;
    final String title;
    final boolean answerable;

    QuestionType(String letter, String title, boolean answerable) {
        this.letter = letter;
        this.title = title;
        this.answerable = answerable;
    }

    static QuestionType ofLetter(String letter) {
        for (QuestionType t : values()) {
            if (t.letter.equals(letter)) {
                return t;
            }
        }
        throw new IllegalArgumentException("No question type " + letter);
    }
}
