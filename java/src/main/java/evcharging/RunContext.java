package evcharging;

import evcharging.Messages.Entry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shared monotonic clock, synchronized event log, and system stop flag. */
public final class RunContext {
    public static final Duration POLL = Duration.ofMillis(2);
    private static final int QUEUE = 64;

    public record LogEntry(long timeNanos, String message) { }

    private final long startNanos = System.nanoTime();
    private final List<Entry> entries = new ArrayList<>();
    private final AtomicBoolean stopped = new AtomicBoolean();

    public static <T> ArrayBlockingQueue<T> queue() {
        return new ArrayBlockingQueue<>(QUEUE);
    }

    /** Nanoseconds since the start of the run. */
    public long now() {
        return System.nanoTime() - startNanos;
    }

    /** Alias kept for compatibility with ChargerController. */
    public long nowNanos() {
        return now();
    }

    public synchronized void log(String message) {
        entries.add(new Entry(now(), message));
    }

    public synchronized List<Entry> entries() {
        return List.copyOf(entries);
    }

    /** Alias kept for compatibility with ChargerController. */
    public synchronized List<LogEntry> logSnapshot() {
        return entries.stream()
                .map(e -> new LogEntry(e.nanos(), e.text()))
                .toList();
    }

    public boolean stopped() {
        return stopped.get() || Thread.currentThread().isInterrupted();
    }

    public void stop() {
        stopped.set(true);
    }

    public <T> void send(BlockingQueue<T> queue, T message) {
        try {
            if (!queue.offer(message, 1, TimeUnit.SECONDS) && !stopped()) {
                throw new IllegalStateException("inbox full, could not send " + message);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public <T> Optional<T> receive(BlockingQueue<T> queue, Duration timeout) {
        try {
            return Optional.ofNullable(queue.poll(timeout.toNanos(), TimeUnit.NANOSECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }
}
