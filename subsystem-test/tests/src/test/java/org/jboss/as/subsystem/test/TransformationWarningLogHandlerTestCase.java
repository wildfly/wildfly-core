/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.jboss.as.subsystem.test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.jboss.as.controller.PathAddress;
import org.jboss.as.controller.PathElement;
import org.jboss.as.controller.transform.TransformationTarget;
import org.jboss.as.controller.transform.TransformersLogger;
import org.junit.Assert;
import org.junit.Test;

/**
 * Tests for {@link TransformationWarningLogHandler}.
 */
public class TransformationWarningLogHandlerTestCase {

    private static final Logger TARGET_LOGGER = Logger.getLogger("org.jboss.as.controller.transformer.testhost");

    @Test
    public void testBasicInterceptionAndCleaning() throws Exception {
        List<String> warnings = new ArrayList<>();
        try (AutoCloseable ignored = TransformationWarningLogHandler.attach(warnings::add)) {
            LogRecord record = new LogRecord(Level.WARNING, "Transformation of the subsystem for the ''testhost'' host produced the following warning(s): {1}");
            record.setParameters(new Object[]{"testhost", Collections.singleton("\t\tProblem message 1\n")});
            TARGET_LOGGER.log(record);
        }

        Assert.assertEquals(1, warnings.size());
        Assert.assertEquals("Problem message 1", warnings.get(0));

        // After closing, no more warnings should be intercepted
        LogRecord afterClose = new LogRecord(Level.WARNING, "Another warning");
        afterClose.setParameters(new Object[]{"testhost", Collections.singleton("\t\tProblem message after close\n")});
        TARGET_LOGGER.log(afterClose);

        Assert.assertEquals(1, warnings.size());
    }

    @Test
    public void testNestedConsumers() throws Exception {
        List<String> outerWarnings = new ArrayList<>();
        List<String> innerWarnings = new ArrayList<>();

        try (AutoCloseable outer = TransformationWarningLogHandler.attach(outerWarnings::add)) {
            emitWarning("Outer warning 1");

            try (AutoCloseable inner = TransformationWarningLogHandler.attach(innerWarnings::add)) {
                emitWarning("Inner warning 1");
            }

            emitWarning("Outer warning 2");
        }

        Assert.assertEquals(2, outerWarnings.size());
        Assert.assertEquals("Outer warning 1", outerWarnings.get(0));
        Assert.assertEquals("Outer warning 2", outerWarnings.get(1));

        Assert.assertEquals(1, innerWarnings.size());
        Assert.assertEquals("Inner warning 1", innerWarnings.get(0));
    }

    @Test
    public void testFallbackFormatting() throws Exception {
        List<String> warnings = new ArrayList<>();
        try (AutoCloseable ignored = TransformationWarningLogHandler.attach(warnings::add)) {
            // Test pre-formatted message fallback
            LogRecord record = new LogRecord(Level.WARNING, "Transformation of the subsystem for the '<unknown>' host produced the following warning(s): [\t\tFallback warning 1\n, \t\tFallback warning 2\n]");
            TARGET_LOGGER.log(record);
        }

        Assert.assertEquals(2, warnings.size());
        Assert.assertEquals("Fallback warning 1", warnings.get(0));
        Assert.assertEquals("Fallback warning 2", warnings.get(1));
    }

    @Test
    public void testTransformersLoggerIntegration() throws Exception {
        TransformationTarget target = (TransformationTarget) Proxy.newProxyInstance(
                TransformationTarget.class.getClassLoader(),
                new Class<?>[]{TransformationTarget.class},
                (proxy, method, args) -> {
                    if ("getHostName".equals(method.getName())) {
                        return "testhost-logger";
                    }
                    return null;
                }
        );
        TransformersLogger logger = TransformersLogger.getLogger(target);

        List<String> warnings = new ArrayList<>();
        Method flushMethod = TransformersLogger.class.getDeclaredMethod("flushLogQueue");
        flushMethod.setAccessible(true);
        try (AutoCloseable ignored = TransformationWarningLogHandler.attach(warnings::add)) {
            logger.logDiscardedResourceWarning(PathAddress.pathAddress(PathElement.pathElement("subsystem", "test"), PathElement.pathElement("child", "one")), "testhost-logger");
            logger.logWarning("Custom warning message");
            flushMethod.invoke(logger);
        }

        Assert.assertEquals(2, warnings.size());
        Assert.assertTrue(warnings.get(0), warnings.stream().anyMatch(w -> w.contains("child")));
        Assert.assertTrue(warnings.get(1), warnings.stream().anyMatch(w -> w.contains("Custom warning message")));
    }

    @Test
    public void testConcurrentIsolation() throws Exception {
        int threadCount = 10;
        int messagesPerThread = 50;
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicReference<Throwable> error = new AtomicReference<>();

        for (int i = 0; i < threadCount; i++) {
            final int threadId = i;
            new Thread(() -> {
                try {
                    startLatch.await(5, TimeUnit.SECONDS);
                    List<String> captured = new ArrayList<>();
                    try (AutoCloseable ignored = TransformationWarningLogHandler.attach(captured::add)) {
                        for (int j = 0; j < messagesPerThread; j++) {
                            emitWarning("Thread-" + threadId + "-msg-" + j);
                        }
                    }
                    Assert.assertEquals(messagesPerThread, captured.size());
                    for (int j = 0; j < messagesPerThread; j++) {
                        Assert.assertEquals("Thread-" + threadId + "-msg-" + j, captured.get(j));
                    }
                } catch (Throwable t) {
                    error.compareAndSet(null, t);
                } finally {
                    doneLatch.countDown();
                }
            }).start();
        }

        startLatch.countDown();
        Assert.assertTrue(doneLatch.await(10, TimeUnit.SECONDS));
        if (error.get() != null) {
            throw new AssertionError("Thread failure", error.get());
        }
    }

    private static void emitWarning(String message) {
        LogRecord record = new LogRecord(Level.WARNING, "Transformation of the subsystem produced: {1}");
        record.setParameters(new Object[]{"testhost", Collections.singleton("\t\t" + message + "\n")});
        TARGET_LOGGER.log(record);
    }
}
