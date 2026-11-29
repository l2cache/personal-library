package com.personallibrary.conversation.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import com.personallibrary.conversation.Comparison;
import com.personallibrary.conversation.Comparison.ItemCategory;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** The rule checks of a comparison: an item cites only its own author, and nothing is moved to another author. */
class CompareResultValidatorTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, String> OWNER = Map.of("P1", "A1", "P2", "A1", "P3", "A2", "P4", "A2");

    private static String item(String id, String text, String... labels) {
        return "{\"id\":\"" + id + "\",\"term\":null,\"text\":\"" + text + "\",\"labels\":["
                + String.join(",", java.util.Arrays.stream(labels).map(l -> "\"" + l + "\"").toList()) + "]}";
    }

    private static String result(String a1Positions, String a2Positions, String disagreements) {
        return "{\"topic\":\"t\",\"topicRelation\":\"SAME_TOPIC\",\"relationNote\":\"n\",\"authors\":["
                + "{\"author\":\"A1\",\"definitions\":[],\"assumptions\":[],\"limitations\":[],\"positions\":[" + a1Positions + "]},"
                + "{\"author\":\"A2\",\"definitions\":[],\"assumptions\":[],\"limitations\":[],\"positions\":[" + a2Positions + "]}],"
                + "\"disagreements\":[" + disagreements + "]}";
    }

    private static CompareResultValidator.Validated validate(String json) {
        return CompareResultValidator.validate(JSON, json, OWNER, new LinkedHashSet<>(List.of("A1", "A2")), 5);
    }

    @Test
    void aCitationOfAnotherAuthorIsRemovedAndTheItemKeepsItsOwn() {
        var v = validate(result(item("x", "Claim one.", "P1", "P3"), item("y", "Claim two.", "P3"), ""));

        assertThat(v.items().get("A1").get(ItemCategory.POSITION)).singleElement()
                .satisfies(i -> assertThat(i.labels()).containsExactly("P1"));
        assertThat(v.foreignRemoved()).isEqualTo(1);
    }

    @Test
    void anItemThatCitesOnlyAnotherAuthorIsDroppedAndNotMovedToThatAuthor() {
        var v = validate(result(item("x", "Claim one.", "P3", "P4"), item("y", "Claim two.", "P3"), ""));

        assertThat(v.items().get("A1").get(ItemCategory.POSITION)).isEmpty();
        assertThat(v.items().get("A2").get(ItemCategory.POSITION)).extracting(Comparison.ComparedItem::text).containsExactly("Claim two.");
        assertThat(v.dropped()).singleElement().satisfies(d -> {
            assertThat(d.reason()).isEqualTo(Comparison.ItemDropReason.NO_OWN_CITATION);
            assertThat(d.author()).isEqualTo("A1");
            assertThat(d.labels()).containsExactly("P3", "P4");
        });
        assertThat(v.foreignRemoved()).isEqualTo(2);
    }

    @Test
    void unknownLabelsLabelsInBracketsAndRepeatsAreHandled() {
        var v = validate(result(item("x", "Claim [P3] one.", "[p1]", "P9", "P1"), item("y", "Claim two.", "P3"), ""));

        var items = v.items().get("A1").get(ItemCategory.POSITION);
        assertThat(items).singleElement().satisfies(i -> {
            assertThat(i.labels()).containsExactly("P1");
            assertThat(i.text()).isEqualTo("Claim one.");
        });
        assertThat(v.foreignRemoved()).isEqualTo(1);
    }

    @Test
    void anUnknownAuthorAndAnEmptyTextAreInvalidAndAnItemBeyondTheLimitIsListed() {
        String many = String.join(",", java.util.stream.IntStream.rangeClosed(1, 7)
                .mapToObj(i -> item("m" + i, "Position number " + i + ".", "P1")).toList());
        var v = validate(result(many + "," + item("e", "  ", "P1"), "", ""));

        assertThat(v.items().get("A1").get(ItemCategory.POSITION)).hasSize(5);
        assertThat(v.overLimit()).isEqualTo(2);
        assertThat(v.dropped()).extracting(Comparison.ComparedDroppedItem::reason).containsOnly(Comparison.ItemDropReason.OVER_LIMIT,
                Comparison.ItemDropReason.INVALID);
        var other = CompareResultValidator.validate(JSON, result("", item("x", "Claim.", "P3"), "").replace("\"A2\"", "\"A7\""),
                OWNER, new LinkedHashSet<>(List.of("A1", "A2")), 5);
        assertThat(other.dropped()).singleElement().satisfies(d -> assertThat(d.reason()).isEqualTo(Comparison.ItemDropReason.INVALID));
    }

    @Test
    void aDisagreementJoinsTwoItemsOfTwoDifferentAuthors() {
        String d = "{\"topic\":\"t\",\"summary\":\"s\",\"left\":\"x\",\"right\":\"y\"},"
                + "{\"topic\":\"t\",\"summary\":\"s\",\"left\":\"x\",\"right\":\"x2\"},"
                + "{\"topic\":\"t\",\"summary\":\"s\",\"left\":\"x\",\"right\":\"nope\"}";
        var v = validate(result(item("x", "Claim one.", "P1") + "," + item("x2", "Claim three.", "P2"),
                item("y", "Claim two.", "P3"), d));

        assertThat(v.proposals()).singleElement().satisfies(p -> {
            assertThat(p.leftId()).isEqualTo("A1.p1");
            assertThat(p.rightId()).isEqualTo("A2.p1");
        });
        assertThat(v.malformedProposals()).isEqualTo(2);
    }

    @Test
    void aProposalThatNamesAnItemThatWasDroppedIsMalformed() {
        String d = "{\"topic\":\"t\",\"summary\":\"s\",\"left\":\"x\",\"right\":\"y\"}";
        var v = validate(result(item("x", "Claim one.", "P3"), item("y", "Claim two.", "P3"), d));

        assertThat(v.proposals()).isEmpty();
        assertThat(v.malformedProposals()).isEqualTo(1);
    }
}
