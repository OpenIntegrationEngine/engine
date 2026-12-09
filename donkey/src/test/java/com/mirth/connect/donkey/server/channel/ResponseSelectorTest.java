// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Calendar;
import java.util.HashMap;

import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com.mirth.connect.donkey.model.channel.SourceConnectorProperties;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.ContentType;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.MessageContent;
import com.mirth.connect.donkey.model.message.MessageSerializer;
import com.mirth.connect.donkey.model.message.Response;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.message.AutoResponder;
import com.mirth.connect.donkey.server.message.DataType;

public class ResponseSelectorTest {

    private AutoResponder auto;
    private ResponseSelector selector;
    private ConnectorMessage source;
    private Message message;
    private Response expected;

    @Before
    public void setUp() throws Exception {
        auto = mock(AutoResponder.class);
        selector = new ResponseSelector(new DataType("HL7V2", mock(MessageSerializer.class), auto));

        source = new ConnectorMessage("ch", "Chan", 1L, 0, "srv", Calendar.getInstance(), Status.TRANSFORMED);
        source.setRaw(new MessageContent("ch", 1L, 0, ContentType.RAW, "raw", null, false));
        source.setSourceMap(new HashMap<>());
        source.setChannelMap(new HashMap<>());
        source.setResponseMap(new HashMap<>());

        message = new Message();
        message.setChannelId("ch");
        message.setMessageId(1L);
        message.getConnectorMessages().put(0, source);

        expected = new Response();
        when(auto.getResponse(any(), any(), any())).thenReturn(expected);
    }

    private ConnectorMessage addDestination(int metaDataId, Status status) {
        ConnectorMessage destination = new ConnectorMessage("ch", "Chan", 1L, metaDataId, "srv", Calendar.getInstance(), status);
        destination.setSourceMap(new HashMap<>());
        destination.setChannelMap(new HashMap<>());
        destination.setResponseMap(new HashMap<>());
        message.getConnectorMessages().put(metaDataId, destination);
        return destination;
    }

    private Status destinationsCompletedStatus() throws Exception {
        selector.setRespondFromName(SourceConnectorProperties.RESPONSE_DESTINATIONS_COMPLETED);
        Response result = selector.getResponse(source, message);
        assertSame(expected, result);
        ArgumentCaptor<Status> status = ArgumentCaptor.forClass(Status.class);
        verify(auto).getResponse(status.capture(), eq("raw"), any());
        return status.getValue();
    }

    @Test
    public void canRespond_falseForNullAndNone_trueOtherwise() {
        selector.setRespondFromName(null);
        assertFalse(selector.canRespond());

        selector.setRespondFromName(SourceConnectorProperties.RESPONSE_NONE);
        assertFalse(selector.canRespond());

        selector.setRespondFromName(SourceConnectorProperties.RESPONSE_AUTO_BEFORE);
        assertTrue(selector.canRespond());

        selector.setRespondFromName("d1");
        assertTrue(selector.canRespond());
    }

    @Test
    public void autoBefore_respondsReceivedFromRaw() throws Exception {
        source.setStatus(Status.ERROR);
        selector.setRespondFromName(SourceConnectorProperties.RESPONSE_AUTO_BEFORE);

        assertSame(expected, selector.getResponse(source, message));

        verify(auto).getResponse(Status.RECEIVED, "raw", source);
    }

    @Test
    public void afterSourceTransformer_usesSourceStatus() throws Exception {
        source.setStatus(Status.FILTERED);
        selector.setRespondFromName(SourceConnectorProperties.RESPONSE_SOURCE_TRANSFORMED);

        assertSame(expected, selector.getResponse(source, message));

        verify(auto).getResponse(Status.FILTERED, "raw", source);
    }

    @Test
    public void destinationsCompleted_highestPrecedenceWins_whenSeenFirst() throws Exception {
        selector.setNumDestinations(2);
        addDestination(1, Status.ERROR);
        addDestination(2, Status.SENT);

        assertEquals(Status.ERROR, destinationsCompletedStatus());
    }

    @Test
    public void destinationsCompleted_highestPrecedenceWins_whenSeenLast() throws Exception {
        selector.setNumDestinations(2);
        addDestination(1, Status.SENT);
        addDestination(2, Status.QUEUED);

        assertEquals(Status.QUEUED, destinationsCompletedStatus());
    }

    @Test
    public void destinationsCompleted_allFiltered_isFiltered() throws Exception {
        selector.setNumDestinations(2);
        addDestination(1, Status.FILTERED);
        addDestination(2, Status.FILTERED);

        assertEquals(Status.FILTERED, destinationsCompletedStatus());
    }

    @Test
    public void destinationsCompleted_unrankedStatusIgnored() throws Exception {
        selector.setNumDestinations(2);
        addDestination(1, Status.SENT);
        addDestination(2, Status.PENDING);

        assertEquals(Status.SENT, destinationsCompletedStatus());
    }

    @Test
    public void destinationsCompleted_noRankedStatuses_isSent() throws Exception {
        selector.setNumDestinations(1);
        addDestination(1, Status.TRANSFORMED);

        assertEquals(Status.SENT, destinationsCompletedStatus());
    }

    @Test
    public void destinationsCompleted_sourceStatusIgnored() throws Exception {
        source.setStatus(Status.ERROR);
        selector.setNumDestinations(1);
        addDestination(1, Status.SENT);

        assertEquals(Status.SENT, destinationsCompletedStatus());
    }

    @Test
    public void destinationsCompleted_noDestinationMessages_isError() throws Exception {
        selector.setNumDestinations(1);

        assertEquals(Status.ERROR, destinationsCompletedStatus());
    }

    @Test
    public void destinationsCompleted_passesMergedMessage() throws Exception {
        selector.setNumDestinations(1);
        addDestination(1, Status.SENT);
        selector.setRespondFromName(SourceConnectorProperties.RESPONSE_DESTINATIONS_COMPLETED);

        selector.getResponse(source, message);

        ConnectorMessage merged = message.getMergedConnectorMessage();
        verify(auto).getResponse(any(), eq("raw"), same(merged));
    }

    @Test
    public void namedResponse_returnsStoredResponseInstance() throws Exception {
        Response stored = new Response(Status.SENT, "stored");
        source.getResponseMap().put("d1", stored);
        selector.setRespondFromName("d1");

        assertSame(stored, selector.getResponse(source, message));
    }

    @Test
    public void namedResponse_wrapsNonResponseValueAsSent() throws Exception {
        source.getResponseMap().put("d1", "ack");
        selector.setRespondFromName("d1");

        Response result = selector.getResponse(source, message);

        assertEquals(Status.SENT, result.getStatus());
        assertEquals("ack", result.getMessage());
    }

    @Test
    public void namedResponse_missingKey_returnsNull() throws Exception {
        selector.setRespondFromName("d1");

        assertNull(selector.getResponse(source, message));
    }

    @Test
    public void namedResponse_readsSourceResponseMapOnly() throws Exception {
        addDestination(1, Status.SENT).getResponseMap().put("d1", new Response(Status.SENT, "dest"));
        selector.setRespondFromName("d1");

        assertNull(selector.getResponse(source, message));
    }
}
