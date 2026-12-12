/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager.config;

import static java.util.Arrays.asList;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.jboss.logmanager.StandardOutputStreams;
import org.jboss.logmanager.configuration.ConfigurationResource;
import org.jboss.modules.Module;
import org.jboss.modules.ModuleLoader;

/**
 * @author <a href="mailto:david.lloyd@redhat.com">David M. Lloyd</a>
 */
abstract class AbstractPropertyConfiguration<T, C extends AbstractPropertyConfiguration<T, C>> extends AbstractBasicConfiguration<T, C> implements ObjectConfigurable<T>, PropertyConfigurable {
    private final Class<? extends T> actualClass;
    private final ClassLoader classLoader;
    private final String moduleName;
    private final String className;
    private final String[] constructorProperties;
    private final Map<String, ValueExpression<String>> properties = new LinkedHashMap<>(0);
    private final Map<String, Method> postConfigurationMethods = new LinkedHashMap<>();

    protected AbstractPropertyConfiguration(final Class<T> baseClass, final LogContextConfiguration configuration, final Map<String, C> configs, final String name, final String moduleName, final String className, final String[] constructorProperties) {
        super(name, configuration, configs);
        this.moduleName = moduleName;
        this.className = className;
        if (className == null) {
            throw new IllegalArgumentException("className is null");
        }
        this.constructorProperties = constructorProperties;
        final ClassLoader classLoader;
        if (moduleName != null) try {
            classLoader = ModuleFinder.getClassLoader(moduleName);
            this.classLoader = classLoader;
        } catch (Throwable e) {
            throw new IllegalArgumentException(String.format("Failed to load module \"%s\" for %s \"%s\"", moduleName, getDescription(), name), e);
        }
        else {
            classLoader = getClass().getClassLoader();
            this.classLoader = null;
        }
        final Class<? extends T> actualClass;
        try {
            actualClass = Class.forName(className, true, classLoader).asSubclass(baseClass);
        } catch (Exception e) {
            throw new IllegalArgumentException(String.format("Failed to load class \"%s\" for %s \"%s\"", className, getDescription(), name), e);
        }
        this.actualClass = actualClass;
    }

    ConfigAction<T> getConstructAction() {
        return new ConstructAction();
    }

    abstract void addConfigurationResource(ConfigurationResource<T> resource);

    class ConstructAction implements ConfigAction<T> {

        public T validate() throws IllegalArgumentException {
            final int length = constructorProperties.length;
            final Class<?>[] paramTypes = new Class<?>[length];
            for (int i = 0; i < length; i++) {
                final String property = constructorProperties[i];
                final Class<?> type = WrappedAction.execute(() -> getConstructorPropertyType(actualClass, property), classLoader);
                if (type == null) {
                    throw new IllegalArgumentException(String.format("No property named \"%s\" for %s \"%s\"", property, getDescription(), getName()));
                }
                paramTypes[i] = type;
            }
            final Constructor<? extends T> constructor = WrappedAction.execute(() -> {
                try {
                    return actualClass.getConstructor(paramTypes);
                } catch (Exception e) {
                    throw new IllegalArgumentException(String.format("Failed to locate constructor in class \"%s\" for %s \"%s\"", className, getDescription(), getName()), e);
                }
            }, classLoader);
            final Object[] params = new Object[length];
            for (int i = 0; i < length; i++) {
                final String property = constructorProperties[i];
                if (!properties.containsKey(property)) {
                    throw new IllegalArgumentException(String.format("No property named \"%s\" is configured on %s \"%s\"", property, getDescription(), getName()));
                }
                final ValueExpression<String> valueExpression = properties.get(property);
                final Object value = getConfiguration().getValue(actualClass, property, paramTypes[i], valueExpression, true).get();
                params[i] = value;
            }
            return WrappedAction.execute(() -> {
                try {
                    return constructor.newInstance(params);
                } catch (Exception e) {
                    throw new IllegalArgumentException(String.format("Failed to instantiate class \"%s\" for %s \"%s\"", className, getDescription(), getName()), e);
                }
            }, classLoader);
        }

        public void applyPreCreate(final T param) {
            addConfigurationResource(ConfigurationResource.of(param));
        }

        public void applyPostCreate(T param) {
        }

        public void rollback() {
            getConfigs().remove(getName());
        }
    }

    public String getModuleName() {
        return moduleName;
    }

    public String getClassName() {
        return className;
    }

    static boolean contains(Object[] array, Object val) {
        for (Object o : array) {
            if (o.equals(val)) return true;
        }
        return false;
    }

    public void setPropertyValueString(final String propertyName, final String value) throws IllegalArgumentException {
        if (isRemoved()) {
            throw new IllegalArgumentException(String.format("Cannot set property \"%s\" on %s \"%s\" (removed)", propertyName, getDescription(), getName()));
        }
        if (propertyName == null) {
            throw new IllegalArgumentException("propertyName is null");
        }
        setPropertyValueExpression(propertyName, ValueExpression.STRING_RESOLVER.resolve(value));
    }

    public String getPropertyValueString(final String propertyName) {
        return getPropertyValueExpression(propertyName).getResolvedValue();
    }

    @Override
    public ValueExpression<String> getPropertyValueExpression(final String propertyName) {
        return properties.getOrDefault(propertyName, ValueExpression.NULL_STRING_EXPRESSION);
    }

    @Override
    public void setPropertyValueExpression(final String propertyName, final String expression) {
        if (isRemoved()) {
            throw new IllegalArgumentException(String.format("Cannot set property \"%s\" on %s \"%s\" (removed)", propertyName, getDescription(), getName()));
        }
        if (propertyName == null) {
            throw new IllegalArgumentException("propertyName is null");
        }
        setPropertyValueExpression(propertyName, ValueExpression.STRING_RESOLVER.resolve(expression));
    }

    private void setPropertyValueExpression(final String propertyName, final ValueExpression<String> expression) {
        final boolean replacement = properties.containsKey(propertyName);
        final boolean constructorProp = contains(constructorProperties, propertyName);
        final Method setter = WrappedAction.execute(() -> getPropertySetter(actualClass, propertyName), classLoader);
        if (setter == null && !constructorProp) {
            throw new IllegalArgumentException(String.format("No property \"%s\" setter found for %s \"%s\"", propertyName, getDescription(), getName()));
        }
        final ValueExpression<String> oldValue = properties.put(propertyName, expression);
        getConfiguration().addAction(new ConfigAction<ConfigurationResource<?>>() {
            public ConfigurationResource<?> validate() throws IllegalArgumentException {
                if (setter == null) {
                    return ConfigurationResources.NULL_OBJECT;
                }
                return WrappedAction.execute(() -> {
                    final Class<?> propertyType = getPropertyType(actualClass, propertyName);
                    if (propertyType == null) {
                        throw new IllegalArgumentException(String.format("No property \"%s\" type could be determined for %s \"%s\"", propertyName, getDescription(), getName()));
                    }
                    return getConfiguration().getValue(actualClass, propertyName, propertyType, expression, false);
                }, classLoader);
            }

            public void applyPreCreate(final ConfigurationResource<?> param) {
                addPostConfigurationActions();
            }

            public void applyPostCreate(final ConfigurationResource<?> param) {
                if (setter != null) {
                    WrappedAction.execute(() -> {
                        final T instance = getInstance();
                        try {
                            setter.invoke(instance, param.get());
                        } catch (Throwable e) {
                            StandardOutputStreams.printError(e, "Failed to invoke setter %s with value %s.%n", setter.getName(), param.get());
                        }
                    }, classLoader);
                }
            }

            public void rollback() {
                WrappedAction.execute(() -> {
                    final Class<?> propertyType = getPropertyType(actualClass, propertyName);
                    if (propertyType == null) {
                        // We don't want the rest of the rollback to fail so we'll just log a message
                        StandardOutputStreams.printError("No property \"%s\" type could be determined for %s \"%s\"%n", propertyName, getDescription(), getName());
                        return;
                    }
                    final ConfigurationResource<?> producer;
                    if (replacement) {
                        properties.put(propertyName, oldValue);
                        producer = getConfiguration().getValue(actualClass, propertyName, propertyType, oldValue, true);
                    } else {
                        properties.remove(propertyName);
                        producer = getDefaultValue(propertyType);
                    }
                    if (setter != null) {
                        // Get the reference instance, the old value and reset to the old value
                        final T instance = getInstance();
                        if (instance != null) {
                            try {
                                setter.invoke(instance, producer.get());
                            } catch (Throwable e) {
                                StandardOutputStreams.printError(e, "Failed to invoke setter %s with value %s.%n", setter.getName(), producer.get());
                            }
                        } else {
                            // If the instance is not available don't keep the property
                            properties.remove(propertyName);
                        }
                    }
                }, classLoader);
            }
        });
    }

    public boolean hasProperty(final String propertyName) {
        return properties.containsKey(propertyName);
    }

    public boolean removeProperty(final String propertyName) {
        if (isRemoved()) {
            throw new IllegalArgumentException(String.format("Cannot remove property \"%s\" on %s \"%s\" (removed)", propertyName, getDescription(), getName()));
        }
        final Method setter = WrappedAction.execute(() -> getPropertySetter(actualClass, propertyName), classLoader);
        if (setter == null) {
            throw new IllegalArgumentException(String.format("No property \"%s\" setter found for %s \"%s\"", propertyName, getDescription(), getName()));
        }
        final ValueExpression<String> oldValue = properties.remove(propertyName);
        if (oldValue != null) {
            getConfiguration().addAction(new ConfigAction<ConfigurationResource<?>>() {
                public ConfigurationResource<?> validate() throws IllegalArgumentException {
                    return WrappedAction.execute(() -> {
                        final Class<?> propertyType = getPropertyType(actualClass, propertyName);
                        if (propertyType == null) {
                            throw new IllegalArgumentException(String.format("No property \"%s\" type could be determined for %s \"%s\"", propertyName, getDescription(), getName()));
                        }
                        return getDefaultValue(propertyType);
                    }, classLoader);
                }

                public void applyPreCreate(final ConfigurationResource<?> param) {
                    addPostConfigurationActions();
                }

                public void applyPostCreate(final ConfigurationResource<?> param) {
                    WrappedAction.execute(() -> {
                        final T instance = getInstance();
                        try {
                            setter.invoke(instance, param.get());
                        } catch (Throwable e) {
                            StandardOutputStreams.printError(e, "Failed to invoke setter %s with value %s.%n", setter.getName(), param.get());
                        }
                    }, classLoader);
                }

                public void rollback() {
                    WrappedAction.execute(() -> {
                        // We need to once again determine the property type
                        final Class<?> propertyType = getPropertyType(actualClass, propertyName);
                        if (propertyType == null) {
                            // We don't want the rest of the rollback to fail so we'll just log a message
                            StandardOutputStreams.printError("No property \"%s\" type could be determined for %s \"%s\"%n", propertyName, getDescription(), getName());
                            return;
                        }
                        // Get the reference instance, the old value and reset to the old value
                        final T instance = getInstance();
                        final ConfigurationResource<?> producer = getConfiguration().getValue(actualClass, propertyName, propertyType, oldValue, true);
                        try {
                            setter.invoke(instance, producer.get());
                        } catch (Throwable e) {
                            StandardOutputStreams.printError(e, "Failed to invoke setter %s with value %s.%n", setter.getName(), producer.get());
                        }
                    }, classLoader);
                }
            });
            return true;
        }
        return false;
    }

    public List<String> getPropertyNames() {
        return new ArrayList<String>(properties.keySet());
    }

    Class<? extends T> getActualClass() {
        return actualClass;
    }

    @Override
    public List<String> getConstructorProperties() {
        return Arrays.asList(constructorProperties);
    }

    @Override
    public List<String> getPostConfigurationMethods() {
        return new ArrayList<>(postConfigurationMethods.keySet());
    }

    @Override
    public void setPostConfigurationMethods(final String... methodNames) {
        setPostConfigurationMethods(asList(methodNames));
    }

    @Override
    public void setPostConfigurationMethods(final List<String> methodNames) {
        final Map<String, Method> oldMethods = new LinkedHashMap<String, Method>(postConfigurationMethods);
        postConfigurationMethods.clear();
        final LinkedHashSet<String> names = new LinkedHashSet<String>(methodNames);
        getConfiguration().addAction(new ConfigAction<Map<String, Method>>() {
            @Override
            public Map<String, Method> validate() throws IllegalArgumentException {
                final Map<String, Method> result = new LinkedHashMap<String, Method>();
                for (String methodName : names) {
                    WrappedAction.execute(() -> {
                        try {
                            result.put(methodName, actualClass.getMethod(methodName));
                        } catch (NoSuchMethodException e) {
                            throw new IllegalArgumentException(String.format("Method '%s' not found on '%s'", methodName, actualClass.getName()));
                        }
                    }, classLoader);
                }
                return result;
            }

            @Override
            public void applyPreCreate(final Map<String, Method> param) {
            }

            @Override
            public void applyPostCreate(final Map<String, Method> param) {
                postConfigurationMethods.clear();
                postConfigurationMethods.putAll(param);
                addPostConfigurationActions(true);
            }

            @Override
            public void rollback() {
                postConfigurationMethods.clear();
                postConfigurationMethods.putAll(oldMethods);
                addPostConfigurationActions(true);
            }
        });
    }

    protected final void addPostConfigurationActions() {
        addPostConfigurationActions(false);
    }

    private void addPostConfigurationActions(final boolean replace) {
        final String name = className + "." + getName();
        final LogContextConfiguration configuration = getConfiguration();
        if (!replace && configuration.postConfigurationActionsExist(name)) {
            return;
        }
        final Deque<ConfigAction<?>> queue = new ArrayDeque<>(postConfigurationMethods.size());
        for (final String methodName : postConfigurationMethods.keySet()) {
            final ConfigAction<Method> configAction = new ConfigAction<>() {

                public Method validate() throws IllegalArgumentException {
                    final Method result = postConfigurationMethods.get(methodName);
                    if (result == null) {
                        throw new IllegalArgumentException(String.format("Method '%s' not found on '%s'", methodName, actualClass.getName()));
                    }
                    return result;
                }

                public void applyPreCreate(final Method param) {
                }

                public void applyPostCreate(final Method param) {
                    WrappedAction.execute(() -> {
                        final T instance = getInstance();
                        try {
                            param.invoke(instance);
                        } catch (Throwable e) {
                            StandardOutputStreams.printError(e, "Failed to invoke method %s.%n", param.getName());
                        }
                    }, classLoader);
                }

                public void rollback() {
                    // ignore any rollbacks at this point
                }
            };
            queue.addLast(configAction);
        }
        configuration.addPostConfigurationActions(name, queue);
    }

    protected final Deque<?> removePostConfigurationActions() {
        final String name = className + "." + getName();
        return getConfiguration().removePostConfigurationActions(name);
    }

    private static Class<?> getPropertyType(Class<?> clazz, String propertyName) {
        final Method setter = getPropertySetter(clazz, propertyName);
        return setter != null ? setter.getParameterTypes()[0] : null;
    }

    private static Class<?> getConstructorPropertyType(Class<?> clazz, String propertyName) {
        final Method getter = getPropertyGetter(clazz, propertyName);
        return getter != null ? getter.getReturnType() : getPropertyType(clazz, propertyName);
    }

    private static Method getPropertySetter(Class<?> clazz, String propertyName) {
        final String upperPropertyName = Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        final String set = "set" + upperPropertyName;
        for (Method method : clazz.getMethods()) {
            if ((method.getName()
                    .equals(set) && Modifier.isPublic(method.getModifiers())) && method.getParameterTypes().length == 1) {
                return method;
            }
        }
        return null;
    }

    private static Method getPropertyGetter(Class<?> clazz, String propertyName) {
        final String upperPropertyName = Character.toUpperCase(propertyName.charAt(0)) + propertyName.substring(1);
        final Pattern pattern = Pattern.compile("(get|has|is)(" + Pattern.quote(upperPropertyName) + ")");
        for (Method method : clazz.getMethods()) {
            if ((pattern.matcher(method.getName())
                    .matches() && Modifier.isPublic(method.getModifiers())) && method.getParameterTypes().length == 0) {
                return method;
            }
        }
        return null;
    }

    private static ConfigurationResource<?> getDefaultValue(final Class<?> paramType) {
        if (paramType == boolean.class) {
            return ConfigurationResource.of(Boolean.FALSE);
        } else if (paramType == byte.class) {
            return ConfigurationResource.of((byte) 0x00);
        } else if (paramType == short.class) {
            return ConfigurationResource.of((short) 0);
        } else if (paramType == int.class) {
            return ConfigurationResource.of(0);
        } else if (paramType == long.class) {
            return ConfigurationResource.of(0L);
        } else if (paramType == float.class) {
            return ConfigurationResource.of(0.0f);
        } else if (paramType == double.class) {
            return ConfigurationResource.of(0.0d);
        } else if (paramType == char.class) {
            return ConfigurationResource.of((char) 0x00);
        } else {
            return ConfigurationResources.NULL_OBJECT;
        }
    }

    static class ModuleFinder {

        private ModuleFinder() {
        }

        static ClassLoader getClassLoader(final String moduleName) throws Exception {
            ModuleLoader moduleLoader = ModuleLoader.forClass(ModuleFinder.class);
            if (moduleLoader == null) {
                moduleLoader = Module.getBootModuleLoader();
            }
            return moduleLoader.loadModule(moduleName).getClassLoader();
        }
    }
}
