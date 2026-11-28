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
    private final Map<Path, Integer> pins = new HashMap<>();

    CacheDirectory(CacheProperties properties, PdfBlobStore blobStore) {
        this.properties = properties;
        this.blobStore = blobStore;
    }

    public Path root() {
        return properties.directory();
    }

    /** Returns a pinned local copy of the PDF, materialising it from the large object when absent. */
    public PdfLocalCopy openPdf(UUID blobId) throws IOException {
        Path dir = root().resolve("pdf");
        Path file = dir.resolve(blobId + ".pdf");
        synchronized (this) {
            Files.createDirectories(dir);
            if (!Files.isRegularFile(file)) {
                materialise(blobId, dir, file);
            }
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
            pins.merge(file, 1, Integer::sum);
            evict(file);
        }
        return new PdfLocalCopy(file, () -> unpin(file));
    }

    /** Removes the cached copy of a blob, if any and not in use. */
    public synchronized void discardPdf(UUID blobId) {
        Path file = root().resolve("pdf").resolve(blobId + ".pdf");
        if (!pins.containsKey(file)) {
            deleteQuietly(file);
        }
    }

    private void materialise(UUID blobId, Path dir, Path target) throws IOException {
        Path temp = Files.createTempFile(dir, blobId + "-", ".part");
        try {
            try (OutputStream out = Files.newOutputStream(temp)) {
                blobStore.read(blobId, out);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            deleteQuietly(temp);
            throw e;
        }
    }

    private synchronized void unpin(Path file) {
        pins.computeIfPresent(file, (key, count) -> count > 1 ? count - 1 : null);
    }

    /** Deletes least recently used unpinned copies until the size budget holds; {@code keep} is never deleted. */
    private void evict(Path keep) {
        Path dir = root().resolve("pdf");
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
}
