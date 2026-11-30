/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager.config;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Properties;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import org.jboss.logmanager.ExtHandler;
import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.configuration.ContextConfiguration;
import org.jboss.logmanager.handlers.QueueHandler;
import org.junit.jupiter.api.Test;

/**
 * Tests the handler life cycle managed by {@link HandlerConfigurationImpl}.
 */
class HandlerConfigurationTestCase {
    private static final String HANDLER_NAME = "TEST";

    @Test
    void removeHandlerNameDetachesChild() throws Exception {
        try (LogContext context = LogContext.create()) {
            final LogContextConfiguration configuration = LogContextConfiguration.getInstance(context);
            final HandlerConfiguration parent = configuration.addHandlerConfiguration(null, QueueHandler.class.getName(), "parent");
            configuration.addHandlerConfiguration(null, QueueHandler.class.getName(), "child");
            assertTrue(parent.addHandlerName("child"));
            configuration.commit();

            final ExtHandler parentHandler = assertInstanceOf(ExtHandler.class, parent.getInstance());
            final Handler child = configuration.getHandlerConfiguration("child").getInstance();
            assertArrayEquals(new Handler[] {child}, parentHandler.getHandlers());

            assertTrue(parent.removeHandlerName("child"));
            configuration.commit();
            assertEquals(0, parentHandler.getHandlers().length, "The child handler was not removed from the parent handler");
        }
    }

    @Test
    void plainHandlerClosedOnRemove() throws Exception {
        try (LogContext context = LogContext.create()) {
            final LogContextConfiguration configuration = LogContextConfiguration.getInstance(context);
            configuration.addHandlerConfiguration(null, PlainHandler.class.getName(), HANDLER_NAME);
            configuration.commit();
            final PlainHandler handler = getHandler(configuration);

            assertTrue(configuration.removeHandlerConfiguration(HANDLER_NAME));
            configuration.commit();
            assertTrue(handler.closed, "The handler was not closed when it was removed");
        }
    }

    @Test
    void plainHandlerClosedOnRollback() throws Exception {
        try (LogContext context = LogContext.create()) {
            final LogContextConfiguration configuration = LogContextConfiguration.getInstance(context);
            configuration.addHandlerConfiguration(null, PlainHandler.class.getName(), HANDLER_NAME);
            configuration.prepare();
            final PlainHandler handler = getHandler(configuration);

            configuration.forget();
            assertTrue(handler.closed, "The handler was not closed when its construction was rolled back");
        }
    }

    @Test
    void plainHandlerClosedOnReset() throws Exception {
        try (LogContext context = LogContext.create()) {
            final LogContextConfiguration configuration = LogContextConfiguration.getInstance(context);
            configuration.addHandlerConfiguration(null, PlainHandler.class.getName(), HANDLER_NAME);
            configuration.commit();
            final PlainHandler handler = getHandler(configuration);

            LogContextConfiguration.reset(context.detach(ContextConfiguration.CONTEXT_CONFIGURATION_KEY));
            assertTrue(handler.closed, "The handler was not closed when the configuration was reset");
        }
    }

    @Test
    void handlersClosedWhenLogContextClosed() throws Exception {
        final PlainHandler handler;
        try (LogContext context = LogContext.create()) {
            final Properties properties = new Properties();
            properties.setProperty("logger.handlers", HANDLER_NAME);
            properties.setProperty("handler." + HANDLER_NAME, PlainHandler.class.getName());
            final LogContextConfiguration configuration = LogContextConfiguration.create(context, properties);
            handler = getHandler(configuration);
            assertFalse(handler.closed);
        }
        assertTrue(handler.closed, "The handler was not closed when the log context was closed");
    }

    private static PlainHandler getHandler(final LogContextConfiguration configuration) {
        return assertInstanceOf(PlainHandler.class, configuration.getHandlerConfiguration(HANDLER_NAME).getInstance());
    }

    /**
     * A handler that does not extend {@link ExtHandler}, so it does not implement {@link AutoCloseable}.
     */
    public static class PlainHandler extends Handler {
        volatile boolean closed;

        @Override
        public void publish(final LogRecord record) {
        }

        @Override
        public void flush() {
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
