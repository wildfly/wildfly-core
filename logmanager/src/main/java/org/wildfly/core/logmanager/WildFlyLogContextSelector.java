/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager;

import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.LogContextSelector;

/**
 * The log context selector to use for the WildFly logging extension.
 *
 * @author <a href="mailto:jperkins@ibm.com">James R. Perkins</a>
 */
public interface WildFlyLogContextSelector extends LogContextSelector {

    /**
     * Register a class loader with a log context.
     *
     * @param classLoader the class loader
     * @param logContext  the log context
     *
     * @throws IllegalArgumentException if the class loader is already associated with a log context
     * @see org.jboss.logmanager.ClassLoaderLogContextSelector#registerLogContext(ClassLoader,
     * org.jboss.logmanager.LogContext)
     */
    void registerLogContext(ClassLoader classLoader, LogContext logContext);

    /**
     * Unregister a class loader/log context association.
     *
     * @param classLoader the class loader
     * @param logContext  the log context
     *
     * @return {@code true} if the association exists and was removed, {@code false} otherwise
     *
     * @see org.jboss.logmanager.ClassLoaderLogContextSelector#unregisterLogContext(ClassLoader,
     * org.jboss.logmanager.LogContext)
     */
    boolean unregisterLogContext(ClassLoader classLoader, LogContext logContext);

    /**
     * Register a class loader which is a known log API, and thus should be skipped over when searching for the
     * log context to use for the caller class.
     *
     * @param apiClassLoader the API class loader
     *
     * @return {@code true} if this class loader was previously unknown, or {@code false} if it was already
     * registered
     *
     * @see org.jboss.logmanager.ClassLoaderLogContextSelector#addLogApiClassLoader(ClassLoader)
     */
    boolean addLogApiClassLoader(ClassLoader apiClassLoader);

    /**
     * Get or create the log context based on the logging profile.
     *
     * @param profileName the logging profile to get or create the log context for
     *
     * @return the log context that was found or a new log context
     */
    LogContext getOrCreateProfile(final String profileName);

    /**
     * Returns the log context associated with the logging profile or {@code null} if the logging profile does not have
     * an associated log context.
     *
     * @param loggingProfile the logging profile associated with the log context
     *
     * @return the log context or {@code null} if the logging profile is not associated with a log context
     */
    LogContext getProfileContext(String loggingProfile);

    /**
     * Checks to see if the logging profile has a log context associated with it.
     *
     * @param loggingProfile the logging profile to check
     *
     * @return {@code true} if the logging profile has an associated log context, otherwise {@code false}
     */
    boolean profileContextExists(String loggingProfile);

    /**
     * Removes the associated log context from the logging profile.
     *
     * @param loggingProfile the logging profile associated with the log context
     *
     * @return the log context that was removed or {@code null} if there was no log context associated
     */
    LogContext removeProfileContext(String loggingProfile);

    static WildFlyLogContextSelector getContextSelector() {
        final LogContextSelector found = LogContext.getLogContextSelector();
        if (found instanceof WildFlyLogContextSelector selector) {
            return selector;
        }
        // We need to create a new instance and wrap the current one
        synchronized (WildFlyLogContextSelector.class) {
            final LogContextSelector doubleCheck = LogContext.getLogContextSelector();
            if (doubleCheck instanceof WildFlyLogContextSelector selector) {
                return selector;
            }
            final WildFlyLogContextSelector wrapped = new WildFlyLogContextSelectorImpl(doubleCheck);
            LogContext.setLogContextSelector(wrapped);
            return wrapped;
        }
    }

    static WildFlyLogContextSelector getEmbeddedContextSelector() {
        final LogContextSelector found = LogContext.getLogContextSelector();
        if (found instanceof EmbeddedLogContextSelector selector) {
            return selector;
        }
        // We need to create a new instance and wrap the current one
        synchronized (WildFlyLogContextSelector.class) {
            final LogContextSelector doubleCheck = LogContext.getLogContextSelector();
            if (doubleCheck instanceof EmbeddedLogContextSelector selector) {
                return selector;
            }
            final WildFlyLogContextSelector embedded = new EmbeddedLogContextSelector();
            LogContext.setLogContextSelector(embedded);
            return embedded;
        }
    }
}
