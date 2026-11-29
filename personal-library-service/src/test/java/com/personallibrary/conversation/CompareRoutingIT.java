package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import com.personallibrary.conversation.ConversationFixture.Asked;
import com.personallibrary.retrieval.SourceScope;

import org.junit.jupiter.api.Test;

/** Auto routes a request to compare to COMPARE only when the scope holds the books of at least two authors. */
class CompareRoutingIT extends AbstractCompareIT {

    private static final String REQUEST = "compare how these books see the aggregate root guards consistency boundary";

    private Asked auto(SourceScope scope) {
        Conversation c = fixture.conversation(ConversationFixture.settings(scope, GroundingMode.STRICT_LIBRARY));
        return ask(c.id(), REQUEST, null, null, true);
    }

    @Test
    void twoAuthorsInScopeRouteToCompare() {
        Asked asked = auto(new SourceScope.SelectedBooks(List.of(builders, testing)));

        Message answer = asked.answer();
        assertThat(answer.intent()).isEqualTo(Intent.COMPARE);
        assertThat(answer.intentSource()).isEqualTo("ROUTED");
        assertThat(answer.snapshot().routing().options()).contains(Intent.COMPARE);
        assertThat(answer.comparison()).isNotNull();
        assertThat(answer.comparison().authors()).hasSize(2);
    }

    @Test
    void oneAuthorOrOneBookNeverRouteToCompare() {
        for (SourceScope scope : List.<SourceScope>of(new SourceScope.SelectedBooks(List.of(builders, buildersTwo)),
                new SourceScope.OneBook(builders))) {
            Message answer = auto(scope).answer();
            assertThat(answer.snapshot().routing().options()).as(scope.toString()).doesNotContain(Intent.COMPARE);
            assertThat(answer.intent()).isEqualTo(Intent.ANSWER);
            assertThat(answer.comparison()).isNull();
        }
    }
}
