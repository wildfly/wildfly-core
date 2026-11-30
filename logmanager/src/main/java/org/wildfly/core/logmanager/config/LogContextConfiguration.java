/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package org.wildfly.core.logmanager.config;

import static java.lang.Character.isJavaIdentifierPart;
import static java.lang.Character.isJavaIdentifierStart;
import static java.lang.Character.isWhitespace;

import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.logging.ErrorManager;
import java.util.logging.Filter;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;

import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.Logger;
import org.jboss.logmanager.configuration.ConfigurationResource;
import org.jboss.logmanager.configuration.ContextConfiguration;
import org.jboss.logmanager.filters.AcceptAllFilter;
import org.jboss.logmanager.filters.AllFilter;
import org.jboss.logmanager.filters.AnyFilter;
import org.jboss.logmanager.filters.DenyAllFilter;
import org.jboss.logmanager.filters.InvertFilter;
import org.jboss.logmanager.filters.LevelChangingFilter;
import org.jboss.logmanager.filters.LevelFilter;
import org.jboss.logmanager.filters.LevelRangeFilter;
import org.jboss.logmanager.filters.RegexFilter;
import org.jboss.logmanager.filters.SubstituteFilter;

/**
 * A log context configuration.
 *
 * @author <a href="mailto:david.lloyd@redhat.com">David M. Lloyd</a>
 */
public class LogContextConfiguration extends DelegatingContextConfiguration {

    private static final ConfigurationResource<Filter> ACCEPT_FILTER = ConfigurationResource.of(AcceptAllFilter.getInstance());
    private static final ConfigurationResource<Filter> DENY_FILTER = ConfigurationResource.of(DenyAllFilter.getInstance());
    private static final Lock INSTANCE_LOCK = new ReentrantLock();

    private final Map<String, LoggerConfigurationImpl> loggers = new HashMap<>();
    private final Map<String, HandlerConfigurationImpl> handlers = new HashMap<>();
    private final Map<String, FormatterConfigurationImpl> formatters = new HashMap<>();
    private final Map<String, FilterConfigurationImpl> filters = new HashMap<>();
    private final Map<String, ErrorManagerConfigurationImpl> errorManagers = new HashMap<>();
    private final Map<String, PojoConfigurationImpl> pojos = new HashMap<>();

    private final Deque<ConfigAction<?>> transactionState = new ArrayDeque<>();
    private final Map<String, Deque<ConfigAction<?>>> postConfigurationTransactionState = new LinkedHashMap<>();
    private final Deque<ConfigAction<?>> preparedTransactions = new ArrayDeque<>();

    private boolean prepared = false;

    /**
     * Creates a new context configuration.
     *
     * @param context the log context to configure
     */
    LogContextConfiguration(final LogContext context) {
        super(new ContextConfiguration(context));
    }

    /**
     * Creates a context configuration that records its resources in the given configuration.
     * <p>
     * The configurations already in the delegate, for example handlers configured from a {@code logging.properties}
     * file by another configurator, are not visible through the {@code get*Configuration} and {@code get*Names}
     * methods of the new instance.
     * </p>
     *
     * @param delegate the configuration that holds the handlers, filters, formatters, error managers and objects; must
     *                 not be {@code null}
     */
    protected LogContextConfiguration(final ContextConfiguration delegate) {
        super(delegate);
    }

    @Override
    public void close() throws Exception {
        super.close();
        loggers.clear();
        handlers.clear();
        filters.clear();
        formatters.clear();
        errorManagers.clear();
        pojos.clear();
    }

    /**
     * Returns the configuration attached to the log context, attaching a new one if none is attached.
     * <p>
     * If the attached configuration is a {@link ContextConfiguration} that is not a {@code LogContextConfiguration},
     * it is wrapped with {@link #LogContextConfiguration(ContextConfiguration)} and the wrapper replaces it as the
     * attachment. This method is safe to call from multiple threads.
     * </p>
     *
     * @param logContext the log context; must not be {@code null}
     *
     * @return the configuration attached to the log context
     */
    public static LogContextConfiguration getInstance(final LogContext logContext) {
        if (logContext.getAttachment(ContextConfiguration.CONTEXT_CONFIGURATION_KEY) instanceof LogContextConfiguration configuration) {
            return configuration;
        }
        INSTANCE_LOCK.lock();
        try {
            final ContextConfiguration current = logContext.getAttachment(ContextConfiguration.CONTEXT_CONFIGURATION_KEY);
            if (current instanceof LogContextConfiguration configuration) {
                return configuration;
            }
            // Wrap an attached upstream configuration, or create a new one if none is attached
            final LogContextConfiguration configuration = current == null
                    ? new LogContextConfiguration(logContext)
                    : new LogContextConfiguration(current);
            logContext.attach(ContextConfiguration.CONTEXT_CONFIGURATION_KEY, configuration);
            return configuration;
        } finally {
            INSTANCE_LOCK.unlock();
        }
    }

    /**
     * Creates a configuration for the log context from the properties, commits it, and attaches it to the log context.
     * <p>
     * The properties use the {@code logging.properties} format.
     * </p>
     * <p>
     * The configuration is attached with {@link ContextConfiguration#CONTEXT_CONFIGURATION_KEY} and replaces any
     * configuration already attached. A replaced configuration is not reset or closed. To replace a configuration,
     * detach it and pass it to {@link #reset(ContextConfiguration)} before calling this method.
     * </p>
     *
     * @param context    the log context to configure; must not be {@code null}
     * @param properties the configuration properties; must not be {@code null}
     *
     * @return the committed configuration
     */
    public static LogContextConfiguration create(final LogContext context, final Properties properties) {
        final LogContextConfiguration configuration = new LogContextConfiguration(context);
        PropertyLogContextConfiguration.configure(configuration, properties);
        context.attach(ContextConfiguration.CONTEXT_CONFIGURATION_KEY, configuration);
        return configuration;
    }

    /**
     * Creates a configuration for the log context from the input stream, commits it, and attaches it to the log context.
     * <p>
     * The stream uses the {@code logging.properties} format. If the stream is {@code null}, the configuration is read
     * from the URL in the {@code logging.configuration} system property, or from {@code logging.properties} on the class
     * path. If neither exists, the returned configuration is empty.
     * </p>
     * <p>
     * The configuration is attached with {@link ContextConfiguration#CONTEXT_CONFIGURATION_KEY} and replaces any
     * configuration already attached. A replaced configuration is not reset or closed. To replace a configuration,
     * detach it and pass it to {@link #reset(ContextConfiguration)} before calling this method.
     * </p>
     *
     * @param context     the log context to configure; must not be {@code null}
     * @param inputStream the configuration properties, or {@code null} to look up the configuration
     *
     * @return the committed configuration
     */
    public static LogContextConfiguration create(final LogContext context, final InputStream inputStream) {
        final LogContextConfiguration configuration = new LogContextConfiguration(context);
        final LogContextConfiguration result = PropertyLogContextConfiguration.configure(configuration, inputStream);
        context.attach(ContextConfiguration.CONTEXT_CONFIGURATION_KEY, result);
        return result;
    }

    /**
     * Resets the loggers of the configuration's log context and closes the configuration's resources, without closing
     * the log context.
     * <p>
     * Unlike {@link ContextConfiguration#close()}, this method keeps every logger in the logger tree of the log
     * context. A {@link Logger} obtained before the reset, for example one held in a static field, uses the next
     * configuration attached to the log context.
     * </p>
     * <p>
     * Each logger has its handlers and filter removed, inherits handlers from its parent, and does not inherit filters.
     * The root logger level is set to {@link Level#INFO}; every other logger level is set to {@code null}. Handlers are
     * removed from the loggers before any resource is closed. Handlers added to a logger directly, and not through the
     * configuration, are removed from the logger but not closed.
     * </p>
     *
     * @param configuration the configuration to reset, already detached from its log context; must not be {@code null}
     *
     * @throws RuntimeException the first failure to close a resource, with later failures added as suppressed exceptions.
     *                   Every logger is reset and every resource is closed before this is thrown.
     */
    public static void reset(final ContextConfiguration configuration) {
        final LogContext context = configuration.getContext();
        final Set<String> loggerNames = new HashSet<>(configuration.getLoggers());
        loggerNames.add("");
        for (String name : loggerNames) {
            final Logger logger = context.getLoggerIfExists(name);
            if (logger != null) {
                logger.clearHandlers();
                logger.setFilter(null);
                logger.setUseParentFilters(false);
                logger.setUseParentHandlers(true);
                logger.setLevel(name.isEmpty() ? Level.INFO : null);
            }
        }
        Exception failure = closeAll(configuration.getHandlers().keySet(), configuration::removeHandler, null);
        failure = closeAll(configuration.getFilters().keySet(), configuration::removeFilter, failure);
        failure = closeAll(configuration.getFormatters().keySet(), configuration::removeFormatter, failure);
        failure = closeAll(configuration.getErrorManagers().keySet(), configuration::removeErrorManager, failure);
        failure = closeAll(configuration.getObjects().keySet(), configuration::removeObject, failure);
        if (failure != null) {
            if (failure instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new RuntimeException(failure);
        }
    }

    public LoggerConfiguration addLoggerConfiguration(final String loggerName) {
        if (loggers.containsKey(loggerName)) {
            throw new IllegalArgumentException(String.format("Logger \"%s\" already exists", loggerName));
        }
        final LoggerConfigurationImpl loggerConfiguration = new LoggerConfigurationImpl(loggerName, this);
        loggers.put(loggerName, loggerConfiguration);
        transactionState.addLast(new ConfigAction<Logger>() {
            public Logger validate() throws IllegalArgumentException {
                return getLogger(loggerName);
            }

            public void applyPreCreate(final Logger param) {
            }

            public void applyPostCreate(Logger param) {
            }

            public void rollback() {
                loggers.remove(loggerName);
            }
        });
        return loggerConfiguration;
    }

    public boolean removeLoggerConfiguration(final String loggerName) {
        final LoggerConfigurationImpl removed = loggers.remove(loggerName);
        if (removed != null) {
            transactionState.addLast(removed.getRemoveAction());
            removed.setRemoved();
            return true;
        } else {
            return false;
        }
    }

    public LoggerConfiguration getLoggerConfiguration(final String loggerName) {
        return loggers.get(loggerName);
    }

    public List<String> getLoggerNames() {
        return new ArrayList<>(loggers.keySet());
    }

    public HandlerConfiguration addHandlerConfiguration(final String moduleName, final String className, final String handlerName, final String... constructorProperties) {
        if (handlers.containsKey(handlerName)) {
            throw new IllegalArgumentException(String.format("Handler \"%s\" already exists", handlerName));
        }
        final HandlerConfigurationImpl handlerConfiguration = new HandlerConfigurationImpl(this, handlerName, moduleName, className, constructorProperties);
        handlers.put(handlerName, handlerConfiguration);
        addAction(handlerConfiguration.getConstructAction());
        return handlerConfiguration;
    }

    public boolean removeHandlerConfiguration(final String handlerName) {
        final HandlerConfigurationImpl removed = handlers.remove(handlerName);
        if (removed != null) {
            transactionState.addLast(removed.getRemoveAction());
            removed.setRemoved();
            return true;
        } else {
            return false;
        }
    }

    public HandlerConfiguration getHandlerConfiguration(final String handlerName) {
        return handlers.get(handlerName);
    }

    public List<String> getHandlerNames() {
        return new ArrayList<>(handlers.keySet());
    }

    public FormatterConfiguration addFormatterConfiguration(final String moduleName, final String className, final String formatterName, final String... constructorProperties) {
        if (formatters.containsKey(formatterName)) {
            throw new IllegalArgumentException(String.format("Formatter \"%s\" already exists", formatterName));
        }
        final FormatterConfigurationImpl formatterConfiguration = new FormatterConfigurationImpl(this, formatterName, moduleName, className, constructorProperties);
        formatters.put(formatterName, formatterConfiguration);
        addAction(formatterConfiguration.getConstructAction());
        return formatterConfiguration;
    }

    public boolean removeFormatterConfiguration(final String formatterName) {
        final FormatterConfigurationImpl removed = formatters.remove(formatterName);
        if (removed != null) {
            transactionState.addLast(removed.getRemoveAction());
            removed.setRemoved();
            return true;
        } else {
            return false;
        }
    }

    public FormatterConfiguration getFormatterConfiguration(final String formatterName) {
        return formatters.get(formatterName);
    }

    public List<String> getFormatterNames() {
        return new ArrayList<>(formatters.keySet());
    }

    public FilterConfiguration addFilterConfiguration(final String moduleName, final String className, final String filterName, final String... constructorProperties) {
        if (filters.containsKey(filterName)) {
            throw new IllegalArgumentException(String.format("Filter \"%s\" already exists", filterName));
        }
        final FilterConfigurationImpl filterConfiguration = new FilterConfigurationImpl(this, filterName, moduleName, className, constructorProperties);
        filters.put(filterName, filterConfiguration);
        addAction(filterConfiguration.getConstructAction());
        return filterConfiguration;
    }

    public boolean removeFilterConfiguration(final String filterName) {
        final FilterConfigurationImpl removed = filters.remove(filterName);
        if (removed != null) {
            transactionState.addLast(removed.getRemoveAction());
            removed.setRemoved();
            return true;
        } else {
            return false;
        }
    }

    public FilterConfiguration getFilterConfiguration(final String filterName) {
        return filters.get(filterName);
    }

    public List<String> getFilterNames() {
        return new ArrayList<>(filters.keySet());
    }

    public ErrorManagerConfiguration addErrorManagerConfiguration(final String moduleName, final String className, final String errorManagerName, final String... constructorProperties) {
        if (errorManagers.containsKey(errorManagerName)) {
            throw new IllegalArgumentException(String.format("ErrorManager \"%s\" already exists", errorManagerName));
        }
        final ErrorManagerConfigurationImpl errorManagerConfiguration = new ErrorManagerConfigurationImpl(this, errorManagerName, moduleName, className, constructorProperties);
        errorManagers.put(errorManagerName, errorManagerConfiguration);
        addAction(errorManagerConfiguration.getConstructAction());
        return errorManagerConfiguration;
    }

    public boolean removeErrorManagerConfiguration(final String errorManagerName) {
        final ErrorManagerConfigurationImpl removed = errorManagers.remove(errorManagerName);
        if (removed != null) {
            transactionState.addLast(removed.getRemoveAction());
            removed.setRemoved();
            return true;
        } else {
            return false;
        }
    }

    public ErrorManagerConfiguration getErrorManagerConfiguration(final String errorManagerName) {
        return errorManagers.get(errorManagerName);
    }

    public List<String> getErrorManagerNames() {
        return new ArrayList<>(errorManagers.keySet());
    }

    public PojoConfiguration addPojoConfiguration(final String moduleName, final String className, final String pojoName, final String... constructorProperties) {
        if (pojos.containsKey(pojoName)) {
            throw new IllegalArgumentException(String.format("POJO \"%s\" already exists", pojoName));
        }
        final PojoConfigurationImpl pojoConfiguration = new PojoConfigurationImpl(this, pojoName, moduleName, className, constructorProperties);
        pojos.put(pojoName, pojoConfiguration);
        transactionState.addLast(pojoConfiguration.getConstructAction());
        return pojoConfiguration;
    }

    public boolean removePojoConfiguration(final String pojoName) {
        final PojoConfigurationImpl removed = pojos.remove(pojoName);
        if (removed != null) {
            transactionState.addLast(removed.getRemoveAction());
            removed.setRemoved();
            return true;
        }
        return false;
    }

    public PojoConfiguration getPojoConfiguration(final String pojoName) {
        return pojos.get(pojoName);
    }

    public List<String> getPojoNames() {
        return new ArrayList<>(pojos.keySet());
    }

    public void prepare() {
        doPrepare(transactionState);
        for (Deque<ConfigAction<?>> items : postConfigurationTransactionState.values()) {
            doPrepare(items);
        }
        prepared = true;
    }

    public void commit() {
        if (!prepared) {
            prepare();
        }
        clear();
    }

    public void forget() {
        doForget(transactionState);
        doForget(preparedTransactions);
        for (Deque<ConfigAction<?>> items : postConfigurationTransactionState.values()) {
            doForget(items);
        }
        clear();
    }

    void addAction(final ConfigAction<?> action) {
        transactionState.addLast(action);
    }

    /**
     * Adds or replaces the post configuration actions for the configuration identified by the {@code name} parameter.
     *
     * @param name    the name of the configuration
     * @param actions the actions to be invoked after the properties have been set
     */
    void addPostConfigurationActions(final String name, final Deque<ConfigAction<?>> actions) {
        if (actions != null && !actions.isEmpty()) {
            postConfigurationTransactionState.put(name, actions);
        }
    }

    /**
     * Removes the post configuration actions for the configuration identified by the {@code name} parameter.
     *
     * @param name the name of the configuration
     */
    Deque<?> removePostConfigurationActions(final String name) {
        return postConfigurationTransactionState.remove(name);
    }

    /**
     * Checks to see if configuration actions have already been defined for the configuration.
     *
     * @param name the name of the configuration
     *
     * @return {@code true} if the configuration actions have been defined, otherwise {@code false}
     */
    boolean postConfigurationActionsExist(final String name) {
        return postConfigurationTransactionState.containsKey(name);
    }

    ConfigurationResource<?> getValue(final Class<?> objClass, final String propertyName, final Class<?> paramType, final ValueExpression<String> valueExpression, final boolean immediate) {
        if (valueExpression == null || valueExpression.getResolvedValue() == null) {
            if (paramType.isPrimitive()) {
                throw new IllegalArgumentException(String.format("Cannot assign null value to primitive property \"%s\" of %s", propertyName, objClass));
            }
            return ConfigurationResources.NULL_OBJECT;
        }
        final String resolvedValue = valueExpression.getResolvedValue();
        final String trimmedValue = resolvedValue.trim();
        if (paramType == String.class) {
            // Don't use the trimmed value for strings
            return ConfigurationResource.of(resolvedValue);
        } else if (paramType == Handler.class) {
            if (!handlers.containsKey(trimmedValue) || immediate && !hasHandler(trimmedValue)) {
                throw new IllegalArgumentException(String.format("No handler named \"%s\" is defined", trimmedValue));
            }
            if (immediate) {
                return ConfigurationResource.of(getHandler(trimmedValue));
            } else {
                return ConfigurationResource.of(() -> getHandler(trimmedValue));
            }
        } else if (paramType == Filter.class) {
            return resolveFilter(trimmedValue, immediate);
        } else if (paramType == Formatter.class) {
            if (!formatters.containsKey(trimmedValue) || immediate && !hasFormatter(trimmedValue)) {
                throw new IllegalArgumentException(String.format("No formatter named \"%s\" is defined", trimmedValue));
            }
            if (immediate) {
                return ConfigurationResource.of(getFormatter(trimmedValue));
            } else {
                return ConfigurationResource.of(() -> getFormatter(trimmedValue));
            }
        } else if (paramType == ErrorManager.class) {
            if (!errorManagers.containsKey(trimmedValue) || immediate && !hasErrorManager(trimmedValue)) {
                throw new IllegalArgumentException(String.format("No error manager named \"%s\" is defined", trimmedValue));
            }
            if (immediate) {
                return ConfigurationResource.of(getErrorManager(trimmedValue));
            } else {
                return ConfigurationResource.of(() -> getErrorManager(trimmedValue));
            }
        } else if (paramType == Level.class) {
            return ConfigurationResource.of(LogContext.getSystemLogContext().getLevelForName(trimmedValue));
        } else if (paramType == java.util.logging.Logger.class) {
            return ConfigurationResource.of(LogContext.getSystemLogContext().getLogger(trimmedValue));
        } else if (paramType == boolean.class || paramType == Boolean.class) {
            return ConfigurationResource.of(Boolean.valueOf(trimmedValue));
        } else if (paramType == byte.class || paramType == Byte.class) {
            return ConfigurationResource.of(Byte.valueOf(trimmedValue));
        } else if (paramType == short.class || paramType == Short.class) {
            return ConfigurationResource.of(Short.valueOf(trimmedValue));
        } else if (paramType == int.class || paramType == Integer.class) {
            return ConfigurationResource.of(Integer.valueOf(trimmedValue));
        } else if (paramType == long.class || paramType == Long.class) {
            return ConfigurationResource.of(Long.valueOf(trimmedValue));
        } else if (paramType == float.class || paramType == Float.class) {
            return ConfigurationResource.of(Float.valueOf(trimmedValue));
        } else if (paramType == double.class || paramType == Double.class) {
            return ConfigurationResource.of(Double.valueOf(trimmedValue));
        } else if (paramType == char.class || paramType == Character.class) {
            return ConfigurationResource.of(!trimmedValue.isEmpty() ? trimmedValue.charAt(0) : 0);
        } else if (paramType == TimeZone.class) {
            return ConfigurationResource.of(TimeZone.getTimeZone(trimmedValue));
        } else if (paramType == Charset.class) {
            return ConfigurationResource.of(Charset.forName(trimmedValue));
        } else if (paramType.isEnum()) {
            return ConfigurationResource.of(Enum.valueOf(paramType.asSubclass(Enum.class), trimmedValue));
        } else if (pojos.containsKey(trimmedValue)) {
            return ConfigurationResource.of(() -> getObject(trimmedValue));
        } else {
            throw new IllegalArgumentException("Unknown parameter type for property " + propertyName + " on " + objClass);
        }
    }

    Map<String, FilterConfigurationImpl> getFilterConfigurations() {
        return filters;
    }

    Map<String, ErrorManagerConfigurationImpl> getErrorManagerConfigurations() {
        return errorManagers;
    }

    Map<String, HandlerConfigurationImpl> getHandlerConfigurations() {
        return handlers;
    }

    Map<String, FormatterConfigurationImpl> getFormatterConfigurations() {
        return formatters;
    }

    Map<String, LoggerConfigurationImpl> getLoggerConfigurations() {
        return loggers;
    }

    Map<String, PojoConfigurationImpl> getPojoConfigurations() {
        return pojos;
    }

    ConfigurationResource<Filter> resolveFilter(String expression) {
        return resolveFilter(expression, false);
    }

    private void clear() {
        prepared = false;
        postConfigurationTransactionState.clear();
        transactionState.clear();
        preparedTransactions.clear();
    }

    private void doPrepare(final Deque<ConfigAction<?>> transactionState) {
        List<Object> items = new ArrayList<>();
        for (ConfigAction<?> action : transactionState) {
            items.add(action.validate());
            preparedTransactions.add(action);
        }
        Iterator<Object> iterator = items.iterator();
        for (ConfigAction<?> action : transactionState) {
            doApplyPreCreate(action, iterator.next());
        }
        iterator = items.iterator();
        for (ConfigAction<?> action : transactionState) {
            doApplyPostCreate(action, iterator.next());
        }
        transactionState.clear();
    }

    private void doForget(final Deque<ConfigAction<?>> transactionState) {
        Iterator<ConfigAction<?>> iterator = transactionState.descendingIterator();
        while (iterator.hasNext()) {
            final ConfigAction<?> action = iterator.next();
            try {
                action.rollback();
            } catch (Throwable ignored) {
            }
        }
    }

    private ConfigurationResource<Filter> parseFilterExpression(Iterator<String> iterator, boolean outermost, final boolean immediate) {
        if (!iterator.hasNext()) {
            if (outermost) {
                return ConfigurationResources.NULL_FILTER;
            }
            throw endOfExpression();
        }
        final String token = iterator.next();
        if ("accept".equals(token)) {
            return ACCEPT_FILTER;
        } else if ("deny".equals(token)) {
            return DENY_FILTER;
        } else if ("not".equals(token)) {
            expect("(", iterator);
            final ConfigurationResource<Filter> nested = parseFilterExpression(iterator, false, immediate);
            expect(")", iterator);
            return ConfigurationResource.of(() -> new InvertFilter(nested.get()));
        } else if ("all".equals(token)) {
            expect("(", iterator);
            final List<ConfigurationResource<Filter>> resources = new ArrayList<>();
            do {
                resources.add(parseFilterExpression(iterator, false, immediate));
            } while (expect(",", ")", iterator));
            return ConfigurationResource.of(() -> {
                final int length = resources.size();
                final Filter[] filters = new Filter[length];
                for (int i = 0; i < length; i++) {
                    filters[i] = resources.get(i).get();
                }
                return new AllFilter(filters);
            });
        } else if ("any".equals(token)) {
            expect("(", iterator);
            final List<ConfigurationResource<Filter>> resources = new ArrayList<>();
            do {
                resources.add(parseFilterExpression(iterator, false, immediate));
            } while (expect(",", ")", iterator));
            return ConfigurationResource.of(() -> {
                final int length = resources.size();
                final Filter[] filters = new Filter[length];
                for (int i = 0; i < length; i++) {
                    filters[i] = resources.get(i).get();
                }
                return new AnyFilter(filters);
            });
        } else if ("levelChange".equals(token)) {
            expect("(", iterator);
            final String levelName = expectName(iterator);
            final Level level = getContext().getLevelForName(levelName);
            expect(")", iterator);
            return ConfigurationResource.of(new LevelChangingFilter(level));
        } else if ("levels".equals(token)) {
            expect("(", iterator);
            final Set<Level> levels = new HashSet<Level>();
            do {
                levels.add(getContext().getLevelForName(expectName(iterator)));
            } while (expect(",", ")", iterator));
            return ConfigurationResource.of(new LevelFilter(levels));
        } else if ("levelRange".equals(token)) {
            final boolean minInclusive = expect("[", "(", iterator);
            final Level minLevel = getContext().getLevelForName(expectName(iterator));
            expect(",", iterator);
            final Level maxLevel = getContext().getLevelForName(expectName(iterator));
            final boolean maxInclusive = expect("]", ")", iterator);
            return ConfigurationResource.of(new LevelRangeFilter(minLevel, minInclusive, maxLevel, maxInclusive));
        } else if ("match".equals(token)) {
            expect("(", iterator);
            final String pattern = expectString(iterator);
            expect(")", iterator);
            return ConfigurationResource.of(new RegexFilter(pattern));
        } else if ("substitute".equals(token)) {
            expect("(", iterator);
            final String pattern = expectString(iterator);
            expect(",", iterator);
            final String replacement = expectString(iterator);
            expect(")", iterator);
            return ConfigurationResource.of(new SubstituteFilter(pattern, replacement, false));
        } else if ("substituteAll".equals(token)) {
            expect("(", iterator);
            final String pattern = expectString(iterator);
            expect(",", iterator);
            final String replacement = expectString(iterator);
            expect(")", iterator);
            return ConfigurationResource.of(new SubstituteFilter(pattern, replacement, true));
        } else {
            if (!filters.containsKey(token) || immediate && !hasFilter(token)) {
                throw new IllegalArgumentException(String.format("No filter named \"%s\" is defined", token));
            }
            if (immediate) {
                return ConfigurationResource.of(getFilter(token));
            } else {
                return ConfigurationResource.of(() -> getFilter(token));
            }
        }
    }

    private ConfigurationResource<Filter> resolveFilter(String expression, final boolean immediate) {
        if (expression == null) {
            return ConfigurationResources.NULL_FILTER;
        }
        // First check for a defined filter
        if (filters.containsKey(expression)) {
            if (immediate) {
                return ConfigurationResource.of(getFilter(expression));
            } else {
                return ConfigurationResource.of(() -> getFilter(expression));
            }
        }
        final Iterator<String> iterator = tokens(expression).iterator();
        final ConfigurationResource<Filter> result = parseFilterExpression(iterator, true, immediate);
        if (iterator.hasNext()) {
            throw new IllegalArgumentException("Extra data after filter expression");
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static <T> void doApplyPreCreate(ConfigAction<T> action, Object arg) {
        try {
            action.applyPreCreate((T) arg);
        } catch (Throwable ignored) {
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> void doApplyPostCreate(ConfigAction<T> action, Object arg) {
        try {
            action.applyPostCreate((T) arg);
        } catch (Throwable ignored) {
        }
    }

    private static List<String> tokens(String source) {
        final List<String> tokens = new ArrayList<>();
        final int length = source.length();
        int idx = 0;
        while (idx < length) {
            int ch;
            ch = source.codePointAt(idx);
            if (isWhitespace(ch)) {
                ch = source.codePointAt(idx);
                idx = source.offsetByCodePoints(idx, 1);
            } else if (isJavaIdentifierStart(ch)) {
                int start = idx;
                do {
                    idx = source.offsetByCodePoints(idx, 1);
                } while (idx < length && isJavaIdentifierPart(ch = source.codePointAt(idx)));
                tokens.add(source.substring(start, idx));
            } else if (ch == '"') {
                final StringBuilder b = new StringBuilder();
                // tag token as a string
                b.append('"');
                idx = source.offsetByCodePoints(idx, 1);
                while (idx < length && (ch = source.codePointAt(idx)) != '"') {
                    ch = source.codePointAt(idx);
                    if (ch == '\\') {
                        idx = source.offsetByCodePoints(idx, 1);
                        if (idx == length) {
                            throw new IllegalArgumentException("Truncated filter expression string");
                        }
                        ch = source.codePointAt(idx);
                        switch (ch) {
                            case '\\':
                                b.append('\\');
                                break;
                            case '\'':
                                b.append('\'');
                                break;
                            case '"':
                                b.append('"');
                                break;
                            case 'b':
                                b.append('\b');
                                break;
                            case 'f':
                                b.append('\f');
                                break;
                            case 'n':
                                b.append('\n');
                                break;
                            case 'r':
                                b.append('\r');
                                break;
                            case 't':
                                b.append('\t');
                                break;
                            default:
                                throw new IllegalArgumentException("Invalid escape found in filter expression string");
                        }
                    } else {
                        b.appendCodePoint(ch);
                    }
                    idx = source.offsetByCodePoints(idx, 1);
                }
                idx = source.offsetByCodePoints(idx, 1);
                tokens.add(b.toString());
            } else {
                int start = idx;
                idx = source.offsetByCodePoints(idx, 1);
                tokens.add(source.substring(start, idx));
            }
        }
        return tokens;
    }

    private static String expectName(Iterator<String> iterator) {
        if (iterator.hasNext()) {
            final String next = iterator.next();
            if (isJavaIdentifierStart(next.codePointAt(0))) {
                return next;
            }
        }
        throw new IllegalArgumentException("Expected identifier next in filter expression");
    }

    private static String expectString(Iterator<String> iterator) {
        if (iterator.hasNext()) {
            final String next = iterator.next();
            if (next.codePointAt(0) == '"') {
                return next.substring(1);
            }
        }
        throw new IllegalArgumentException("Expected string next in filter expression");
    }

    private static boolean expect(String trueToken, String falseToken, Iterator<String> iterator) {
        final boolean hasNext = iterator.hasNext();
        final String next = hasNext ? iterator.next() : null;
        final boolean result;
        if (!hasNext || !((result = trueToken.equals(next)) || falseToken.equals(next))) {
            throw new IllegalArgumentException("Expected '" + trueToken + "' or '" + falseToken + "' next in filter expression");
        }
        return result;
    }

    private static void expect(String token, Iterator<String> iterator) {
        if (!iterator.hasNext() || !token.equals(iterator.next())) {
            throw new IllegalArgumentException("Expected '" + token + "' next in filter expression");
        }
    }

    private static IllegalArgumentException endOfExpression() {
        return new IllegalArgumentException("Unexpected end of filter expression");
    }

    private static Exception closeAll(final Set<String> names,
                                      final Function<String, ? extends ConfigurationResource<?>> remover,
                                      final Exception previousFailure) {
        Exception failure = previousFailure;
        // Copy the names, the set is a view of the map the remover modifies
        for (String name : List.copyOf(names)) {
            final ConfigurationResource<?> resource = remover.apply(name);
            if (resource != null) {
                try {
                    resource.close();
                } catch (Exception e) {
                    if (failure == null) {
                        failure = e;
                    } else {
                        failure.addSuppressed(e);
                    }
                }
            }
        }
        return failure;
    }
}
