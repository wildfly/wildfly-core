/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Properties;
import java.util.logging.Handler;

import org.jboss.logmanager.ExtHandler;
import org.jboss.logmanager.Level;
import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.LogContextConfigurator;
import org.jboss.logmanager.Logger;
import org.jboss.logmanager.configuration.ContextConfiguration;
import org.junit.jupiter.api.Test;
import org.wildfly.core.logmanager.config.LogContextConfiguration;

/**
 * Tests that reconfiguring a log context applies the new configuration to loggers obtained before the
 * reconfiguration, for example loggers held in static fields, and closes the previous configuration's handlers.
 */
class LogContextReconfigureTestCase {

    private static final String LOGGER_NAME = "org.wildfly.core.logmanager.test";
    private static final String HANDLER_NAME = "TEST";

    @Test
    void resetKeepsExistingLoggers() throws Exception {
        try (LogContext context = LogContext.create()) {
            final Logger logger = context.getLogger(LOGGER_NAME);

            final LogContextConfiguration first = LogContextConfiguration.create(context, createProperties("INFO"));
            final TestHandler firstHandler = getTestHandler(first);
            assertFalse(logger.isLoggable(Level.DEBUG));

            LogContextConfiguration.reset(context.detach(ContextConfiguration.CONTEXT_CONFIGURATION_KEY));
            assertTrue(firstHandler.closed, "The handler from the first configuration was not closed");

            final LogContextConfiguration second = LogContextConfiguration.create(context, createProperties("DEBUG"));

            assertTrue(logger.isLoggable(Level.DEBUG), "The existing logger did not use the new configuration");
            assertEquals(Level.DEBUG, logger.getLevel());
            assertNotSame(firstHandler, getTestHandler(second));
        }
    }

    @Test
    void configuratorReplacesPreviousConfiguration() throws Exception {
        try (LogContext context = LogContext.create()) {
            final Logger logger = context.getLogger(LOGGER_NAME);
            final LogContextConfigurator configurator = new WildFlyConfiguratorFactory().create();

            configurator.configure(context, toInputStream(createProperties("INFO")));
            final TestHandler firstHandler = getTestHandler(context);
            assertFalse(logger.isLoggable(Level.DEBUG));

            configurator.configure(context, toInputStream(createProperties("DEBUG")));

            assertTrue(firstHandler.closed, "The handler from the first configuration was not closed");
            assertTrue(logger.isLoggable(Level.DEBUG), "The existing logger did not use the new configuration");
            assertEquals(Level.DEBUG, logger.getLevel());
            final TestHandler secondHandler = getTestHandler(context);
            assertNotSame(firstHandler, secondHandler);
            assertFalse(secondHandler.closed);
        }
    }

    @Test
    void configuratorWithoutInputStreamDoesNotReplaceConfiguration() throws Exception {
        try (LogContext context = LogContext.create()) {
            new WildFlyConfiguratorFactory().create().configure(context, toInputStream(createProperties("INFO")));
            final ContextConfiguration configuration = context.getAttachment(ContextConfiguration.CONTEXT_CONFIGURATION_KEY);
            final TestHandler handler = getTestHandler(context);

            // The log manager creates a new factory for each readConfiguration() call
            new WildFlyConfiguratorFactory().create().configure(context, null);

            assertSame(configuration, context.getAttachment(ContextConfiguration.CONTEXT_CONFIGURATION_KEY),
                    "The configuration was replaced");
            assertFalse(handler.closed, "The handler was closed");
        }
    }

    @Test
    void configuratorDoesNotThrowOnInvalidConfiguration() throws Exception {
        try (LogContext context = LogContext.create()) {
            final Properties properties = createProperties("INFO");
            properties.setProperty("handler." + HANDLER_NAME, "org.wildfly.core.logmanager.DoesNotExist");
            final LogContextConfigurator configurator = new WildFlyConfiguratorFactory().create();

            assertDoesNotThrow(() -> configurator.configure(context, toInputStream(properties)));
            assertNull(context.getAttachment(ContextConfiguration.CONTEXT_CONFIGURATION_KEY));
        }
    }

    private static TestHandler getTestHandler(final LogContext context) {
        return getTestHandler(context.getAttachment(ContextConfiguration.CONTEXT_CONFIGURATION_KEY));
    }

    private static TestHandler getTestHandler(final ContextConfiguration configuration) {
        final Handler handler = configuration.getHandler(HANDLER_NAME);
        return assertInstanceOf(TestHandler.class, handler);
    }

    private static Properties createProperties(final String level) {
        final Properties properties = new Properties();
        properties.setProperty("loggers", LOGGER_NAME);
        properties.setProperty("logger.level", "INFO");
        properties.setProperty("logger.handlers", HANDLER_NAME);
        properties.setProperty("logger." + LOGGER_NAME + ".level", level);
        properties.setProperty("handler." + HANDLER_NAME, TestHandler.class.getName());
        return properties;
    }

    private static InputStream toInputStream(final Properties properties) {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            properties.store(out, null);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new ByteArrayInputStream(out.toByteArray());
    }

    public static class TestHandler extends ExtHandler {
        volatile boolean closed;

        public TestHandler() {
        }

        @Override
        public void close() throws SecurityException {
            closed = true;
            super.close();
        }
    }
}
