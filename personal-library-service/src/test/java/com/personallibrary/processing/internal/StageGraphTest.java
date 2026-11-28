package com.personallibrary.processing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Set;

import com.personallibrary.catalog.IndexingStatus;
import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageContext;
import com.personallibrary.processing.StageKey;
import com.personallibrary.processing.StageOutcome;

import org.junit.jupiter.api.Test;

class StageGraphTest {

    private static Stage stage(String key, String... after) {
        return new Stage() {
            @Override
            public StageKey key() {
                return new StageKey(key);
            }

            @Override
            public Set<StageKey> after() {
                return Set.of(after).stream().map(StageKey::new).collect(java.util.stream.Collectors.toSet());
            }

            @Override
            public StageOutcome runOnline(StageContext context) {
                return StageOutcome.done(null);
            }
        };
    }

    @Test
    void dependentsAreEveryStageBehindAStageDirectlyOrNot() {
        var registry = new StageRegistry(List.of(stage("A"), stage("B", "A"), stage("C", "B"), stage("D")));

        assertThat(registry.dependents(new StageKey("A"))).extracting(StageKey::value).containsExactlyInAnyOrder("B", "C");
        assertThat(registry.dependents(new StageKey("D"))).isEmpty();
    }

    @Test
    void ordersPredecessorsFirst() {
        var registry = new StageRegistry(List.of(stage("C", "B"), stage("B", "A"), stage("A")));

        assertThat(registry.order()).extracting(StageKey::value).containsExactly("A", "B", "C");
    }

    @Test
    void rejectsACycle() {
        assertThatThrownBy(() -> new StageRegistry(List.of(stage("A", "B"), stage("B", "A"))))
                .hasMessageContaining("cycle");
    }

    @Test
    void rejectsAnUnknownPredecessor() {
        assertThatThrownBy(() -> new StageRegistry(List.of(stage("A", "MISSING"))))
                .hasMessageContaining("unknown stage MISSING");
    }

    @Test
    void rejectsDuplicateKeys() {
        assertThatThrownBy(() -> new StageRegistry(List.of(stage("A"), stage("A"))))
                .hasMessageContaining("Two stages");
    }

    @Test
    void rejectsMalformedKeys() {
        assertThatThrownBy(() -> new StageKey("lower")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aggregatesJobStatesIntoTheBookStatus() {
        assertThat(JobEngine.aggregate(List.of(), false)).isEqualTo(IndexingStatus.PENDING);
        assertThat(JobEngine.aggregate(List.of("PENDING", "PENDING"), false)).isEqualTo(IndexingStatus.PENDING);
        assertThat(JobEngine.aggregate(List.of("DONE", "PENDING"), false)).isEqualTo(IndexingStatus.RUNNING);
        assertThat(JobEngine.aggregate(List.of("RUNNING", "PENDING"), false)).isEqualTo(IndexingStatus.RUNNING);
        assertThat(JobEngine.aggregate(List.of("DONE", "SKIPPED"), false)).isEqualTo(IndexingStatus.READY);
        assertThat(JobEngine.aggregate(List.of("DONE", "AWAITING_BATCH"), false))
                .isEqualTo(IndexingStatus.AWAITING_BATCH);
        assertThat(JobEngine.aggregate(List.of("DONE", "FAILED", "PENDING"), false)).isEqualTo(IndexingStatus.FAILED);
        assertThat(JobEngine.aggregate(List.of("FAILED"), true)).isEqualTo(IndexingStatus.FAILED);
        assertThat(JobEngine.aggregate(List.of("DONE", "FAILED", "BLOCKED"), false)).isEqualTo(IndexingStatus.FAILED);
    }

    @Test
    void aBookWithoutATextLayerIsNotSettledWhileStagesArePending() {
        assertThat(JobEngine.aggregate(List.of("DONE", "PENDING"), true)).isEqualTo(IndexingStatus.RUNNING);
        assertThat(JobEngine.aggregate(List.of("DONE", "RUNNING", "PENDING"), true)).isEqualTo(IndexingStatus.RUNNING);
        assertThat(JobEngine.aggregate(List.of("DONE", "AWAITING_BATCH"), true))
                .isEqualTo(IndexingStatus.AWAITING_BATCH);
        assertThat(JobEngine.aggregate(List.of("DONE", "DONE"), true)).isEqualTo(IndexingStatus.NO_TEXT_LAYER);
        assertThat(JobEngine.aggregate(List.of("DONE", "SKIPPED", "DONE"), true))
                .isEqualTo(IndexingStatus.NO_TEXT_LAYER);
    }

    @Test
    void aNewStageOfAFinishedBookReopensTheStatusUntilItFinishes() {
        assertThat(JobEngine.aggregate(List.of("DONE", "DONE"), false)).isEqualTo(IndexingStatus.READY);
        assertThat(JobEngine.aggregate(List.of("DONE", "DONE", "PENDING"), false)).isEqualTo(IndexingStatus.RUNNING);
    }
}
