/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.wildfly.extension.elytron;

import static org.jboss.as.controller.descriptions.ModelDescriptionConstants.SUBSYSTEM;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.wildfly.security.realm.token.test.util.JwtTestUtil.createRsaJwk;
import static org.wildfly.security.realm.token.test.util.JwtTestUtil.createTokenDispatcher;
import static org.wildfly.security.realm.token.test.util.JwtTestUtil.jwksToJson;

import java.io.IOException;
import java.net.URI;
import java.security.AccessController;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivilegedAction;
import java.security.Provider;
import java.security.Security;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import javax.net.ssl.SSLContext;

import jakarta.json.JsonObject;

import okhttp3.mockwebserver.MockWebServer;

import org.jboss.as.controller.PathAddress;
import org.jboss.as.controller.operations.common.Util;
import org.jboss.as.subsystem.test.AdditionalInitialization;
import org.jboss.as.subsystem.test.KernelServices;
import org.jboss.as.version.Stability;
import org.jboss.dmr.ModelNode;
import org.jboss.msc.service.ServiceName;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.wildfly.security.WildFlyElytronProvider;
import org.wildfly.security.auth.server.RealmIdentity;
import org.wildfly.security.auth.server.RealmUnavailableException;
import org.wildfly.security.auth.server.SecurityRealm;
import org.wildfly.security.evidence.BearerTokenEvidence;
import org.wildfly.security.evidence.Evidence;
import org.wildfly.security.realm.token.test.util.JwtTestUtil;
import org.wildfly.security.realm.token.test.util.RsaJwk;

/**
 * Preview-stability tests for {@code token-realm} JWT {@code allowed-jku-values} configuration.
 */
public class JwtSecurityRealmPreviewTestCase extends AbstractElytronSubsystemBaseTest {

    private static final Provider wildFlyElytronProvider = new WildFlyElytronProvider();
    private static final String JWT_REALM_PREVIEW_TEST = "jwt-realm-preview-test.xml";
    private static final MockWebServer server = new MockWebServer();
    private static final String JKU_ALLOWED_VALUES_PROPERTY = "wildfly.elytron.jwt.allowed.jku.values.JwtRealm";

    private static KeyPair keyPair1;
    private static KeyPair keyPair2;

    public JwtSecurityRealmPreviewTestCase() {
        super(ElytronExtension.SUBSYSTEM_NAME, new ElytronExtension(), Stability.PREVIEW);
    }

    @BeforeClass
    public static void setUp() throws Exception {
        AccessController.doPrivileged((PrivilegedAction<Integer>) () -> Security.insertProviderAt(wildFlyElytronProvider, 1));

        TestEnvironment.setUpKeyStores();

        keyPair1 = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        RsaJwk jwk1 = createRsaJwk(keyPair1, "1");

        keyPair2 = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        RsaJwk jwk2 = createRsaJwk(keyPair2, "2");

        JsonObject jwks = jwksToJson(jwk1, jwk2);

        server.setDispatcher(createTokenDispatcher(jwks.toString()));
        server.start(50831);

        System.setProperty(JKU_ALLOWED_VALUES_PROPERTY, "https://localhost:50832 https://localhost:50831");
    }

    @AfterClass
    public static void cleanUp() throws IOException {
        System.clearProperty(JKU_ALLOWED_VALUES_PROPERTY);
        server.shutdown();
    }

    @Override
    protected String getSubsystemXml() throws IOException {
        return readResource(JWT_REALM_PREVIEW_TEST);
    }

    @Override
    protected AdditionalInitialization createAdditionalInitialization() {
        return new TestEnvironment(Stability.PREVIEW);
    }

    @Test
    public void testJwtRealmWithSubsystemAllowedJkuValue() throws Exception {
        KernelServices services = createKernelServices();

        BearerTokenEvidence evidence = new BearerTokenEvidence(
                JwtTestUtil.createJwt(keyPair1, 60, -1, "1", new URI("https://localhost:50831")));

        SecurityRealm securityRealm = assertSecurityRealmNotNull(services, "JwtRealmWithAllowedJkuValues");
        assertTrue(identityExists(securityRealm, evidence));
    }

    @Test
    public void testJwtRealmWithSubsystemDisallowedJkuValue() throws Exception {
        KernelServices services = createKernelServices();

        BearerTokenEvidence evidence = new BearerTokenEvidence(
                JwtTestUtil.createJwt(keyPair1, 60, -1, "1", new URI("https://localhost:50834")));

        SecurityRealm securityRealm = assertSecurityRealmNotNull(services, "JwtRealmWithAllowedJkuValues");
        assertFalse(identityExists(securityRealm, evidence));
    }

    @Test
    public void testSubsystemConfigTakesPrecedenceOverSystemProperty() throws Exception {
        String customProp = "wildfly.elytron.jwt.allowed.jku.values.JwtRealmWithAllowedJkuValues";
        String previous = System.getProperty(customProp);
        System.setProperty(customProp, "https://localhost:50834");
        try {
            KernelServices services = createKernelServices();
            SecurityRealm securityRealm = assertSecurityRealmNotNull(services, "JwtRealmWithAllowedJkuValues");

            BearerTokenEvidence evidenceAllowedInSubsystem = new BearerTokenEvidence(
                    JwtTestUtil.createJwt(keyPair1, 60, -1, "1", new URI("https://localhost:50831")));
            assertTrue(identityExists(securityRealm, evidenceAllowedInSubsystem));

            BearerTokenEvidence evidenceInSystemPropertyOnly = new BearerTokenEvidence(
                    JwtTestUtil.createJwt(keyPair1, 60, -1, "1", new URI("https://localhost:50834")));
            assertFalse(identityExists(securityRealm, evidenceInSystemPropertyOnly));
        } finally {
            if (previous == null) {
                System.clearProperty(customProp);
            } else {
                System.setProperty(customProp, previous);
            }
        }
    }

    @Test
    public void testReadResourceJwtRealmWithAllowedJkuValues() throws Exception {
        KernelServices services = createKernelServices();

        ModelNode readResource = Util.getReadResourceOperation(getSecurityRealmAddress("JwtRealmWithAllowedJkuValues"));
        readResource.get("recursive").set(true);
        ModelNode response = services.executeOperation(readResource);
        assertEquals(response.toString(), "success", response.get("outcome").asString());

        ModelNode result = response.get("result");
        assertTrue(result.hasDefined("jwt"));
        ModelNode jwt = result.get("jwt");
        assertTrue(jwt.hasDefined("allowed-jku-values"));
        List<ModelNode> allowedJkuValues = jwt.get("allowed-jku-values").asList();
        assertEquals(2, allowedJkuValues.size());
        assertEquals("https://localhost:50832", allowedJkuValues.get(0).asString());
        assertEquals("https://localhost:50831", allowedJkuValues.get(1).asString());
    }

    @Test
    public void testEmptyAllowedJkuValuesFallsBackToSystemProperty() throws Exception {
        String realmName = "EmptyAllowedJkuRealm";
        String customProp = "wildfly.elytron.jwt.allowed.jku.values." + realmName;
        String previous = System.getProperty(customProp);
        System.setProperty(customProp, "https://localhost:50831");
        try {
            KernelServices services = createKernelServices();
            PathAddress address = getSecurityRealmAddress(realmName);

            ModelNode add = Util.createAddOperation(address);
            add.get(ElytronDescriptionConstants.PRINCIPAL_CLAIM).set("sub");
            ModelNode jwt = add.get(ElytronDescriptionConstants.JWT);
            jwt.get(ElytronDescriptionConstants.ISSUER).add("elytron-oauth2-realm");
            jwt.get(ElytronDescriptionConstants.AUDIENCE).add("my-app-valid");
            jwt.get(ElytronDescriptionConstants.CLIENT_SSL_CONTEXT).set("ClientCaSslContext");
            jwt.get(ElytronDescriptionConstants.ALLOWED_JKU_VALUES).setEmptyList();

            ModelNode response = services.executeOperation(add);
            assertEquals(response.toJSONString(false), "success", response.get("outcome").asString());

            SecurityRealm securityRealm = assertSecurityRealmNotNull(services, realmName);
            BearerTokenEvidence allowedEvidence = new BearerTokenEvidence(
                    JwtTestUtil.createJwt(keyPair1, 60, -1, "1", new URI("https://localhost:50831")));
            assertTrue(identityExists(securityRealm, allowedEvidence));

            BearerTokenEvidence disallowedEvidence = new BearerTokenEvidence(
                    JwtTestUtil.createJwt(keyPair1, 60, -1, "1", new URI("https://localhost:50834")));
            assertFalse(identityExists(securityRealm, disallowedEvidence));
        } finally {
            if (previous == null) {
                System.clearProperty(customProp);
            } else {
                System.setProperty(customProp, previous);
            }
        }
    }

    @Test
    public void testAllowedJkuValuesStability() throws Exception {
        KernelServices services = super.createKernelServicesBuilder(new TestEnvironment(Stability.PREVIEW))
                .setSubsystemXml("<subsystem xmlns=\"urn:wildfly:elytron:preview:19.0\"/>").build();
        assertTrue(services.isSuccessfulBoot());

        PathAddress address = getSecurityRealmAddress("PreviewJwtRealm");

        ModelNode add = Util.createAddOperation(address);
        add.get(ElytronDescriptionConstants.PRINCIPAL_CLAIM).set("sub");
        ModelNode jwt = add.get(ElytronDescriptionConstants.JWT);
        jwt.get(ElytronDescriptionConstants.ISSUER).add("elytron-oauth2-realm");
        jwt.get(ElytronDescriptionConstants.AUDIENCE).add("my-app-valid");
        ModelNode response = services.executeOperation(add);
        assertEquals(response.toJSONString(false), "success", response.get("outcome").asString());

        ModelNode descriptionOp = Util.createOperation("read-resource-description", address);
        descriptionOp.get("recursive").set(true);
        ModelNode description = services.executeOperation(descriptionOp);
        assertEquals(description.toJSONString(false), "success", description.get("outcome").asString());
        ModelNode jwtDesc = description.get("result", "attributes", "jwt");
        ModelNode jkuDesc = jwtDesc.get("value-type", ElytronDescriptionConstants.ALLOWED_JKU_VALUES);
        assertTrue(jkuDesc.isDefined());
        assertEquals(Stability.PREVIEW.toString(), jkuDesc.get("stability").asString());
    }

    @Test
    public void testPreviewStabilityLogsAttributeWarning() throws Exception {
        assertWarningForStability(Stability.PREVIEW, "WFLYELY01093", "WFLYELY01090");
    }

    @Test
    public void testExperimentalStabilityLogsAttributeWarning() throws Exception {
        assertWarningForStability(Stability.EXPERIMENTAL, "WFLYELY01093", "WFLYELY01090");
    }

    private void assertWarningForStability(Stability stability, String expectedCode, String unexpectedCode) throws Exception {
        String customProp = "wildfly.elytron.jwt.allowed.jku.values.JwtRealmWithoutAllowedJkuValues";
        String previous = System.getProperty(customProp);
        System.clearProperty(customProp);
        Logger logger = Logger.getLogger("org.wildfly.extension.elytron");
        List<String> messages = new CopyOnWriteArrayList<>();
        SimpleFormatter formatter = new SimpleFormatter();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record != null) {
                    messages.add(formatter.formatMessage(record));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            createKernelServices(JWT_REALM_PREVIEW_TEST, stability);
            assertTrue("Expected log code " + expectedCode + " in " + messages,
                    messages.stream().anyMatch(m -> m.contains(expectedCode)));
            assertFalse("Unexpected log code " + unexpectedCode + " in " + messages,
                    messages.stream().anyMatch(m -> m.contains(unexpectedCode)));
        } finally {
            logger.removeHandler(handler);
            if (previous != null) {
                System.setProperty(customProp, previous);
            }
        }
    }

    private SecurityRealm assertSecurityRealmNotNull(KernelServices services, String securityRealmName) {
        ServiceName serviceName = Capabilities.SECURITY_REALM_RUNTIME_CAPABILITY.getCapabilityServiceName(securityRealmName);
        SecurityRealm securityRealm = (SecurityRealm) services.getContainer().getService(serviceName).getValue();
        assertNotNull(securityRealm);
        return securityRealm;
    }

    private void setSSLContext(KernelServices services, String sslContextName) {
        ServiceName serviceName = Capabilities.SSL_CONTEXT_RUNTIME_CAPABILITY.getCapabilityServiceName(sslContextName);
        SSLContext sslContext = (SSLContext) services.getContainer().getService(serviceName).getValue();
        assertNotNull(sslContext);
        server.useHttps(sslContext.getSocketFactory(), false);
    }

    private KernelServices createKernelServices() throws Exception {
        return createKernelServices(JWT_REALM_PREVIEW_TEST, Stability.PREVIEW);
    }

    private KernelServices createKernelServices(String xmlResource, Stability stability) throws Exception {
        KernelServices services = super.createKernelServicesBuilder(new TestEnvironment(stability)).setSubsystemXmlResource(xmlResource).build();
        if (!services.isSuccessfulBoot()) {
            if (services.getBootError() != null) {
                fail(services.getBootError().toString());
            }
            fail("Failed to boot, no reason provided");
        }
        setSSLContext(services, "SslContext");
        return services;
    }

    private boolean identityExists(SecurityRealm realm, Evidence evidence) throws RealmUnavailableException {
        RealmIdentity identity = realm.getRealmIdentity(evidence);
        assertNotNull(identity);
        return identity.exists();
    }

    private static PathAddress getSecurityRealmAddress(String securityRealmName) {
        return PathAddress.pathAddress(SUBSYSTEM, ElytronExtension.SUBSYSTEM_NAME).append("token-realm", securityRealmName);
    }
}
