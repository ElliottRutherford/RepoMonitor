package repomonitor;

import java.time.Duration;

/** Spaces out requests to one registry: each starts at least gap after the previous one, across all threads. */
final class Pacer {

    private long nextStart = System.nanoTime();

    /** Blocks until this request's turn. */
    void await(Duration gap) throws InterruptedException {
        long start;
        synchronized (this) {
            start = Math.max(System.nanoTime(), nextStart);
            nextStart = start + gap.toNanos();
        }
        long wait = start - System.nanoTime();
        if (wait > 0) Thread.sleep(Duration.ofNanos(wait));
    }
}
