package retrievaleval;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

/** Bounded parallel map that keeps the order of its input and rethrows the first failure as it was thrown. */
final class Par {

    private Par() {
    }

    static <T, R> List<R> map(List<T> items, int concurrency, Function<T, R> function) {
        if (items.isEmpty()) {
            return List.of();
        }
        if (concurrency <= 1 || items.size() == 1) {
            List<R> out = new ArrayList<>();
            for (T item : items) {
                out.add(function.apply(item));
            }
            return out;
        }
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(concurrency, items.size()));
        try {
            List<Future<R>> futures = new ArrayList<>();
            for (T item : items) {
                futures.add(pool.submit(() -> function.apply(item)));
            }
            List<R> out = new ArrayList<>();
            try {
                for (Future<R> future : futures) {
                    out.add(future.get());
                }
            } catch (ExecutionException e) {
                pool.shutdownNow();
                if (e.getCause() instanceof RuntimeException runtime) {
                    throw runtime;
                }
                if (e.getCause() instanceof Error error) {
                    throw error;
                }
                throw new IllegalStateException(e.getCause());
            } catch (InterruptedException e) {
                pool.shutdownNow();
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return out;
        } finally {
            pool.shutdown();
        }
    }
}
