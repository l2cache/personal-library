package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import com.personallibrary.conversation.ConversationFixture.Asked;

import org.junit.jupiter.api.Test;

/** A proposed disagreement stays only when the stance decision accepts it as conflicting; the rest is listed with why. */
class DisagreementVerificationIT extends AbstractCompareIT {

    @Test
    void aConflictingPairStaysInTheDisagreements() {
        Comparison c = compare(threeAuthors(), "").answer().comparison();

        assertThat(c.disagreements()).hasSize(1);
        assertThat(c.rejectedDisagreements()).isEmpty();
        assertThat(c.checks().disagreementsProposed()).isEqualTo(1);
        assertThat(c.checks().stanceCheck()).isEqualTo(Comparison.ComparisonCheckStatus.DONE);
        assertThat(c.disagreements().get(0).confidence()).isGreaterThanOrEqualTo(0.6);
    }

    @Test
    void aPairThatTheDecisionCallsAgreeingMovesToTheRejectedList() {
        Comparison c = compare(threeAuthors(), "AGREEING").answer().comparison();

        assertThat(c.disagreements()).isEmpty();
        assertThat(c.rejectedDisagreements()).hasSize(1);
        Comparison.ComparedDisagreement rejected = c.rejectedDisagreements().get(0);
        assertThat(rejected.stance()).isEqualTo(Comparison.DisagreementStance.AGREEING);
        assertThat(rejected.reason()).isEqualTo(Comparison.DisagreementRejectReason.OTHER_STANCE);
        assertThat(rejected.left().citations()).isNotEmpty();
        assertThat(rejected.right().citations()).isNotEmpty();
    }

    @Test
    void anAlternativeAndAnUnrelatedPairAreRejectedToo() {
        for (String word : new String[] {"ALTERNATIVE", "UNRELATED"}) {
            Comparison c = compare(threeAuthors(), word).answer().comparison();
            assertThat(c.disagreements()).as(word).isEmpty();
            assertThat(c.rejectedDisagreements().get(0).stance()).as(word)
                    .isEqualTo(Comparison.DisagreementStance.valueOf(word));
        }
    }

    @Test
    void aConflictThatTheDecisionIsNotSureOfIsNotAccepted() {
        Comparison c = compare(threeAuthors(), "UNSURE").answer().comparison();

        assertThat(c.disagreements()).isEmpty();
        Comparison.ComparedDisagreement rejected = c.rejectedDisagreements().get(0);
        assertThat(rejected.stance()).isEqualTo(Comparison.DisagreementStance.CONFLICTING);
        assertThat(rejected.reason()).isEqualTo(Comparison.DisagreementRejectReason.NOT_SURE);
        assertThat(rejected.confidence()).isLessThan(0.6);
    }

    @Test
    void aPairTheDecisionCouldNotJudgeIsNotVerifiedAndNeverAccepted() {
        Asked asked = compare(threeAuthors(), "STANCEFAIL");

        Comparison c = asked.answer().comparison();
        assertThat(asked.answer().status()).isEqualTo(Message.Status.COMPLETE);
        assertThat(c.disagreements()).isEmpty();
        Comparison.ComparedDisagreement rejected = c.rejectedDisagreements().get(0);
        assertThat(rejected.reason()).isEqualTo(Comparison.DisagreementRejectReason.NOT_VERIFIED);
        assertThat(rejected.stance()).isNull();
        assertThat(rejected.problem()).contains("refused");
    }

    @Test
    void proposalsThatNameNothingOrOneAuthorAreCountedAndTheRestIsBounded() {
        Comparison malformed = compare(threeAuthors(), "BADREF SAMEAUTHOR").answer().comparison();
        assertThat(malformed.checks().disagreementsMalformed()).isEqualTo(2);
        assertThat(malformed.checks().disagreementsProposed()).isEqualTo(1);

        Comparison many = compare(threeAuthors(), "MANYDISAGREE").answer().comparison();
        assertThat(many.checks().disagreementsProposed()).isEqualTo(6);
        assertThat(many.checks().disagreementsOverLimit()).isEqualTo(2);
        assertThat(many.disagreements()).hasSize(6);
    }

    @Test
    void whenTheAuthorsDoNotShareATopicNoDisagreementIsProposedOrAsked() {
        Comparison c = compare(threeAuthors(), "DIFFERENTTOPICS").answer().comparison();

        assertThat(c.checks().disagreementsProposed()).isZero();
        assertThat(c.checks().stanceCheck()).isEqualTo(Comparison.ComparisonCheckStatus.SKIPPED);
    }
}
