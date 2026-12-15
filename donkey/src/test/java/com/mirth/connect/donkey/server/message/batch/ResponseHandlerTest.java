// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.message.batch;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

import com.mirth.connect.donkey.server.channel.DispatchResult;

public class ResponseHandlerTest {

    private static DispatchResult result(long messageId) {
        DispatchResult result = mock(DispatchResult.class);
        when(result.getMessageId()).thenReturn(messageId);
        return result;
    }

    @Test
    public void respondsWithTheLastResultByDefault() {
        SimpleResponseHandler handler = new SimpleResponseHandler();
        DispatchResult first = result(1);
        DispatchResult last = result(2);

        handler.setDispatchResult(first);
        handler.setDispatchResult(last);

        assertSame(last, handler.getResultForResponse());
        assertSame(last, handler.getDispatchResult());
    }

    @Test
    public void respondsWithTheFirstResultWhenUseFirstResponseIsSet() {
        SimpleResponseHandler handler = new SimpleResponseHandler();
        handler.setUseFirstResponse(true);
        DispatchResult first = result(1);
        DispatchResult last = result(2);

        handler.setDispatchResult(first);
        handler.setDispatchResult(last);

        assertSame(first, handler.getResultForResponse());
        assertSame(last, handler.getDispatchResult());
    }

    @Test
    public void collectingHandlerRecordsEveryMessageIdInOrder() {
        CollectingResponseHandler handler = new CollectingResponseHandler();

        handler.setDispatchResult(result(5));
        handler.setDispatchResult(result(7));
        handler.setDispatchResult(result(6));

        assertEquals(Arrays.asList(5L, 7L, 6L), handler.getMessageIds());
    }

    @Test
    public void collectingHandlerStillSelectsTheResponseResult() {
        CollectingResponseHandler handler = new CollectingResponseHandler();
        handler.setUseFirstResponse(true);
        DispatchResult first = result(1);

        handler.setDispatchResult(first);
        handler.setDispatchResult(result(2));

        assertSame(first, handler.getResultForResponse());
        assertEquals(Arrays.asList(1L, 2L), handler.getMessageIds());
    }

    @Test
    public void collectingHandlerSkipsANullResult() {
        CollectingResponseHandler handler = new CollectingResponseHandler();

        handler.setDispatchResult(result(1));
        handler.setDispatchResult(null);
        handler.setDispatchResult(result(2));

        assertEquals(Arrays.asList(1L, 2L), handler.getMessageIds());
    }

    @Test
    public void collectingHandlerStartsEmpty() {
        assertEquals(Collections.emptyList(), new CollectingResponseHandler().getMessageIds());
    }
}
