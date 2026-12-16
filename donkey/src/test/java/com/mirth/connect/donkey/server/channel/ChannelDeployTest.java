// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.channel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import com.mirth.connect.donkey.model.channel.DebugOptions;
import com.mirth.connect.donkey.model.channel.MetaDataColumn;
import com.mirth.connect.donkey.model.channel.MetaDataColumnType;
import com.mirth.connect.donkey.model.event.DeployedStateEventType;
import com.mirth.connect.donkey.model.event.Event;
import com.mirth.connect.donkey.model.message.Status;
import com.mirth.connect.donkey.server.ConnectorTaskException;
import com.mirth.connect.donkey.server.DeployException;
import com.mirth.connect.donkey.server.Donkey;
import com.mirth.connect.donkey.server.UndeployException;
import com.mirth.connect.donkey.server.controllers.ChannelController;
import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.event.DeployedStateEvent;
import com.mirth.connect.donkey.server.event.EventDispatcher;
import com.mirth.connect.donkey.server.message.DataType;
import com.mirth.connect.donkey.server.message.batch.BatchAdaptorFactory;
import com.mirth.connect.donkey.server.queue.ConnectorMessageQueueDataSource;
import com.mirth.connect.donkey.server.queue.DestinationQueue;
import com.mirth.connect.donkey.server.queue.SourceQueue;
import com.mirth.connect.donkey.testing.StaticOverride;

public class ChannelDeployTest {

    private static final String CHANNEL_ID = "channel-id";

    private StaticOverride donkeyOverride;
    private StaticOverride channelControllerOverride;
    private EventDispatcher eventDispatcher;
    private ChannelController channelController;
    private Statistics statistics;

    private Channel channel;
    private DonkeyDaoFactory daoFactory;
    private SourceConnector sourceConnector;
    private SourceQueue sourceQueue;
    private DestinationConnector destination1;
    private DestinationConnector destination2;
    private DestinationQueue queue1;
    private DestinationQueue queue2;
    private DestinationChainProvider provider1;
    private DestinationChainProvider provider2;

    @Before
    public void setUp() throws Exception {
        eventDispatcher = mock(EventDispatcher.class);
        Donkey donkey = mock(Donkey.class);
        when(donkey.getEventDispatcher()).thenReturn(eventDispatcher);
        donkeyOverride = StaticOverride.install(Donkey.class, "instance", donkey);

        statistics = new Statistics(false);
        channelController = mock(ChannelController.class);
        when(channelController.getStatistics()).thenReturn(statistics);
        channelControllerOverride = StaticOverride.install(ChannelController.class, "instance", channelController);

        daoFactory = mock(DonkeyDaoFactory.class);
        DonkeyDao dao = mock(DonkeyDao.class);
        when(daoFactory.getDao()).thenReturn(dao);

        sourceConnector = mock(SourceConnector.class);
        when(sourceConnector.getFilterTransformerExecutor()).thenReturn(mock(FilterTransformerExecutor.class));
        when(sourceConnector.getInboundDataType()).thenReturn(mock(DataType.class));
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(true);
        sourceQueue = mock(SourceQueue.class);

        queue1 = mock(DestinationQueue.class);
        queue2 = mock(DestinationQueue.class);
        destination1 = mockDestination(1, queue1);
        destination2 = mockDestination(2, queue2);
        provider1 = new DestinationChainProvider();
        provider1.addDestination(1, destination1);
        provider2 = new DestinationChainProvider();
        provider2.addDestination(2, destination2);

        channel = new Channel();
        channel.setChannelId(CHANNEL_ID);
        channel.setName("deploy test");
        channel.setServerId("server-id");
        channel.setDaoFactory(daoFactory);
        channel.setSourceConnector(sourceConnector);
        channel.setSourceQueue(sourceQueue);
        channel.addDestinationChainProvider(provider1);
        channel.addDestinationChainProvider(provider2);
    }

    @After
    public void restoreStatics() {
        try {
            if (channelControllerOverride != null) {
                channelControllerOverride.close();
            }
        } finally {
            if (donkeyOverride != null) {
                donkeyOverride.close();
            }
        }
    }

    private DestinationConnector mockDestination(int metaDataId, DestinationQueue queue) {
        DestinationConnector destination = mock(DestinationConnector.class);
        when(destination.getMetaDataId()).thenReturn(metaDataId);
        when(destination.getFilterTransformerExecutor()).thenReturn(mock(FilterTransformerExecutor.class));
        when(destination.getQueue()).thenReturn(queue);
        return destination;
    }

    private void assertNothingDeployed() throws Exception {
        verify(sourceQueue, never()).setDataSource(any());
        verify(queue1, never()).setDataSource(any());
        verify(queue2, never()).setDataSource(any());
        verify(sourceConnector, never()).onDeploy();
        verify(destination1, never()).onDeploy();
        verify(destination2, never()).onDeploy();
        verify(eventDispatcher, never()).dispatchEvent(any());
    }

    private void assertRefusedBeforeStorageIsInitialized(DeployException e) throws Exception {
        assertTrue(e.getMessage(), e.getMessage().contains("configuration is incomplete"));
        verify(channelController, never()).initChannelStorage(any());
        assertNothingDeployed();
    }

    private void assertRefusedBeforeMetaDataUpdate(DeployException e, String expectedMessagePart) throws Exception {
        assertTrue(e.getMessage(), e.getMessage().contains(expectedMessagePart));
        verify(daoFactory, never()).getDao();
        assertNothingDeployed();
    }

    private List<DeployedStateEvent> dispatchedEventsOfType(DeployedStateEventType type) {
        ArgumentCaptor<Event> captor = ArgumentCaptor.forClass(Event.class);
        verify(eventDispatcher, atLeast(0)).dispatchEvent(captor.capture());
        List<DeployedStateEvent> events = new ArrayList<DeployedStateEvent>();
        for (Event event : captor.getAllValues()) {
            DeployedStateEvent stateEvent = (DeployedStateEvent) event;
            if (stateEvent.getState() == type) {
                events.add(stateEvent);
            }
        }
        return events;
    }

    @Test
    public void deployRefusesNullChannelId() throws Exception {
        channel.setChannelId(null);

        assertRefusedBeforeStorageIsInitialized(assertThrows(DeployException.class, () -> channel.deploy()));
    }

    @Test
    public void deployRefusesNullDaoFactory() throws Exception {
        channel.setDaoFactory(null);

        assertRefusedBeforeStorageIsInitialized(assertThrows(DeployException.class, () -> channel.deploy()));
    }

    @Test
    public void deployRefusesNullSourceConnector() throws Exception {
        channel.setSourceConnector(null);

        assertRefusedBeforeStorageIsInitialized(assertThrows(DeployException.class, () -> channel.deploy()));
    }

    @Test
    public void deployRefusesSourceWithoutFilterTransformerExecutor() throws Exception {
        when(sourceConnector.getFilterTransformerExecutor()).thenReturn(null);

        assertRefusedBeforeStorageIsInitialized(assertThrows(DeployException.class, () -> channel.deploy()));
    }

    @Test
    public void deployRefusesDestinationWithoutFilterTransformerExecutor() throws Exception {
        when(destination2.getFilterTransformerExecutor()).thenReturn(null);

        assertRefusedBeforeStorageIsInitialized(assertThrows(DeployException.class, () -> channel.deploy()));
    }

    @Test
    public void deployInitializesChannelStorageForTheChannel() throws Exception {
        channel.deploy();

        verify(channelController).initChannelStorage(CHANNEL_ID);
    }

    @Test
    public void deployUpdatesTheCustomMetaDataColumnsBeforeDeployingConnectors() throws Exception {
        DonkeyDao dao = daoFactory.getDao();
        MetaDataColumn added = new MetaDataColumn("ADDED", MetaDataColumnType.STRING, "added");
        when(dao.getMetaDataColumns(CHANNEL_ID)).thenReturn(Arrays.asList(new MetaDataColumn("REMOVED", MetaDataColumnType.STRING, "removed")));
        channel.setMetaDataColumns(Arrays.asList(added));

        channel.deploy();

        InOrder order = inOrder(dao, sourceConnector);
        order.verify(dao).addMetaDataColumn(CHANNEL_ID, added);
        order.verify(dao).removeMetaDataColumn(CHANNEL_ID, "REMOVED");
        order.verify(dao).commit();
        order.verify(sourceConnector).onDeploy();
    }

    @Test
    public void deployRefusesSourceQueueingWhenStorageIsDisabled() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(false);
        channel.getStorageSettings().setEnabled(false);

        assertRefusedBeforeMetaDataUpdate(assertThrows(DeployException.class, () -> channel.deploy()), "source connector has queueing enabled");
    }

    @Test
    public void deployRefusesSourceQueueingWithoutRawStorage() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(false);
        channel.getStorageSettings().setStoreRaw(false);

        assertRefusedBeforeMetaDataUpdate(assertThrows(DeployException.class, () -> channel.deploy()), "source connector has queueing enabled");
    }

    @Test
    public void deployRefusesSourceQueueingWithoutMapStorageOrDurableRaw() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(false);
        channel.getStorageSettings().setStoreMaps(false);
        channel.getStorageSettings().setRawDurable(false);

        assertRefusedBeforeMetaDataUpdate(assertThrows(DeployException.class, () -> channel.deploy()), "source connector has queueing enabled");
    }

    @Test
    public void deploySourceQueueingAcceptsMapStorageWithoutDurableRaw() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(false);
        channel.getStorageSettings().setRawDurable(false);

        channel.deploy();

        verify(sourceConnector).onDeploy();
    }

    @Test
    public void deploySourceQueueingAcceptsDurableRawWithoutMapStorage() throws Exception {
        when(sourceConnector.isRespondAfterProcessing()).thenReturn(false);
        channel.getStorageSettings().setStoreMaps(false);

        channel.deploy();

        verify(sourceConnector).onDeploy();
    }

    @Test
    public void deployWithoutSourceQueueingAcceptsDisabledStorage() throws Exception {
        channel.getStorageSettings().setEnabled(false);

        channel.deploy();

        verify(sourceConnector).onDeploy();
    }

    @Test
    public void deployRefusesDestinationQueueingWhenStorageIsDisabled() throws Exception {
        when(destination2.isQueueEnabled()).thenReturn(true);
        channel.getStorageSettings().setEnabled(false);

        assertRefusedBeforeMetaDataUpdate(assertThrows(DeployException.class, () -> channel.deploy()), "destination connectors have queueing enabled");
    }

    @Test
    public void deployRefusesDestinationQueueingWithoutSourceEncodedStorage() throws Exception {
        when(destination2.isQueueEnabled()).thenReturn(true);
        channel.getStorageSettings().setStoreSourceEncoded(false);

        assertRefusedBeforeMetaDataUpdate(assertThrows(DeployException.class, () -> channel.deploy()), "destination connectors have queueing enabled");
    }

    @Test
    public void deployRefusesDestinationQueueingWithoutSentStorage() throws Exception {
        when(destination2.isQueueEnabled()).thenReturn(true);
        channel.getStorageSettings().setStoreSent(false);

        assertRefusedBeforeMetaDataUpdate(assertThrows(DeployException.class, () -> channel.deploy()), "destination connectors have queueing enabled");
    }

    @Test
    public void deployRefusesDestinationQueueingWithoutMapStorage() throws Exception {
        when(destination2.isQueueEnabled()).thenReturn(true);
        channel.getStorageSettings().setStoreMaps(false);

        assertRefusedBeforeMetaDataUpdate(assertThrows(DeployException.class, () -> channel.deploy()), "destination connectors have queueing enabled");
    }

    @Test
    public void deployConfiguresAndDeploysSourceThenEachDestinationInOrder() throws Exception {
        BatchAdaptorFactory batchAdaptorFactory = mock(BatchAdaptorFactory.class);
        when(sourceConnector.getBatchAdaptorFactory()).thenReturn(batchAdaptorFactory);

        channel.deploy();

        ArgumentCaptor<ConnectorMessageQueueDataSource> sourceDataSource = ArgumentCaptor.forClass(ConnectorMessageQueueDataSource.class);
        ArgumentCaptor<ConnectorMessageQueueDataSource> dataSource1 = ArgumentCaptor.forClass(ConnectorMessageQueueDataSource.class);
        ArgumentCaptor<ConnectorMessageQueueDataSource> dataSource2 = ArgumentCaptor.forClass(ConnectorMessageQueueDataSource.class);
        InOrder order = inOrder(sourceQueue, sourceConnector, batchAdaptorFactory, queue1, destination1, queue2, destination2);
        order.verify(sourceQueue).setDataSource(sourceDataSource.capture());
        order.verify(sourceQueue).updateSize();
        order.verify(sourceConnector).onDeploy();
        order.verify(batchAdaptorFactory).onDeploy();
        order.verify(queue1).setDataSource(dataSource1.capture());
        order.verify(queue1).updateSize();
        order.verify(destination1).onDeploy();
        order.verify(queue2).setDataSource(dataSource2.capture());
        order.verify(queue2).updateSize();
        order.verify(destination2).onDeploy();

        assertDataSource(sourceDataSource.getValue(), 0, Status.RECEIVED);
        assertDataSource(dataSource1.getValue(), 1, Status.QUEUED);
        assertDataSource(dataSource2.getValue(), 2, Status.QUEUED);
    }

    private void assertDataSource(ConnectorMessageQueueDataSource dataSource, int metaDataId, Status status) {
        assertEquals(CHANNEL_ID, dataSource.getChannelId());
        assertEquals(metaDataId, dataSource.getMetaDataId());
        assertEquals(status, dataSource.getStatus());
    }

    @Test
    public void deployGivesEveryDestinationAndChainTheDaoFactoryAndStorageSettings() throws Exception {
        StorageSettings storageSettings = new StorageSettings();
        channel.setStorageSettings(storageSettings);

        channel.deploy();

        assertSame(daoFactory, provider1.getDaoFactory());
        assertSame(storageSettings, provider1.getStorageSettings());
        assertSame(daoFactory, provider2.getDaoFactory());
        assertSame(storageSettings, provider2.getStorageSettings());
        verify(destination1).setDaoFactory(daoFactory);
        verify(destination1).setStorageSettings(storageSettings);
        verify(destination2).setDaoFactory(daoFactory);
        verify(destination2).setStorageSettings(storageSettings);
    }

    @Test
    public void debugDeployDeploysConnectorsWithTheDebugOptions() throws Exception {
        DebugOptions debugOptions = new DebugOptions();

        channel.debugDeploy(debugOptions);

        verify(sourceConnector).onDebugDeploy(debugOptions);
        verify(destination1).onDebugDeploy(debugOptions);
        verify(destination2).onDebugDeploy(debugOptions);
        verify(sourceConnector, never()).onDeploy();
        verify(destination1, never()).onDeploy();
        verify(destination2, never()).onDeploy();
    }

    @Test
    public void deployCreatesResponseSelectorWhenMissing() throws Exception {
        assertNull(channel.getResponseSelector());

        channel.deploy();

        assertNotNull(channel.getResponseSelector());
    }

    @Test
    public void deployKeepsExistingResponseSelectorAndSetsTheDestinationCount() throws Exception {
        ResponseSelector responseSelector = mock(ResponseSelector.class);
        channel.setResponseSelector(responseSelector);

        channel.deploy();

        assertSame(responseSelector, channel.getResponseSelector());
        verify(responseSelector).setNumDestinations(2);
    }

    @Test
    public void deployedEventCarriesEachConnectorsQueueSizeAndStatistics() throws Exception {
        when(sourceQueue.size()).thenReturn(3);
        when(queue1.size()).thenReturn(5);
        when(queue2.size()).thenReturn(7);
        Map<Status, Long> sourceStats = new HashMap<Status, Long>();
        sourceStats.put(Status.RECEIVED, 4L);
        Map<Integer, Map<Status, Long>> channelStats = new HashMap<Integer, Map<Status, Long>>();
        channelStats.put(0, sourceStats);
        Map<String, Map<Integer, Map<Status, Long>>> stats = new HashMap<String, Map<Integer, Map<Status, Long>>>();
        stats.put(CHANNEL_ID, channelStats);
        statistics.update(stats);

        channel.deploy();

        List<DeployedStateEvent> events = dispatchedEventsOfType(DeployedStateEventType.DEPLOYED);
        assertEquals(1, events.size());
        DeployedStateEvent event = events.get(0);
        assertEquals(CHANNEL_ID, event.getChannelId());
        assertEquals("deploy test", event.getChannelName());

        Map<Integer, Map<Status, Long>> connectorStatistics = event.getConnectorStatistics();
        assertEquals(new HashSet<Integer>(Arrays.asList(0, 1, 2)), connectorStatistics.keySet());
        assertEquals(Long.valueOf(3), connectorStatistics.get(0).get(Status.QUEUED));
        assertEquals(Long.valueOf(4), connectorStatistics.get(0).get(Status.RECEIVED));
        assertEquals(Long.valueOf(5), connectorStatistics.get(1).get(Status.QUEUED));
        assertEquals(Long.valueOf(0), connectorStatistics.get(1).get(Status.RECEIVED));
        assertEquals(Long.valueOf(7), connectorStatistics.get(2).get(Status.QUEUED));
    }

    @Test
    public void failedDeployUndeploysEveryConnectorAttemptedIncludingTheFailedOne() throws Exception {
        ConnectorTaskException failure = new ConnectorTaskException("destination 2 failed");
        doThrow(failure).when(destination2).onDeploy();

        DeployException e = assertThrows(DeployException.class, () -> channel.deploy());

        assertSame(failure, e.getCause());
        InOrder order = inOrder(sourceConnector, destination1, destination2);
        order.verify(sourceConnector).onUndeploy();
        order.verify(destination1).onUndeploy();
        order.verify(destination2).onUndeploy();
        assertTrue(dispatchedEventsOfType(DeployedStateEventType.DEPLOYED).isEmpty());
    }

    @Test
    public void failedSourceDeployDoesNotTouchDestinations() throws Exception {
        ConnectorTaskException failure = new ConnectorTaskException("source failed");
        doThrow(failure).when(sourceConnector).onDeploy();

        DeployException e = assertThrows(DeployException.class, () -> channel.deploy());

        assertSame(failure, e.getCause());
        verify(sourceConnector).onUndeploy();
        verify(queue1, never()).setDataSource(any());
        verify(queue2, never()).setDataSource(any());
        verify(destination1, never()).onDeploy();
        verify(destination2, never()).onDeploy();
        verify(destination1, never()).setDaoFactory(any());
        verify(destination2, never()).setDaoFactory(any());
        verify(destination1, never()).setStorageSettings(any());
        verify(destination2, never()).setStorageSettings(any());
        verify(destination1, never()).onUndeploy();
        verify(destination2, never()).onUndeploy();
    }

    @Test
    public void failedDeployReportsTheDeployFailureEvenWhenRollbackFails() throws Exception {
        ConnectorTaskException deployFailure = new ConnectorTaskException("destination 2 failed");
        doThrow(deployFailure).when(destination2).onDeploy();
        doThrow(new ConnectorTaskException("source rollback failed")).when(sourceConnector).onUndeploy();

        DeployException e = assertThrows(DeployException.class, () -> channel.deploy());

        assertSame(deployFailure, e.getCause());
        verify(destination1).onUndeploy();
        verify(destination2).onUndeploy();
    }

    @Test
    public void undeployUndeploysBatchAdaptorFactorySourceAndDestinationsThenSendsUndeployedEvent() throws Exception {
        BatchAdaptorFactory batchAdaptorFactory = mock(BatchAdaptorFactory.class);
        when(sourceConnector.getBatchAdaptorFactory()).thenReturn(batchAdaptorFactory);

        channel.undeploy();

        InOrder order = inOrder(batchAdaptorFactory, sourceConnector, destination1, destination2);
        order.verify(batchAdaptorFactory).onUndeploy();
        order.verify(sourceConnector).onUndeploy();
        order.verify(destination1).onUndeploy();
        order.verify(destination2).onUndeploy();
        List<DeployedStateEvent> events = dispatchedEventsOfType(DeployedStateEventType.UNDEPLOYED);
        assertEquals(1, events.size());
        assertEquals(CHANNEL_ID, events.get(0).getChannelId());
    }

    @Test
    public void undeployContinuesPastFailuresAndThrowsTheFirstCauseWithoutUndeployedEvent() throws Exception {
        ConnectorTaskException first = new ConnectorTaskException("source failed");
        doThrow(first).when(sourceConnector).onUndeploy();
        doThrow(new ConnectorTaskException("destination 1 failed")).when(destination1).onUndeploy();

        UndeployException e = assertThrows(UndeployException.class, () -> channel.undeploy());

        assertSame(first, e.getCause());
        verify(destination1).onUndeploy();
        verify(destination2).onUndeploy();
        assertTrue(dispatchedEventsOfType(DeployedStateEventType.UNDEPLOYED).isEmpty());
    }

}
