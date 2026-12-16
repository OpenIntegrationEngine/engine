// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.junit.Test;

import com.mirth.connect.donkey.util.DonkeyElement.DonkeyElementException;

public class DonkeyElementXmlTest {

    @Test
    public void toXmlOmitsTheXmlDeclaration() throws Exception {
        String xml = new DonkeyElement("<a><b>1</b></a>").toXml();

        assertFalse(xml, xml.contains("<?xml"));
    }

    @Test
    public void toXmlRoundTripsStructureAttributesAndText() throws Exception {
        DonkeyElement reparsed = new DonkeyElement(new DonkeyElement("<a k=\"v\"><b>1</b><c/></a>").toXml());

        assertEquals("a", reparsed.getNodeName());
        assertEquals("v", reparsed.getAttribute("k"));
        assertEquals("1", reparsed.getChildElement("b").getTextContent());
        assertEquals(2, reparsed.getChildElements().size());
    }

    @Test
    public void toXmlOfAChildSerializesOnlyThatSubtree() throws Exception {
        DonkeyElement child = new DonkeyElement("<a><b>1</b><c/></a>").getChildElement("b");

        DonkeyElement reparsed = new DonkeyElement(child.toXml());

        assertEquals("b", reparsed.getNodeName());
        assertEquals("1", reparsed.getTextContent());
    }

    @Test
    public void toStringEqualsToXml() throws Exception {
        DonkeyElement element = new DonkeyElement("<a><b>1</b></a>");

        assertEquals(element.toXml(), element.toString());
    }

    @Test
    public void childInheritsTheDefaultNamespace() throws Exception {
        DonkeyElement root = new DonkeyElement("<a xmlns=\"urn:x\"><b/></a>");

        assertEquals("urn:x", root.getChildElement("b").getNamespaceURI());
    }

    @Test(expected = DonkeyElementException.class)
    public void constructorRejectsEmptyInput() throws Exception {
        new DonkeyElement("");
    }

    @Test(expected = DonkeyElementException.class)
    public void constructorRejectsUnclosedElement() throws Exception {
        new DonkeyElement("<a>");
    }

    @Test(expected = DonkeyElementException.class)
    public void constructorRejectsNonXmlText() throws Exception {
        new DonkeyElement("not xml");
    }
}
