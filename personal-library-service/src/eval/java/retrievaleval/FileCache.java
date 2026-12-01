package retrievaleval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * The cache of every model result: one small JSON file per result under {@code <out>/cache/<phase>/}, named by the hash
 * of everything the call was given (prompt file text, model, variables). A changed prompt changes the hash of its own
 * phase only; a crash loses nothing that was written (files are moved into place whole).
 */
final class FileCache {

    /** What one call returned and cost. */
    record Entry(String output, long inputTokens, long outputTokens, double usd, String model, long latencyMs) {
    }

    private final Path root;

    FileCache(Path root) {
        this.root = root;
    }

    Optional<Entry> get(String phase, String key) {
        Path file = file(phase, key);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Json.read(Files.readString(file, StandardCharsets.UTF_8), Entry.class));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (RuntimeException e) {
            return Optional.empty(); // a torn or foreign file is a miss; the next put overwrites it
        }
    }

    void put(String phase, String key, Entry entry) {
        Path file = file(phase, key);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = Files.createTempFile(file.getParent(), ".tmp", ".json");
            Files.writeString(tmp, Json.write(entry), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                // two threads that made the same call (the same text twice) write the same bytes; on Windows the second
                // move onto a file that is being read or moved is refused. The result is there, so the loser steps aside.
                Files.deleteIfExists(tmp);
                if (!Files.isRegularFile(file)) {
                    throw e;
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    boolean has(String phase, String key) {
        return Files.isRegularFile(file(phase, key));
    }

    private Path file(String phase, String key) {
        return root.resolve(phase).resolve(key.substring(0, 2)).resolve(key + ".json");
    }
}
