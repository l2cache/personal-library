package com.personallibrary.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The works an author refers to are found in the library: a reference of book B to book A is resolved and points back to
 * the page where B mentions it; a work that is not in the library, or that the decision does not find among the
 * candidates, stays unresolved; a book that arrives later is found by the references of the earlier ones.
 */
class ReferenceResolutionIT extends AbstractKnowledgeIT {

    private static String mention(String title, String author) {
        return " and now see \"" + title + "\" by " + author + " (2003). ";
    }

    private JsonNode references(UUID book) throws Exception {
        return json.readTree(mvc.perform(get("/api/books/" + book + "/references")).andReturn().getResponse()
                .getContentAsString());
    }

    private JsonNode reference(UUID book, String title) throws Exception {
        for (JsonNode r : references(book).at("/references")) {
            if (r.at("/title").asString().equals(title)) {
                return r;
            }
        }
        throw new AssertionError("No reference " + title);
    }

    @Test
    void aReferenceToAnOwnedBookIsResolvedAndPointsBackToTheMentionAndAnUnknownWorkStaysUnresolved() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String titleA = "Garden Patterns Compendium " + suffix;
        UUID a = book(titleA, null, chapter("Soil", prose(900, "gardening")));
        UUID b = book("Citing Book " + suffix, null,
                chapter("First", prose(900, "reading"), prose(300, "reading") + mention(titleA, "Test Author")
                        + prose(300, "reading") + mention("Quantum Bakery Almanac", "Nobody Special")));

        engine.runUntilIdle();

        assertThat(stageStatus(b, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        JsonNode resolved = reference(b, titleA);
        assertThat(resolved.at("/resolution").asString()).isEqualTo("RESOLVED");
        assertThat(resolved.at("/resolvedBook/id").asString()).isEqualTo(a.toString());
        assertThat(resolved.at("/mentions").size()).isEqualTo(1);
        JsonNode mention = resolved.at("/mentions/0");
        assertThat(mention.at("/exact").asBoolean()).isTrue();
        // the chunk is the second of the book, so the seeded page is 1 + 1 / 3; the span is the quoted words inside it
        assertThat(mention.at("/pdfPage").asInt()).isEqualTo(1);
        assertThat(mention.at("/quote").asString()).startsWith("see \"" + titleA + "\"");
        String path = mention.at("/readerPath").asString();
        assertThat(path).startsWith("/books/" + b + "/read?page=1&hl=").contains("&gen=1");
        long[] span = java.util.Arrays.stream(path.substring(path.indexOf("hl=") + 3, path.indexOf("&gen"))
                .split("-")).mapToLong(Long::parseLong).toArray();
        String text = jdbc.queryForObject("SELECT text FROM chunk WHERE book_id = ? AND ordinal = 1", String.class, b);
        long coreStart = jdbc.queryForObject("SELECT core_start FROM chunk WHERE book_id = ? AND ordinal = 1",
                Long.class, b);
        assertThat(text.substring((int) (span[0] - coreStart), (int) (span[1] - coreStart))).startsWith("see \""
                + titleA);
        // a work with no book of that title is not in the library, and no question is asked for it
        assertThat(reference(b, "Quantum Bakery Almanac").at("/resolution").asString()).isEqualTo("NONE");
        assertThat(reference(b, "Quantum Bakery Almanac").at("/resolvedBook").isNull()).isTrue();
        assertThat(knowledge.referenceQuestions.get()).isEqualTo(1);

        // the cited book knows who cites it, with the place
        JsonNode cited = json.readTree(mvc.perform(get("/api/books/" + a + "/cited-by")).andReturn().getResponse()
                .getContentAsString());
        assertThat(cited.at("/citedBy").size()).isEqualTo(1);
        assertThat(cited.at("/citedBy/0/citingBook/id").asString()).isEqualTo(b.toString());
        assertThat(cited.at("/citedBy/0/mentions/0/readerPath").asString()).isEqualTo(path);
    }

    @Test
    void aReferenceTheDecisionDoesNotFindAmongTheCandidatesIsNoneAndIsNotAskedAgain() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String similar = "Orchard Methods Reference " + suffix;
        book(similar, null, chapter("Trees", prose(900, "orchards")));
        UUID citing = book("Citing Orchard " + suffix, null, chapter("First", prose(900, "reading")
                + mention(similar, "Someone")));
        knowledge.unresolved.add(Concepts.normalize(similar));

        engine.runUntilIdle();

        assertThat(reference(citing, similar).at("/resolution").asString()).isEqualTo("NONE");
        assertThat(knowledge.referenceQuestions.get()).isEqualTo(1);

        start(citing);
        engine.runUntilIdle();

        assertThat(knowledge.referenceQuestions.get()).as("the candidates are the same: nothing is asked").isEqualTo(1);
        assertThat(reference(citing, similar).at("/resolution").asString()).isEqualTo("NONE");
    }

    @Test
    void aBookThatArrivesLaterIsFoundByTheReferencesOfTheEarlierOnes() throws Exception {
        String suffix = Long.toString(System.nanoTime());
        String titleA = "Late Arrival Handbook " + suffix;
        UUID citing = book("Early Citing " + suffix, null, chapter("First", prose(900, "reading")
                + mention(titleA, "Someone")));
        engine.runUntilIdle();
        assertThat(reference(citing, titleA).at("/resolution").asString()).isEqualTo("NONE");

        UUID late = book(titleA, null, chapter("Soil", prose(900, "gardening")));
        engine.runUntilIdle();

        assertThat(stageStatus(late, "LINK_KNOWLEDGE")).isEqualTo("DONE");
        assertThat(reference(citing, titleA).at("/resolution").asString()).isEqualTo("RESOLVED");
        assertThat(reference(citing, titleA).at("/resolvedBook/id").asString()).isEqualTo(late.toString());
        assertThat(stageSummary(late, "LINK_KNOWLEDGE")).contains("1 references of other books now resolved");
    }
}
