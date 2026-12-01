package com.personallibrary.processing.internal;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.personallibrary.processing.Stage;
import com.personallibrary.processing.StageKey;

import org.springframework.stereotype.Component;

/**
 * All stage beans of the application. The graph is validated when the registry is built (so at startup): duplicate
 * keys, unknown predecessors and cycles stop the application from starting.
 */
@Component
public class StageRegistry {

    private final Map<StageKey, Stage> stages;
    private final List<StageKey> order;

    public StageRegistry(List<Stage> beans) {
        Map<StageKey, Stage> byKey = new LinkedHashMap<>();
        for (Stage stage : beans) {
            if (byKey.put(stage.key(), stage) != null) {
                throw new IllegalStateException("Two stages have the key " + stage.key());
            }
        }
        this.order = topologicalOrder(byKey);
        this.stages = Collections.unmodifiableMap(byKey);
    }

    public Stage get(StageKey key) {
        Stage stage = stages.get(key);
        if (stage == null) {
            throw new IllegalArgumentException("No stage " + key);
        }
        return stage;
    }

    public boolean contains(StageKey key) {
        return stages.containsKey(key);
    }

    /** Every stage key, predecessors before successors (ties in registration order). */
    public List<StageKey> order() {
        return order;
    }

    /** The stages that run after {@code key}, directly or through other stages. */
    public Set<StageKey> dependents(StageKey key) {
        Set<StageKey> result = new LinkedHashSet<>();
        boolean grew = true;
        while (grew) {
            grew = false;
            for (Stage stage : stages.values()) {
                if (!result.contains(stage.key())
                        && (stage.after().contains(key) || stage.after().stream().anyMatch(result::contains))) {
                    result.add(stage.key());
                    grew = true;
                }
            }
        }
        return result;
    }

    /** The stages that wait for {@code key} without being blocked by its failure, directly or through others. */
    public Set<StageKey> softDependents(StageKey key) {
        Set<StageKey> result = new LinkedHashSet<>();
        for (Stage stage : stages.values()) {
            if (stage.softAfter().contains(key)) {
                result.add(stage.key());
                result.addAll(dependents(stage.key()));
            }
        }
        return result;
    }

    /** Every stage with the predecessors that must be DONE or SKIPPED. */
    Map<StageKey, Set<StageKey>> predecessors() {
        Map<StageKey, Set<StageKey>> result = new LinkedHashMap<>();
        stages.forEach((key, stage) -> result.put(key, stage.after()));
        return result;
    }

    /** Every stage with the predecessors that must only have finished, successfully or not. */
    Map<StageKey, Set<StageKey>> softPredecessors() {
        Map<StageKey, Set<StageKey>> result = new LinkedHashMap<>();
        stages.forEach((key, stage) -> result.put(key, stage.softAfter()));
        return result;
    }

    /** The stages that go on while another stage of the book waits for the owner's decision on batch indexing. */
    Set<StageKey> tolerantOfOwnerDecision() {
        Set<StageKey> result = new LinkedHashSet<>();
        stages.forEach((key, stage) -> {
            if (stage.proceedsWhileOwnerDecides()) {
                result.add(key);
            }
        });
        return result;
    }

    /** The enrichment stages: the claim takes them only when no core job is runnable. */
    Set<StageKey> enrichmentStages() {
        Set<StageKey> result = new LinkedHashSet<>();
        stages.forEach((key, stage) -> {
            if (stage.enrichment()) {
                result.add(key);
            }
        });
        return result;
    }

    /** The stages {@code key} waits for, whether or not their failure blocks it. */
    public Set<StageKey> allPredecessors(StageKey key) {
        Set<StageKey> all = new LinkedHashSet<>(get(key).after());
        all.addAll(get(key).softAfter());
        return all;
    }

    public int version(StageKey key) {
        return get(key).version();
    }

    private static List<StageKey> topologicalOrder(Map<StageKey, Stage> byKey) {
        for (Stage stage : byKey.values()) {
            for (StageKey predecessor : java.util.stream.Stream.concat(stage.after().stream(),
                    stage.softAfter().stream()).toList()) {
                if (!byKey.containsKey(predecessor)) {
                    throw new IllegalStateException("Stage " + stage.key() + " runs after unknown stage " + predecessor);
                }
            }
        }
        List<StageKey> sorted = new ArrayList<>();
        Set<StageKey> placed = new LinkedHashSet<>();
        while (placed.size() < byKey.size()) {
            boolean progressed = false;
            for (Stage stage : byKey.values()) {
                if (!placed.contains(stage.key()) && placed.containsAll(stage.after())
                        && placed.containsAll(stage.softAfter())) {
                    placed.add(stage.key());
                    sorted.add(stage.key());
                    progressed = true;
                }
            }
            if (!progressed) {
                Set<StageKey> rest = new LinkedHashSet<>(byKey.keySet());
                rest.removeAll(placed);
                throw new IllegalStateException("The stage graph has a cycle among " + rest);
            }
        }
        return List.copyOf(sorted);
    }
}
