/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager;

import org.jboss.logmanager.ConfiguratorFactory;
import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.LogContextConfigurator;
import org.jboss.logmanager.Logger;
import org.jboss.logmanager.StandardOutputStreams;
import org.wildfly.core.logmanager.config.LogContextConfiguration;
import org.jboss.logmanager.configuration.ContextConfiguration;

/**
 * Creates the {@link LogContextConfigurator} that {@link org.jboss.logmanager.LogManager} uses to configure a log
 * context from a {@code logging.properties} file.
 * <p>
 * The log manager uses the factory with the lowest {@linkplain #priority() priority}. This factory returns {@code 0},
 * which is lower than the {@code 100} of the log manager's default factory.
 * </p>
 * <p>
 * A call to {@link LogContextConfigurator#configure(LogContext, java.io.InputStream) configure} with an input stream
 * replaces the configuration attached to the log context. A call with a {@code null} input stream configures the log
 * context only if this factory has not configured it before, so a later call to
 * {@link java.util.logging.LogManager#readConfiguration()} does not replace the configuration.
 * </p>
 * <p>
 * The previous configuration is reset with {@link LogContextConfiguration#reset(ContextConfiguration)}, which keeps
 * existing loggers in the logger tree, so loggers obtained before the call use the new configuration. If the input
 * stream is {@code null}, the configuration is read from the URL in the {@code logging.configuration} system property,
 * or from {@code logging.properties} on the class path. If neither exists, an empty configuration is attached. If the
 * configuration fails, the failure is printed to the standard error stream and is not thrown.
 * </p>
 *
 * @author <a href="mailto:jperkins@ibm.com">James R. Perkins</a>
 */
public class WildFlyConfiguratorFactory implements ConfiguratorFactory {
    private static final Logger.AttachmentKey<Boolean> CONFIGURED_KEY = new Logger.AttachmentKey<>();

    @Override
    public LogContextConfigurator create() {
        return (logContext, inputStream) -> {
            final LogContext context = logContext == null ? WildFlyLogContextSelector.getContextSelector()
                    .getLogContext() : logContext;
            // readConfiguration() configures a log context once; readConfiguration(InputStream) always replaces it
            final boolean configured = context.attachIfAbsent(CONFIGURED_KEY, Boolean.TRUE) != null;
            if (inputStream == null && configured) {
                return;
            }
            final ContextConfiguration previous = context.detach(ContextConfiguration.CONTEXT_CONFIGURATION_KEY);
            if (previous != null) {
                LogContextConfiguration.reset(previous);
            }
            try {
                LogContextConfiguration.create(context, inputStream);
            } catch (Throwable t) {
                // The JDK's LogManager swallows exceptions thrown while reading the primordial configuration
                StandardOutputStreams.printError(t, "Failed to read or configure the log manager%n");
            }
        };
    }

    @Override
    public int priority() {
        return 0;
    }
}
