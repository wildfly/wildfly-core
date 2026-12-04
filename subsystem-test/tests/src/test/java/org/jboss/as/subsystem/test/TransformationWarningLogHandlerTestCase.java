/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.jboss.as.subsystem.test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.Assert;
import org.junit.Test;

/**
 * Tests for {@link TransformationWarningLogHandler}.
 */
public class TransformationWarningLogHandlerTestCase {

    private static final Logger TARGET_LOGGER = Logger.getLogger("org.jboss.as.controller.transformer.testhost");
    private static final Logger PARENT_LOGGER = Logger.getLogger("org.jboss.as.controller.transformer");

    @Test
    public void testBasicInterceptionAndCleaning() throws Exception {
        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        Assert.assertEquals(0, PARENT_LOGGER.getHandlers().length);

        List<String> warnings = new ArrayList<>();
        try (TransformationWarningLogHandler.Registration ignored = TransformationWarningLogHandler.attach(warnings::add)) {
            Assert.assertTrue(TransformationWarningLogHandler.isAttached());
            Assert.assertEquals(1, PARENT_LOGGER.getHandlers().length);

            LogRecord record = new LogRecord(Level.WARNING, "Problems found: {1}");
            record.setParameters(new Object[]{"testhost", Collections.singleton("\t\tProblem message 1\n")});
            TARGET_LOGGER.log(record);
        }

        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        Assert.assertEquals(0, PARENT_LOGGER.getHandlers().length);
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
        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        List<String> outerWarnings = new ArrayList<>();
        List<String> innerWarnings = new ArrayList<>();

        try (TransformationWarningLogHandler.Registration outer = TransformationWarningLogHandler.attach(outerWarnings::add)) {
            Assert.assertTrue(TransformationWarningLogHandler.isAttached());
            emitWarning("Outer warning 1");

            try (TransformationWarningLogHandler.Registration inner = TransformationWarningLogHandler.attach(innerWarnings::add)) {
                Assert.assertTrue(TransformationWarningLogHandler.isAttached());
                emitWarning("Inner warning 1");
            }

            Assert.assertTrue(TransformationWarningLogHandler.isAttached());
            emitWarning("Outer warning 2");
        }

        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        Assert.assertEquals(0, PARENT_LOGGER.getHandlers().length);
        Assert.assertEquals(2, outerWarnings.size());
        Assert.assertEquals("Outer warning 1", outerWarnings.get(0));
        Assert.assertEquals("Outer warning 2", outerWarnings.get(1));

        Assert.assertEquals(1, innerWarnings.size());
        Assert.assertEquals("Inner warning 1", innerWarnings.get(0));
    }

    @Test
    public void testIdempotentClose() {
        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        List<String> warnings = new ArrayList<>();
        TransformationWarningLogHandler.Registration reg = TransformationWarningLogHandler.attach(warnings::add);
        Assert.assertTrue(TransformationWarningLogHandler.isAttached());

        reg.close();
        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        Assert.assertEquals(0, PARENT_LOGGER.getHandlers().length);

        // Closing again should not throw and should not corrupt the active count
        reg.close();
        Assert.assertFalse(TransformationWarningLogHandler.isAttached());

        // A new attachment should still work properly
        try (TransformationWarningLogHandler.Registration reg2 = TransformationWarningLogHandler.attach(warnings::add)) {
            Assert.assertTrue(TransformationWarningLogHandler.isAttached());
        }
        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        Assert.assertEquals(0, PARENT_LOGGER.getHandlers().length);
    }

    @Test
    public void testDirectMessageInterception() throws Exception {
        List<String> warnings = new ArrayList<>();
        try (TransformationWarningLogHandler.Registration ignored = TransformationWarningLogHandler.attach(warnings::add)) {
            LogRecord record = new LogRecord(Level.WARNING, "\t\tDirect warning message\n");
            TARGET_LOGGER.log(record);
        }

        Assert.assertEquals(1, warnings.size());
        Assert.assertEquals("Direct warning message", warnings.get(0));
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
                    try (TransformationWarningLogHandler.Registration ignored = TransformationWarningLogHandler.attach(captured::add)) {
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
        Assert.assertFalse(TransformationWarningLogHandler.isAttached());
        Assert.assertEquals(0, PARENT_LOGGER.getHandlers().length);
    }

    private static void emitWarning(String message) {
        LogRecord record = new LogRecord(Level.WARNING, "Problems found: {1}");
        record.setParameters(new Object[]{"testhost", Collections.singleton("\t\t" + message + "\n")});
        TARGET_LOGGER.log(record);
    }
}
