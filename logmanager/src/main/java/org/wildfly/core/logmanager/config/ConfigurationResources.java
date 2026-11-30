/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager.config;

import java.util.logging.Filter;

import org.jboss.logmanager.configuration.ConfigurationResource;

/**
 *
 * @author <a href="mailto:jperkins@ibm.com">James R. Perkins</a>
 */
class ConfigurationResources {

    static final ConfigurationResource<Object> NULL_OBJECT = nullResource();
    static final ConfigurationResource<Filter> NULL_FILTER = nullResource();

    private static <T> ConfigurationResource<T> nullResource() {
        return new ConfigurationResource<T>() {
            @Override
            public void close() throws Exception {
                // Do nothing
            }

            @Override
            public T get() {
                return null;
            }
        };
    }
}
