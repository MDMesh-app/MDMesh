package com.hmdm.testsupport;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.spi.LoggingEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * Records everything a log4j logger logs, at every level, until {@link #close}, which detaches it and puts the
 * logger's level back.
 */
public final class LogCapture implements AutoCloseable {

    private final Logger logger;
    private final Level previous;
    // Written from whatever thread logs.
    private final List<LoggingEvent> events = new CopyOnWriteArrayList<>();
    private final AppenderSkeleton appender = new AppenderSkeleton() {
        @Override
        protected void append(LoggingEvent event) {
            events.add(event);
        }

        @Override
        public void close() {
        }

        @Override
        public boolean requiresLayout() {
            return false;
        }
    };

    private LogCapture(Logger logger) {
        this.logger = logger;
        this.previous = logger.getLevel();
        logger.setLevel(Level.ALL);
        logger.addAppender(appender);
    }

    /** What {@code type}'s logger logs. */
    public static LogCapture of(Class<?> type) {
        return new LogCapture(Logger.getLogger(type));
    }

    /** What every logger logs. */
    public static LogCapture root() {
        return new LogCapture(Logger.getRootLogger());
    }

    public List<LoggingEvent> events() {
        return new ArrayList<>(events);
    }

    /** The rendered messages, in order. */
    public List<String> messages() {
        return events.stream().map(e -> String.valueOf(e.getRenderedMessage())).collect(Collectors.toList());
    }

    /** The rendered messages at WARN or above, in order. */
    public List<String> warnings() {
        return events.stream().filter(e -> e.getLevel().isGreaterOrEqual(Level.WARN))
                .map(e -> String.valueOf(e.getRenderedMessage())).collect(Collectors.toList());
    }

    /** Every message and stack trace, one per line: what a log file would hold. */
    public String text() {
        List<String> lines = new ArrayList<>();
        for (LoggingEvent e : events) {
            lines.add(String.valueOf(e.getRenderedMessage()));
            if (e.getThrowableStrRep() != null) {
                lines.add(String.join("\n", e.getThrowableStrRep()));
            }
        }
        return String.join("\n", lines);
    }

    @Override
    public void close() {
        logger.removeAppender(appender);
        logger.setLevel(previous);
    }
}
