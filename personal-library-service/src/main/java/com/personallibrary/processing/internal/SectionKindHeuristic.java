package com.personallibrary.processing.internal;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.personallibrary.processing.SectionTree.Kind;

/**
 * The rule that decides a section's kind when the classification decision gives no accepted answer: keywords in the
 * title, then the level. Never fails; the level decides when no keyword does (top level: chapter, deeper: section).
 * The stub decider uses the same rule.
 */
final class SectionKindHeuristic {

    private static final Pattern PART = Pattern.compile(
            "(?i)^(part|book|teil|partie|parte)\\s+([ivxlcdm]+|\\d+|one|two|three|four|five|six|seven|eight|nine|ten)\\b.*");
    private static final Pattern CHAPTER = Pattern.compile(
            "(?i)^(chapter|kapitel|chapitre|cap[ií]tulo|capitolo|rozdzia[lł])\\s+.*|^\\d+[.:]?\\s+\\S.*");
    private static final Pattern APPENDIX = Pattern.compile(
            "(?i)^(appendix|appendices|annex|anhang|annexe|ap[eé]ndice|appendice)\\b.*");
    private static final Pattern NUMBER_PREFIX = Pattern.compile("^[\\divxlc]+[.:)]?\\s+");
    private static final List<String> FRONT = List.of("preface", "foreword", "prologue", "acknowledgements",
            "acknowledgments", "dedication", "introduction", "about this book", "how to use this book",
            "abbreviations", "vorwort", "einleitung", "avant-propos", "préface", "prefacio", "prefazione", "wstęp",
            "note to the reader");
    /** Publisher and author boilerplate: no evidence for an answer (see {@code SectionTree.Kind.PUBLISHER_MATTER}). */
    private static final List<String> PUBLISHER = List.of("copyright", "copyright and credits", "copyright information",
            "credits", "title page", "half title", "dedication", "colophon", "about the author", "about the authors",
            "about the reviewer", "about the reviewers", "about the technical reviewer", "about the technical reviewers",
            "about the contributors", "contributors", "other books you may enjoy", "you may also enjoy",
            "other books by", "also by", "more books from", "advertisement", "advertisements", "leave a review",
            "why subscribe", "packt is searching for authors like you", "get in touch", "feedback from our readers",
            "about the cover illustration", "impressum", "über den autor", "à propos de l'auteur");
    private static final List<String> CONTENTS = List.of("contents", "table of contents", "brief contents",
            "detailed contents", "list of figures", "list of tables", "list of illustrations", "inhalt",
            "inhaltsverzeichnis", "table des matières", "sommaire", "índice general", "indice generale");
    private static final List<String> INDEX = List.of("index", "subject index", "name index", "author index",
            "register", "sachregister", "index of names");
    private static final List<String> BIBLIOGRAPHY = List.of("bibliography", "references", "works cited",
            "further reading", "suggested reading", "selected bibliography", "literatur", "literaturverzeichnis",
            "bibliographie", "bibliografía", "bibliografia");
    private static final List<String> GLOSSARY = List.of("glossary", "glossar", "glossaire", "glosario", "glossario");
    private static final List<String> BACK = List.of("notes", "endnotes", "afterword", "epilogue", "postscript");

    private SectionKindHeuristic() {
    }

    static Kind kind(String title, int level) {
        String t = title == null ? "" : title.strip().toLowerCase(Locale.ROOT);
        String plain = NUMBER_PREFIX.matcher(t).replaceFirst("").replaceAll("[.:]+$", "").strip();
        if (APPENDIX.matcher(t).matches()) {
            return Kind.APPENDIX;
        }
        if (PART.matcher(t).matches() && level <= 2) {
            return Kind.PART;
        }
        if (level <= 2 && matches(plain, PUBLISHER)) {
            return Kind.PUBLISHER_MATTER;
        }
        if (level == 1) {
            if (matches(plain, CONTENTS)) {
                return Kind.CONTENTS;
            }
            if (matches(plain, INDEX)) {
                return Kind.INDEX;
            }
            if (matches(plain, BIBLIOGRAPHY)) {
                return Kind.BIBLIOGRAPHY;
            }
            if (matches(plain, GLOSSARY)) {
                return Kind.GLOSSARY;
            }
            if (matches(plain, BACK)) {
                return Kind.BACK_MATTER;
            }
            if (matches(plain, FRONT)) {
                return Kind.FRONT_MATTER;
            }
        }
        if (level > 1 && BIBLIOGRAPHY.contains(plain)) {
            // "Further reading" at the end of a chapter: the chapter's own list of references
            return Kind.BIBLIOGRAPHY;
        }
        return level <= 1 ? Kind.CHAPTER : Kind.SECTION;
    }

    private static boolean matches(String plain, List<String> words) {
        for (String word : words) {
            if (plain.equals(word) || plain.startsWith(word + " ") && plain.length() < word.length() + 20) {
                return true;
            }
        }
        return false;
    }

    /** Whether the title itself says what it is (a keyword or a form), as opposed to the level fallback. */
    static boolean recognised(String title, int level) {
        Kind kind = kind(title, level);
        return kind != Kind.CHAPTER && kind != Kind.SECTION
                || CHAPTER.matcher(title == null ? "" : title.strip()).matches();
    }
}
