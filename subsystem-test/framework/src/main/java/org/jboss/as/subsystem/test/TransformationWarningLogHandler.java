/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.jboss.as.subsystem.test;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * Log handler that intercepts transformation warnings logged to the
 * {@code org.jboss.as.controller.transformer} logger hierarchy and routes them
 * to a per-thread {@link Consumer}.
 *
 */
class TransformationWarningLogHandler extends Handler {

    private static final String TARGET_LOGGER_NAME = "org.jboss.as.controller.transformer";
    // Strong reference to prevent the Logger from being garbage-collected
    private static final Logger TARGET_LOGGER = Logger.getLogger(TARGET_LOGGER_NAME);
    private static final TransformationWarningLogHandler INSTANCE = new TransformationWarningLogHandler();
    private static int activeRegistrations = 0;

    private static final ThreadLocal<Consumer<String>> CURRENT_CONSUMER = new ThreadLocal<>();

    static class Registration implements AutoCloseable {
        private final Consumer<String> previous;
        private boolean closed;

        private Registration(Consumer<String> previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            synchronized (INSTANCE) {
                if (closed) {
                    return;
                }
                closed = true;
                try {
                    if (previous != null) {
                        CURRENT_CONSUMER.set(previous);
                    } else {
                        CURRENT_CONSUMER.remove();
                    }
                } finally {
                    if (--activeRegistrations == 0) {
                        TARGET_LOGGER.removeHandler(INSTANCE);
                    }
                }
            }
        }
    }

    private TransformationWarningLogHandler() {
    }

    /**
     * Attaches a consumer for the current thread. The returned {@link Registration}
     * restores any previous consumer or clears the current thread's registration upon close.
     *
     * @param consumer the consumer to receive transformation warning messages
     * @return a {@link Registration} to remove or restore the consumer
     */
    static Registration attach(Consumer<String> consumer) {
        Objects.requireNonNull(consumer, "consumer cannot be null");
        synchronized (INSTANCE) {
            if (activeRegistrations == 0) {
                TARGET_LOGGER.addHandler(INSTANCE);
            }
            activeRegistrations++;
            Consumer<String> previous = CURRENT_CONSUMER.get();
            CURRENT_CONSUMER.set(consumer);
            return new Registration(previous);
        }
    }

    static boolean isAttached() {
        synchronized (INSTANCE) {
            return activeRegistrations > 0;
        }
    }

    @Override
    public void publish(LogRecord record) {
        if (record == null) {
            return;
        }
        Consumer<String> consumer = CURRENT_CONSUMER.get();
        if (consumer == null) {
            return;
        }
        Object[] params = record.getParameters();
        if (params != null && params.length > 1 && params[1] instanceof Iterable<?>) {
            for (Object problem : (Iterable<?>) params[1]) {
                if (problem != null) {
                    consumer.accept(cleanMessage(problem.toString()));
                }
            }
        } else if (record.getMessage() != null && !record.getMessage().isEmpty()) {
            consumer.accept(cleanMessage(record.getMessage()));
        }
    }

    private static String cleanMessage(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.trim();
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() throws SecurityException {
    }
}
