// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Calendar;
import java.util.Collections;
import java.util.List;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.DonkeyException;
import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.MetaDataColumnType;
import com.mirth.connect.donkey.model.event.ErrorEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.MessageSerializerException;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.channel.components.FilterTransformerException;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.event.ErrorEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.test.util.TestDestinationConnector;
import com.mirth.connect.donkey.testing.StaticOverride;

public class DestinationConnectorTransformTest {

    private static final String CHANNEL_ID = "channel-1";
    private static final int META_DATA_ID = 3;
    private static final long MESSAGE_ID = 7;
    private static final String DESTINATION_NAME = "Destination 3";

    private static StaticOverride donkeyOverride;
    private static Donkey donkey;

    private EventDispatcher donkeyDispatcher;
    private DonkeyDao dao;
    private FilterTransformerExecutor executor;
    private StorageSettings storageSettings;
    private List<MetaDataColumn> metaDataColumns;
    private TestDestinationConnector connector;
    private ConnectorMessage message;
    private MessageContent transformed;
    private MessageContent encoded;

    @BeforeClass
    public static void installDonkey() {
        donkey = mock(Donkey.class);
        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);
        assertSame(donkey, Donkey.getInstance());
    }

    @AfterClass
    public static void restoreDonkey() {
        if (donkeyOverride != null) {
            donkeyOverride.close();
        }
    }

    @Before
    public void setUp() {
        donkeyDispatcher = mock(EventDispatcher.class);
        when(donkey.getEventDispatcher()).thenReturn(donkeyDispatcher);

        dao = mock(DonkeyDao.class);
        executor = mock(FilterTransformerExecutor.class);
        storageSettings = new StorageSettings();
        metaDataColumns = Collections.singletonList(new MetaDataColumn("ORDER_NO", MetaDataColumnType.STRING, "orderNo"));

        connector = new TestDestinationConnector();
        connector.setChannelId(CHANNEL_ID);
        connector.setMetaDataId(META_DATA_ID);
        connector.setDestinationName(DESTINATION_NAME);
        connector.setFilterTransformerExecutor(executor);
        connector.setMetaDataReplacer(new MetaDataReplacer());
        connector.setMetaDataColumns(metaDataColumns);
        connector.setStorageSettings(storageSettings);

        message = new ConnectorMessage(CHANNEL_ID, "Channel", MESSAGE_ID, META_DATA_ID, "server", Calendar.getInstance(), Status.RECEIVED);
        message.getConnectorMap().put("orderNo", "A-100");
        transformed = new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.TRANSFORMED, "transformed", "HL7V2", false);
        encoded = new MessageContent(CHANNEL_ID, MESSAGE_ID, META_DATA_ID, ContentType.ENCODED, "encoded", "HL7V2", false);
    }

    @After
    public void clearInterruptFlag() {
        Thread.interrupted();
    }

    private void executorLeavesTransformed() throws Exception {
        doAnswer(invocation -> {
            ConnectorMessage cm = invocation.getArgument(0);
            cm.setStatus(Status.TRANSFORMED);
            cm.setTransformed(transformed);
            cm.setEncoded(encoded);
            return null;
        }).when(executor).processConnectorMessage(message);
    }

    private void executorFilters() throws Exception {
        doAnswer(invocation -> {
            ConnectorMessage cm = invocation.getArgument(0);
            cm.setStatus(Status.FILTERED);
            return null;
        }).when(executor).processConnectorMessage(message);
    }

    @Test
    public void transformedMessageIsQueuedWithoutUpdatingStatus() throws Exception {
        executorLeavesTransformed();

        connector.transform(dao, message, Status.RECEIVED, true);

        assertEquals(Status.QUEUED, message.getStatus());
        verify(dao, never()).updateStatus(any(), any());
        verify(dao, never()).updateErrors(any());
    }

    @Test
    public void initialAttemptInsertsTransformedEncodedAndMetaData() throws Exception {
        executorLeavesTransformed();

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao).insertMessageContent(transformed);
        verify(dao).insertMessageContent(encoded);
        verify(dao).insertMetaData(message, metaDataColumns);
        verify(dao).updateMaps(message);
        assertEquals(Collections.singletonMap("ORDER_NO", "A-100"), message.getMetaDataMap());
    }

    @Test
    public void laterAttemptStoresTransformedEncodedAndMetaData() throws Exception {
        executorLeavesTransformed();

        connector.transform(dao, message, Status.QUEUED, false);

        verify(dao).storeMessageContent(transformed);
        verify(dao).storeMessageContent(encoded);
        verify(dao).storeMetaData(message, metaDataColumns);
        verify(dao).updateMaps(message);
        verify(dao, never()).insertMessageContent(any());
        verify(dao, never()).insertMetaData(any(), any());
    }

    @Test
    public void mapsAreNotUpdatedWhenStoreMapsIsOff() throws Exception {
        storageSettings.setStoreMaps(false);
        executorLeavesTransformed();

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao, never()).updateMaps(any());
        verify(dao).insertMessageContent(transformed);
    }

    @Test
    public void transformedContentIsNotStoredWhenStoreTransformedIsOff() throws Exception {
        storageSettings.setStoreTransformed(false);
        executorLeavesTransformed();

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao, never()).insertMessageContent(transformed);
        verify(dao).insertMessageContent(encoded);
    }

    @Test
    public void encodedContentIsNotStoredWhenStoreDestinationEncodedIsOff() throws Exception {
        storageSettings.setStoreDestinationEncoded(false);
        executorLeavesTransformed();

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao, never()).insertMessageContent(encoded);
        verify(dao).insertMessageContent(transformed);
    }

    @Test
    public void metaDataIsNotStoredWhenStoreCustomMetaDataIsOff() throws Exception {
        storageSettings.setStoreCustomMetaData(false);
        executorLeavesTransformed();

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao, never()).insertMetaData(any(), any());
    }

    @Test
    public void metaDataIsNotStoredWhenNoColumnValueResolves() throws Exception {
        message.getConnectorMap().clear();
        executorLeavesTransformed();

        connector.transform(dao, message, Status.RECEIVED, true);

        assertTrue(message.getMetaDataMap().isEmpty());
        verify(dao, never()).insertMetaData(any(), any());
    }

    @Test
    public void absentTransformedAndEncodedContentIsNotStored() throws Exception {
        doAnswer(invocation -> {
            ((ConnectorMessage) invocation.getArgument(0)).setStatus(Status.TRANSFORMED);
            return null;
        }).when(executor).processConnectorMessage(message);

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao, never()).insertMessageContent(any());
        assertEquals(Status.QUEUED, message.getStatus());
    }

    @Test
    public void filteredMessageRecordsFilteredResponseAndUpdatesStatus() throws Exception {
        executorFilters();

        connector.transform(dao, message, Status.RECEIVED, true);

        assertEquals(Status.FILTERED, message.getStatus());
        Response response = (Response) message.getResponseMap().get("d" + META_DATA_ID);
        assertEquals(Status.FILTERED, response.getStatus());
        assertEquals("", response.getMessage());
        assertEquals("Message has been filtered", response.getStatusMessage());
        verify(dao).updateStatus(message, Status.RECEIVED);
        verify(dao).updateMaps(message);
        verify(dao, never()).updateErrors(any());
    }

    @Test
    public void filteredMessageDoesNotUpdateMapsWhenStoreMapsIsOff() throws Exception {
        storageSettings.setStoreMaps(false);
        executorFilters();

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao).updateStatus(message, Status.RECEIVED);
        verify(dao, never()).updateMaps(any());
    }

    @Test
    public void filteredMessageStillStoresItsTransformedContent() throws Exception {
        doAnswer(invocation -> {
            ConnectorMessage cm = invocation.getArgument(0);
            cm.setStatus(Status.FILTERED);
            cm.setTransformed(transformed);
            return null;
        }).when(executor).processConnectorMessage(message);

        connector.transform(dao, message, Status.RECEIVED, true);

        verify(dao).insertMessageContent(transformed);
        verify(dao).updateStatus(message, Status.RECEIVED);
    }

    @Test
    public void updateStatusReceivesThePreviousStatusPassedIn() throws Exception {
        executorFilters();

        connector.transform(dao, message, Status.QUEUED, false);

        verify(dao).updateStatus(message, Status.QUEUED);
    }

    @Test
    public void donkeyExceptionMarksMessageErrorWithFormattedError() throws Exception {
        doThrow(new DonkeyException("boom", "formatted boom")).when(executor).processConnectorMessage(message);

        connector.transform(dao, message, Status.RECEIVED, true);

        assertEquals(Status.ERROR, message.getStatus());
        assertEquals("formatted boom", message.getProcessingError());
        Response response = (Response) message.getResponseMap().get("d" + META_DATA_ID);
        assertEquals(Status.ERROR, response.getStatus());
        assertEquals("", response.getMessage());
        assertEquals("Error converting message or evaluating filter/transformer", response.getStatusMessage());
        InOrder order = inOrder(dao);
        order.verify(dao).updateErrors(message);
        order.verify(dao).updateStatus(message, Status.RECEIVED);
        verify(dao).updateMaps(message);
    }

    @Test
    public void filterTransformerExceptionDoesNotDispatchAnErrorEvent() throws Exception {
        doThrow(new FilterTransformerException("boom", new RuntimeException("root"), "formatted boom")).when(executor).processConnectorMessage(message);

        connector.transform(dao, message, Status.RECEIVED, true);

        verifyNoInteractions(donkeyDispatcher);
    }

    @Test
    public void serializerExceptionDispatchesSerializerErrorEvent() throws Exception {
        MessageSerializerException failure = new MessageSerializerException("cannot serialize", new RuntimeException("root"), "formatted serializer error");
        doThrow(failure).when(executor).processConnectorMessage(message);

        connector.transform(dao, message, Status.RECEIVED, true);

        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(donkeyDispatcher).dispatchEvent(captor.capture());
        ErrorEvent event = (ErrorEvent) captor.getValue();
        assertEquals(ErrorEventType.SERIALIZER, event.getType());
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals(Integer.valueOf(META_DATA_ID), event.getMetaDataId());
        assertEquals(Long.valueOf(MESSAGE_ID), event.getMessageId());
        assertEquals(DESTINATION_NAME, event.getConnectorName());
        assertNull(event.getConnectorType());
        assertEquals("cannot serialize", event.getCustomMessage());
        assertSame(failure, event.getThrowable());
        assertEquals(Status.ERROR, message.getStatus());
        assertEquals("formatted serializer error", message.getProcessingError());
        verify(dao).updateErrors(message);
        verify(dao).updateStatus(message, Status.RECEIVED);
    }

    @Test
    public void exceptionWithoutFormattedErrorSetsErrorStatusButWritesNoErrorRow() throws Exception {
        doThrow(new DonkeyException("boom")).when(executor).processConnectorMessage(message);

        connector.transform(dao, message, Status.RECEIVED, true);

        assertEquals(Status.ERROR, message.getStatus());
        verify(dao, never()).updateErrors(any());
        verify(dao).updateStatus(message, Status.RECEIVED);
    }

    @Test
    public void interruptedThreadStopsTransformBeforeStoringMetaData() throws Exception {
        doAnswer(invocation -> {
            ConnectorMessage cm = invocation.getArgument(0);
            cm.setStatus(Status.TRANSFORMED);
            cm.setTransformed(transformed);
            Thread.currentThread().interrupt();
            return null;
        }).when(executor).processConnectorMessage(message);

        assertThrows(InterruptedException.class, () -> connector.transform(dao, message, Status.RECEIVED, true));

        verify(dao, never()).insertMetaData(any(), any());
        verify(dao, never()).insertMessageContent(any());
        verify(dao, never()).updateStatus(any(), any());
    }
}
