// SPDX-License-Identifier: MPL-2.0
// SPDX-FileCopyrightText: Open Integration Engine Contributors

package com.mirth.connect.donkey.model.message;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import java.util.Arrays;
import java.util.List;

import org.junit.Test;

public class ContentTypeTest {

    // Codes are stored in the database, so they must never change.
    private static final ContentType[] TYPES_BY_CODE = { ContentType.RAW, ContentType.PROCESSED_RAW, ContentType.TRANSFORMED, ContentType.ENCODED, ContentType.SENT, ContentType.RESPONSE, ContentType.RESPONSE_TRANSFORMED, ContentType.PROCESSED_RESPONSE, ContentType.CONNECTOR_MAP, ContentType.CHANNEL_MAP, ContentType.RESPONSE_MAP, ContentType.PROCESSING_ERROR, ContentType.POSTPROCESSOR_ERROR, ContentType.RESPONSE_ERROR, ContentType.SOURCE_MAP };

    @Test
    public void contentTypeCodesAreTheOnesPersistedInTheDatabase() {
        assertEquals(TYPES_BY_CODE.length, ContentType.values().length);

        for (int i = 0; i < TYPES_BY_CODE.length; i++) {
            assertEquals(TYPES_BY_CODE[i].name(), i + 1, TYPES_BY_CODE[i].getContentTypeCode());
        }
    }

    @Test
    public void fromCodeReturnsTheTypeForEveryCode() {
        for (ContentType type : ContentType.values()) {
            assertSame(type.name(), type, ContentType.fromCode(type.getContentTypeCode()));
        }
    }

    @Test
    public void fromCodeReturnsNullForUnknownCode() {
        assertNull(ContentType.fromCode(0));
        assertNull(ContentType.fromCode(16));
        assertNull(ContentType.fromCode(-1));
    }

    @Test
    public void errorCodesAreBitsForTheThreeErrorTypesAndZeroForTheRest() {
        assertEquals(1, ContentType.PROCESSING_ERROR.getErrorCode());
        assertEquals(2, ContentType.POSTPROCESSOR_ERROR.getErrorCode());
        assertEquals(4, ContentType.RESPONSE_ERROR.getErrorCode());

        for (ContentType type : ContentType.values()) {
            if (!Arrays.asList(ContentType.getErrorTypes()).contains(type)) {
                assertEquals(type.name(), 0, type.getErrorCode());
            }
        }
    }

    @Test
    public void messageMapAndErrorTypesPartitionAllValues() {
        List<ContentType> messageTypes = Arrays.asList(ContentType.getMessageTypes());
        List<ContentType> mapTypes = Arrays.asList(ContentType.getMapTypes());
        List<ContentType> errorTypes = Arrays.asList(ContentType.getErrorTypes());

        for (ContentType type : ContentType.values()) {
            int groups = (messageTypes.contains(type) ? 1 : 0) + (mapTypes.contains(type) ? 1 : 0) + (errorTypes.contains(type) ? 1 : 0);
            assertEquals(type.name(), 1, groups);
        }
        assertEquals(ContentType.values().length, messageTypes.size() + mapTypes.size() + errorTypes.size());
    }

    @Test
    public void displayValuesAreMessageTypesThenMapTypesThenErrorTypes() {
        ContentType[] expected = { ContentType.RAW, ContentType.PROCESSED_RAW, ContentType.TRANSFORMED, ContentType.ENCODED, ContentType.SENT, ContentType.RESPONSE, ContentType.RESPONSE_TRANSFORMED, ContentType.PROCESSED_RESPONSE, ContentType.CONNECTOR_MAP, ContentType.CHANNEL_MAP, ContentType.RESPONSE_MAP, ContentType.SOURCE_MAP, ContentType.PROCESSING_ERROR, ContentType.POSTPROCESSOR_ERROR, ContentType.RESPONSE_ERROR };

        assertArrayEquals(expected, ContentType.getDisplayValues());
    }

    @Test
    public void toStringIsTitleCaseWithSpaces() {
        assertEquals("Raw", ContentType.RAW.toString());
        assertEquals("Processed Raw", ContentType.PROCESSED_RAW.toString());
        assertEquals("Postprocessor Error", ContentType.POSTPROCESSOR_ERROR.toString());
    }
}
