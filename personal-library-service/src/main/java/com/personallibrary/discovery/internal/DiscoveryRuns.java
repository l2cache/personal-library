package com.personallibrary.discovery.internal;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.personallibrary.conversation.GroundedEvidence;
import com.personallibrary.discovery.DiscoveryRun;
import com.personallibrary.discovery.DiscoveryRun.ApproachesResult;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryCoverage;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryNote;
import com.personallibrary.discovery.DiscoveryRun.DiscoveryRunLine;
import com.personallibrary.discovery.DiscoveryRun.NextReadsResult;
import com.personallibrary.discovery.DiscoveryRun.PrerequisitesResult;
import com.personallibrary.discovery.DiscoveryRun.SubjectBooksResult;
import com.personallibrary.shared.UuidV7;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * The table {@code discovery_run}: a run is stored with its citations in one transaction, and read back tolerantly (a
 * result that cannot be read is reported in the run's notes, never as a failure of the read).
 */
@Component
class DiscoveryRuns {

    private static final Logger log = LoggerFactory.getLogger(DiscoveryRuns.class);

    /** The part of a run that is kept as JSON in {@code result}. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Stored(DiscoveryCoverage coverage, List<DiscoveryNote> notes, SubjectBooksResult subjectBooks,
            PrerequisitesResult prerequisites, NextReadsResult nextReads, ApproachesResult approaches,
            Map<String, Integer> promptVersions) {
    }

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final TransactionTemplate transaction;
    private final GroundedEvidence evidence;

    DiscoveryRuns(JdbcClient jdbc, JsonMapper json, TransactionTemplate transaction, GroundedEvidence evidence) {
        this.jdbc = jdbc;
        this.json = json;
        this.transaction = transaction;
        this.evidence = evidence;
    }

    /**
     * Makes the run id up front (the citations of a result are numbered before the run is stored, and the result refers to
     * the numbers).
     */
    UUID newId() {
        return UuidV7.generate();
    }

    /**
     * Stores the run and its citations together.
     *
     * @param cited    the citations to make once the run's row exists (they refer to it), numbered in this order
     * @param passages the passages the labels of {@code cited} name
     */
    DiscoveryRun create(UUID id, String kind, String question, Object input, Stored result, UUID traceId,
            java.util.function.Supplier<List<GroundedEvidence.Cited>> cited,
            List<GroundedEvidence.Passage> passages) {
        transaction.executeWithoutResult(status -> {
            jdbc.sql("""
                    INSERT INTO discovery_run (id, kind, question, input, result, trace_id)
                    VALUES (:id, :kind, :question, CAST(:input AS jsonb), CAST(:result AS jsonb), :trace)""")
                    .param("id", id).param("kind", kind).param("question", question)
                    .param("input", json.writeValueAsString(input)).param("result", json.writeValueAsString(result))
                    .param("trace", traceId).update();
            evidence.cite(id, cited.get(), passages);
        });
        return find(id).orElseThrow();
    }

    Optional<DiscoveryRun> find(UUID id) {
        return jdbc.sql("SELECT id, kind, question, result::text, trace_id, created_at FROM discovery_run WHERE id = :id")
                .param("id", id).query((rs, n) -> read(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, UUID.class), rs.getTimestamp(6))).optional();
    }

    /** Deletes the run; its citations go with it (foreign key cascade). False when there is no such run. */
    boolean delete(UUID id) {
        return jdbc.sql("DELETE FROM discovery_run WHERE id = :id").param("id", id).update() > 0;
    }

    List<DiscoveryRunLine> list(int limit) {
        return jdbc.sql("SELECT id, kind, question, created_at FROM discovery_run ORDER BY created_at DESC, id DESC LIMIT"
                + " :limit").param("limit", limit).query((rs, n) -> new DiscoveryRunLine(rs.getObject(1, UUID.class),
                        rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant())).list();
    }

    private DiscoveryRun read(UUID id, String kind, String question, String result, UUID trace, Timestamp created) {
        List<com.personallibrary.conversation.Citation> citations = evidence.citationsOf(id);
        try {
            Stored stored = json.readValue(result, Stored.class);
            return new DiscoveryRun(id, kind, question, created.toInstant(), stored.coverage(),
                    stored.notes() == null ? List.of() : stored.notes(), stored.subjectBooks(), stored.prerequisites(),
                    stored.nextReads(), stored.approaches(), citations, stored.promptVersions() == null ? Map.of() : stored.promptVersions(),
                    trace);
        } catch (RuntimeException e) {
            log.warn("The result of discovery run {} cannot be read: {}", id, e.toString());
            return new DiscoveryRun(id, kind, question, created.toInstant(), new DiscoveryCoverage(0, 0, 0, 0, List.of()),
                    List.of(new DiscoveryNote("RESULT_UNREADABLE", "The stored result of this run cannot be read by this"
                            + " version; ask the question again.")), null, null, null, null, citations, Map.of(), trace);
        }
    }
}
