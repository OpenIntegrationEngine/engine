// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.mirth.connect.donkey.util.DonkeyElement.DonkeyElementException;

public class DonkeyElementChildrenTest {

    @Test
    public void getChildElementReturnsTheFirstMatchingChild() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b>1</b><c/><b>2</b></a>");

        assertEquals("1", root.getChildElement("b").getTextContent());
    }

    @Test
    public void getChildElementReturnsNullWhenNoChildMatches() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b>1</b></a>");

        assertNull(root.getChildElement("x"));
    }

    @Test
    public void getChildElementDoesNotSearchGrandchildren() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b><c/></b></a>");

        assertNull(root.getChildElement("c"));
    }

    @Test
    public void getChildElementsSkipsWhitespaceAndTextNodes() throws Exception {
        DonkeyElement root = new DonkeyElement("<a>\n <b/>\n text\n</a>");

        List<DonkeyElement> children = root.getChildElements();

        assertEquals(1, children.size());
        assertEquals("b", children.get(0).getNodeName());
    }

    @Test
    public void getChildElementsKeepsDocumentOrderAndDuplicates() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b>1</b><c/><b>2</b></a>");

        List<DonkeyElement> children = root.getChildElements();

        assertEquals(3, children.size());
        assertEquals("b", children.get(0).getNodeName());
        assertEquals("c", children.get(1).getNodeName());
        assertEquals("2", children.get(2).getTextContent());
    }

    @Test
    public void addChildElementAppendsAnEmptyChildAfterExistingOnes() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b/></a>");

        DonkeyElement added = root.addChildElement("c");

        assertEquals("c", added.getNodeName());
        assertEquals("", added.getTextContent());
        assertSame(added.getElement(), root.getChildElements().get(1).getElement());
    }

    @Test
    public void addChildElementWithContentSetsTheText() throws Exception {
        DonkeyElement root = new DonkeyElement("<a/>");

        root.addChildElement("b", "hello");

        assertEquals("hello", root.getChildElement("b").getTextContent());
    }

    @Test
    public void addChildElementWithContentEscapesMarkupWhenSerialized() throws Exception {
        DonkeyElement root = new DonkeyElement("<a/>");
        root.addChildElement("b", "<&>");

        String xml = root.toXml();

        assertTrue(xml, xml.contains("&lt;&amp;&gt;"));
        assertEquals("<&>", new DonkeyElement(xml).getChildElement("b").getTextContent());
    }

    @Test
    public void addChildElementIfNotExistsReturnsTheExistingChildUnchanged() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b>old</b></a>");

        DonkeyElement child = root.addChildElementIfNotExists("b", "new");

        assertEquals("old", child.getTextContent());
        assertEquals(1, root.getChildElements().size());
    }

    @Test
    public void addChildElementIfNotExistsAddsTheChildWhenMissing() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b/></a>");

        DonkeyElement child = root.addChildElementIfNotExists("c", "new");

        assertEquals("new", child.getTextContent());
        assertEquals(2, root.getChildElements().size());
        assertEquals("c", root.getChildElements().get(1).getNodeName());
    }

    @Test
    public void addChildElementIfNotExistsWithoutContentAddsAnEmptyChild() throws Exception {
        DonkeyElement root = new DonkeyElement("<a/>");

        DonkeyElement added = root.addChildElementIfNotExists("c");
        DonkeyElement existing = root.addChildElementIfNotExists("c");

        assertEquals(1, root.getChildElements().size());
        assertEquals("", root.getChildElement("c").getTextContent());
        assertEquals("c", added.getNodeName());
        assertEquals("c", existing.getNodeName());
    }

    @Test
    public void addChildElementFromXmlAppendsTheParsedSubtree() throws Exception {
        DonkeyElement root = new DonkeyElement("<a/>");

        DonkeyElement added = root.addChildElementFromXml("<x y=\"1\"><z/></x>");

        assertEquals("x", added.getNodeName());
        assertEquals("1", added.getAttribute("y"));
        assertEquals("z", added.getChildElements().get(0).getNodeName());
        assertEquals("x", root.getChildElements().get(0).getNodeName());
    }

    @Test(expected = DonkeyElementException.class)
    public void addChildElementFromXmlRejectsMalformedXml() throws Exception {
        new DonkeyElement("<a/>").addChildElementFromXml("<x><y></x>");
    }

    @Test
    public void removeChildRemovesOnlyTheFirstMatchAndReturnsIt() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b>1</b><c/><b>2</b></a>");

        DonkeyElement removed = root.removeChild("b");

        assertEquals("1", removed.getTextContent());
        List<DonkeyElement> remaining = root.getChildElements();
        assertEquals(2, remaining.size());
        assertEquals("c", remaining.get(0).getNodeName());
        assertEquals("2", remaining.get(1).getTextContent());
    }

    @Test
    public void removeChildReturnsNullAndChangesNothingWhenNoMatch() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b/></a>");

        assertNull(root.removeChild("x"));
        assertEquals(1, root.getChildElements().size());
    }

    @Test
    public void removeChildrenWithoutNameRemovesTextAndElements() throws Exception {
        DonkeyElement root = new DonkeyElement("<a>text<b/><c/></a>");

        root.removeChildren();

        assertFalse(root.hasChildNodes());
    }

    @Test
    public void removeChildrenByNameRemovesEveryMatchAndKeepsOthers() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b>1</b><c/><b>2</b></a>");

        assertTrue(root.removeChildren("b"));

        List<DonkeyElement> remaining = root.getChildElements();
        assertEquals(1, remaining.size());
        assertEquals("c", remaining.get(0).getNodeName());
    }

    @Test
    public void removeChildrenByNameReturnsFalseWhenNothingMatches() throws Exception {
        DonkeyElement root = new DonkeyElement("<a><b/></a>");

        assertFalse(root.removeChildren("x"));
        assertEquals(1, root.getChildElements().size());
    }

    @Test
    public void setNodeNameRenamesAndKeepsChildrenAndAttributes() throws Exception {
        DonkeyElement root = new DonkeyElement("<a k=\"v\"><b>1</b></a>");

        root.setNodeName("renamed");

        assertEquals("renamed", root.getNodeName());
        assertEquals("v", root.getAttribute("k"));
        assertEquals("1", root.getChildElement("b").getTextContent());
    }
}
