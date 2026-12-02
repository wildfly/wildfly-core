/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jboss.as.controller.security;

import static org.jboss.as.controller.descriptions.ModelDescriptionConstants.VALUE;
import static org.jboss.as.controller.logging.ControllerLogger.MGMT_OP_LOGGER;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.StringTokenizer;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.jboss.as.controller.AttributeDefinition;
import org.jboss.as.controller.AttributeMarshaller;
import org.jboss.as.controller.AttributeParser;
import org.jboss.as.controller.CapabilityReferenceRecorder;
import org.jboss.as.controller.ObjectTypeAttributeDefinition;
import org.jboss.as.controller.OperationContext;
import org.jboss.as.controller.OperationFailedException;
import org.jboss.as.controller.PathAddress;
import org.jboss.as.controller.SimpleAttributeDefinition;
import org.jboss.as.controller.SimpleAttributeDefinitionBuilder;
import org.jboss.as.controller.access.management.SensitiveTargetAccessConstraintDefinition;
import org.jboss.as.controller.capability.RuntimeCapability;
import org.jboss.as.controller.logging.ControllerLogger;
import org.jboss.as.controller.operations.validation.ParameterValidator;
import org.jboss.as.controller.registry.Resource;
import org.jboss.as.controller.transform.TransformationContext;
import org.jboss.as.controller.transform.description.RejectAttributeChecker;
import org.jboss.dmr.ModelNode;
import org.jboss.dmr.ModelType;
import org.jboss.msc.service.Service;
import org.jboss.msc.service.ServiceBuilder;
import org.jboss.msc.service.ServiceController;
import org.jboss.msc.service.ServiceName;
import org.jboss.msc.service.ServiceRegistry;
import org.wildfly.common.function.ExceptionFunction;
import org.wildfly.common.function.ExceptionSupplier;
import org.wildfly.security.auth.SupportLevel;
import org.wildfly.security.credential.Credential;
import org.wildfly.security.credential.PasswordCredential;
import org.wildfly.security.credential.source.impl.CommandCredentialSource;
import org.wildfly.security.credential.source.CredentialSource;
import org.wildfly.security.credential.source.impl.CredentialStoreCredentialSource;
import org.wildfly.security.credential.store.CredentialStore;
import org.wildfly.security.credential.store.CredentialStoreException;
import org.wildfly.security.password.Password;
import org.wildfly.security.password.interfaces.ClearPassword;
import org.wildfly.security.util.PasswordBasedEncryptionUtil;
import org.wildfly.service.ServiceDependency;

/**
 * Utility class holding attribute definitions for credential-reference attribute in the model.
 * The class is unifying access to credentials defined through {@link org.wildfly.security.credential.store.CredentialStore}.
 *
 * It defines credential-reference attribute that other subsystems can use to reference external credentials of various
 * types.
 *
 * @author <a href="mailto:pskopek@redhat.com">Peter Skopek</a>
 */
public final class CredentialReference {

    /**
     * Capability required by a credential-reference attribute if its {@code store} field is configured.
     */
    public static final String CREDENTIAL_STORE_CAPABILITY = "org.wildfly.security.credential-store";
    /**
     * Standard name of a credential reference attribute.
     */
    public static final String CREDENTIAL_REFERENCE = "credential-reference";
    /**
     * Name of a field in the complex credential reference attribute.
     */
    public static final String STORE = "store";
    /**
     * Name of a field in the complex credential reference attribute.
     */
    public static final String ALIAS = "alias";
    /**
     * Name of a field in the complex credential reference attribute.
     */
    public static final String TYPE = "type";
    /**
     * Name of a field in the complex credential reference attribute.
     */
    public static final String CLEAR_TEXT = "clear-text";

    public static final String CREDENTIAL_STORE_UPDATE = "credential-store-update";
    public static final String STATUS = "status";
    public static final String NEW_ENTRY_ADDED = "new-entry-added";
    public static final String EXISTING_ENTRY_UPDATED = "existing-entry-updated";
    public static final String NEW_ALIAS = "new-alias";
    public static final String UPDATE_ROLLED_BACK = "update-rolled-back";

    public static final String KEY_DELIMITER = ".";

    private static final OperationContext.AttachmentKey<Map<String, CredentialStoreUpdateInfo>> CREDENTIAL_STORE_UPDATE_INFO = OperationContext.AttachmentKey.create(Map.class);

    private static final SimpleAttributeDefinition credentialStoreAttribute;
    private static final SimpleAttributeDefinition credentialAliasAttribute;
    private static final SimpleAttributeDefinition credentialTypeAttribute;
    private static final SimpleAttributeDefinition clearTextAttribute;

    /** A variant that has a default capability reference configured for the attribute */
    private static final SimpleAttributeDefinition credentialStoreAttributeWithCapabilityReference;

    private static final ObjectTypeAttributeDefinition credentialReferenceAD;

    /** Uses credentialStoreAttributeWithCapabilityReference */
    private static final ObjectTypeAttributeDefinition credentialReferenceADWithCapabilityReference;

    private static final String CREDENTIAL_STORE_API_CAPABILITY = "org.wildfly.security.credential-store-api";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String CHARS = "abcdefghijklmnopqrstuvwxyz0123456789";

    static {
        // both clear-text and store allowed
        credentialStoreAttribute = new SimpleAttributeDefinitionBuilder(STORE, ModelType.STRING, true)
                .setXmlName(STORE)
                .build();
        credentialAliasAttribute = new SimpleAttributeDefinitionBuilder(ALIAS, ModelType.STRING, true)
                .setXmlName(ALIAS)
                .setAllowExpression(true)
                .setRequires(STORE)
                .build();
        credentialTypeAttribute = new SimpleAttributeDefinitionBuilder(TYPE, ModelType.STRING, true)
                .setXmlName(TYPE)
                .setAllowExpression(true)
                .build();
        clearTextAttribute = new SimpleAttributeDefinitionBuilder(CLEAR_TEXT, ModelType.STRING, true)
                .setXmlName(CLEAR_TEXT)
                .setAllowExpression(true)
                .build();
        credentialReferenceAD = getAttributeBuilder(CREDENTIAL_REFERENCE, CREDENTIAL_REFERENCE, false, false)
                .setRestartAllServices()
                .build();

        credentialStoreAttributeWithCapabilityReference = new SimpleAttributeDefinitionBuilder(credentialStoreAttribute)
                .setCapabilityReference(CREDENTIAL_STORE_CAPABILITY)
                .build();

        credentialReferenceADWithCapabilityReference = getAttributeBuilder(CREDENTIAL_REFERENCE, CREDENTIAL_REFERENCE, false, true)
                .setRestartAllServices()
                .build();
    }

    private CredentialReference() {
    }

    // utility static methods

    /**
     * Returns a definition for a credential reference attribute. The {@code store} field in the
     * attribute does not register any requirement for a credential store capability.
     *
     * @return credential reference attribute definition
     *
     */
    public static ObjectTypeAttributeDefinition getAttributeDefinition() {
        return credentialReferenceAD;
    }

    /**
     * Returns a definition for a credential reference attribute, one that optionally
     * {@link org.jboss.as.controller.AbstractAttributeDefinitionBuilder#setCapabilityReference(String) registers a requirement}
     * for a {@link #CREDENTIAL_STORE_CAPABILITY credential store capability}.
     * If a requirement is registered, the dependent capability will be the single capability registered by the
     * resource that uses this attribute definition. The resource must expose one and only one capability in order
     * to use this facility.
     *
     * @param referenceCredentialStore {@code true} if the {@code store} field in the
     *                                 attribute should register a requirement for a credential store capability.
     *
     * @return credential reference attribute definition
     */
    public static ObjectTypeAttributeDefinition getAttributeDefinition(boolean referenceCredentialStore) {
        return referenceCredentialStore
                ? credentialReferenceADWithCapabilityReference
                : credentialReferenceAD;
    }

    /**
     * Gets an attribute builder for a credential-reference attribute with the standard {@code credential-reference}
     * attribute name, a configurable setting as to whether the attribute is required, and optionally configured to
     * {@link org.jboss.as.controller.AbstractAttributeDefinitionBuilder#setCapabilityReference(String) register a requirement}
     * for a {@link #CREDENTIAL_STORE_CAPABILITY credential store capability}.
     * If a requirement is registered, the dependent capability will be the single capability registered by the
     * resource that uses this attribute definition. The resource must expose one and only one capability in order
     * to use this facility.
     *
     * @param allowNull whether the attribute is required
     * @param referenceCredentialStore {@code true} if the {@code store} field in the
     *                                 attribute should register a requirement for a credential store capability.
     * @return an {@link ObjectTypeAttributeDefinition.Builder} which can be used to build an attribute definition
     */
    public static ObjectTypeAttributeDefinition.Builder getAttributeBuilder(boolean allowNull, boolean referenceCredentialStore) {
        AttributeDefinition csAttr = referenceCredentialStore ? credentialStoreAttributeWithCapabilityReference : credentialStoreAttribute;
        return getAttributeBuilder(CREDENTIAL_REFERENCE, CREDENTIAL_REFERENCE, allowNull, csAttr);
    }

    /**
     * Get an attribute builder for a credential-reference attribute with the specified characteristics. The
     * {@code store} field in the attribute does not register any requirement for a credential store capability.
     *
     * @param name name of attribute
     * @param xmlName name of xml element
     * @param allowNull {@code false} if the attribute is required
     * @return an {@link ObjectTypeAttributeDefinition.Builder} which can be used to build an attribute definition
     */
    public static ObjectTypeAttributeDefinition.Builder getAttributeBuilder(String name, String xmlName, boolean allowNull) {
        return getAttributeBuilder(name, xmlName, allowNull, false);
    }

    /**
     * Get an attribute builder for a credential-reference attribute with the specified characteristics, optionally configured to
     * {@link org.jboss.as.controller.AbstractAttributeDefinitionBuilder#setCapabilityReference(String) register a requirement}
     * for a {@link #CREDENTIAL_STORE_CAPABILITY credential store capability}.
     * If a requirement is registered, the dependent capability will be the single capability registered by the
     * resource that uses this attribute definition. The resource must expose one and only one capability in order
     * to use this facility.
     *
     * @param name name of attribute
     * @param xmlName name of xml element
     * @param allowNull {@code false} if the attribute is required
     * @param referenceCredentialStore {@code true} if the {@code store} field in the
     *                                 attribute should register a requirement for a credential store capability.
     * @return an {@link ObjectTypeAttributeDefinition.Builder} which can be used to build an attribute definition
     */
    public static ObjectTypeAttributeDefinition.Builder getAttributeBuilder(String name, String xmlName,
                                                                            boolean allowNull, boolean referenceCredentialStore) {
        AttributeDefinition csAttr = referenceCredentialStore ? credentialStoreAttributeWithCapabilityReference : credentialStoreAttribute;
        return getAttributeBuilder(name, xmlName, allowNull, csAttr);
    }

    /**
     * Get an attribute builder for a credential-reference attribute with the specified characteristics, optionally configured to
     * {@link org.jboss.as.controller.AbstractAttributeDefinitionBuilder#setCapabilityReference(CapabilityReferenceRecorder)} register a requirement}
     * for a {@link #CREDENTIAL_STORE_CAPABILITY credential store capability}.
     *
     * @param name name of attribute
     * @param xmlName name of xml element
     * @param allowNull {@code false} if the attribute is required
     * @param capabilityStoreReferenceRecorder a capability reference recorder that can record a requirement
     *                                         for the credential store referenced by the {@code store}
     *                                         field of the returned attribute definition. Can be {@code null},
     *                                         in which case no requirement would be recorded. If not {@code null}
     *                                         the recorder's
     *                                         {@link CapabilityReferenceRecorder#getBaseRequirementName() base requirement name}
     *                                         must equal {@link #CREDENTIAL_STORE_CAPABILITY}
     *
     * @return an {@link ObjectTypeAttributeDefinition.Builder} which can be used to build attribute definition
     */
    public static ObjectTypeAttributeDefinition.Builder getAttributeBuilder(String name, String xmlName, boolean allowNull,
                                                                            CapabilityReferenceRecorder capabilityStoreReferenceRecorder) {
        if (capabilityStoreReferenceRecorder == null) {
            return getAttributeBuilder(name, xmlName, allowNull, false);
        }

        assert CREDENTIAL_STORE_CAPABILITY.equals(capabilityStoreReferenceRecorder.getBaseRequirementName());
        AttributeDefinition csAttr = new SimpleAttributeDefinitionBuilder(credentialStoreAttribute)
                .setCapabilityReference(capabilityStoreReferenceRecorder)
                .build();
        return getAttributeBuilder(name, xmlName, allowNull, csAttr);
    }

    private static ObjectTypeAttributeDefinition.Builder getAttributeBuilder(String name, String xmlName, boolean allowNull, AttributeDefinition credentialStoreDefinition) {
        return new ObjectTypeAttributeDefinition.Builder(name, credentialStoreDefinition, credentialAliasAttribute, credentialTypeAttribute, clearTextAttribute)
                .setXmlName(xmlName)
                .setAttributeMarshaller(AttributeMarshaller.ATTRIBUTE_OBJECT)
                .setAttributeParser(AttributeParser.OBJECT_PARSER)
                .setRequired(!allowNull)
                .setAccessConstraints(SensitiveTargetAccessConstraintDefinition.CREDENTIAL)
                .setValidator(new CredentialReferenceValidator());
    }

    /**
     * Utility method to return part of {@link ObjectTypeAttributeDefinition} for credential reference attribute.
     *
     * {@see CredentialReference#getAttributeDefinition}
     * @param credentialReferenceValue value of credential reference attribute
     * @param name name of part to return (supported names: {@link #STORE} {@link #ALIAS} {@link #TYPE}
     *    {@link #CLEAR_TEXT}
     * @return value of part as {@link String}
     * @throws OperationFailedException when something goes wrong
     */
    public static String credentialReferencePartAsStringIfDefined(ModelNode credentialReferenceValue, String name) throws OperationFailedException {
        assert credentialReferenceValue.isDefined() : credentialReferenceValue;
        if (credentialReferenceValue.hasDefined(name)) {
            ModelNode result = credentialReferenceValue.get(name);
            if (result.isDefined()) {
                return result.asString();
            }
        }
        return null;
    }

    /**
     * Returns a service dependency on a {@link CredentialSource} used to obtain a credential referenced by the specified attribute.
     * @param context operation context
     * @param attribute an attribute that references a credential
     * @param model a resource model
     * @return a {@link CredentialSource} service dependency
     * @throws OperationFailedException if the attribute could not be resolved
     */
    public static ServiceDependency<CredentialSource> getCredentialSourceDependency(OperationContext context, AttributeDefinition attribute, ModelNode model) throws OperationFailedException {
        return getCredentialSourceDependency(context, attribute, model, null);
    }

    /**
     * Returns a service dependency on a {@link CredentialSource} used to obtain a credential referenced by the specified attribute.
     * @param context operation context
     * @param attribute an attribute that references a credential
     * @param model a resource model
     * @param qualifier optional discriminator string (e.g. parent attribute or group name) to distinguish this credential reference in the operation context attachment map when multiple credential references exist for the resource address
     * @return a {@link CredentialSource} service dependency
     * @throws OperationFailedException if the attribute could not be resolved
     */
    public static ServiceDependency<CredentialSource> getCredentialSourceDependency(OperationContext context, AttributeDefinition attribute, ModelNode model, String qualifier) throws OperationFailedException {
        Stream.Builder<ServiceName> builder = Stream.builder();
        ExceptionSupplier<CredentialSource, Exception> credentialSource = getCredentialSourceSupplier(context, attribute, model, builder, qualifier);
        Stream<ServiceName> dependencies = builder.build();
        return new ServiceDependency<>() {
            @Override
            public void accept(ServiceBuilder<?> builder) {
                dependencies.forEach(builder::requires);
            }

            @Override
            public CredentialSource get() {
                try {
                    return credentialSource.get();
                } catch (Exception e) {
                    throw new IllegalArgumentException(attribute.getName(), e);
                }
            }
        };
    }

    /**
     * Get the ExceptionSupplier of {@link CredentialSource} which might throw an Exception while getting it.
     * {@link CredentialSource} is used later to retrieve the credential requested by configuration.
     *
     * @param context operation context
     * @param credentialReferenceAttributeDefinition credential-reference attribute definition
     * @param model containing the actual values
     * @param serviceBuilder of service which needs the credential
     * @return ExceptionSupplier of CredentialSource
     * @throws OperationFailedException wrapping exception when something goes wrong
     */
    public static ExceptionSupplier<CredentialSource, Exception> getCredentialSourceSupplier(OperationContext context, ObjectTypeAttributeDefinition credentialReferenceAttributeDefinition, ModelNode model, ServiceBuilder<?> serviceBuilder) throws OperationFailedException {
        return getCredentialSourceSupplier(context, credentialReferenceAttributeDefinition, model, serviceBuilder, null);
    }

    /**
     * Get the ExceptionSupplier of {@link CredentialSource} which might throw an Exception while getting it.
     * {@link CredentialSource} is used later to retrieve the credential requested by configuration.
     *
     * @param context operation context
     * @param credentialReferenceAttributeDefinition credential-reference attribute definition
     * @param model containing the actual values
     * @param serviceBuilder of service which needs the credential
     * @param qualifier optional discriminator string (e.g. parent attribute or group name) to distinguish this credential reference in the operation context attachment map when multiple credential references exist for the resource address
     * @return ExceptionSupplier of CredentialSource
     * @throws OperationFailedException wrapping exception when something goes wrong
     */
    public static ExceptionSupplier<CredentialSource, Exception> getCredentialSourceSupplier(OperationContext context, ObjectTypeAttributeDefinition credentialReferenceAttributeDefinition, ModelNode model, ServiceBuilder<?> serviceBuilder, String qualifier) throws OperationFailedException {
        return getCredentialSourceSupplier(context, credentialReferenceAttributeDefinition, model, (serviceBuilder != null) ? serviceBuilder::requires : null, qualifier);
    }

    private static ExceptionSupplier<CredentialSource, Exception> getCredentialSourceSupplier(OperationContext context, AttributeDefinition credentialReferenceAttributeDefinition, ModelNode model, Consumer<ServiceName> dependencyConsumer, String qualifier) throws OperationFailedException {
        ModelNode value = credentialReferenceAttributeDefinition.resolveModelAttribute(context, model);

        if (dependencyConsumer == null) {
            handleCredentialReferenceUpdate(context, value, credentialReferenceAttributeDefinition.getName(), qualifier);
        }

        final String credentialStoreName;
        final String credentialAlias;
        final String credentialType;
        final String secret;
        final String key = getAttachmentMapKey(context, qualifier, credentialReferenceAttributeDefinition.getName());
        CredentialStoreUpdateInfo credentialStoreUpdateInfo = null;

        if (value.isDefined()) {
            credentialStoreName = credentialReferencePartAsStringIfDefined(value, CredentialReference.STORE);
            credentialAlias = credentialReferencePartAsStringIfDefined(value, CredentialReference.ALIAS);
            credentialType = credentialReferencePartAsStringIfDefined(value, CredentialReference.TYPE);
            if (value.hasDefined(CredentialReference.CLEAR_TEXT)) {
                secret = value.get(CredentialReference.CLEAR_TEXT).asString();
            } else {
                Map<String, CredentialStoreUpdateInfo> credentialStoreUpdateInfoMap = context.getAttachment(CREDENTIAL_STORE_UPDATE_INFO);
                if (credentialStoreUpdateInfoMap == null) {
                    secret = null;
                } else {
                    credentialStoreUpdateInfo = credentialStoreUpdateInfoMap.get(key);
                    secret = credentialStoreUpdateInfo != null ? credentialStoreUpdateInfo.getClearText() : null;
                }
            }
        } else {
            credentialStoreName = null;
            credentialAlias = null;
            credentialType = null;
            secret = null;
        }

        final ServiceRegistry serviceRegistry;
        final ServiceName credentialStoreServiceName;
        if (credentialAlias != null) {
            // use credential store service
            String credentialStoreCapabilityName = RuntimeCapability.buildDynamicCapabilityName(CREDENTIAL_STORE_CAPABILITY, credentialStoreName);
            credentialStoreServiceName = context.getCapabilityServiceName(credentialStoreCapabilityName, CredentialStore.class);
            serviceRegistry = context.getServiceRegistry(true);
            if (dependencyConsumer != null) {
                dependencyConsumer.accept(credentialStoreServiceName);

                if (secret != null) {
                    ServiceName credentialStoreUpdateServiceName = CredentialStoreUpdateService.createServiceName(key, credentialStoreName);
                    CredentialStoreUpdateService credentialStoreUpdateService = new CredentialStoreUpdateService(credentialAlias, secret, context.getResult(), credentialStoreUpdateInfo);
                    ServiceBuilder<CredentialStoreUpdateService> credentialStoreUpdateServiceBuilder = context.getServiceTarget().addService(credentialStoreUpdateServiceName, credentialStoreUpdateService).setInitialMode(ServiceController.Mode.ACTIVE);
                    credentialStoreUpdateServiceBuilder.addDependency(context.getCapabilityServiceName(credentialStoreCapabilityName, CredentialStore.class), CredentialStore.class, credentialStoreUpdateService.getCredentialStoreInjector());
                    credentialStoreUpdateServiceBuilder.install();
                    dependencyConsumer.accept(credentialStoreUpdateServiceName);
                }
            } else {
                if (credentialAlias != null && secret != null) {
                    CredentialStore credentialStore = getCredentialStore(serviceRegistry, credentialStoreServiceName);
                    try {
                        updateCredentialStore(credentialStore, credentialAlias, secret, context.getResult(), credentialStoreUpdateInfo);
                    } catch (CredentialStoreException e) {
                        throw new OperationFailedException(e);
                    }
                }
            }
        } else {
            credentialStoreServiceName = null;
            serviceRegistry = null;
        }

        return new ExceptionSupplier<CredentialSource, Exception>() {

            /**
             * Gets a Credential Store Supplier.
             *
             * @return a supplier
             */
            @Override
            public CredentialSource get() throws Exception {
                if (credentialAlias != null) {
                    return new CredentialStoreCredentialSource(
                            () -> {
                                ServiceController<?> controller = serviceRegistry.getService(credentialStoreServiceName);
                                if (controller != null) {
                                    Service<CredentialStore> credentialStoreService = (Service<CredentialStore>) controller.getService();
                                    return credentialStoreService.getValue();
                                } else {
                                    return null;
                                }
                            }, credentialAlias);
                } else if (credentialType != null && credentialType.equalsIgnoreCase("COMMAND")) {
                    CommandCredentialSource.Builder command = CommandCredentialSource.builder();
                    String commandSpec = secret.trim();
                    String[] parts;
                    if (commandSpec.startsWith("{EXT")) {
                        parts = parseCommand(stripType(commandSpec), " ");  // space delimited
                    } else if (commandSpec.startsWith("{CMD")) {
                        parts = parseCommand(stripType(commandSpec), ",");  // comma delimited
                    } else {
                        parts = parseCommand(commandSpec, " ");
                    }
                    for(String part: parts) {
                        command.addCommand(part);
                    }
                    return command.build();
                } else if (secret != null && secret.startsWith("MASK-")) {
                    // simple MASK- string with PicketBox compatibility and fixed algorithm and initial key material
                    return new MaskCredentialSource(secret);
                } else {
                    if (secret != null) {
                        // clear text password
                        return new ClearTextCredentialSource(secret);
                    } else {
                        return null;  // this indicates use of original method to get password from configuration
                    }
                }
            }
        };
    }

    static String[] parseCommand(String command, String delimiter) {
        // comma can be back slashed
        final String[] parsedCommand = command.split("(?<!\\\\)" + delimiter);
        for (int k = 0; k < parsedCommand.length; k++) {
            if (parsedCommand[k].indexOf('\\') != -1)
                parsedCommand[k] = parsedCommand[k].replaceAll("\\\\" + delimiter, delimiter);
        }
        return parsedCommand;
    }

    static String stripType(String commandSpec) {
        StringTokenizer tokenizer = new StringTokenizer(commandSpec, "{}");
        tokenizer.nextToken();
        return tokenizer.nextToken();
    }

    /**
     * Gets a {@link CredentialSource} directly using the runtime capability API without registering service dependencies.
     *
     * @param context operation context
     * @param credentialReferenceAttributeDefinition credential-reference attribute definition
     * @param model containing the actual values
     * @return the resolved {@link CredentialSource}, or {@code null} if no credential is configured
     * @throws OperationFailedException if an error occurs while resolving or building the credential source
     */
    public static CredentialSource getCredentialSource(OperationContext context, ObjectTypeAttributeDefinition credentialReferenceAttributeDefinition, ModelNode model) throws OperationFailedException {
        ModelNode value = credentialReferenceAttributeDefinition.resolveModelAttribute(context, model);

        final String credentialStoreName = value.isDefined() ? credentialReferencePartAsStringIfDefined(value, CredentialReference.STORE) : null;
        final String credentialAlias = value.isDefined() ? credentialReferencePartAsStringIfDefined(value, CredentialReference.ALIAS) : null;
        final String credentialType = value.isDefined() ? credentialReferencePartAsStringIfDefined(value, CredentialReference.TYPE) : null;
        final String clearText = value.isDefined() && value.hasDefined(CredentialReference.CLEAR_TEXT) ? value.get(CredentialReference.CLEAR_TEXT).asString() : null;

        if (clearText != null) {
            if ("COMMAND".equals(credentialType)) {
                CommandCredentialSource.Builder command = CommandCredentialSource.builder();
                String commandSpec = clearText.trim();
                String[] parts;
                if (commandSpec.startsWith("{EXT")) {
                    parts = parseCommand(stripType(commandSpec), " ");  // space delimited
                } else if (commandSpec.startsWith("{CMD")) {
                    parts = parseCommand(stripType(commandSpec), ",");  // comma delimited
                } else {
                    parts = parseCommand(commandSpec, " ");
                }
                for(String part: parts) {
                    command.addCommand(part);
                }

                try {
                    return command.build();
                } catch (GeneralSecurityException e) {
                    throw MGMT_OP_LOGGER.unableToBuildCommandCredentialSource(e);
                }
            }

            if (clearText.startsWith("MASK-")) {
                return new MaskCredentialSource(clearText);
            }

            return new ClearTextCredentialSource(clearText);
        }
        if (credentialStoreName != null && credentialAlias != null) {
            ExceptionFunction<OperationContext, CredentialStore, OperationFailedException> credentialStoreApi = context
                    .getCapabilityRuntimeAPI(CREDENTIAL_STORE_API_CAPABILITY, credentialStoreName,
                            ExceptionFunction.class);
            final CredentialStore credentialStore = credentialStoreApi.apply(context);

            return new CredentialStoreCredentialSource(() -> credentialStore, credentialAlias);
        }

        return null;
    }

    static CredentialStore getCredentialStore(ServiceRegistry serviceRegistry, ServiceName serviceName) {
        ServiceController<CredentialStore> serviceContainer = (ServiceController<CredentialStore>) serviceRegistry.getRequiredService(serviceName);
        return serviceContainer.getService().getValue();
    }

    private static void storeSecret(CredentialStore credentialStore, String alias, String secretValue) throws CredentialStoreException {
        if (alias != null && secretValue != null) {
            char[] secret = secretValue.toCharArray();
            Password clearPassword = ClearPassword.createRaw(ClearPassword.ALGORITHM_CLEAR, secret);
            credentialStore.store(alias, new PasswordCredential(clearPassword));
            try {
                credentialStore.flush();
            } catch (CredentialStoreException e) {
                // flush failed, remove the entry from the store to avoid an inconsistency between
                // the store on the FS and in the memory
                credentialStore.remove(alias, PasswordCredential.class);
                throw e;
            }
        }
    }

    private static void removeSecret(CredentialStore credentialStore, String alias, String secretValue) throws CredentialStoreException {
        if (alias != null) {
            credentialStore.remove(alias, PasswordCredential.class);
            try {
                credentialStore.flush();
            } catch (CredentialStoreException e) {
                // the operation fails, return removed entry back to the store to avoid an inconsistency
                // between the store on the FS and in the memory
                char[] secret = secretValue.toCharArray();
                Password clearPassword = ClearPassword.createRaw(ClearPassword.ALGORITHM_CLEAR, secret);
                credentialStore.store(alias, new PasswordCredential(clearPassword));
                throw e;
            }
        }
    }

    static void updateCredentialStore(CredentialStore credentialStore, String alias, String secret, ModelNode result, CredentialStoreUpdateInfo credentialStoreUpdateInfo) throws CredentialStoreException {
        boolean exists = credentialStore.exists(alias, PasswordCredential.class);
        if (exists) {
            PasswordCredential passwordCredential = credentialStore.retrieve(alias, PasswordCredential.class);
            ClearPassword clearPassword = passwordCredential.getPassword(ClearPassword.class);
            credentialStoreUpdateInfo.setPreviousClearText(String.valueOf(clearPassword.getPassword()));
            credentialStoreUpdateInfo.setPreviousAlias(alias);
        } else {
            credentialStoreUpdateInfo.setPreviousClearText(null);
            credentialStoreUpdateInfo.setPreviousAlias(null);
        }
        storeSecret(credentialStore, alias, secret);
        ModelNode credentialStoreUpdateResult = result.get(CREDENTIAL_STORE_UPDATE);
        if (exists) {
            credentialStoreUpdateResult.get(STATUS).set(EXISTING_ENTRY_UPDATED);
        } else {
            credentialStoreUpdateResult.get(STATUS).set(NEW_ENTRY_ADDED);
            credentialStoreUpdateResult.get(NEW_ALIAS).set(alias);
        }

    }

    /**
     * Handles updates to the default {@code credential-reference} attribute on the provided model during the model stage of an operation.
     * If a clear-text secret is being stored into a credential store, removes the clear-text from the persistent model and stores it in
     * the operation context attachment map.
     *
     * @param context operation context
     * @param model model node containing the {@code credential-reference} attribute
     * @throws OperationFailedException if validation or resolution fails
     */
    public static void handleCredentialReferenceUpdate(OperationContext context, ModelNode model) throws OperationFailedException {
        handleCredentialReferenceUpdate(context, model.get(CREDENTIAL_REFERENCE), CREDENTIAL_REFERENCE);
    }

    /**
     * Rolls back any credential store updates made during the operation using the model stored in the resource.
     *
     * @param credentialReferenceAD credential-reference attribute definition
     * @param context operation context
     * @param resource resource being rolled back
     */
    public static void rollbackCredentialStoreUpdate(AttributeDefinition credentialReferenceAD, OperationContext context, final Resource resource) {
        try {
            ModelNode value = credentialReferenceAD.resolveModelAttribute(context, resource.getModel());
            if (value.isDefined()) {
                String store = credentialReferencePartAsStringIfDefined(value, CredentialReference.STORE);
                String alias = credentialReferencePartAsStringIfDefined(value, CredentialReference.ALIAS);
                rollbackCredentialStoreUpdate(credentialReferenceAD, context, store, alias);
            }
        } catch (OperationFailedException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Rolls back any credential store updates made during the operation using the resolved attribute value.
     *
     * @param credentialReferenceAD credential-reference attribute definition
     * @param context operation context
     * @param resolvedValue resolved credential-reference attribute value
     */
    public static void rollbackCredentialStoreUpdate(AttributeDefinition credentialReferenceAD, OperationContext context, final ModelNode resolvedValue) {
        rollbackCredentialStoreUpdate(credentialReferenceAD, context, resolvedValue, null);
    }

    /**
     * Rolls back any credential store updates made during the operation using the resolved attribute value and qualifier.
     *
     * @param credentialReferenceAD credential-reference attribute definition
     * @param context operation context
     * @param resolvedValue resolved credential-reference attribute value
     * @param qualifier optional discriminator string (e.g. parent attribute or group name) to distinguish this credential reference in the operation context attachment map when multiple credential references exist for the resource address
     */
    public static void rollbackCredentialStoreUpdate(AttributeDefinition credentialReferenceAD, OperationContext context, final ModelNode resolvedValue, String qualifier) {
        if (resolvedValue.isDefined()) {
            try {
                final String store = CredentialReference.credentialReferencePartAsStringIfDefined(resolvedValue, STORE);
                final String alias = CredentialReference.credentialReferencePartAsStringIfDefined(resolvedValue, ALIAS);
                rollbackCredentialStoreUpdate(credentialReferenceAD, context, store, alias, qualifier);
            } catch (OperationFailedException e) {
                throw new RuntimeException(e);
            }
        }
    }

    /**
     * Rolls back any credential store updates made for the specified credential store and alias.
     *
     * @param credentialReferenceAD credential-reference attribute definition
     * @param context operation context
     * @param store name of the credential store
     * @param alias alias in the credential store
     */
    public static void rollbackCredentialStoreUpdate(AttributeDefinition credentialReferenceAD, OperationContext context, String store, String alias) {
        rollbackCredentialStoreUpdate(credentialReferenceAD, context, store, alias, null);
    }

    /**
     * Rolls back any credential store updates made for the specified credential store, alias, and qualifier.
     *
     * @param credentialReferenceAD credential-reference attribute definition
     * @param context operation context
     * @param store name of the credential store
     * @param alias alias in the credential store
     * @param qualifier optional discriminator string (e.g. parent attribute or group name) to distinguish this credential reference in the operation context attachment map when multiple credential references exist for the resource address
     */
    public static void rollbackCredentialStoreUpdate(AttributeDefinition credentialReferenceAD, OperationContext context, String store, String alias, String qualifier) {
        try {
            Map<String, CredentialStoreUpdateInfo> credentialStoreUpdateInfoMap = context.getAttachment(CREDENTIAL_STORE_UPDATE_INFO);
            CredentialStoreUpdateInfo credentialStoreUpdateInfo = credentialStoreUpdateInfoMap != null ? credentialStoreUpdateInfoMap.get(getAttachmentMapKey(context, qualifier, credentialReferenceAD.getName())) : null;
            if (store != null && credentialStoreUpdateInfo != null && credentialStoreUpdateInfo.getClearText() != null) {
                final String credentialStoreCapabilityName = RuntimeCapability.buildDynamicCapabilityName(CREDENTIAL_STORE_CAPABILITY, store);
                final ServiceName credentialStoreServiceName = context.getCapabilityServiceName(credentialStoreCapabilityName, CredentialStore.class);
                final CredentialStore credentialStore = getCredentialStore(context.getServiceRegistry(true), credentialStoreServiceName);
                ModelNode credentialStoreUpdateResult = context.getResult().get(CREDENTIAL_STORE_UPDATE);
                if (credentialStoreUpdateInfo.getPreviousAlias() == null) {
                    // alias didn't exist before so remove the newly created entry
                    removeSecret(credentialStore, alias, credentialStoreUpdateInfo.getClearText());
                    credentialStoreUpdateResult.remove(NEW_ALIAS);
                } else {
                    // revert back to previous value
                    storeSecret(credentialStore, alias, credentialStoreUpdateInfo.getPreviousClearText());
                }
                credentialStoreUpdateResult.get(STATUS).set(UPDATE_ROLLED_BACK);
            }
        } catch (CredentialStoreException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Handles updates to a specified credential-reference attribute value during the model stage of an operation.
     * If a clear-text secret is being stored into a credential store, removes the clear-text from the persistent model and stores it in
     * the operation context attachment map.
     *
     * @param context operation context
     * @param credentialReference the credential-reference ModelNode value
     * @param credentialReferenceAttributeName name of the credential-reference attribute
     * @throws OperationFailedException if validation or resolution fails
     */
    public static void handleCredentialReferenceUpdate(OperationContext context, ModelNode credentialReference, String credentialReferenceAttributeName) throws OperationFailedException {
        handleCredentialReferenceUpdate(context, credentialReference, credentialReferenceAttributeName, null);
    }

    /**
     * Handles updates to a specified credential-reference attribute value during the model stage of an operation, using a qualifier
     * to disambiguate multiple or nested credential references on the same resource address.
     * If a clear-text secret is being stored into a credential store, removes the clear-text from the persistent model and stores it in
     * the operation context attachment map.
     *
     * @param context operation context
     * @param credentialReference the credential-reference ModelNode value
     * @param credentialReferenceAttributeName name of the credential-reference attribute
     * @param qualifier optional discriminator string (e.g. parent attribute or group name) to distinguish this credential reference in the operation context attachment map when multiple credential references exist for the resource address
     * @throws OperationFailedException if validation or resolution fails
     */
    public static void handleCredentialReferenceUpdate(OperationContext context, ModelNode credentialReference, String credentialReferenceAttributeName, String qualifier) throws OperationFailedException {
        final String credentialStoreName;
        final String credentialType;
        final String secret;
        final String credentialAlias;

        if (credentialReference.isDefined()) {
            credentialStoreName = credentialReferencePartAsStringIfDefined(credentialReference, CredentialReference.STORE);
            credentialAlias = credentialReferencePartAsStringIfDefined(credentialReference, ALIAS);
            credentialType = credentialReferencePartAsStringIfDefined(credentialReference, CredentialReference.TYPE);
            secret = credentialReferencePartAsStringIfDefined(credentialReference, CLEAR_TEXT);
        } else {
            credentialStoreName = null;
            credentialAlias = null;
            credentialType = null;
            secret = null;
        }

        boolean removeSecret = false;
        if (credentialStoreName != null && secret != null) {
            if (credentialAlias != null) {
                removeSecret = true;
            } else if (! (credentialType != null && credentialType.equalsIgnoreCase("COMMAND")) && ! secret.startsWith("MASK-")) {
                credentialReference.get(ALIAS).set(generateAlias());
                removeSecret = true;
            }
            if (removeSecret) {
                // need to remove clear-text attribute from model
                Map<String, CredentialStoreUpdateInfo> credentialStoreUpdateInfoMap = context.getAttachment(CREDENTIAL_STORE_UPDATE_INFO);
                if (credentialStoreUpdateInfoMap == null) {
                    credentialStoreUpdateInfoMap = Collections.synchronizedMap(new HashMap<>());
                    context.attach(CREDENTIAL_STORE_UPDATE_INFO, credentialStoreUpdateInfoMap);
                }
                credentialStoreUpdateInfoMap.put(getAttachmentMapKey(context, qualifier, credentialReferenceAttributeName), new CredentialStoreUpdateInfo(secret));
                credentialReference.get(CLEAR_TEXT).set(new ModelNode());
            }
        }
    }

    /**
     * Applies credential reference updates to the runtime credential store during {@code applyUpdateToRuntime} / stage RUNTIME of an operation.
     *
     * @param context operation context
     * @param operation operation model node
     * @param resolvedValue the resolved attribute value
     * @param currentValue the current attribute value before the operation
     * @param attributeName name of the credential-reference attribute
     * @return {@code true} if the attribute value changed and requires service reload or restart
     * @throws OperationFailedException if an error occurs updating the credential store
     */
    public static boolean applyCredentialReferenceUpdateToRuntime(OperationContext context, ModelNode operation,
                                                                  ModelNode resolvedValue, ModelNode currentValue,
                                                                  String attributeName) throws OperationFailedException {
        return applyCredentialReferenceUpdateToRuntime(context, operation, resolvedValue, currentValue, attributeName, null);
    }

    /**
     * Applies credential reference updates to the runtime credential store during {@code applyUpdateToRuntime} / stage RUNTIME of an operation,
     * using a qualifier to disambiguate multiple or nested credential references on the same resource address.
     *
     * @param context operation context
     * @param operation operation model node
     * @param resolvedValue the resolved attribute value
     * @param currentValue the current attribute value before the operation
     * @param attributeName name of the credential-reference attribute
     * @param qualifier optional discriminator string (e.g. parent attribute or group name) to distinguish this credential reference in the operation context attachment map when multiple credential references exist for the resource address
     * @return {@code true} if the attribute value changed and requires service reload or restart
     * @throws OperationFailedException if an error occurs updating the credential store
     */
    public static boolean applyCredentialReferenceUpdateToRuntime(OperationContext context, ModelNode operation,
                                                                  ModelNode resolvedValue, ModelNode currentValue,
                                                                  String attributeName, String qualifier) throws OperationFailedException {
        if (resolvedValue.isDefined()) {
            final String store = CredentialReference.credentialReferencePartAsStringIfDefined(resolvedValue, STORE);
            final String alias = CredentialReference.credentialReferencePartAsStringIfDefined(resolvedValue, ALIAS);
            final String secret = CredentialReference.credentialReferencePartAsStringIfDefined(operation.get(VALUE), CLEAR_TEXT);

            if (alias != null && secret != null) {
                final String credentialStoreCapabilityName = RuntimeCapability.buildDynamicCapabilityName(CREDENTIAL_STORE_CAPABILITY, store);
                final ServiceName credentialStoreServiceName = context.getCapabilityServiceName(credentialStoreCapabilityName, CredentialStore.class);
                final CredentialStore credentialStore = getCredentialStore(context.getServiceRegistry(true), credentialStoreServiceName);
                try {
                    Map<String, CredentialStoreUpdateInfo> credentialStoreUpdateInfoMap = context.getAttachment(CREDENTIAL_STORE_UPDATE_INFO);
                    CredentialStoreUpdateInfo credentialStoreUpdateInfo = credentialStoreUpdateInfoMap != null
                            ? credentialStoreUpdateInfoMap.get(getAttachmentMapKey(context, qualifier, attributeName)) : null;
                    updateCredentialStore(credentialStore, alias, secret, context.getResult(), credentialStoreUpdateInfo);
                } catch (CredentialStoreException e) {
                    throw new OperationFailedException(e);
                }
            }
        }
        return ! operation.get(VALUE).equals(currentValue);
    }

    private static String generateAlias() {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            int index = (int) (RANDOM.nextDouble() * CHARS.length());
            builder.append(CHARS.substring(index, index + 1));
        }
        return builder.toString();
    }

    private static String getAttachmentMapKey(OperationContext context, String credentialReferenceAttributeName) {
        return getAttachmentMapKey(context, null, credentialReferenceAttributeName);
    }

    private static String getAttachmentMapKey(OperationContext context, String qualifier, String credentialReferenceAttributeName) {
        StringBuilder sb = new StringBuilder();
        sb.append(context.getCurrentAddress().toPathStyleString().replaceFirst("/", "").replace("/", KEY_DELIMITER));
        if (qualifier != null) {
            sb.append(KEY_DELIMITER).append(qualifier);
        }
        sb.append(KEY_DELIMITER).append(credentialReferenceAttributeName);
        return sb.toString();
    }

    public static final RejectAttributeChecker REJECT_CREDENTIAL_REFERENCE_WITH_BOTH_STORE_AND_CLEAR_TEXT = new RejectAttributeChecker.DefaultRejectAttributeChecker() {

        @Override
        public String getRejectionLogMessage(Map<String, ModelNode> attributes) {
            return ControllerLogger.ROOT_LOGGER.invalidAttributeValue(CLEAR_TEXT).getMessage();
        }

        @Override
        protected boolean rejectAttribute(PathAddress address, String attributeName, ModelNode attributeValue, TransformationContext context) {
            if (attributeValue.isDefined()) {
                String store = null;
                String secret = null;
                if (attributeValue.hasDefined(STORE)) {
                    store = attributeValue.get(STORE).asString();
                }
                if (attributeValue.hasDefined(CLEAR_TEXT)) {
                    secret = attributeValue.get(CLEAR_TEXT).asString();
                }
                return store != null && secret != null;
            }
            return false;
        }
    };

    private static class CredentialReferenceValidator implements ParameterValidator {

        public void validateParameter(String parameterName, ModelNode value) throws OperationFailedException {
            if (value.isDefined()) {
                String store = null;
                String secret = null;
                String alias = null;
                if (value.hasDefined(STORE)) {
                    store = value.get(STORE).asString();
                }
                if (value.hasDefined(CLEAR_TEXT)) {
                    secret = value.get(CLEAR_TEXT).asString();
                }
                if (value.hasDefined(ALIAS)) {
                    alias = value.get(ALIAS).asString();
                }
                boolean valid = false;
                if (secret != null && store == null && alias == null) {
                    valid = true; // clear-text only
                } else if (store != null && (secret != null || alias != null)) {
                    valid = true; // store and at least one of clear-text and alias
                }
                if (! valid) {
                    throw ControllerLogger.ROOT_LOGGER.invalidCredentialReferenceValue(parameterName, CLEAR_TEXT, STORE, CLEAR_TEXT, ALIAS);
                }

            }
        }
    }

    static class MaskCredentialSource implements CredentialSource {

        private final String secret;

        MaskCredentialSource(final String secret) {
            this.secret = secret;
        }

        @Override
        public SupportLevel getCredentialAcquireSupport(Class<? extends Credential> credentialType, String algorithmName, AlgorithmParameterSpec parameterSpec) throws IOException {
            return credentialType == PasswordCredential.class ? SupportLevel.SUPPORTED : SupportLevel.UNSUPPORTED;
        }

        @Override
        public <C extends Credential> C getCredential(Class<C> credentialType, String algorithmName, AlgorithmParameterSpec parameterSpec) throws IOException {
            String[] part = secret.substring(5).split(";");  // strip "MASK-" and split by ';'
            if (part.length != 3) {
                throw ControllerLogger.ROOT_LOGGER.wrongMaskedPasswordFormat();
            }
            String salt = part[1];
            final int iterationCount;
            try {
                iterationCount = Integer.parseInt(part[2]);
            } catch (NumberFormatException e) {
                throw ControllerLogger.ROOT_LOGGER.wrongMaskedPasswordFormat();
            }
            try {
                PasswordBasedEncryptionUtil decryptUtil = new PasswordBasedEncryptionUtil.Builder()
                        .picketBoxCompatibility()
                        .salt(salt)
                        .iteration(iterationCount)
                        .decryptMode()
                        .build();
                return credentialType.cast(new PasswordCredential(ClearPassword.createRaw(ClearPassword.ALGORITHM_CLEAR,
                        decryptUtil.decodeAndDecrypt(part[0]))));
            } catch (GeneralSecurityException e) {
                throw new IOException(e);
            }
        }
    }

    static class ClearTextCredentialSource implements CredentialSource {

        private final String secret;

        ClearTextCredentialSource(final String secret) {
            this.secret = secret;
        }

        @Override
        public SupportLevel getCredentialAcquireSupport(Class<? extends Credential> credentialType, String algorithmName, AlgorithmParameterSpec parameterSpec) throws IOException {
            return credentialType == PasswordCredential.class ? SupportLevel.SUPPORTED : SupportLevel.UNSUPPORTED;
        }

        @Override
        public <C extends Credential> C getCredential(Class<C> credentialType, String algorithmName, AlgorithmParameterSpec parameterSpec) throws IOException {
            return credentialType.cast(new PasswordCredential(ClearPassword.createRaw(ClearPassword.ALGORITHM_CLEAR, secret.toCharArray())));
        }

    }


}
