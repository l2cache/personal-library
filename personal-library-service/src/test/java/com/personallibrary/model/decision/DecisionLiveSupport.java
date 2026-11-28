package com.personallibrary.model.decision;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import com.personallibrary.model.DecisionAnswer;
import com.personallibrary.model.DecisionOutcome;

/** Shared assertions of the live decision tests: all three question types of the ping decision were answered. */
final class DecisionLiveSupport {

    static final String MESSAGE = "I was charged twice for my subscription this month. "
            + "Please refund the extra charge today, this is urgent.";

    private DecisionLiveSupport() {
    }

    static void assertAllThreeTypes(DecisionOutcome outcome, String vendor, Map<String, Object> row) {
        assertThat(outcome.resolved().vendor()).isEqualTo(vendor);
        assertThat(outcome.resolved().substituted()).isFalse();
        var billing = (DecisionAnswer.YesNo) outcome.yesNo("billing");
        var tone = (DecisionAnswer.Choice) outcome.choice("tone");
        var urgency = (DecisionAnswer.Score) outcome.score("urgency");
        assertThat(billing.probability()).as("billing is clearly yes").isGreaterThan(0.5);
        assertThat(tone.probabilities()).containsKeys("angry", "calm", "excited");
        assertThat(tone.option()).isIn("angry", "calm", "excited");
        assertThat(urgency.probabilities()).hasSize(3);
        assertThat(urgency.nearestLevel()).isBetween(0, 2);
        assertThat(urgency.value()).isBetween(0.0, 2.0);
        assertThat(outcome.usage().input()).isPositive();
        assertThat(row).containsEntry("mode", "DECISION").containsEntry("status", "SUCCEEDED")
                .containsEntry("vendor", vendor);
        assertThat(row.get("prompt_revision_id")).isNotNull();
        // The stored response is the vendor's own HTTP response, not our mapping of it.
        var stored = DecisionWire.JSON.readTree(String.valueOf(row.get("response")));
        assertThat(stored.get("status").asInt()).isEqualTo(200);
        assertThat(stored.get("attemptCount").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(stored.get("body").get("model").asString()).isEqualTo(outcome.model());
        assertThat(stored.get("body").get("answers")).isNotEmpty();
        assertThat(stored.get("body").get("usage")).isNotNull();
        assertThat(String.valueOf(row.get("response"))).doesNotContainIgnoringCase("authorization")
                .doesNotContain("Bearer");
        System.out.println("LIVE stored response structure " + vendor + ": status=" + stored.get("status")
                + " attempts=" + stored.get("attemptCount") + " body fields="
                + stored.get("body").propertyNames() + " answers type="
                + (stored.get("body").get("answers").isArray() ? "array" : "object"));
        System.out.println("LIVE decision " + vendor + ": requested=" + outcome.resolved().vendorRequested() + "/"
                + outcome.resolved().modelRequested() + " answered=" + outcome.model() + " tokens="
                + outcome.usage() + " latencyMs=" + outcome.latencyMs() + " billing=" + billing + " tone="
                + tone.option() + "(" + tone.confidence() + ") urgency=" + urgency.levelLabel() + "(value "
                + urgency.value() + ", confidence " + urgency.confidence() + ", probabilities "
                + urgency.probabilities() + ")");
    }
}
