package dev.blastradius.shop.ops;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.core.AppenderBase;
import jakarta.annotation.PostConstruct;

/**
 * Keeps the last log events (WARN and above, plus INFO from the shop itself) in memory and
 * serves them on /ops/logs. It stands in for a log platform such as Loki or Splunk, so the
 * agent reads real application logs without the stack needing a log pipeline.
 */
@Component
public class OpsLog {

    public record Event(Instant at, String level, String service, String logger, String message, String error) {
    }

    private static final int CAPACITY = 500;
    private final Deque<Event> events = new ArrayDeque<>();
    private final String service;

    public OpsLog(@Value("${shop.service-name}") String service) {
        this.service = service;
    }

    @PostConstruct
    void attach() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AppenderBase<ILoggingEvent> appender = new AppenderBase<>() {
            @Override
            protected void append(ILoggingEvent e) {
                boolean ours = e.getLoggerName().startsWith("dev.blastradius");
                if (e.getLevel().isGreaterOrEqual(Level.WARN) || (ours && e.getLevel().isGreaterOrEqual(Level.INFO))) {
                    record(e);
                }
            }
        };
        appender.setContext(context);
        appender.setName("ops-ring-buffer");
        appender.start();
        context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
    }

    private synchronized void record(ILoggingEvent e) {
        IThrowableProxy t = e.getThrowableProxy();
        String error = t == null ? null : t.getClassName() + ": " + t.getMessage();
        String logger = e.getLoggerName().substring(e.getLoggerName().lastIndexOf('.') + 1);
        events.addLast(new Event(Instant.ofEpochMilli(e.getTimeStamp()), e.getLevel().toString(), service, logger, e.getFormattedMessage(), error));
        while (events.size() > CAPACITY) {
            events.removeFirst();
        }
    }

    public synchronized List<Event> since(Instant from, String minLevel, int limit) {
        Level min = Level.toLevel(minLevel, Level.INFO);
        List<Event> out = new ArrayList<>();
        for (Event e : events) {
            if (!e.at().isBefore(from) && Level.toLevel(e.level()).isGreaterOrEqual(min)) {
                out.add(e);
            }
        }
        return out.size() <= limit ? out : out.subList(out.size() - limit, out.size());
    }

    public synchronized void clear() {
        events.clear();
    }
}
