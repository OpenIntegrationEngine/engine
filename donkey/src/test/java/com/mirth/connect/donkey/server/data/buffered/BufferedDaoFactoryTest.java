// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.data.buffered;

import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.Before;
import org.junit.Test;

import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.server.data.StatisticsUpdater;
import com.mirth.connect.donkey.server.data.jdbc.ConnectionPool;
import com.mirth.connect.donkey.util.SerializerProvider;

/**
 * A BufferedDaoFactory hands out independent buffering DAOs backed by its delegate factory.
 */
public class BufferedDaoFactoryTest {

    private DonkeyDaoFactory delegateFactory;
    private DonkeyDao delegate;
    private SerializerProvider serializerProvider;
    private BufferedDaoFactory factory;

    @Before
    public void setUp() {
        delegateFactory = mock(DonkeyDaoFactory.class);
        delegate = mock(DonkeyDao.class);
        serializerProvider = mock(SerializerProvider.class);
        when(delegateFactory.getDao(serializerProvider)).thenReturn(delegate);
        factory = new BufferedDaoFactory(delegateFactory, serializerProvider, mock(StatisticsUpdater.class));
    }

    @Test
    public void getDaoWithSerializerProvider_opensTheDelegateWithThatProvider() {
        SerializerProvider other = mock(SerializerProvider.class);
        DonkeyDao otherDelegate = mock(DonkeyDao.class);
        when(delegateFactory.getDao(other)).thenReturn(otherDelegate);

        DonkeyDao dao = factory.getDao(other);
        dao.deleteMessage("ch-2", 22L);
        dao.commit();

        verify(delegateFactory).getDao(other);
        verify(delegateFactory, never()).getDao(serializerProvider);
        verify(otherDelegate).deleteMessage("ch-2", 22L);
    }

    @Test
    public void setDelegateFactory_switchesTheDelegateUsedByLaterDaos() {
        DonkeyDaoFactory newFactory = mock(DonkeyDaoFactory.class);
        DonkeyDao newDelegate = mock(DonkeyDao.class);
        when(newFactory.getDao(serializerProvider)).thenReturn(newDelegate);

        factory.setDelegateFactory(newFactory);
        DonkeyDao dao = factory.getDao();
        dao.deleteMessage("ch-1", 11L);
        dao.commit();

        assertSame(newFactory, factory.getDelegateFactory());
        verify(newDelegate).deleteMessage("ch-1", 11L);
        verifyNoInteractions(delegateFactory, delegate);
    }

    @Test
    public void getConnectionPool_returnsTheDelegateFactoryPool() {
        ConnectionPool pool = mock(ConnectionPool.class);
        when(delegateFactory.getConnectionPool()).thenReturn(pool);

        assertSame(pool, factory.getConnectionPool());
    }

    @Test
    public void getDao_returnsAnIndependentBufferEachTime() {
        DonkeyDao first = factory.getDao();
        DonkeyDao second = factory.getDao();

        first.deleteMessage("ch-1", 11L);
        second.commit();

        assertNotSame(first, second);
        verifyNoInteractions(delegateFactory, delegate);
    }
}
