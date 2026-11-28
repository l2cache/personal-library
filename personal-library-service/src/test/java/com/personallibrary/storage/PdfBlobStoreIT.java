package com.personallibrary.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PdfBlobStoreIT extends AbstractIntegrationTest {

    @Autowired
    PdfBlobStore store;
    @Autowired
    CacheDirectory cache;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    PlatformTransactionManager transactionManager;

    @Test
    void roundTripFullAndRangeReads() {
        byte[] data = new byte[700_000];
        new Random(1).nextBytes(data);
        BlobInfo info = inTransaction(() -> store.store(new ByteArrayInputStream(data), data.length));

        assertThat(info.sizeBytes()).isEqualTo(data.length);
        assertThat(read(info.id(), 0, Long.MAX_VALUE)).isEqualTo(data);
        assertThat(read(info.id(), 300_000, 200_000)).isEqualTo(Arrays.copyOfRange(data, 300_000, 500_000));
        assertThat(read(info.id(), 699_990, 1_000)).isEqualTo(Arrays.copyOfRange(data, 699_990, 700_000));
        assertThat(store.find(info.id())).contains(info);
    }

    @Test
    void limitIsInclusiveAndExceedingItAbortsAndRollsBack() {
        byte[] data = new byte[300_000];
        new Random(2).nextBytes(data);
        int before = largeObjects();

        assertThatThrownBy(() -> inTransaction(() -> store.store(new ByteArrayInputStream(data), data.length - 1)))
                .isInstanceOf(BlobTooLargeException.class);
        assertThat(largeObjects()).isEqualTo(before);

        BlobInfo exact = inTransaction(() -> store.store(new ByteArrayInputStream(data), data.length));
        assertThat(exact.sizeBytes()).isEqualTo(data.length);
        assertThat(largeObjects()).isEqualTo(before + 1);
    }

    @Test
    void storingWithoutATransactionIsRefused() {
        assertThatThrownBy(() -> store.store(new ByteArrayInputStream(new byte[] {1}), 10))
                .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
    }

    @Test
    void deletingTheRowUnlinksTheLargeObject() {
        byte[] data = new byte[1000];
        new Random(3).nextBytes(data);
        BlobInfo info = inTransaction(() -> store.store(new ByteArrayInputStream(data), data.length));
        int before = largeObjects();

        jdbc.sql("DELETE FROM pdf_blob WHERE id = ?").param(info.id()).update();

        assertThat(largeObjects()).isEqualTo(before - 1);
    }

    @Test
    void localCopyIsMaterialisedAgainAfterDeletionAndPinnedCopiesSurvive() throws Exception {
        byte[] data = new byte[50_000];
        new Random(4).nextBytes(data);
        BlobInfo info = inTransaction(() -> store.store(new ByteArrayInputStream(data), data.length));

        Path first;
        try (PdfLocalCopy copy = cache.openPdf(info.id())) {
            first = copy.path();
            assertThat(Files.readAllBytes(first)).isEqualTo(data);
            cache.discardPdf(info.id());
            assertThat(first).as("pinned copies are not discarded").exists();
        }
        cache.discardPdf(info.id());
        assertThat(first).doesNotExist();

        try (PdfLocalCopy again = cache.openPdf(info.id())) {
            assertThat(Files.readAllBytes(again.path())).isEqualTo(data);
        }
    }

    @Test
    void leastRecentlyUsedCopiesAreEvictedBeyondTheBudget() throws Exception {
        CacheDirectory small = new CacheDirectory(new CacheProperties(
                Files.createTempDirectory("pl-lru"), 120_000), store);
        UUID[] ids = new UUID[3];
        for (int i = 0; i < ids.length; i++) {
            byte[] data = new byte[50_000];
            new Random(10 + i).nextBytes(data);
            ids[i] = inTransaction(() -> store.store(new ByteArrayInputStream(data), data.length)).id();
        }

        Path[] paths = new Path[3];
        for (int i = 0; i < ids.length; i++) {
            try (PdfLocalCopy copy = small.openPdf(ids[i])) {
                paths[i] = copy.path();
            }
            Thread.sleep(20);
        }

        assertThat(paths[0]).as("oldest copy evicted").doesNotExist();
        assertThat(paths[1]).exists();
        assertThat(paths[2]).exists();
    }

    private byte[] read(UUID id, long offset, long length) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            store.read(id, offset, length, out);
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    private <T> T inTransaction(java.util.concurrent.Callable<T> action) {
        return new TransactionTemplate(transactionManager).execute(status -> {
            try {
                return action.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }

    private int largeObjects() {
        return jdbc.sql("SELECT count(*) FROM pg_largeobject_metadata").query(Integer.class).single();
    }
}
