// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.server.data.buffered;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.Test;

import com.mirth.connect.donkey.server.data.DonkeyDao;
import com.mirth.connect.donkey.server.data.DonkeyDaoFactory;
import com.mirth.connect.donkey.util.SerializerProvider;

public class BufferedDaoCheckChannelTablesTest {

    @Test
    public void commit_passesCheckAndCreateChannelTablesToTheDelegate() {
        DonkeyDaoFactory delegateFactory = mock(DonkeyDaoFactory.class);
        DonkeyDao delegate = mock(DonkeyDao.class);
        SerializerProvider serializerProvider = mock(SerializerProvider.class);
        when(delegateFactory.getDao(serializerProvider)).thenReturn(delegate);
        DonkeyDao dao = new BufferedDaoFactory(delegateFactory, serializerProvider, null).getDao();

        dao.checkAndCreateChannelTables();
        dao.commit();

        verify(delegate).checkAndCreateChannelTables();
    }
}
