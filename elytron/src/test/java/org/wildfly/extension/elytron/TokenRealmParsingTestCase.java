/*
 * Copyright The WildFly Authors
 * SPDX-License-Identifier: Apache-2.0
 */
package org.wildfly.extension.elytron;

import static org.jboss.as.controller.descriptions.ModelDescriptionConstants.OP;
import static org.jboss.as.controller.descriptions.ModelDescriptionConstants.OP_ADDR;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import javax.xml.namespace.QName;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.jboss.as.controller.PathAddress;
import org.jboss.as.controller.PathElement;
import org.jboss.dmr.ModelNode;
import org.jboss.dmr.ModelType;
import org.jboss.staxmapper.XMLExtendedStreamReader;
import org.jboss.staxmapper.XMLExtendedStreamWriter;
import org.jboss.staxmapper.XMLMapper;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

/**
 * Verifies token-realm XML fields against every supported schema, independently of server stability.
 *
 * @author <a href="mailto:darran.lofthouse@jboss.com">Darran Lofthouse</a>
 */
@RunWith(Parameterized.class)
public class TokenRealmParsingTestCase {

    @Parameterized.Parameters(name = "{0}")
    public static Iterable<ElytronSubsystemSchema> parameters() {
        return EnumSet.allOf(ElytronSubsystemSchema.class);
    }

    private final ElytronSubsystemSchema schema;

    public TokenRealmParsingTestCase(ElytronSubsystemSchema schema) {
        this.schema = schema;
    }

    @Test
    public void testLegacyJwt() throws Exception {
        assertRoundTrip("<jwt issuer=\"issuer\" audience=\"audience\"/>");
    }

    @Test
    public void testAllowedJkuValues() throws Exception {
        assertPreviewField("<jwt allowed-jku-values=\"https://localhost:50831 https://localhost:50832\"/>",
                "allowed-jku-values");
    }

    @Test
    public void testAllowedJkuValuesExpression() throws Exception {
        String xml = "<jwt allowed-jku-values=\"${test.jku:https://localhost:50831}\"/>";
        assertPreviewField(xml, "allowed-jku-values");
        if (schema == ElytronSubsystemSchema.VERSION_19_0_PREVIEW) {
            ModelNode jwt = parse(xml).get(1).get("jwt");
            assertEquals(ModelType.EXPRESSION, jwt.get("allowed-jku-values").get(0).getType());
        }
    }

    @Test
    public void testJwtTimeouts() throws Exception {
        assertPreviewField("<jwt connection-timeout=\"1000\"/>", "connection-timeout");
        assertPreviewField("<jwt read-timeout=\"2000\"/>", "read-timeout");
    }

    @Test
    public void testIntrospectionTimeouts() throws Exception {
        String attributes = " client-id=\"client\" client-secret=\"secret\" introspection-url=\"https://localhost/introspect\"";
        assertPreviewField("<oauth2-introspection" + attributes + " connection-timeout=\"1000\"/>", "connection-timeout");
        assertPreviewField("<oauth2-introspection" + attributes + " read-timeout=\"2000\"/>", "read-timeout");
    }

    private void assertPreviewField(String validator, String field) throws Exception {
        if (schema == ElytronSubsystemSchema.VERSION_19_0_PREVIEW) {
            assertRoundTrip(validator);
        } else {
            XMLStreamException exception = assertThrows(XMLStreamException.class, () -> parse(validator));
            assertTrue(exception.getMessage(), exception.getMessage().contains(field));
        }
    }

    private List<ModelNode> parse(String validator) throws XMLStreamException {
        return parseDocument("<subsystem xmlns=\"" + schema.getNamespace().getUri() + "\">"
                + "<security-realms><token-realm name=\"test\">" + validator
                + "</token-realm></security-realms></subsystem>");
    }

    private List<ModelNode> parseDocument(String xml) throws XMLStreamException {
        XMLMapper mapper = XMLMapper.Factory.create();
        mapper.registerRootElement(new QName(schema.getNamespace().getUri(), "subsystem"),
                (XMLExtendedStreamReader reader, List<ModelNode> operations) ->
                        schema.getXMLDescription().parse(reader, PathAddress.EMPTY_ADDRESS, operations));
        XMLStreamReader reader = XMLInputFactory.newInstance().createXMLStreamReader(new StringReader(xml));
        try {
            List<ModelNode> operations = new ArrayList<>();
            mapper.parseDocument(operations, reader);
            return operations;
        } finally {
            reader.close();
        }
    }

    private void assertRoundTrip(String validator) throws XMLStreamException {
        List<ModelNode> operations = parse(validator);
        ModelNode model = new ModelNode();
        for (ModelNode operation : operations) {
            ModelNode resource = model;
            for (PathElement element : PathAddress.pathAddress(operation.get(OP_ADDR))) {
                resource = resource.get(element.getKey(), element.getValue());
            }
            ModelNode attributes = operation.clone();
            attributes.remove(OP);
            attributes.remove(OP_ADDR);
            resource.set(attributes);
        }
        StringWriter output = new StringWriter();
        XMLMapper.Factory.create().deparseDocument(
                (XMLExtendedStreamWriter writer, ModelNode value) -> schema.getXMLDescription().persist(writer, value), model,
                XMLOutputFactory.newInstance().createXMLStreamWriter(output));
        assertEquals(operations, parseDocument(output.toString()));
    }
}
