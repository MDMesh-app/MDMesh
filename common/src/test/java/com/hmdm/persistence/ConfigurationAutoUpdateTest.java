package com.hmdm.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.domain.Configuration;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** "Follow latest versions" (autoUpdate) is off unless a save says so, is read back, and a copy keeps it. */
public class ConfigurationAutoUpdateTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    public void aSaveWithoutItLeavesItOff() throws Exception {
        assertFalse(JSON.readValue("{\"name\":\"w\"}", Configuration.class).isAutoUpdate());
    }

    @Test
    public void aSaveCarriesItAndTheAnswerShowsIt() throws Exception {
        Configuration c = JSON.readValue("{\"name\":\"w\",\"autoUpdate\":true}", Configuration.class);
        assertTrue(c.isAutoUpdate());
        assertTrue(JSON.writeValueAsString(c).contains("\"autoUpdate\":true"));
    }

    @Test
    public void aCopyKeepsIt() {
        Configuration c = new Configuration();
        c.setAutoUpdate(true);
        assertEquals(true, c.newCopy().isAutoUpdate());
    }
}
