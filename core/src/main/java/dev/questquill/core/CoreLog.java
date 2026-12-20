package dev.questquill.core;

import org.jetbrains.annotations.Nullable;

import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/**
 * core logs with {@code java.util.logging}, which Minecraft does not write to its log files. A
 * port calls {@link #forwardTo} once at startup to send core's records to the game's logger.
 */
public final class CoreLog {
    /** Held so the configured logger is not garbage collected (JUL keeps loggers weakly). */
    private static final Logger ROOT = Logger.getLogger("dev.questquill.core");

    private CoreLog() {
    }

    /** Receives one record of core. */
    @FunctionalInterface
    public interface Sink {
        void log(Level level, String loggerName, String message, @Nullable Throwable error);
    }

    /** Sends every record of core at {@link Level#FINE} or above to {@code sink}, and nowhere else. */
    public static synchronized void forwardTo(Sink sink) {
        for (Handler h : ROOT.getHandlers()) {
            ROOT.removeHandler(h);
        }
        Formatter formatter = new SimpleFormatter();
        ROOT.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (isLoggable(record)) {
                    sink.log(record.getLevel(), record.getLoggerName(), formatter.formatMessage(record), record.getThrown());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        ROOT.setUseParentHandlers(false);
        ROOT.setLevel(Level.FINE);
    }

    /** Back to the JUL default (the console). For tests. */
    static synchronized void reset() {
        for (Handler h : ROOT.getHandlers()) {
            ROOT.removeHandler(h);
        }
        ROOT.setUseParentHandlers(true);
        ROOT.setLevel(null);
    }
}
