package com.personallibrary.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.personallibrary.model.Effort;
import com.personallibrary.shared.ApiException;

import org.junit.jupiter.api.Test;

/** How settings merge, and that stored settings are read or refused, never guessed. */
class ConversationSettingsTest {

    private static ConversationSettings withModel(ModelSelection model) {
        return new ConversationSettings(null, null, null, model, null, null);
    }

    @Test
    void effortAndTemperatureReplaceEachOnItsOwnAndLeaveTheModelAlone() {
        ModelSelection base = new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, 0.2);

        assertThat(base.merge(new ModelSelection(null, null, null, 0.9)))
                .isEqualTo(new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, 0.9));
        assertThat(base.merge(new ModelSelection(null, null, Effort.LOW, null)))
                .isEqualTo(new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.LOW, 0.2));
    }

    @Test
    void aVendorOrAModelNamedReplacesBothTogether() {
        ModelSelection base = new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, 0.2);

        assertThat(base.merge(new ModelSelection("openai", "gpt-5.5", null, null)))
                .isEqualTo(new ModelSelection("openai", "gpt-5.5", Effort.HIGH, 0.2));
    }

    @Test
    void anEmptySelectionIsAnExplicitResetAndNoSelectionKeepsTheModel() {
        ModelSelection base = new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, 0.2);

        assertThat(base.merge(ModelSelection.DEFAULT)).isEqualTo(ModelSelection.DEFAULT);
        assertThat(base.merge(null)).isEqualTo(base);
    }

    @Test
    void settingsMergePartByPartAndALeftOutPartIsKept() {
        ConversationSettings base = new ConversationSettings(null, null, GroundingMode.GENERAL,
                new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, null), null, true);

        ConversationSettings merged = base.merge(withModel(new ModelSelection(null, null, null, 0.5)));

        assertThat(merged.grounding()).isEqualTo(GroundingMode.GENERAL);
        assertThat(merged.relevanceFilter()).isTrue();
        assertThat(merged.model()).isEqualTo(new ModelSelection("anthropic", "claude-sonnet-5-5", Effort.HIGH, 0.5));
        assertThat(base.merge(null)).isSameAs(base);
    }

    @Test
    void storedSettingsThatCannotBeReadAreRefusedNotReadAsDefaults() {
        for (String damaged : new String[] {"{\"scope\":{\"kind\":\"BOOK\",\"bookId\":\"nonsense\"}}", "not json",
                "{\"version\":9}", "null"}) {
            assertThatThrownBy(() -> ConversationSettings.fromJson(damaged)).as(damaged)
                    .isInstanceOfSatisfying(ApiException.class,
                            e -> assertThat(e.code()).isEqualTo("CONVERSATION_SETTINGS_CORRUPT"));
        }
        assertThat(ConversationSettings.fromJson("{}").grounding()).isNull();
    }
}
