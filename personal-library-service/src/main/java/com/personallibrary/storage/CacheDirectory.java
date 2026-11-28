package com.personallibrary.storage;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Disposable local files. Everything here can be rebuilt from PostgreSQL, so the directory may be deleted at any
 * time: it is recreated on demand and missing copies are materialised again from the large object.
 */
@Component
public class CacheDirectory {

    private static final Logger log = LoggerFactory.getLogger(CacheDirectory.class);

    private final CacheProperties properties;
    private final PdfBlobStore blobStore;

    /** Pin counts per file; every access holds this monitor only for a few map operations or one eviction scan. */
    private final Map<Path, Integer> pins = new HashMap<>();

    /** One lock per blob that is being opened; entries disappear when nobody uses them. */
    private final Map<UUID, BlobLock> blobLocks = new HashMap<>();

    private final AtomicInteger materialisations = new AtomicInteger();

    CacheDirectory(CacheProperties properties, PdfBlobStore blobStore) {
        this.properties = properties;
        this.blobStore = blobStore;
        sweepOrphans();
    }

    public Path root() {
        return properties.directory();
    }

    /** Number of copies materialised from large objects since start (diagnostics and tests). */
    int materialisations() {
        return materialisations.get();
    }

    /**
     * Returns a pinned local copy of the PDF, materialising it from the large object when absent. Concurrent callers
     * for the same blob wait for one materialisation; other blobs are not blocked.
     */
    public PdfLocalCopy openPdf(UUID blobId) throws IOException {
        Path dir = root().resolve("pdf");
        Path file = dir.resolve(blobId + ".pdf");
        BlobLock blobLock = lockFor(blobId);
        blobLock.lock.lock();
        try {
            pin(file); // pinned before the existence check, so eviction cannot remove the file in between
            try {
                Files.createDirectories(dir);
                if (!Files.isRegularFile(file)) {
                    materialise(blobId, dir, file);
                }
                Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
            } catch (IOException | RuntimeException e) {
                unpin(file);
                throw e;
            }
        } finally {
            blobLock.lock.unlock();
            releaseLock(blobId);
        }
        evict(file);
        return new PdfLocalCopy(file, () -> unpin(file));
    }

    /** Removes the cached copy of a blob, if any and not in use. */
    public void discardPdf(UUID blobId) {
        Path file = root().resolve("pdf").resolve(blobId + ".pdf");
        synchronized (pins) {
            if (!pins.containsKey(file)) {
                deleteQuietly(file);
            }
        }
    }

    private void materialise(UUID blobId, Path dir, Path target) throws IOException {
        Path temp = Files.createTempFile(dir, blobId + "-", ".part");
        try {
            try (OutputStream out = Files.newOutputStream(temp)) {
                blobStore.read(blobId, out);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            materialisations.incrementAndGet();
        } catch (IOException | RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }
    }

    private BlobLock lockFor(UUID blobId) {
        synchronized (blobLocks) {
            BlobLock entry = blobLocks.computeIfAbsent(blobId, id -> new BlobLock());
            entry.users++;
            return entry;
        }
    }

    private void releaseLock(UUID blobId) {
        synchronized (blobLocks) {
            BlobLock entry = blobLocks.get(blobId);
            if (entry != null && --entry.users == 0) {
                blobLocks.remove(blobId);
            }
        }
    }

    private void pin(Path file) {
        synchronized (pins) {
            pins.merge(file, 1, Integer::sum);
        }
    }

    private void unpin(Path file) {
        synchronized (pins) {
            pins.computeIfPresent(file, (key, count) -> count > 1 ? count - 1 : null);
        }
    }

    /** Deletes least recently used unpinned copies until the size budget holds; {@code keep} is never deleted. */
    private void evict(Path keep) {
        Path dir = root().resolve("pdf");
        synchronized (pins) {
            try (Stream<Path> entries = Files.list(dir)) {
                List<Path> files = new ArrayList<>(entries.filter(p -> p.toString().endsWith(".pdf")).toList());
                long total = 0;
                for (Path entry : files) {
                    total += Files.size(entry);
                }
                files.sort(Comparator.comparing(CacheDirectory::lastModified));
                for (Path candidate : files) {
                    if (total <= properties.maxBytes()) {
                        break;
                    }
                    if (candidate.equals(keep) || pins.containsKey(candidate)) {
                        continue;
                    }
                    total -= Files.size(candidate);
                    deleteQuietly(candidate);
                    log.debug("Evicted cached PDF {}", candidate.getFileName());
                }
            } catch (IOException | UncheckedIOException e) {
                log.warn("Cache eviction failed: {}", e.toString());
            }
        }
    }

    /** Deletes half-written copies left behind by a crash; runs once at start, before any materialisation. */
    private void sweepOrphans() {
        Path dir = root().resolve("pdf");
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (Stream<Path> entries = Files.list(dir)) {
            entries.filter(p -> p.toString().endsWith(".part")).forEach(CacheDirectory::deleteQuietly);
        } catch (IOException e) {
            log.warn("Cache sweep failed: {}", e.toString());
        }
    }

    private static FileTime lastModified(Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Could not delete {}: {}", path, e.toString());
        }
    }

    private static final class BlobLock {
        final ReentrantLock lock = new ReentrantLock();
        int users;
    }
}
