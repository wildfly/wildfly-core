/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.util.List;
import java.util.logging.Filter;
import java.util.logging.LogRecord;

import org.jboss.logmanager.ExtLogRecord;
import org.jboss.logmanager.Level;
import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.Logger;
import org.junit.jupiter.api.Test;

/**
 * @author <a href="mailto:jperkins@redhat.com">James R. Perkins</a>
 */
class LogContextConfigurationTestCase {
    private static final String LOGGER_NAME = LogContextConfigurationTestCase.class.getName();
    private static final List<FilterDescription> FILTER_DESCRIPTIONS = List.of(
            new FilterDescription("substituteAll(\"\\\\s\", \"_\")", " test ", "_test_", true),
            new FilterDescription("substituteAll(\"\\\"\", \"'\")", "Test \"quoted\" replacement", "Test 'quoted' replacement", true),
            new FilterDescription("substitute(\"\\\\s\", \"_\")", " test ", "_test ", true),
            new FilterDescription("substitute(\"\\\\n\", \"\\r\\n\")", "Test Unix to Windows\n", "Test Unix to Windows\r\n", true),
            new FilterDescription("accept", "test accept", true),
            new FilterDescription("deny", "test deny", false),
            new FilterDescription("match(\"\\\\f\")", "test match \u000C", true),
            new FilterDescription("match(\"[a-zA-Z \\\"]+\")", "Test \"quoted\" text", true),
            new FilterDescription("match(\"\\\\s+\")", "test_match_no_spaces", false),
            new FilterDescription("not(match(\"\\\\b\"))", "Test word boundaries", false)
    );

    @Test
    void filterParsing() throws Exception {
        try (LogContext context = LogContext.create()) {
            final LogContextConfiguration configuration = LogContextConfiguration.getInstance(context);
            final LoggerConfiguration loggerConfiguration = configuration.addLoggerConfiguration(LOGGER_NAME);
            final Logger logger = context.getLogger(LOGGER_NAME);

            for (FilterDescription description : FILTER_DESCRIPTIONS) {
                // Set the filter and commit
                loggerConfiguration.setFilter(description.filterExpression);
                configuration.commit();
                assertFilter(logger, description);
            }
        }
    }

    @Test
    void namedFilter() throws Exception {
        assertNamedFilter(new FilterDescription("test", "test named filter", "test named filter | filtered", true));
    }

    @Test
    void embeddedNamedFilter() throws Exception {
        assertNamedFilter(new FilterDescription("all(test)", "test named filter", "test named filter | filtered", true));
    }

    private static void assertNamedFilter(final FilterDescription description) throws Exception {
        try (LogContext context = LogContext.create()) {
            final LogContextConfiguration configuration = LogContextConfiguration.getInstance(context);
            final LoggerConfiguration loggerConfiguration = configuration.addLoggerConfiguration(LOGGER_NAME);
            final Logger logger = context.getLogger(LOGGER_NAME);

            configuration.addFilterConfiguration(null, TestFilter.class.getName(), "test");
            loggerConfiguration.setFilter(description.filterExpression);
            configuration.commit();
            assertFilter(logger, description);
        }
    }

    private static void assertFilter(final Logger logger, final FilterDescription description) {
        final ExtLogRecord record = new ExtLogRecord(Level.INFO, description.logMessage, Logger.class.getName());
        record.setLoggerName(LOGGER_NAME);

        final Filter filter = logger.getFilter();
        assertNotNull(filter, () -> "Expected a filter on the logger, but one was not found: " + description);
        assertEquals(description.isLoggable, filter.isLoggable(record), () -> "Filter.isLoggable() test failed: " + description);
        assertEquals(description.expectedMessage, record.getMessage(), () -> "Unexpected message: " + description);
    }

    private record FilterDescription(String filterExpression, String logMessage, String expectedMessage,
                                     boolean isLoggable) {
        private FilterDescription(final String filterExpression, final String message, final boolean isLoggable) {
            this(filterExpression, message, message, isLoggable);
        }
    }

    public static class TestFilter implements Filter {

        @Override
        public boolean isLoggable(final LogRecord record) {
            record.setMessage(record.getMessage() + " | filtered");
            return true;
        }
    }
}
