package evcharging;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/** Shared monotonic clock, synchronized event log, and system stop flag. */
public final class RunContext {
    public record LogEntry(long timeNanos, String message) { }

    private final long startNanos = System.nanoTime();
    private final List<LogEntry> entries = new ArrayList<>();
    private final AtomicBoolean stopped = new AtomicBoolean();

    public long nowNanos() {
        return System.nanoTime() - startNanos;
    }

    public synchronized void log(String message) {
        entries.add(new LogEntry(nowNanos(), message));
    }

    public synchronized List<LogEntry> logSnapshot() {
        return List.copyOf(entries);
    }

    public boolean stopped() {
        return stopped.get();
    }

    public void stop() {
        stopped.set(true);
    }
}
