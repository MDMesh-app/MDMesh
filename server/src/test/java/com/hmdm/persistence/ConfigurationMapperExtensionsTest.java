package com.hmdm.persistence;

import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.testsupport.Fakes;
import org.junit.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Scanner;

import static org.junit.Assert.assertTrue;

/**
 * Where configurations.extensions is read and written. Every save goes through the one update statement, so it is
 * where a save without extensions (an older client) keeps the stored value; every new configuration (a blank one, a
 * copy, a new customer's) goes through the one insert, which stores the empty object without them. Reads are
 * SELECT *, mapped by JsonObjectTypeHandler.
 */
public class ConfigurationMapperExtensionsTest {

    static String squash(String sql) {
        return sql.replaceAll("\\s+", " ");
    }

    /** The insert statement of ConfigurationMapper.xml, whitespace squashed. */
    static String insertSql() {
        InputStream in = ConfigurationMapper.class.getResourceAsStream("ConfigurationMapper.xml");
        String xml = squash(new Scanner(in, StandardCharsets.UTF_8.name()).useDelimiter("\\A").next());
        return xml.substring(xml.indexOf("<insert id=\"insertConfiguration\""), xml.indexOf("</insert>"));
    }

    @Test
    public void theUpdateKeepsTheStoredExtensionsWhenTheSaveHasNone() {
        String sql = squash(Fakes.sqlOf(ConfigurationMapper.class, "updateConfiguration"));
        assertTrue(sql, sql.contains("extensions=COALESCE(CAST(#{extensions} AS jsonb), extensions) WHERE id=#{id}"));
    }

    @Test
    public void theInsertStoresTheEmptyObjectWhenTheConfigurationHasNone() {
        String insert = insertSql();
        assertTrue(insert, insert.contains(", extensions) VALUES"));
        assertTrue(insert, insert.contains(", COALESCE(CAST(#{extensions} AS jsonb), '{}'::jsonb))"));
    }
}
