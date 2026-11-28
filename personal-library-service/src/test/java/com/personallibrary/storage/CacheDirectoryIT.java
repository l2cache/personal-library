package com.personallibrary.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class CacheDirectoryIT extends AbstractIntegrationTest {

    @Autowired
    PdfBlobStore store;
    @Autowired
    DataSource dataSource;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void manyCallersOfOneBlobProduceOneCopy() throws Exception {
        UUID id = blob(1);
        CacheDirectory cache = newCache(Long.MAX_VALUE, store);
        int callers = 8;
        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<Path>> futures = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try (PdfLocalCopy copy = cache.openPdf(id)) {
                        return copy.path();
                    }
                }));
            }
            start.countDown();
            for (Future<Path> future : futures) {
                assertThat(future.get(30, TimeUnit.SECONDS))
                        .isEqualTo(cache.root().resolve("pdf").resolve(id + ".pdf"));
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(cache.materialisations()).isEqualTo(1);
    }

    @Test
    void aSlowMaterialisationDoesNotBlockOtherBlobs() throws Exception {
        UUID slow = blob(2);
        UUID fast = blob(3);
        CountDownLatch slowStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        PdfBlobStore gated = new PdfBlobStore(dataSource, jdbc, transactionManager) {
            @Override
            public void read(UUID blobId, OutputStream out) throws IOException {
                if (blobId.equals(slow)) {
                    slowStarted.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                super.read(blobId, out);
            }
        };
        CacheDirectory cache = newCache(Long.MAX_VALUE, gated);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Path> slowOpen = pool.submit(() -> {
                try (PdfLocalCopy copy = cache.openPdf(slow)) {
                    return copy.path();
                }
            });
            assertThat(slowStarted.await(10, TimeUnit.SECONDS)).isTrue();

            Future<Path> fastOpen = pool.submit(() -> {
                try (PdfLocalCopy copy = cache.openPdf(fast)) {
                    return copy.path();
                }
            });
            assertThat(fastOpen.get(10, TimeUnit.SECONDS)).exists();
            assertThat(slowOpen).isNotDone();

            release.countDown();
            assertThat(slowOpen.get(10, TimeUnit.SECONDS)).exists();
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void orphanedPartFilesAreSweptAtStartAndNeverCountAgainstTheBudget() throws Exception {
        Path root = Files.createTempDirectory("pl-sweep");
        Path dir = Files.createDirectories(root.resolve("pdf"));
        Path orphan = Files.write(dir.resolve(UUID.randomUUID() + "-123.part"), new byte[100_000]);

        CacheDirectory cache = new CacheDirectory(new CacheProperties(root, 60_000), store);
        assertThat(orphan).doesNotExist();

        UUID id = blob(4); // 50,000 bytes
        Path copy;
        try (PdfLocalCopy local = cache.openPdf(id)) {
            copy = local.path();
        }
        assertThat(copy).exists();
    }

    private CacheDirectory newCache(long maxBytes, PdfBlobStore blobStore) throws IOException {
        return new CacheDirectory(new CacheProperties(Files.createTempDirectory("pl-cache-it"), maxBytes), blobStore);
    }

    private UUID blob(long seed) {
        byte[] data = new byte[50_000];
        new Random(1000 + seed).nextBytes(data);
        return new TransactionTemplate(transactionManager).execute(status -> {
            try {
                return store.store(new ByteArrayInputStream(data), data.length).id();
            } catch (IOException e) {
                throw new AssertionError(e);
            }
        });
    }
}
