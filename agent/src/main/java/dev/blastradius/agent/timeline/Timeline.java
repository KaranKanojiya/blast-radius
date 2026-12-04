package dev.blastradius.agent.timeline;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Everything a GameDay does, in order: steps, tool calls, approvals, results. Streamed to
 * the web UI over Server-Sent Events and used to write the report.
 *
 * <p>Each subscriber has its own queue and sender thread, so a slow or stalled browser tab
 * can never block the GameDay itself. A subscriber that falls too far behind is dropped;
 * on reconnect it receives the full history again.
 */
@Component
public class Timeline {

    /**
     * @param kind step | tool | result | approval | decision | warning | done
     * @param data structured details (tool arguments, metrics, plan, diagnosis)
     */
    public record Event(long seq, Instant at, String kind, String title, String text, Object data) {
    }

    private record Message(String name, Object data) {
    }

    private static final int QUEUE_CAPACITY = 1000;

    private final class Subscriber {
        final SseEmitter emitter = new SseEmitter(0L);
        final BlockingQueue<Message> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
        final Thread sender = Thread.ofVirtual().unstarted(this::drain);

        void drain() {
            try {
                while (true) {
                    Message m = queue.take();
                    emitter.send(SseEmitter.event().name(m.name()).data(m.data()));
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException | IllegalStateException e) {
                // client went away
            }
            subscribers.remove(this);
        }

        void offer(Message m) {
            if (!queue.offer(m)) {
                subscribers.remove(this);
                sender.interrupt();
                emitter.complete();
            }
        }
    }

    private final List<Event> events = new ArrayList<>();
    private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();
    private final AtomicLong seq = new AtomicLong();

    public Event emit(String kind, String title, String text, Object data) {
        Event e = new Event(seq.incrementAndGet(), Instant.now(), kind, title, text, data);
        synchronized (events) {
            events.add(e);
        }
        subscribers.forEach(s -> s.offer(new Message("event", e)));
        return e;
    }

    public SseEmitter subscribe() {
        Subscriber s = new Subscriber();
        s.emitter.onCompletion(() -> {
            subscribers.remove(s);
            s.sender.interrupt();
        });
        s.emitter.onTimeout(() -> subscribers.remove(s));
        synchronized (events) {
            events.forEach(e -> s.queue.offer(new Message("event", e)));
            subscribers.add(s);
        }
        s.sender.start();
        return s.emitter;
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
        subscribers.forEach(s -> s.offer(new Message("reset", "{}")));
    }
}
