package com.personallibrary.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

class EffortAndTemperatureMappingTest {

    private static ModelCapabilities model(boolean effort, Set<Effort> levels, boolean temperature) {
        return new ModelCapabilities("v", "m", true, Set.of(ModelRole.GENERATION), effort, levels, temperature, null,
                false, false, null);
    }

    @Test
    void supportedEffortIsSentUnchanged() {
        var caps = model(true, Set.of(Effort.values()), false);

        var applied = ParameterMapper.apply(caps, Effort.XHIGH, null);

        assertThat(applied.effort()).isEqualTo(Effort.XHIGH);
        assertThat(applied.ignored()).isEmpty();
    }

    @Test
    void unsupportedLevelIsClampedDownAndRecorded() {
        var caps = model(true, Set.of(Effort.LOW, Effort.MEDIUM, Effort.HIGH, Effort.XHIGH), false);

        var applied = ParameterMapper.apply(caps, Effort.MAX, null);

        assertThat(applied.effort()).isEqualTo(Effort.XHIGH);
        assertThat(applied.ignored()).containsKey("effort");
    }

    @Test
    void levelBelowTheSupportedRangeIsRaisedToTheLowest() {
        var caps = model(true, Set.of(Effort.MEDIUM, Effort.HIGH), false);

        assertThat(ParameterMapper.apply(caps, Effort.LOW, null).effort()).isEqualTo(Effort.MEDIUM);
    }

    @Test
    void modelWithoutEffortSupportGetsNoEffortAndTheRequestIsRecorded() {
        var applied = ParameterMapper.apply(model(false, Set.of(), false), Effort.HIGH, null);

        assertThat(applied.effort()).isNull();
        assertThat(applied.ignored()).containsKey("effort");
    }

    @Test
    void temperatureIsSentOnlyWhenTheModelSupportsIt() {
        var supported = ParameterMapper.apply(model(false, Set.of(), true), null, 0.3);
        var unsupported = ParameterMapper.apply(model(false, Set.of(), false), null, 0.3);

        assertThat(supported.temperature()).isEqualTo(0.3);
        assertThat(supported.ignored()).isEmpty();
        assertThat(unsupported.temperature()).isNull();
        assertThat(unsupported.ignored()).containsKey("temperature");
    }

    @Test
    void nothingRequestedMeansNothingIgnored() {
        var applied = ParameterMapper.apply(ModelCapabilities.unknown("v", "m"), null, null);

        assertThat(applied.effort()).isNull();
        assertThat(applied.temperature()).isNull();
        assertThat(applied.ignored()).isEmpty();
    }
}
