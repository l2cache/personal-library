package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.conversation.internal.ConversationStore;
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
        assertThat(comparison.outcome()).isEqualTo(Comparison.ComparisonOutcome.COMPARED);
        assertThat(comparison.authors()).hasSize(3);
        Map<Integer, Citation> citations = byOrdinal(asked);
        for (Comparison.ComparedVoice voice : comparison.authors()) {
            assertThat(voice.hasEvidence()).isTrue();
            assertThat(voice.definitions()).isNotEmpty();
            assertThat(citesOnlyOwnBooks(voice, citations)).as(voice.name()).isTrue();
            for (Comparison.ItemCategory category : Comparison.ItemCategory.values()) {
                voice.items(category).forEach(i -> assertThat(i.support()).isEqualTo(Comparison.ItemSupport.SUPPORTED));
            }
        }
        // only the passages of the selected books
        List<UUID> selected = List.of(builders, testing, roots);
        assertThat(citations.values()).allSatisfy(c -> assertThat(selected).contains(c.bookId()));
        // the strict check judged every item, and the text holds one marker per citation
        AnswerReport.Support support = answer.report().support();
        assertThat(support.status()).isEqualTo(AnswerReport.SupportStatus.CHECKED);
        assertThat(support.checkedSentences()).isEqualTo(comparison.checks().itemsChecked()).isPositive();
        comparison.authors().forEach(v -> assertThat(answer.content()).contains("### " + v.name()));
        assertThat(answer.content()).doesNotContain("Definitions", "Positions", "####");
        assertThat(answer.snapshot().promptVersions()).containsKeys("answer/compare", "knowledge/position-stance",
                "answer/claim-support", "answer/repair-comparison");
        assertThat(answer.intent()).isEqualTo(Intent.COMPARE);
        // the one accepted disagreement joins two different authors and keeps the citations of both sides
        assertThat(comparison.disagreements()).hasSize(1);
        Comparison.ComparedDisagreement d = comparison.disagreements().get(0);
        assertThat(d.left().author()).isNotEqualTo(d.right().author());
        assertThat(d.left().citations()).isNotEmpty();
        assertThat(d.right().citations()).isNotEmpty();
        assertThat(d.stance()).isEqualTo(Comparison.DisagreementStance.CONFLICTING);
    }

    @Test
    void booksOfTheSameAuthorAreOneVoice() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(builders, buildersTwo, testing));

        Asked asked = compare(scope, "");

        Comparison comparison = asked.answer().comparison();
        assertThat(comparison.authors()).hasSize(2);
        Comparison.ComparedVoice alice = comparison.authors().stream().filter(v -> v.name().contains("Alice")).findFirst()
                .orElseThrow();
        assertThat(alice.books()).extracting(Comparison.ComparedBook::id).contains(builders, buildersTwo);
        assertThat(citesOnlyOwnBooks(alice, byOrdinal(asked))).isTrue();
    }

    @Test
    void aCitationOfAnotherAuthorIsRemovedAndAnItemWithNothingOfItsOwnIsDropped() {
        Asked asked = compare(threeAuthors(), "CROSSCITE ONLYFOREIGN");

        Comparison comparison = asked.answer().comparison();
        assertThat(comparison.checks().foreignCitationsRemoved()).isGreaterThanOrEqualTo(2);
        assertThat(comparison.droppedItems()).extracting(Comparison.ComparedDroppedItem::reason)
                .contains(Comparison.ItemDropReason.NO_OWN_CITATION);
        assertThat(comparison.checks().itemsDropped()).isEqualTo(comparison.droppedItems().size());
        Map<Integer, Citation> citations = byOrdinal(asked);
        comparison.authors().forEach(v -> assertThat(citesOnlyOwnBooks(v, citations)).as(v.name()).isTrue());
        // the dropped item is neither in a column nor in the text
        assertThat(comparison.authors().stream().flatMap(v -> v.limitations().stream())
                .map(Comparison.ComparedItem::text)).noneMatch(t -> t.contains("only the other author's passage"));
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
        // a reader of the plain text is told too
        assertThat(kept.answer().content()).contains("(⚠ not supported by its passage) ");
        assertThat(kept.answer().unsupportedClaims().get(0).sentence()).contains("UNSUPPORTED");
        assertThat(k.authors().stream().flatMap(v -> v.positions().stream())
                .filter(i -> i.support() == Comparison.ItemSupport.UNSUPPORTED)).hasSize(1);
        // an unsupported item cannot carry a disagreement
        assertThat(k.disagreements()).isEmpty();
        assertThat(k.rejectedDisagreements()).extracting(Comparison.ComparedDisagreement::reason)
                .contains(Comparison.DisagreementRejectReason.SIDE_UNSUPPORTED);
    }

    @Test
    void theRepairCanRemoveAnItemAndAnUnusableRepairLeavesItFlagged() {
        Comparison removed = compare(threeAuthors(), "UNSUPPORTED REMOVEITEM").answer().comparison();
        assertThat(removed.droppedItems()).extracting(Comparison.ComparedDroppedItem::reason)
                .contains(Comparison.ItemDropReason.REMOVED_BY_REPAIR);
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
        assertThat(c.checks().claimCheck()).isEqualTo(Comparison.ComparisonCheckStatus.SKIPPED);
        assertThat(c.authors().stream().flatMap(v -> v.definitions().stream()))
                .allSatisfy(i -> assertThat(i.support()).isEqualTo(Comparison.ItemSupport.NOT_CHECKED));
        assertThat(c.checks().foreignCitationsRemoved()).isPositive();
        assertThat(answer.report().unsourced()).isEmpty();
    }

    @Test
    void authorsThatDoNotAddressTheSameTopicAreAFirstClassOutcome() {
        Comparison c = compare(threeAuthors(), "DIFFERENTTOPICS").answer().comparison();

        assertThat(c.topicRelation()).isEqualTo(Comparison.ComparisonTopicRelation.DIFFERENT_TOPICS);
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
        assertThat(c.outcome()).isEqualTo(Comparison.ComparisonOutcome.ONE_SIDED);
        assertThat(c.topicRelation()).isNull();
        assertThat(c.authors()).hasSize(2);
        assertThat(c.authors().get(0).hasEvidence()).isTrue();
        Comparison.ComparedVoice empty = c.authors().get(1);
        assertThat(empty.hasEvidence()).isFalse();
        assertThat(empty.books()).extracting(Comparison.ComparedBook::id).containsExactly(garden);
        assertThat(c.disagreements()).isEmpty();
        assertThat(c.checks().stanceCheck()).isEqualTo(Comparison.ComparisonCheckStatus.SKIPPED);
        assertThat(asked.answer().content()).contains("### " + empty.name()).contains("—");
    }

    @Test
    void whenNoAuthorHasPassagesNothingIsGenerated() {
        SourceScope scope = new SourceScope.SelectedBooks(List.of(garden, testing));

        Asked asked = compare(scope, GroundingMode.STRICT_LIBRARY, "xylophone quasar");

        Message answer = asked.answer();
        assertThat(answer.status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(answer.comparison().outcome()).isEqualTo(Comparison.ComparisonOutcome.NOTHING_FOUND);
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
    void anAnswerThatNamesNoAuthorOfTheComparisonFailsHonestlyInsteadOfShowingAnEmptyComparison() {
        // the schema of the request lists the keys of the authors: a name, as the real model once wrote, does not satisfy it
        for (String keyword : List.of("AUTHORNAMES", "BADAUTHOR")) {
            Asked asked = compare(threeAuthors(), keyword);

            Message failed = asked.answer();
            assertThat(failed.status()).as(keyword).isEqualTo(Message.Status.FAILED);
            assertThat(failed.errorCode()).isEqualTo("COMPARISON_INVALID");
            assertThat(failed.comparison()).isNull();
        }
    }

    @Test
    void theSchemaOfTheRequestListsTheKeysOfTheAuthors() {
        Asked asked = compare(threeAuthors(), "");

        var calls = jdbc.queryForList("""
                SELECT request->'outputSchema'->'properties'->'authors'->'items'->'properties'->'author' AS author
                FROM llm_call WHERE prompt_id = 'answer/compare' AND message_id = ?""", asked.answer().id());
        assertThat(calls).hasSize(1);
        String author = String.valueOf(calls.get(0).get("author"));
        assertThat(author).contains("\"enum\"").contains("A1").contains("A2").contains("A3").doesNotContain("x-enum-from");
    }

    @Test
    void anAuthorHoldsAtMostFiveItemsPerCategory() {
        Comparison c = compare(threeAuthors(), "OVERLIMIT").answer().comparison();

        assertThat(c.authors().get(0).definitions()).hasSize(CompareLimits.MAX_ITEMS);
        assertThat(c.checks().itemsOverLimit()).isEqualTo(3);
        assertThat(c.droppedItems()).filteredOn(d -> d.reason() == Comparison.ItemDropReason.OVER_LIMIT).hasSize(3);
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

    @Test
    void anAuthorWhoseStatementsAllWereDroppedIsNotASideAndTheComparisonSaysSo() {
        SourceScope two = new SourceScope.SelectedBooks(List.of(builders, testing));

        Asked asked = compare(two, "NOSTATEMENTS");

        Comparison c = asked.answer().comparison();
        assertThat(c.outcome()).isEqualTo(Comparison.ComparisonOutcome.INCOMPLETE);
        assertThat(c.topicRelation()).isNull();
        Comparison.ComparedVoice silent = c.authors().get(1);
        assertThat(silent.hasEvidence()).isTrue();
        assertThat(silent.hasItems()).isFalse();
        assertThat(c.droppedItems()).filteredOn(d -> d.author().equals(silent.key())).isNotEmpty()
                .allSatisfy(d -> assertThat(d.reason()).isEqualTo(Comparison.ItemDropReason.NO_OWN_CITATION));
        assertThat(c.disagreements()).isEmpty();
        assertThat(c.checks().stanceCheck()).isEqualTo(Comparison.ComparisonCheckStatus.SKIPPED);
        assertThat(asked.answer().content()).contains("No comparison could be made");
        // with a third author who does have statements the other two are still compared
        Comparison three = compare(threeAuthors(), "NOSTATEMENTS").answer().comparison();
        assertThat(three.outcome()).isEqualTo(Comparison.ComparisonOutcome.COMPARED);
        assertThat(three.authors().stream().filter(Comparison.ComparedVoice::hasItems)).hasSize(2);
    }

    @Test
    void theStoredTextHoldsStatementsNotBoilerplateSoThatSearchAndFollowUpsReadWell() {
        Asked first = compare(threeAuthors(), "UNSUPPORTED KEEPME");
        UUID conversation = first.answer().conversationId();

        // the list of conversations, searched for words of a statement, shows the statement
        var found = store.list(10, "Alice Author", ConversationStore.Order.RECENT);
        assertThat(found).filteredOn(s -> s.id().equals(conversation)).singleElement().satisfies(s -> {
            assertThat(s.snippet()).contains("Alice Author");
            assertThat(s.snippet()).doesNotContain("[P", "Definitions", "Positions", "####");
        });
        var statement = store.list(10, "holds that", ConversationStore.Order.RECENT);
        assertThat(statement).filteredOn(s -> s.id().equals(conversation)).singleElement()
                .satisfies(s -> assertThat(s.snippet()).contains("holds that").doesNotContain("[P"));

        // a follow-up question sees the answer without live citation labels
        Asked follow = ask(conversation, QUESTION + " and what else", Intent.ANSWER, null, false);
        String user = jdbc.queryForObject("SELECT request->>'user' FROM llm_call WHERE message_id = ?"
                + " AND prompt_id = 'answer/answer'", String.class, follow.answer().id());
        String earlier = user.substring(0, user.indexOf("Passages:")); // the earlier turns come before the new passages
        assertThat(earlier).contains("Earlier in this conversation (your answer)", "holds that")
                .doesNotContain("[P1]", "[P2]", "[P3]");
    }

    @Test
    void aStoredComparisonThatCannotBeReadIsReportedAndTheTextStays() {
        Asked asked = compare(threeAuthors(), "");
        UUID id = asked.answer().id();
        assertThat(store.findMessage(id).orElseThrow().comparisonProblem()).isNull();

        jdbc.update("UPDATE message SET structured = CAST(? AS jsonb) WHERE id = ?", "{\"version\":\"not a number\"}", id);

        Message reread = store.findMessage(id).orElseThrow();
        assertThat(reread.comparison()).isNull();
        assertThat(reread.comparisonProblem()).isEqualTo(Message.COMPARISON_UNREADABLE);
        assertThat(reread.content()).isNotBlank();
        var shown = conversations.detail(asked.answer().conversationId()).messages().stream()
                .filter(m -> m.message().id().equals(id)).findFirst().orElseThrow();
        assertThat(shown.message().comparisonProblem()).isEqualTo(Message.COMPARISON_UNREADABLE);
        assertThat(shown.citations()).isNotEmpty();
    }

    @Test
    void theStanceDecisionIsLoggedWithItsOwnPurposeAfterTheGenerationCall() {
        Asked asked = compare(threeAuthors(), "");

        var rows = jdbc.queryForList("""
                SELECT s.purpose, s.role, p.prompt_id AS parent_prompt FROM llm_call s
                JOIN llm_call p ON p.id = s.parent_call_id
                WHERE s.message_id = ? AND s.prompt_id = 'knowledge/position-stance'""", asked.answer().id());
        assertThat(rows).singleElement().satisfies(row -> {
            assertThat(row.get("purpose")).isEqualTo("answer.stance");
            assertThat(row.get("parent_prompt")).isEqualTo("answer/compare");
        });
    }

    @Test
    void inLibraryFirstAndGeneralModeAnItemStillCitesItsOwnAuthorsPassagesAndNothingIsCheckedByModel() {
        for (GroundingMode mode : new GroundingMode[] {GroundingMode.LIBRARY_FIRST, GroundingMode.GENERAL}) {
            Asked asked = compare(threeAuthors(), mode, QUESTION + " CROSSCITE");

            Comparison c = asked.answer().comparison();
            assertThat(c.checks().claimCheck()).as(mode.name()).isEqualTo(Comparison.ComparisonCheckStatus.SKIPPED);
            assertThat(c.checks().foreignCitationsRemoved()).as(mode.name()).isPositive();
            Map<Integer, Citation> citations = byOrdinal(asked);
            c.authors().forEach(v -> assertThat(citesOnlyOwnBooks(v, citations)).as(v.name()).isTrue());
            // the stance decision runs on the statements that were not claim-checked
            assertThat(c.checks().stanceCheck()).as(mode.name()).isEqualTo(Comparison.ComparisonCheckStatus.DONE);
            assertThat(c.authors().stream().flatMap(v -> v.positions().stream())).as(mode.name())
                    .allSatisfy(i -> assertThat(i.support()).isEqualTo(Comparison.ItemSupport.NOT_CHECKED));
        }
    }

    /** The limit of items per category and author, as the validator holds it. */
    private static final class CompareLimits {
        static final int MAX_ITEMS = 5;
    }
}
