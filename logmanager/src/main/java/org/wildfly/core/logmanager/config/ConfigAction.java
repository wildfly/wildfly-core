/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager.config;

/**
 * @author <a href="mailto:david.lloyd@redhat.com">David M. Lloyd</a>
 * @author <a href="mailto:jperkins@ibm.com">James R. Perkins</a>
 */
interface ConfigAction<T> {
    T validate() throws IllegalArgumentException;

    void applyPreCreate(T param);

    void applyPostCreate(T param);

    void rollback();
}
