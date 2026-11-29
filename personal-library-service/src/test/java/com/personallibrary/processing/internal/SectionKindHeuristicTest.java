package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;


import com.personallibrary.processing.SectionTree.Kind;

import org.junit.jupiter.api.Test;

class SectionKindHeuristicTest {

    @Test
    void keywordsAndLevelsDecideWhenTheDecisionDoesNot() {
        assertThat(SectionKindHeuristic.kind("Index", 1)).isEqualTo(Kind.INDEX);
        assertThat(SectionKindHeuristic.kind("Bibliography", 1)).isEqualTo(Kind.BIBLIOGRAPHY);
        assertThat(SectionKindHeuristic.kind("References", 1)).isEqualTo(Kind.BIBLIOGRAPHY);
        assertThat(SectionKindHeuristic.kind("Glossary", 1)).isEqualTo(Kind.GLOSSARY);
        assertThat(SectionKindHeuristic.kind("Table of Contents", 1)).isEqualTo(Kind.CONTENTS);
        assertThat(SectionKindHeuristic.kind("Notes", 1)).isEqualTo(Kind.BACK_MATTER);
        assertThat(SectionKindHeuristic.kind("Preface", 1)).isEqualTo(Kind.FRONT_MATTER);
        assertThat(SectionKindHeuristic.kind("Acknowledgements", 1)).isEqualTo(Kind.FRONT_MATTER);
        assertThat(SectionKindHeuristic.kind("Appendix B: Tables", 1)).isEqualTo(Kind.APPENDIX);
        assertThat(SectionKindHeuristic.kind("Part II Language", 1)).isEqualTo(Kind.PART);
        assertThat(SectionKindHeuristic.kind("Chapter 3 Memory", 1)).isEqualTo(Kind.CHAPTER);
        assertThat(SectionKindHeuristic.kind("Memory and attention", 1)).isEqualTo(Kind.CHAPTER);
        assertThat(SectionKindHeuristic.kind("3.1 Short term memory", 2)).isEqualTo(Kind.SECTION);
        // a keyword only counts at the top level: a section called "Notes" in a chapter is a section
        assertThat(SectionKindHeuristic.kind("Notes", 2)).isEqualTo(Kind.SECTION);
        assertThat(SectionKindHeuristic.kind("Introduction", 2)).isEqualTo(Kind.SECTION);
    }

    @Test
    void publisherAndAuthorBoilerplateIsPublisherMatterAtTheTopTwoLevels() {
        assertThat(SectionKindHeuristic.kind("Other Books You May Enjoy", 1)).isEqualTo(Kind.PUBLISHER_MATTER);
        assertThat(SectionKindHeuristic.kind("Copyright and Credits", 1)).isEqualTo(Kind.PUBLISHER_MATTER);
        assertThat(SectionKindHeuristic.kind("About the Author", 2)).isEqualTo(Kind.PUBLISHER_MATTER);
        assertThat(SectionKindHeuristic.kind("Dedication", 1)).isEqualTo(Kind.PUBLISHER_MATTER);
        assertThat(SectionKindHeuristic.kind("About the reviewers", 1)).isEqualTo(Kind.PUBLISHER_MATTER);
        // deeper down a heading with such words is a section of the text
        assertThat(SectionKindHeuristic.kind("Credits", 3)).isEqualTo(Kind.SECTION);
        // the preface and acknowledgements stay front matter: they say something about the book
        assertThat(SectionKindHeuristic.kind("Preface", 1)).isEqualTo(Kind.FRONT_MATTER);
    }
}
