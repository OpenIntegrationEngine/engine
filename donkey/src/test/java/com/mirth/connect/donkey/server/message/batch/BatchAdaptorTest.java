// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.message.batch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class BatchAdaptorTest {

    private static class ListBatchAdaptor extends BatchAdaptor {
        private final List<String> messages;
        private final List<Integer> requestedIds = new ArrayList<Integer>();
        private Exception failure;
        private int failAt;

        ListBatchAdaptor(String... messages) {
            super(null, null, null);
            this.messages = Arrays.asList(messages);
        }

        void failAt(int sequenceId, Exception failure) {
            this.failAt = sequenceId;
            this.failure = failure;
        }

        @Override
        protected String getNextMessage(int batchSequenceId) throws Exception {
            requestedIds.add(batchSequenceId);
            if (batchSequenceId == failAt) {
                throw failure;
            }
            return batchSequenceId <= messages.size() ? messages.get(batchSequenceId - 1) : null;
        }

        @Override
        public void cleanup() {}
    }

    @Test
    public void returnsMessagesInOrderWithSequenceIdsFromOne() throws Exception {
        ListBatchAdaptor adaptor = new ListBatchAdaptor("a", "b", "c");

        assertEquals("a", adaptor.getMessage());
        assertEquals(1, adaptor.getBatchSequenceId());
        assertEquals("b", adaptor.getMessage());
        assertEquals(2, adaptor.getBatchSequenceId());
        assertEquals("c", adaptor.getMessage());
        assertEquals(3, adaptor.getBatchSequenceId());
        assertNull(adaptor.getMessage());
    }

    @Test
    public void batchIsCompleteOnlyAfterTheLastMessage() throws Exception {
        ListBatchAdaptor adaptor = new ListBatchAdaptor("a", "b", "c");

        adaptor.getMessage();
        assertFalse(adaptor.isBatchComplete());
        adaptor.getMessage();
        assertFalse(adaptor.isBatchComplete());
        adaptor.getMessage();
        assertTrue(adaptor.isBatchComplete());
    }

    @Test
    public void singleMessageBatchIsCompleteAfterTheFirstMessage() throws Exception {
        ListBatchAdaptor adaptor = new ListBatchAdaptor("only");

        assertEquals("only", adaptor.getMessage());
        assertTrue(adaptor.isBatchComplete());
        assertNull(adaptor.getMessage());
    }

    @Test
    public void emptyBatchReturnsNullFirst() throws Exception {
        ListBatchAdaptor adaptor = new ListBatchAdaptor();

        assertNull(adaptor.getMessage());
        assertEquals(Arrays.asList(1), adaptor.requestedIds);
    }

    @Test
    public void readsEachSequenceIdOnceAndNotPastTheEnd() throws Exception {
        ListBatchAdaptor adaptor = new ListBatchAdaptor("a", "b");

        while (adaptor.getMessage() != null) {}
        adaptor.getMessage();

        assertEquals(Arrays.asList(1, 2, 3), adaptor.requestedIds);
    }

    @Test
    public void wrapsOtherExceptionsWithTheSequenceId() throws Exception {
        ListBatchAdaptor adaptor = new ListBatchAdaptor("a", "b", "c");
        IllegalStateException cause = new IllegalStateException("parse failed");
        adaptor.failAt(1, cause);

        try {
            adaptor.getMessage();
            fail("expected BatchMessageException");
        } catch (BatchMessageException e) {
            assertSame(cause, e.getCause());
            assertEquals("Failed to retrieve batch message at sequence number 1", e.getMessage());
        }
    }

    @Test
    public void rethrowsBatchMessageExceptionUnwrapped() throws Exception {
        ListBatchAdaptor adaptor = new ListBatchAdaptor("a", "b");
        BatchMessageException failure = new BatchMessageException("bad batch");
        adaptor.failAt(1, failure);

        try {
            adaptor.getMessage();
            fail("expected BatchMessageException");
        } catch (BatchMessageException e) {
            assertSame(failure, e);
        }
    }
}
