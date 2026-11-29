package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.retrieval.SourceScope;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

/** A COMPARE question: per-author items that cite their own author, the checks, the bounds and the stored result. */
class CompareIT extends AbstractCompareIT {

    @Test
    void threeAuthorsInStrictModeCiteOnlyTheirOwnBooksAndTheResultIsStored() {
        Asked asked = compare(threeAuthors(), "");

        Message answer = asked.answer();
        assertThat(answer.status()).isEqualTo(Message.Status.COMPLETE);
        Comparison comparison = store.findMessage(answer.id()).orElseThrow().comparison();
        assertThat(comparison).isNotNull();
        assertThat(comparison.outcome()).isEqualTo(Comparison.Outcome.COMPARED);
        assertThat(comparison.authors()).hasSize(3);
        Map<Integer, Citation> citations = byOrdinal(asked);
        for (Comparison.Voice voice : comparison.authors()) {
            assertThat(voice.hasEvidence()).isTrue();
            assertThat(voice.definitions()).isNotEmpty();
            assertThat(citesOnlyOwnBooks(voice, citations)).as(voice.name()).isTrue();
            for (Comparison.Category category : Comparison.Category.values()) {
                voice.items(category).forEach(i -> assertThat(i.support()).isEqualTo(Comparison.Support.SUPPORTED));
            }
        }
        // only the passages of the selected books
        List<UUID> selected = List.of(builders, testing, roots);
        assertThat(citations.values()).allSatisfy(c -> assertThat(selected).contains(c.bookId()));
        // the strict check judged every item, and the text holds one marker per citation
        AnswerReport.Support support = answer.report().support();
        assertThat(support.status()).isEqualTo(AnswerReport.SupportStatus.CHECKED);
        assertThat(support.checkedSentences()).isEqualTo(comparison.checks().itemsChecked()).isPositive();
        assertThat(answer.content()).contains("### ").contains("#### Definitions");
        assertThat(answer.snapshot().promptVersions()).containsKeys("answer/compare", "knowledge/position-stance",
                "answer/claim-support", "answer/repair-comparison");
        assertThat(answer.intent()).isEqualTo(Intent.COMPARE);
        // the one accepted disagreement joins two different authors and keeps the citations of both sides
        assertThat(comparison.disagreements()).hasSize(1);
        Comparison.ProposedDisagreement d = comparison.disagreements().get(0);
        assertThat(d.left().author()).isNotEqualTo(d.right().author());
        assertThat(d.left().citations()).isNotEmpty();
        assertThat(d.right().citations()).isNotEmpty();
        assertThat(d.stance()).isEqualTo(Comparison.Stance.CONFLICTING);
    }

    @Test
    void booksOfTheSameAuthorAreOneVoice() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(builders, buildersTwo, testing));

        Asked asked = compare(scope, "");

        Comparison comparison = asked.answer().comparison();
        assertThat(comparison.authors()).hasSize(2);
        Comparison.Voice alice = comparison.authors().stream().filter(v -> v.name().contains("Alice")).findFirst()
                .orElseThrow();
        assertThat(alice.books()).extracting(Comparison.ComparedBook::id).contains(builders, buildersTwo);
        assertThat(citesOnlyOwnBooks(alice, byOrdinal(asked))).isTrue();
    }

    @Test
    void aCitationOfAnotherAuthorIsRemovedAndAnItemWithNothingOfItsOwnIsDropped() {
        Asked asked = compare(threeAuthors(), "CROSSCITE ONLYFOREIGN");

        Comparison comparison = asked.answer().comparison();
        assertThat(comparison.checks().foreignCitationsRemoved()).isGreaterThanOrEqualTo(2);
        assertThat(comparison.droppedItems()).extracting(Comparison.DroppedItem::reason)
                .contains(Comparison.DropReason.NO_OWN_CITATION);
        assertThat(comparison.checks().itemsDropped()).isEqualTo(comparison.droppedItems().size());
        Map<Integer, Citation> citations = byOrdinal(asked);
        comparison.authors().forEach(v -> assertThat(citesOnlyOwnBooks(v, citations)).as(v.name()).isTrue());
        // the dropped item is neither in a column nor in the text
        assertThat(comparison.authors().stream().flatMap(v -> v.limitations().stream())
                .map(Comparison.Item::text)).noneMatch(t -> t.contains("only the other author's passage"));
    }

    @Test
    void aBadItemIsRepairedWhileAnotherThatTheRepairKeepsStaysVisibleAsUnsupported() {
        Asked repaired = compare(threeAuthors(), "UNSUPPORTED");
        Comparison c = repaired.answer().comparison();
        assertThat(c.checks().itemsFlaggedFirst()).isEqualTo(1);
        assertThat(c.checks().repaired()).isTrue();
        assertThat(c.checks().itemsUnsupported()).isZero();
        assertThat(repaired.answer().unsupportedClaims()).isEmpty();
        assertThat(repaired.answer().report().support().repaired()).isTrue();

        Asked kept = compare(threeAuthors(), "UNSUPPORTED KEEPME");
        Comparison k = kept.answer().comparison();
        assertThat(k.checks().itemsUnsupported()).isEqualTo(1);
        assertThat(kept.answer().unsupportedClaims()).hasSize(1);
        assertThat(kept.answer().unsupportedClaims().get(0).sentence()).contains("UNSUPPORTED");
        assertThat(k.authors().stream().flatMap(v -> v.positions().stream())
                .filter(i -> i.support() == Comparison.Support.UNSUPPORTED)).hasSize(1);
        // an unsupported item cannot carry a disagreement
        assertThat(k.disagreements()).isEmpty();
        assertThat(k.rejectedDisagreements()).extracting(Comparison.ProposedDisagreement::reason)
                .contains(Comparison.RejectReason.SIDE_UNSUPPORTED);
    }

    @Test
    void theRepairCanRemoveAnItemAndAnUnusableRepairLeavesItFlagged() {
        Comparison removed = compare(threeAuthors(), "UNSUPPORTED REMOVEITEM").answer().comparison();
        assertThat(removed.droppedItems()).extracting(Comparison.DroppedItem::reason)
                .contains(Comparison.DropReason.REMOVED_BY_REPAIR);
        assertThat(removed.checks().itemsUnsupported()).isZero();

        Asked failed = compare(threeAuthors(), "UNSUPPORTED REPAIRFAIL");
        assertThat(failed.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(failed.answer().report().support().status()).isEqualTo(AnswerReport.SupportStatus.UNAVAILABLE);
        assertThat(failed.answer().comparison().checks().itemsUnsupported()).isEqualTo(1);

        // a label that no passage has is not kept from a repair either
        Asked foreign = compare(threeAuthors(), "UNSUPPORTED REPAIRBAD");
        assertThat(foreign.answer().comparison().authors().stream().flatMap(v -> v.positions().stream())
                .flatMap(i -> i.labels().stream())).doesNotContain("P99");
    }

    @Test
    void outsideStrictModeNothingIsCheckedByModelButTheRulesStillApply() {
        Asked asked = compare(threeAuthors(), GroundingMode.LIBRARY_FIRST, QUESTION + " CROSSCITE");

        Message answer = asked.answer();
        assertThat(answer.report().support()).isNull();
        Comparison c = answer.comparison();
        assertThat(c.checks().claimCheck()).isEqualTo(Comparison.CheckStatus.SKIPPED);
        assertThat(c.authors().stream().flatMap(v -> v.definitions().stream()))
                .allSatisfy(i -> assertThat(i.support()).isEqualTo(Comparison.Support.NOT_CHECKED));
        assertThat(c.checks().foreignCitationsRemoved()).isPositive();
        assertThat(answer.report().unsourced()).isEmpty();
    }

    @Test
    void authorsThatDoNotAddressTheSameTopicAreAFirstClassOutcome() {
        Comparison c = compare(threeAuthors(), "DIFFERENTTOPICS").answer().comparison();

        assertThat(c.topicRelation()).isEqualTo(Comparison.TopicRelation.DIFFERENT_TOPICS);
        assertThat(c.relationNote()).contains("different subjects");
        assertThat(c.disagreements()).isEmpty();
        assertThat(c.rejectedDisagreements()).isEmpty();
        assertThat(c.authors()).allSatisfy(v -> assertThat(v.definitions()).isNotEmpty());
    }

    @Test
    void whenOnlyOneAuthorHasPassagesTheOtherIsAnEmptyColumnNotAnEmptyTable() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(builders, garden));

        Asked asked = compare(scope, "");

        Comparison c = asked.answer().comparison();
        assertThat(c.outcome()).isEqualTo(Comparison.Outcome.ONE_SIDED);
        assertThat(c.topicRelation()).isNull();
        assertThat(c.authors()).hasSize(2);
        assertThat(c.authors().get(0).hasEvidence()).isTrue();
        Comparison.Voice empty = c.authors().get(1);
        assertThat(empty.hasEvidence()).isFalse();
        assertThat(empty.books()).extracting(Comparison.ComparedBook::id).containsExactly(garden);
        assertThat(c.disagreements()).isEmpty();
        assertThat(c.checks().stanceCheck()).isEqualTo(Comparison.CheckStatus.SKIPPED);
        assertThat(asked.answer().content()).contains("No relevant passage was found in the books of this author");
    }

    @Test
    void whenNoAuthorHasPassagesNothingIsGenerated() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(garden, testing));

        Asked asked = compare(scope, GroundingMode.STRICT_LIBRARY, "xylophone quasar");

        Message answer = asked.answer();
        assertThat(answer.status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(answer.comparison().outcome()).isEqualTo(Comparison.Outcome.NOTHING_FOUND);
        assertThat(answer.content()).contains("nothing to compare");
        assertThat(answer.snapshot().answer()).isNull();
        assertThat(answer.report().support().status()).isEqualTo(AnswerReport.SupportStatus.SKIPPED);
    }

    @Test
    void anAnswerThatIsNotValidJsonIsAskedForOnceMoreAndThenFailsHonestly() {
        Asked once = compare(threeAuthors(), "BADJSONONCE");
        assertThat(once.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(once.answer().comparison().authors()).isNotEmpty();

        Asked cut = compare(threeAuthors(), "TRUNCATE");
        assertThat(cut.answer().status()).isEqualTo(Message.Status.COMPLETE);

        Asked never = compare(threeAuthors(), "BADJSON");
        Message failed = never.answer();
        assertThat(failed.status()).isEqualTo(Message.Status.FAILED);
        assertThat(failed.errorCode()).isEqualTo("COMPARISON_INVALID");
        assertThat(failed.comparison()).as("no half-rendered table").isNull();
        assertThat(failed.content()).isEmpty();
    }

    @Test
    void anAuthorHoldsAtMostFiveItemsPerCategory() {
        Comparison c = compare(threeAuthors(), "OVERLIMIT").answer().comparison();

        assertThat(c.authors().get(0).definitions()).hasSize(CompareLimits.MAX_ITEMS);
        assertThat(c.checks().itemsOverLimit()).isEqualTo(3);
        assertThat(c.droppedItems()).filteredOn(d -> d.reason() == Comparison.DropReason.OVER_LIMIT).hasSize(3);
    }

    @Test
    void aComparisonNeedsTwoAuthorsInTheScope() {
        Conversation oneBook = fixture.conversation(ConversationFixture.settings(new SourceScope.OneBook(builders),
                GroundingMode.STRICT_LIBRARY));
        assertThatThrownBy(() -> ask(oneBook.id(), QUESTION, Intent.COMPARE, null, false))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.code()).isEqualTo("INTENT_SCOPE_UNSUPPORTED"));
        Conversation sameAuthor = fixture.conversation(ConversationFixture.settings(
                new SourceScope.SelectedBooks(List.of(builders, buildersTwo)), GroundingMode.STRICT_LIBRARY));
        assertThatThrownBy(() -> ask(sameAuthor.id(), QUESTION, Intent.COMPARE, null, false))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.code()).isEqualTo("INTENT_SCOPE_UNSUPPORTED");
                    assertThat(e.getMessage()).contains("two different authors");
                });
        assertThat(store.messages(oneBook.id())).isEmpty();
        assertThat(store.messages(sameAuthor.id())).isEmpty();
    }

    @Test
    void theRepliesFollowTheLanguageOfTheQuestion() {
        Asked asked = compare(threeAuthors(), GroundingMode.STRICT_LIBRARY,
                "Wie die aggregate root guards die consistency boundary und das ist es, wir uns sie zu");

        assertThat(asked.answer().comparison().relationNote()).contains("German");
    }

    @Test
    void theComparisonStaysWithItsAnswerWhenTheQuestionIsAskedAgainAsAnAnswer() {
        Asked first = compare(threeAuthors(), "");
        Comparison before = first.answer().comparison();

        Asked again = fixture.regenerate(first.answer().id(), new RegenerateOverride(null, null, null, null, null,
                Intent.ANSWER, null));

        assertThat(again.answer().intent()).isEqualTo(Intent.ANSWER);
        assertThat(again.answer().comparison()).isNull();
        assertThat(again.answer().parentId()).isEqualTo(first.answer().parentId());
        assertThat(store.findMessage(first.answer().id()).orElseThrow().comparison()).isEqualTo(before);
        // and it can be compared again from an answer
        Asked back = fixture.regenerate(again.answer().id(), new RegenerateOverride(null, null, null, null, null,
                Intent.COMPARE, null));
        assertThat(back.answer().comparison()).isNotNull();
        // reopening gives the comparison and the citations of that version
        var detail = conversations.detail(first.answer().conversationId());
        var shown = detail.messages().stream().filter(m -> m.message().id().equals(first.answer().id())).findFirst()
                .orElseThrow();
        assertThat(shown.message().comparison()).isEqualTo(before);
        assertThat(shown.citations()).hasSize(first.done().citations().size());
    }

    /** The limit of items per category and author, as the validator holds it. */
    private static final class CompareLimits {
        static final int MAX_ITEMS = 5;
    }
}
