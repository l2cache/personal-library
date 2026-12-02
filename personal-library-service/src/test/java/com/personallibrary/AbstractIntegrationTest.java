package com.personallibrary;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base class for integration tests: full application context on the {@code stub} profile against a single
 * pgvector container and one temporary cache directory that are shared by all test classes of the JVM.
 */
@SpringBootTest
@ActiveProfiles("stub")
@ExtendWith(FacetConsistencyExtension.class)
// The books of the shared database are not queued again whenever another context starts (a test class can turn the
// startup pass back on with its own @TestPropertySource; the others call ProcessingStarter.enqueueAll themselves).
// The graph views compute their book aggregates on the request (a test reads what it just wrote, not an earlier state).
@org.springframework.test.context.TestPropertySource(properties = {"personal-library.processing.startup-enqueue=false",
    "personal-library.discovery.graph-aggregates-background=false"})
public abstract class AbstractIntegrationTest {

    @ServiceConnection
    public static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("pgvector/pgvector:0.8.7-pg18").asCompatibleSubstituteFor("postgres"))
            // many application contexts stay cached at once, each with its own connection pool
            // A throw-away database: nothing has to survive a crash, so no commit waits for the disk.
            .withCommand("postgres", "-c", "max_connections=500", "-c", "fsync=off", "-c", "synchronous_commit=off",
                    "-c", "full_page_writes=off");

    /** Cache directory of the application under test; tests may delete it, it is recreated on demand. */
    protected static final Path CACHE_DIR;

    static {
        POSTGRES.start();
        try {
            CACHE_DIR = Files.createTempDirectory("pl-test-cache");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Every test class starts with an empty library. The database is shared by all classes of the JVM; a book of an
     * earlier class (with its jobs, chunks and batches) would otherwise be picked up by the job engine of a later one
     * and change what that test observes. Runs before the class's own {@code @BeforeAll} seeding and before its
     * application context is created, so no context ever sees the old books.
     */
    @BeforeAll
    static void emptyLibrary() throws SQLException {
        try (Connection connection = DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword())) {
            LibraryReset.empty(connection);
        }
    }

    @DynamicPropertySource
    static void cacheDirectory(DynamicPropertyRegistry registry) {
        registry.add("personal-library.cache.directory", CACHE_DIR::toString);
        // The job engine is driven by the tests that need it (JobEngine.runUntilIdle); no polling threads in the
        // many cached application contexts that share the database.
        registry.add("personal-library.processing.workers-enabled", () -> "false");
        // The batch poller is driven by the tests that need it (BatchGateway.pollDue); no waiting between polls.
        registry.add("personal-library.models.batch.poller-enabled", () -> "false");
        registry.add("personal-library.models.batch.min-poll", () -> "0s");
        registry.add("personal-library.models.batch.prepared-grace", () -> "0s");
        // Many differently configured contexts stay cached in one JVM; a smaller pool keeps them under max_connections.
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "8");
        registry.add("spring.datasource.hikari.minimum-idle", () -> "0");
    }
}