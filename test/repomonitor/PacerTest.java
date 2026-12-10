package repomonitor;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

class PacerTest {

    @Test
    void theNthTurnStartsAtLeastNGapsAfterTheFirstCall() throws Exception {
        Pacer pacer = new Pacer();
        Duration gap = Duration.ofMillis(50);
        ConcurrentLinkedQueue<Long> turns = new ConcurrentLinkedQueue<>();
        long before = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        pool.invokeAll(List.of(1, 2, 3, 4, 5).stream().map(i -> (java.util.concurrent.Callable<Void>) () -> {
            pacer.await(gap);
            turns.add(System.nanoTime());
            return null;
        }).toList());
        pool.shutdown();
        List<Long> sorted = turns.stream().sorted().toList();
        for (int n = 0; n < sorted.size(); n++) {   // exact: no thread may start before its slot, whatever the scheduler does
            long sinceMs = (sorted.get(n) - before) / 1_000_000;
            assertTrue(sinceMs >= n * 50L, "turn " + n + " after " + sinceMs + " ms");
        }
    }
}
