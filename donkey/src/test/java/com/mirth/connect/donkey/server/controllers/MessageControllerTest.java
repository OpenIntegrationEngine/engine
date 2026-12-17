// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.controllers;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.model.message.Message;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.model.message.attachment.Attachment;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.testing.StaticOverride;

public class MessageControllerTest {
    private static final String CHANNEL_ID = "channel-1";
    private static final Long MESSAGE_ID = 42L;

    private StaticOverride donkeyOverride;
    private DonkeyDaoFactory writeFactory;
    private DonkeyDaoFactory readFactory;
    private DonkeyDao writeDao;
    private DonkeyDao readDao;
    private MessageController controller;

    @Before
    public void setUp() throws Exception {
        Donkey donkey = mock(Donkey.class);
        writeFactory = mock(DonkeyDaoFactory.class);
        readFactory = mock(DonkeyDaoFactory.class);
        writeDao = mock(DonkeyDao.class);
        readDao = mock(DonkeyDao.class);
        when(donkey.getDaoFactory()).thenReturn(writeFactory);
        when(donkey.getReadOnlyDaoFactory()).thenReturn(readFactory);
        when(writeFactory.getDao()).thenReturn(writeDao);
        when(readFactory.getDao()).thenReturn(readDao);

        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);

        // getInstance() would cache a controller holding this test's Donkey mock for later test classes
        Constructor<MessageController> constructor = MessageController.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        controller = constructor.newInstance();
    }

    @After
    public void tearDown() {
        donkeyOverride.close();
    }

    @Test
    public void createAttachment_keepsByteArrayContentAndType() throws UnsupportedDataTypeException {
        byte[] data = { 1, 2, 3, (byte) 0xFF };

        Attachment attachment = controller.createAttachment(data, "application/pdf");

        assertArrayEquals(data, attachment.getContent());
        assertEquals("application/pdf", attachment.getType());
    }

    @Test
    public void createAttachment_assignsADifferentUuidToEachAttachment() throws UnsupportedDataTypeException {
        Attachment first = controller.createAttachment(new byte[] { 1 }, "text/plain");
        Attachment second = controller.createAttachment(new byte[] { 1 }, "text/plain");

        assertEquals(first.getId(), UUID.fromString(first.getId()).toString());
        assertEquals(second.getId(), UUID.fromString(second.getId()).toString());
        assertNotEquals(first.getId(), second.getId());
    }

    @Test
    public void createAttachment_encodesStringsAsUtf8() throws UnsupportedDataTypeException {
        String text = "héllo 世界";

        Attachment attachment = controller.createAttachment(text, "text/plain");

        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), attachment.getContent());
    }

    @Test
    public void createAttachment_base64EncodesByteArrays() throws UnsupportedDataTypeException {
        byte[] data = new byte[100];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }

        Attachment attachment = controller.createAttachment(data, "application/octet-stream", true);

        assertArrayEquals(data, Base64.getMimeDecoder().decode(attachment.getContent()));
        assertEquals("application/octet-stream", attachment.getType());
    }

    @Test
    public void createAttachment_base64EncodesStringsAfterConvertingToUtf8() throws UnsupportedDataTypeException {
        String text = "héllo";

        Attachment attachment = controller.createAttachment(text, "text/plain", true);

        assertArrayEquals(text.getBytes(StandardCharsets.UTF_8), Base64.getMimeDecoder().decode(attachment.getContent()));
    }

    @Test
    public void createAttachment_rejectsAnIntegerPayload() {
        assertThrows(UnsupportedDataTypeException.class, () -> controller.createAttachment(Integer.valueOf(5), "text/plain"));
    }

    @Test
    public void createAttachment_rejectsANullPayload() {
        assertThrows(UnsupportedDataTypeException.class, () -> controller.createAttachment(null, "text/plain", true));
    }

    @Test
    public void isMessageCompleted_isFalseWhenThereAreNoConnectorMessages() {
        assertFalse(controller.isMessageCompleted(new Message()));
    }

    @Test
    public void isMessageCompleted_isTrueWhenEveryConnectorMessageIsCompleted() {
        Message message = messageWith(Status.FILTERED, Status.TRANSFORMED, Status.SENT);

        assertTrue(controller.isMessageCompleted(message));
    }

    @Test
    public void isMessageCompleted_isFalseWhenAnyConnectorMessageIsNotCompleted() {
        for (Status pending : new Status[] { Status.QUEUED, Status.PENDING, Status.ERROR, Status.RECEIVED }) {
            assertFalse(pending.name(), controller.isMessageCompleted(messageWith(Status.SENT, pending, Status.SENT)));
            assertFalse(pending.name(), controller.isMessageCompleted(messageWith(pending, Status.SENT)));
            assertFalse(pending.name(), controller.isMessageCompleted(messageWith(Status.SENT, pending)));
        }
    }

    @Test
    public void isMessageCompletedForStatuses_isFalseForNullAndEmptySets() {
        assertFalse(controller.isMessageCompleted((Set<Status>) null));
        assertFalse(controller.isMessageCompleted(Collections.<Status> emptySet()));
    }

    @Test
    public void isMessageCompletedForStatuses_isFalseWhenOneStatusIsNotCompleted() {
        assertFalse(controller.isMessageCompleted(EnumSet.of(Status.SENT, Status.QUEUED)));
        assertFalse(controller.isMessageCompleted(EnumSet.of(Status.PENDING, Status.FILTERED)));
        assertFalse(controller.isMessageCompleted(EnumSet.of(Status.ERROR)));
    }

    @Test
    public void isMessageCompletedForStatuses_isTrueWhenAllStatusesAreCompleted() {
        assertTrue(controller.isMessageCompleted(EnumSet.of(Status.FILTERED, Status.TRANSFORMED, Status.SENT)));
        assertTrue(controller.isMessageCompleted(EnumSet.of(Status.SENT)));
    }

    @Test
    public void insertAttachment_insertsThenCommitsThenClosesOnTheWriteFactory() {
        Attachment attachment = new Attachment();

        controller.insertAttachment(attachment, CHANNEL_ID, MESSAGE_ID);

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).insertMessageAttachment(CHANNEL_ID, MESSAGE_ID, attachment);
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, never()).rollback();
        verify(writeDao, never()).updateMessageAttachment(CHANNEL_ID, MESSAGE_ID, attachment);
        verifyNoInteractions(readFactory);
    }

    @Test
    public void insertAttachment_rollsBackAndClosesWhenTheInsertFails() {
        Attachment attachment = new Attachment();
        RuntimeException failure = new RuntimeException("insert failed");
        doThrow(failure).when(writeDao).insertMessageAttachment(CHANNEL_ID, MESSAGE_ID, attachment);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> controller.insertAttachment(attachment, CHANNEL_ID, MESSAGE_ID));

        assertSame(failure, thrown);
        InOrder order = inOrder(writeDao);
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
        verify(writeDao, never()).commit();
    }

    @Test
    public void insertAttachment_rollsBackAndClosesWhenTheCommitFails() {
        Attachment attachment = new Attachment();
        RuntimeException failure = new RuntimeException("commit failed");
        doThrow(failure).when(writeDao).commit();

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> controller.insertAttachment(attachment, CHANNEL_ID, MESSAGE_ID));

        assertSame(failure, thrown);
        InOrder order = inOrder(writeDao);
        order.verify(writeDao).commit();
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
    }

    @Test
    public void insertAttachment_stillClosesAndRethrowsTheOriginalErrorWhenRollbackFails() {
        Attachment attachment = new Attachment();
        RuntimeException failure = new RuntimeException("insert failed");
        doThrow(failure).when(writeDao).insertMessageAttachment(CHANNEL_ID, MESSAGE_ID, attachment);
        doThrow(new RuntimeException("rollback failed")).when(writeDao).rollback();

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> controller.insertAttachment(attachment, CHANNEL_ID, MESSAGE_ID));

        assertSame(failure, thrown);
        verify(writeDao).close();
    }

    @Test
    public void updateAttachment_updatesThenCommitsThenClosesOnTheWriteFactory() {
        Attachment attachment = new Attachment();

        controller.updateAttachment(attachment, CHANNEL_ID, MESSAGE_ID);

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).updateMessageAttachment(CHANNEL_ID, MESSAGE_ID, attachment);
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, never()).rollback();
        verify(writeDao, never()).insertMessageAttachment(CHANNEL_ID, MESSAGE_ID, attachment);
        verifyNoInteractions(readFactory);
    }

    @Test
    public void updateAttachment_rollsBackAndClosesWhenTheUpdateFails() {
        Attachment attachment = new Attachment();
        RuntimeException failure = new RuntimeException("update failed");
        doThrow(failure).when(writeDao).updateMessageAttachment(CHANNEL_ID, MESSAGE_ID, attachment);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> controller.updateAttachment(attachment, CHANNEL_ID, MESSAGE_ID));

        assertSame(failure, thrown);
        InOrder order = inOrder(writeDao);
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
        verify(writeDao, never()).commit();
    }

    @Test
    public void deleteMessages_deletesEachEntryByItsMetaDataIdsThenCommitsOnce() {
        Set<Integer> metaDataIds = Collections.singleton(3);
        Map<Long, Set<Integer>> messages = new LinkedHashMap<>();
        messages.put(1L, null);
        messages.put(2L, metaDataIds);
        messages.put(3L, null);

        controller.deleteMessages(CHANNEL_ID, messages);

        InOrder order = inOrder(writeDao);
        order.verify(writeDao).deleteMessage(CHANNEL_ID, 1L);
        order.verify(writeDao).deleteConnectorMessages(CHANNEL_ID, 2L, metaDataIds);
        order.verify(writeDao).deleteMessage(CHANNEL_ID, 3L);
        order.verify(writeDao).commit();
        order.verify(writeDao).close();
        verify(writeDao, times(1)).commit();
        verifyNoInteractions(readFactory);
    }

    @Test
    public void deleteMessages_rollsBackClosesAndDoesNotCommitWhenADeleteFails() {
        RuntimeException failure = new RuntimeException("delete failed");
        doThrow(failure).when(writeDao).deleteMessage(CHANNEL_ID, 2L);
        Map<Long, Set<Integer>> messages = new LinkedHashMap<>();
        messages.put(1L, null);
        messages.put(2L, null);
        messages.put(3L, null);

        RuntimeException thrown = assertThrows(RuntimeException.class, () -> controller.deleteMessages(CHANNEL_ID, messages));

        assertSame(failure, thrown);
        InOrder order = inOrder(writeDao);
        order.verify(writeDao).rollback();
        order.verify(writeDao).close();
        verify(writeDao, never()).commit();
        verify(writeDao, never()).deleteMessage(CHANNEL_ID, 3L);
    }

    private Message messageWith(Status... statuses) {
        Message message = new Message();
        for (int i = 0; i < statuses.length; i++) {
            ConnectorMessage connectorMessage = new ConnectorMessage();
            connectorMessage.setStatus(statuses[i]);
            message.getConnectorMessages().put(i, connectorMessage);
        }
        return message;
    }
}
