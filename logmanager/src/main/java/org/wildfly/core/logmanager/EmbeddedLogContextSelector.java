/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager;

import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.StandardOutputStreams;
import org.jboss.logmanager.configuration.ContextConfiguration;
import org.wildfly.core.logmanager.config.LogContextConfiguration;

/**
 * @author <a href="mailto:jperkins@ibm.com">James R. Perkins</a>
 */
class EmbeddedLogContextSelector extends WildFlyLogContextSelectorImpl {
    private static final LogContext CONTEXT = LogContext.create(true);

    EmbeddedLogContextSelector() {
        super(CONTEXT);
        clearLogContext();
    }

    private static void clearLogContext() {
        // Remove the configuration and reset the loggers. Do not close the log context, as that would remove the
        // loggers from the logger tree, and static loggers would not use the next configuration.
        final ContextConfiguration configuration = CONTEXT.detach(ContextConfiguration.CONTEXT_CONFIGURATION_KEY);
        if (configuration != null) {
            try {
                LogContextConfiguration.reset(configuration);
            } catch (Exception e) {
                StandardOutputStreams.printError(e, "Failed to reset the configuration.");
            }
        }
    }
}
