package com.personallibrary.storage;

import java.nio.file.Path;

/**
 * A PDF materialised in the cache directory for libraries that need a random-access file. It is pinned (never
 * evicted) until closed.
 */
public final class PdfLocalCopy implements AutoCloseable {

    private final Path path;
    private final Runnable release;
    private boolean closed;

    PdfLocalCopy(Path path, Runnable release) {
        this.path = path;
        this.release = release;
    }

    public Path path() {
        return path;
    }

    @Override
    public synchronized void close() {
        if (!closed) {
            closed = true;
            release.run();
        }
    }
}
