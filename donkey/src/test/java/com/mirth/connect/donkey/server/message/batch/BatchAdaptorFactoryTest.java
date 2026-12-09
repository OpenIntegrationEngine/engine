// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.message.batch;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.mirth.connect.donkey.model.message.BatchRawMessage;

public class BatchAdaptorFactoryTest {

    private static class NoopBatchAdaptorFactory extends BatchAdaptorFactory {
        NoopBatchAdaptorFactory() {
            super(null);
        }

        @Override
        public BatchAdaptor createBatchAdaptor(BatchRawMessage batchRawMessage) {
            return null;
        }

        @Override
        public void onDeploy() {}

        @Override
        public void onUndeploy() {}
    }

    @Test(timeout = 10000)
    public void startBatchSucceedsUntilStopped() throws Exception {
        BatchAdaptorFactory factory = new NoopBatchAdaptorFactory();

        assertTrue(factory.startBatch());
        factory.finishBatch();

        factory.stop();

        assertFalse(factory.startBatch());
    }

    @Test(timeout = 10000)
    public void startAfterStopAcceptsBatchesAgain() throws Exception {
        BatchAdaptorFactory factory = new NoopBatchAdaptorFactory();
        factory.stop();

        factory.start();

        assertTrue(factory.startBatch());
    }

    @Test(timeout = 10000)
    public void stopWaitsForBatchesInProgress() throws Exception {
        final BatchAdaptorFactory factory = new NoopBatchAdaptorFactory();
        assertTrue(factory.startBatch());
        assertTrue(factory.startBatch());

        final CountDownLatch stopped = new CountDownLatch(1);
        Thread stopper = new Thread() {
            @Override
            public void run() {
                try {
                    factory.stop();
                    stopped.countDown();
                } catch (Exception e) {
                    // stopped stays at 1 and the assertion below fails
                }
            }
        };
        stopper.setDaemon(true);
        stopper.start();
        while (stopper.isAlive() && stopper.getState() != Thread.State.TIMED_WAITING) {
            Thread.yield();
        }

        factory.finishBatch();
        assertFalse(stopped.await(500, TimeUnit.MILLISECONDS));
        assertFalse(factory.startBatch());

        factory.finishBatch();
        assertTrue(stopped.await(5, TimeUnit.SECONDS));
    }

    @Test
    public void useFirstResponseIsOffUntilSet() {
        BatchAdaptorFactory factory = new NoopBatchAdaptorFactory();

        assertFalse(factory.isUseFirstReponse());
        factory.setUseFirstReponse(true);
        assertTrue(factory.isUseFirstReponse());
    }
}
