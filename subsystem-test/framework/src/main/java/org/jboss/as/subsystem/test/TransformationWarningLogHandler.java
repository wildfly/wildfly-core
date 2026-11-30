/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.jboss.as.subsystem.test;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);

    private static final ThreadLocal<Consumer<String>> CURRENT_CONSUMER = new ThreadLocal<>();

    @FunctionalInterface
    interface Registration extends AutoCloseable {
        @Override
        void close();
    }

    private TransformationWarningLogHandler() {
    }

    private static void ensureInstalled() {
        if (INSTALLED.compareAndSet(false, true)) {
            TARGET_LOGGER.addHandler(INSTANCE);
        }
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
        ensureInstalled();
        Consumer<String> previous = CURRENT_CONSUMER.get();
        CURRENT_CONSUMER.set(consumer);
        return () -> {
            if (previous != null) {
                CURRENT_CONSUMER.set(previous);
            } else {
                CURRENT_CONSUMER.remove();
            }
        };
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
        } else {
            String msg = record.getMessage();
            if (msg != null && !msg.isEmpty()) {
                int start = msg.indexOf("produced the following warning(s): [");
                if (start != -1 && msg.endsWith("]")) {
                    String inner = msg.substring(start + "produced the following warning(s): [".length(), msg.length() - 1);
                    String[] lines = inner.split("\n\\s*,?\\s*");
                    for (String line : lines) {
                        String cleaned = cleanMessage(line);
                        if (!cleaned.isEmpty()) {
                            consumer.accept(cleaned);
                        }
                    }
                } else {
                    consumer.accept(cleanMessage(msg));
                }
            }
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
