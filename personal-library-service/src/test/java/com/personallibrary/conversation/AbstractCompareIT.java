package com.personallibrary.conversation;

import static com.personallibrary.retrieval.RetrievalLibrary.sec;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.processing.SectionTree.Kind;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.BeforeAll;

/**
 * Books for the comparison tests, next to the two of {@link AbstractIntentIT}: "Testing" by Carol Tester and "Roots" by
 * Dave Developer, both about the aggregate root (three chapters of one passage each, so a passage is one chunk), and
 * "Builders Two" by the same author as "Builders" (Alice Author), which makes the two one author.
 */
abstract class AbstractCompareIT extends AbstractIntentIT {

    UUID testing;
    UUID roots;
    UUID buildersTwo;

    static final String QUESTION = "aggregate root guards consistency boundary";

    @BeforeAll
    void seedAuthors() throws Exception {
        String u = String.valueOf(System.nanoTime());
        testing = fixture.library.upload("Testing " + u, List.of("Carol Tester"), List.of());
        roots = fixture.library.upload("Roots " + u, List.of("Dave Developer"), List.of());
        buildersTwo = fixture.library.upload("Builders Two " + u, List.of("alice  AUTHOR"), List.of());
        fixture.seeder.seed(testing, 1, false, true, List.of(
                sec("Chapter 1 Tests", Kind.CHAPTER, -1, "The aggregate root guards the consistency boundary and is tested through its public methods only, so"
                        + " its invariants are exercised the way callers use them."),
                sec("Chapter 2 Doubles", Kind.CHAPTER, -1, "A test assumes that the aggregate root guards invariants: it builds the root"
                        + " in a valid state and then tries to break the consistency boundary."),
                sec("Chapter 3 Costs", Kind.CHAPTER, -1, "Tests of the aggregate root become slow when the boundary is large, which"
                        + " limits how much consistency one root guards.")));
        fixture.seeder.seed(roots, 1, false, true, List.of(
                sec("Chapter 1 Boundaries", Kind.CHAPTER, -1, "A boundary of consistency is drawn around the aggregate root, which"
                        + " guards its invariants; nothing outside may change the objects inside."),
                sec("Chapter 2 Eventual", Kind.CHAPTER, -1, "The aggregate root guards invariants inside one aggregate only: consistency"
                        + " between roots is eventual and the boundary stays small."),
                sec("Chapter 3 Limits", Kind.CHAPTER, -1, "A limit of the aggregate root is that it guards a large consistency boundary, which blocks"
                        + " concurrent changes of its invariants.")));
        fixture.seeder.seed(buildersTwo, 1, false, true, List.of(
                sec("Chapter 1 More", Kind.CHAPTER, -1, "The aggregate root guards the consistency boundary of repositories and their"
                        + " invariants as well.")));
    }

    /** Three authors: Alice Author (Builders), Carol Tester (Testing) and Dave Developer (Roots). */
    SourceScope threeAuthors() {
        return new SourceScope.SelectedBooks(List.of(builders, testing, roots));
    }

    Asked compare(SourceScope scope, GroundingMode mode, String question) {
        Conversation c = fixture.conversation(ConversationFixture.settings(scope, mode));
        return ask(c.id(), question, Intent.COMPARE, null, false);
    }

    Asked compare(SourceScope scope, String extraWords) {
        return compare(scope, GroundingMode.STRICT_LIBRARY, QUESTION + " " + extraWords);
    }

    /** The citations of the answer by ordinal. */
    Map<Integer, Citation> byOrdinal(Asked asked) {
        return asked.done().citations().stream().collect(Collectors.toMap(Citation::ordinal, c -> c));
    }

    /** Every citation an item of the voice names is of one of the voice's books. */
    boolean citesOnlyOwnBooks(Comparison.ComparedVoice voice, Map<Integer, Citation> citations) {
        List<UUID> own = voice.books().stream().map(Comparison.ComparedBook::id).toList();
        for (Comparison.ItemCategory category : Comparison.ItemCategory.values()) {
            for (Comparison.ComparedItem item : voice.items(category)) {
                if (item.citations().isEmpty()) {
                    return false;
                }
                for (int ordinal : item.citations()) {
                    if (!own.contains(citations.get(ordinal).bookId())) {
                        return false;
                    }
                }
            }
        }
        return true;
    }
}
