// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ByteCounterOutputStreamTest {

    @Test
    public void newStreamHasSizeZero() {
        assertEquals(0, new ByteCounterOutputStream().size());
    }

    @Test
    public void writeSingleByteCountsOne() {
        ByteCounterOutputStream stream = new ByteCounterOutputStream();
        stream.write(65);
        assertEquals(1, stream.size());
    }

    @Test
    public void writeArrayCountsItsLength() {
        ByteCounterOutputStream stream = new ByteCounterOutputStream();
        stream.write(new byte[5]);
        assertEquals(5, stream.size());
    }

    @Test
    public void writeRangeCountsOnlyTheRequestedLength() {
        ByteCounterOutputStream stream = new ByteCounterOutputStream();
        stream.write(new byte[10], 2, 3);
        assertEquals(3, stream.size());
    }

    @Test
    public void sizeAccumulatesAcrossWrites() {
        ByteCounterOutputStream stream = new ByteCounterOutputStream();
        stream.write(1);
        stream.write(new byte[5]);
        stream.write(new byte[10], 2, 3);
        assertEquals(9, stream.size());
    }
}
