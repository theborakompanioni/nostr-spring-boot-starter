package org.tbk.nostr.client;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Captures the log events of a logger (at DEBUG and above) while open.
 */
final class CapturedLogs implements AutoCloseable {
    private final Logger logger;

    private final Level previousLevel;

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    private CapturedLogs(Logger logger) {
        this.logger = logger;
        this.previousLevel = logger.getLevel();
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(Level.DEBUG);
    }

    static CapturedLogs of(Class<?> clazz) {
        return new CapturedLogs((Logger) LoggerFactory.getLogger(clazz));
    }

    /**
     * @return the formatted messages logged at exactly the given level
     */
    List<String> messages(Level level) {
        return appender.list.stream()
                .filter(it -> it.getLevel().equals(level))
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    /**
     * @return the formatted messages logged at the given level (as int) or above
     */
    List<String> messages(int minLevel) {
        return appender.list.stream()
                .filter(it -> it.getLevel().toInt() >= minLevel)
                .map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    @Override
    public void close() {
        logger.detachAppender(appender);
        logger.setLevel(previousLevel);
    }
}
