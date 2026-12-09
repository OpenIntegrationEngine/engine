// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Calendar;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.mirth.connect.donkey.model.DonkeyException;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.MessageSerializer;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.SerializationType;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.channel.components.ResponseTransformer;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.message.DataType;
import com.mirth.connect.donkey.util.Serializer;

public class ResponseTransformerExecutorTest {

    private MessageSerializer inSer;
    private MessageSerializer outSer;
    private ResponseTransformer transformer;
    private DonkeyDao dao;
    private StorageSettings settings;
    private Serializer ser;
    private ConnectorMessage cm;
    private Response resp;
    private ResponseTransformerExecutor exec;

    @Before
    public void setUp() throws Exception {
        inSer = mock(MessageSerializer.class);
        outSer = mock(MessageSerializer.class);
        transformer = mock(ResponseTransformer.class);
        dao = mock(DonkeyDao.class);
        settings = new StorageSettings();
        ser = mock(Serializer.class);
        when(ser.serialize(any())).thenReturn("serialized");
        cm = new ConnectorMessage("ch", "Chan", 7L, 1, "srv", Calendar.getInstance(), Status.SENT);
        resp = new Response(Status.SENT, "resp");
        useTypes(SerializationType.XML, SerializationType.XML);
    }

    private void useTypes(SerializationType inbound, SerializationType outbound) {
        exec = new ResponseTransformerExecutor(new DataType("IN", inSer, null, inbound, inbound), new DataType("OUT", outSer, null, outbound, outbound));
        exec.setResponseTransformer(transformer);
    }

    private void run() throws Exception {
        exec.runResponseTransformer(dao, cm, resp, false, settings, ser);
    }

    @Test
    public void isActive_rules() {
        exec.setResponseTransformer(null);
        assertFalse(exec.isActive(new Response(Status.SENT, "x")));

        exec.setResponseTransformer(transformer);
        assertTrue(exec.isActive(new Response(Status.SENT, "x")));
        assertFalse(exec.isActive(new Response(Status.SENT, "")));

        useTypes(SerializationType.RAW, SerializationType.RAW);
        assertTrue(exec.isActive(new Response(Status.SENT, "")));

        exec.setResponseTransformer(null);
        assertFalse(exec.isActive(new Response(Status.SENT, "")));
    }

    @Test
    public void xmlToXml_fullPipeline() throws Exception {
        when(inSer.toXML("resp")).thenReturn("<in/>");
        when(outSer.fromXML("<t/>")).thenReturn("out");
        String[] contentSeenByTransformer = new String[1];
        when(transformer.doTransform(any(), any())).thenAnswer(invocation -> {
            contentSeenByTransformer[0] = cm.getResponseTransformed().getContent();
            return "<t/>";
        });

        run();

        assertEquals("<in/>", contentSeenByTransformer[0]);
        MessageContent transformed = cm.getResponseTransformed();
        assertEquals("<t/>", transformed.getContent());
        assertEquals("XML", transformed.getDataType());
        assertEquals(ContentType.RESPONSE_TRANSFORMED, transformed.getContentType());
        assertEquals("out", resp.getMessage());

        MessageContent processed = cm.getProcessedResponse();
        assertEquals(ContentType.PROCESSED_RESPONSE, processed.getContentType());
        assertEquals("serialized", processed.getContent());
        assertEquals("OUT", processed.getDataType());
        assertEquals("ch", processed.getChannelId());
        assertEquals(7L, processed.getMessageId());
        assertEquals(1, processed.getMetaDataId());

        verify(dao).insertMessageContent(transformed);
        verify(dao).insertMessageContent(processed);
        verify(dao, never()).storeMessageContent(any());
    }

    @Test
    public void jsonInbound_jsonOutbound() throws Exception {
        useTypes(SerializationType.JSON, SerializationType.JSON);
        when(inSer.toJSON("resp")).thenReturn("{in}");
        String[] contentSeenByTransformer = new String[1];
        when(transformer.doTransform(any(), any())).thenAnswer(invocation -> {
            contentSeenByTransformer[0] = cm.getResponseTransformed().getContent();
            return "{t}";
        });
        when(outSer.fromJSON("{t}")).thenReturn("outj");

        run();

        assertEquals("{in}", contentSeenByTransformer[0]);
        assertEquals("outj", resp.getMessage());
        assertEquals("{t}", cm.getResponseTransformed().getContent());
        assertEquals("JSON", cm.getResponseTransformed().getDataType());
        verify(inSer, never()).toXML(any());
        verify(outSer, never()).fromXML(any());
    }

    @Test
    public void xmlInbound_jsonOutbound_tagsTransformedWithOutboundType() throws Exception {
        useTypes(SerializationType.XML, SerializationType.JSON);
        when(inSer.toXML("resp")).thenReturn("<in/>");
        when(transformer.doTransform(any(), any())).thenReturn("{t}");
        when(outSer.fromJSON("{t}")).thenReturn("outj");

        run();

        assertEquals("JSON", cm.getResponseTransformed().getDataType());
        assertEquals("outj", resp.getMessage());
    }

    @Test
    public void rawInbound_skipsSerializationBeforeTransform() throws Exception {
        useTypes(SerializationType.RAW, SerializationType.XML);
        resp.setMessage("");
        boolean[] transformedWasNull = new boolean[1];
        when(transformer.doTransform(any(), any())).thenAnswer(invocation -> {
            transformedWasNull[0] = cm.getResponseTransformed() == null;
            return "<t/>";
        });
        when(outSer.fromXML("<t/>")).thenReturn("out");

        run();

        assertTrue(transformedWasNull[0]);
        verify(inSer, never()).toXML(any());
        verify(inSer, never()).toJSON(any());
        assertEquals("out", resp.getMessage());
    }

    @Test
    public void rawOutbound_usesTransformerOutputDirectly() throws Exception {
        useTypes(SerializationType.XML, SerializationType.RAW);
        when(inSer.toXML("resp")).thenReturn("<in/>");
        when(transformer.doTransform(any(), any())).thenReturn("t");

        run();

        assertEquals("t", resp.getMessage());
        verifyNoInteractions(outSer);
    }

    @Test
    public void existingContent_isUpdatedNotInserted() throws Exception {
        when(inSer.toXML("resp")).thenReturn("<in/>");
        when(transformer.doTransform(any(), any())).thenReturn("<t/>");
        when(outSer.fromXML("<t/>")).thenReturn("out");
        MessageContent existingTransformed = new MessageContent("ch", 7L, 1, ContentType.RESPONSE_TRANSFORMED, "old", "XML", false);
        MessageContent existingProcessed = new MessageContent("ch", 7L, 1, ContentType.PROCESSED_RESPONSE, "old", "OUT", false);
        cm.setResponseTransformed(existingTransformed);
        cm.setProcessedResponse(existingProcessed);

        run();

        assertSame(existingTransformed, cm.getResponseTransformed());
        assertEquals("<t/>", existingTransformed.getContent());
        verify(dao).storeMessageContent(existingTransformed);
        verify(dao).storeMessageContent(cm.getProcessedResponse());
        verify(dao, never()).insertMessageContent(any());
    }

    @Test
    public void storageFlagsOff_persistNothingButStillSetProcessedResponse() throws Exception {
        settings.setStoreResponseTransformed(false);
        settings.setStoreProcessedResponse(false);
        when(inSer.toXML("resp")).thenReturn("<in/>");
        when(transformer.doTransform(any(), any())).thenReturn("<t/>");
        when(outSer.fromXML("<t/>")).thenReturn("out");

        run();

        verifyNoInteractions(dao);
        assertNotNull(cm.getProcessedResponse());
        assertEquals("serialized", cm.getProcessedResponse().getContent());
        assertEquals("<t/>", cm.getResponseTransformed().getContent());
    }

    @Test
    public void transformerFailure_propagatesButStoresPreTransformContent() throws Exception {
        when(inSer.toXML("resp")).thenReturn("<in/>");
        DonkeyException failure = new DonkeyException("x");
        when(transformer.doTransform(any(), any())).thenThrow(failure);

        DonkeyException thrown = assertThrows(DonkeyException.class, this::run);

        assertSame(failure, thrown);
        verify(dao).insertMessageContent(cm.getResponseTransformed());
        assertEquals("<in/>", cm.getResponseTransformed().getContent());
        assertNull(cm.getProcessedResponse());
        assertEquals("resp", resp.getMessage());
    }

    @Test
    public void invalidStatus_becomesErrorWithMessage() throws Exception {
        resp.setStatus(Status.RECEIVED);
        when(transformer.doTransform(any(), any())).thenReturn("<t/>");

        run();

        assertEquals(Status.ERROR, resp.getStatus());
        assertNotNull(cm.getResponseError());
        assertTrue(cm.getResponseError().contains("RECEIVED"));
    }

    @Test
    public void queuedWithQueueDisabled_becomesError() throws Exception {
        resp.setStatus(Status.QUEUED);
        when(transformer.doTransform(any(), any())).thenReturn("<t/>");

        run();

        assertEquals(Status.ERROR, resp.getStatus());
        assertNotNull(cm.getResponseError());
        assertTrue(cm.getResponseError().contains("QUEUED"));
    }

    @Test
    public void queuedWithQueueEnabled_staysQueued() throws Exception {
        resp.setStatus(Status.QUEUED);
        when(transformer.doTransform(any(), any())).thenReturn("<t/>");

        exec.runResponseTransformer(dao, cm, resp, true, settings, ser);

        assertEquals(Status.QUEUED, resp.getStatus());
        assertNull(cm.getResponseError());
    }

    @Test
    public void inactive_appliesTransformWithoutSerializing() throws Exception {
        exec.setResponseTransformer(null);
        when(inSer.transformWithoutSerializing("resp", outSer)).thenReturn("changed");

        run();

        assertEquals("changed", resp.getMessage());
        assertNotNull(cm.getProcessedResponse());
        verify(dao).insertMessageContent(cm.getProcessedResponse());
        verify(inSer, never()).toXML(any());
    }

    @Test
    public void inactive_unchangedResult_storesNothing() throws Exception {
        exec.setResponseTransformer(null);
        when(inSer.transformWithoutSerializing("resp", outSer)).thenReturn("resp");

        run();

        verifyNoInteractions(dao);
        assertNull(cm.getProcessedResponse());
        assertEquals("resp", resp.getMessage());
    }

    @Test
    public void inactive_nullResult_storesNothing() throws Exception {
        exec.setResponseTransformer(null);
        when(inSer.transformWithoutSerializing("resp", outSer)).thenReturn(null);

        run();

        verifyNoInteractions(dao);
        assertNull(cm.getProcessedResponse());
        assertEquals("resp", resp.getMessage());
    }

    @Test
    public void inactive_emptyMessage_skipsTransformWithoutSerializing() throws Exception {
        resp.setMessage("");

        run();

        verify(inSer, never()).transformWithoutSerializing(any(), any());
        verifyNoInteractions(dao);
        verifyNoInteractions(transformer);
    }

    @Test
    public void interruptedThread_throwsBeforeWork() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(InterruptedException.class, this::run);
        } finally {
            Thread.interrupted();
        }

        verifyNoInteractions(dao, transformer);
    }
}
