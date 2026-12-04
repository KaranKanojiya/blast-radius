package dev.blastradius.agent.timeline;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Everything a GameDay does, in order: steps, tool calls, approvals, results. Streamed to
 * the web UI over Server-Sent Events and used to write the report.
 */
@Component
public class Timeline {

    /**
     * @param kind  step | tool | result | approval | decision | warning | done
     * @param data  structured details (tool arguments, metrics, plan, diagnosis)
     */
    public record Event(long seq, Instant at, String kind, String title, String text, Object data) {
    }

    private final List<Event> events = new ArrayList<>();
    private final List<SseEmitter> subscribers = new CopyOnWriteArrayList<>();
    private final AtomicLong seq = new AtomicLong();

    public Event emit(String kind, String title, String text, Object data) {
        Event e = new Event(seq.incrementAndGet(), Instant.now(), kind, title, text, data);
        synchronized (events) {
            events.add(e);
        }
        for (SseEmitter s : subscribers) {
            try {
                s.send(SseEmitter.event().name("event").data(e));
            } catch (IOException | IllegalStateException ex) {
                subscribers.remove(s);
            }
        }
        return e;
    }

    public SseEmitter subscribe() {
        SseEmitter emitter = new SseEmitter(0L);
        subscribers.add(emitter);
        emitter.onCompletion(() -> subscribers.remove(emitter));
        emitter.onTimeout(() -> subscribers.remove(emitter));
        try {
            for (Event e : snapshot()) {
                emitter.send(SseEmitter.event().name("event").data(e));
            }
        } catch (IOException ex) {
            subscribers.remove(emitter);
        }
        return emitter;
    }

    public List<Event> snapshot() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    public void clear() {
        synchronized (events) {
            events.clear();
        }
        for (SseEmitter s : subscribers) {
            try {
                s.send(SseEmitter.event().name("reset").data("{}"));
            } catch (IOException | IllegalStateException ex) {
                subscribers.remove(s);
            }
        }
    }
}
