package com.hmdm.persistence;

import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.testsupport.Fakes;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * The MDMesh screen timeout and time zone (systemScreenTimeout, systemTimeZone) are written by the one insert and the
 * one update, apart from the legacy launcher's timeout and timeZone. Reads are SELECT *.
 */
public class ConfigurationMapperSystemTest {

    @Test
    public void theInsertAndTheUpdateWriteBothColumns() {
        String insert = ConfigurationMapperExtensionsTest.insertSql();
        String update = ConfigurationMapperExtensionsTest.squash(Fakes.sqlOf(ConfigurationMapper.class, "updateConfiguration"));
        for (String column : new String[] {"systemScreenTimeout", "systemTimeZone"}) {
            assertTrue(insert, insert.contains(" " + column + ",") && insert.contains("#{" + column + "}"));
            assertTrue(update, update.contains(column + "=#{" + column + "}"));
        }
    }
}
