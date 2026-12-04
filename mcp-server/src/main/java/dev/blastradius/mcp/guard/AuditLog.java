package dev.blastradius.mcp.guard;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

/** Every tool call and guardrail decision, newest last. Served to the web UI and the GameDay report. */
@Component
public class AuditLog {

    public record Entry(Instant at, String action, Map<String, Object> args, String outcome, String detail) {
    }

    private static final int CAPACITY = 1000;
    private final Deque<Entry> entries = new ArrayDeque<>();
    private final Clock clock;

    public AuditLog(Clock clock) {
        this.clock = clock;
    }

    public synchronized Entry record(String action, Map<String, Object> args, String outcome, String detail) {
        Entry e = new Entry(clock.instant(), action, args, outcome, detail);
        entries.addLast(e);
        while (entries.size() > CAPACITY) {
            entries.removeFirst();
        }
        return e;
    }

    public synchronized List<Entry> since(Instant from) {
        return entries.stream().filter(e -> !e.at().isBefore(from)).toList();
    }

    public synchronized List<Entry> all() {
        return List.copyOf(entries);
    }
}
