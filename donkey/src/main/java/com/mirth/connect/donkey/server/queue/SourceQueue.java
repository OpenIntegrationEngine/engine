/*
 * Copyright (c) Mirth Corporation. All rights reserved.
 * 
 * http://www.mirthcorp.com
 * 
 * The software in this package is published under the terms of the MPL license a copy of which has
 * been included with this distribution in the LICENSE.txt file.
 */

package com.mirth.connect.donkey.server.queue;

import java.util.Collections;
import java.util.Iterator;
import java.util.Map.Entry;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import com.mirth.connect.donkey.model.event.MessageEventType;
import com.mirth.connect.donkey.model.message.ConnectorMessage;
import com.mirth.connect.donkey.server.event.MessageEvent;

public class SourceQueue extends ConnectorMessageQueue {

    private Set<Long> checkedOut = Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>());

    @Override
    protected ConnectorMessage pollFirstValue() {
        Iterator<Entry<Long, ConnectorMessage>> iterator = buffer.entrySet().iterator();

        if (iterator.hasNext()) {
            ConnectorMessage connectorMessage = iterator.next().getValue();

            iterator.remove();

            return connectorMessage;
        }

        return null;
    }

    public synchronized ConnectorMessage poll() {
        if (size == null) {
            updateSize();
        }

        ConnectorMessage connectorMessage = null;

        if (size > 0) {
            connectorMessage = pollFirstValue();

            // if no element was received and there are elements in the database,
            // fill the buffer from the database and get the next element in the queue
            if (connectorMessage == null) {
                fillBuffer();
                connectorMessage = pollFirstValue();
            }

            /*
             * We use a while loop here to ensure that no message gets polled at the same time from
             * multiple queue threads. After calling poll() and acquiring a connector message, the
             * caller is expected to call finish to remove the message ID from the checked out set.
             */
            while (connectorMessage != null && checkedOut.contains(connectorMessage.getMessageId())) {
                connectorMessage = pollFirstValue();
            }
        }

        // if an element was found, decrement the overall count
        if (connectorMessage != null) {
            decrementActualSize();
            checkedOut.add(connectorMessage.getMessageId());
            eventDispatcher.dispatchEvent(new MessageEvent(channelId, metaDataId, MessageEventType.QUEUED, (long) size(), true));
        }

        return connectorMessage;
    }

    public synchronized void finish(ConnectorMessage connectorMessage) {
        if (connectorMessage != null) {
            Long messageId = connectorMessage.getMessageId();

            if (buffer.containsKey(messageId)) {
                buffer.remove(messageId);
            }

            checkedOut.remove(messageId);

            /*
             * Finishing a message frees a checked-out slot, which may allow a poll with timeout that
             * was waiting on a full buffer to proceed. Wake any waiters so they re-check.
             */
            notifyAll();
        }
    }

    @Override
    protected void reset() {
        checkedOut.clear();
    }

    public synchronized void decrementSize() {
        if (size != null) {
            decrementActualSize();
        }

        eventDispatcher.dispatchEvent(new MessageEvent(channelId, metaDataId, MessageEventType.QUEUED, (long) size(), true));
    }

    public synchronized ConnectorMessage poll(long timeout, TimeUnit unit) throws InterruptedException {
        waitTimeout(timeout, unit);

        return poll();
    }

    /*
     * Must be called while holding this queue's monitor (poll(timeout, unit) is synchronized). The
     * condition is tested and the wait performed under the same lock that add(), fillBuffer() and
     * finish() mutate and notify under, so a message that arrives while we are waiting can never be
     * missed (no lost wakeup), and the subsequent poll() runs under the same held lock.
     */
    private void waitTimeout(long timeout, TimeUnit unit) throws InterruptedException {
        if (timeout <= 0) {
            return;
        }

        long remaining = unit.toNanos(timeout);
        long deadline = System.nanoTime() + remaining;

        /*
         * If there are no queued messages, then we want to wait. Otherwise, it's possible that
         * multiple queue threads all have messages checked out and the buffer is full. In this case
         * we also want to wait until at least one of the messages has finished. Re-check the
         * condition after every wakeup (including spurious ones) until a message is pollable or the
         * deadline passes.
         *
         * timeoutLock records whether a poll is currently parked in the timed wait. It is read by
         * tests and diagnostics and is set and cleared under this queue's monitor, so a thread that
         * observes it true can rely on a later add(), fillBuffer() or finish() notifyAll() reaching
         * the waiter.
         */
        try {
            while (size == null || size == 0 || checkedOut.size() == getBufferCapacity()) {
                if (remaining <= 0) {
                    break;
                }

                timeoutLock.set(true);
                TimeUnit.NANOSECONDS.timedWait(this, remaining);
                remaining = deadline - System.nanoTime();
            }
        } finally {
            timeoutLock.set(false);
        }
    }
}