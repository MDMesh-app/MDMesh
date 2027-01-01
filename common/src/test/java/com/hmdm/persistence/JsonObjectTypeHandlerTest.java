/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.Test;

import java.sql.SQLException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class JsonObjectTypeHandlerTest {

    @Test
    public void parseHandlesNullAndObject() throws SQLException {
        assertNull(JsonObjectTypeHandler.parse(null));
        ObjectNode node = JsonObjectTypeHandler.parse("{\"a\":true}");
        assertNotNull(node);
        assertTrue(node.get("a").booleanValue());
    }

    @Test
    public void parseRejectsEmptyBlankAndNonObjectWithSqlException() {
        for (String invalid : new String[]{"", "   ", "[]", "\"text\"", "42", "null"}) {
            try {
                JsonObjectTypeHandler.parse(invalid);
                fail("Expected SQLException for input: " + invalid);
            } catch (SQLException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("not a JSON object"));
            }
        }
        try {
            JsonObjectTypeHandler.parse("{bad");
            fail("Expected SQLException for malformed JSON");
        } catch (SQLException expected) {
            assertEquals("cannot parse a JSON object", expected.getMessage());
        }
    }
}
