/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.notification.PushService;
import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.User;
import com.hmdm.rest.json.Response;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import javax.ws.rs.BadRequestException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Configuration names on real PostgreSQL: unique within a customer, ignoring upper and lower case and spaces at either
 * end, on create, rename and copy, and under concurrent creates; stored stripped; blank or over 100 characters refused.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set ({@link PgDatabase}).</p>
 */
public class ConfigurationNamesPgTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String DUPLICATE = "error.duplicate.configuration";

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("config_names_it_");

    private ConfigurationResource resource;
    private User user;
    private int customer;
    private int kiosk;

    @Before
    public void setUp() throws Exception {
        customer = DB.customer();
        kiosk = DB.configuration(customer, "Kiosk");
        user = Fakes.user(DB.user(customer, PgDatabase.ORG_ADMIN, true), customer,
                "configurations", "add_config", "copy_config");
        SecurityContext.init(user);
        resource = new ConfigurationResource(DB.get(ConfigurationDAO.class), DB.get(ApplicationDAO.class),
                new PushService(null, null, null, null, false), DB.get(CustomerDAO.class), DB.get(UserDAO.class),
                "https://mdm.example.test", Fakes.noExtensionPoints());
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void twoCreatesWithOneNameMakeOneConfiguration() throws Exception {
        int n = 6;
        String body = create("twice").toString();
        CyclicBarrier start = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        List<String> answers = new ArrayList<>();
        try {
            List<Future<Response>> saves = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                saves.add(pool.submit(() -> {
                    SecurityContext.init(user);
                    try {
                        Configuration c = JSON.readValue(body, Configuration.class);
                        start.await();
                        return resource.updateConfiguration(c);
                    } finally {
                        SecurityContext.release();
                    }
                }));
            }
            for (Future<Response> f : saves) answers.add(f.get().getStatus() + " " + f.get().getMessage());
        } finally {
            pool.shutdownNow();
        }
        assertEquals("configurations named 'twice'", 1, named("twice"));
        answers.remove("OK null");
        for (String answer : answers) assertEquals("ERROR " + DUPLICATE, answer);
    }

    @Test
    public void aRenameOrCopyToANameInUseIgnoringCaseAndSpacesIsRefused() throws Exception {
        ObjectNode other = read(DB.configuration(customer, "Other"));
        other.put("name", " KIOSK ");
        assertEquals(DUPLICATE, save(other).getMessage());

        Response copied = resource.copyConfiguration(copy(kiosk, "kiosk"));
        assertEquals(Response.ResponseStatus.ERROR, copied.getStatus());
        assertEquals(DUPLICATE, copied.getMessage());
        assertEquals(1, named("kiosk"));
    }

    @Test
    public void namesAreStoredStripped() throws Exception {
        assertEquals(Response.ResponseStatus.OK, save(create("  Lobby  ")).getStatus());
        assertEquals(Response.ResponseStatus.OK, resource.copyConfiguration(copy(kiosk, " Lobby copy ")).getStatus());
        assertEquals(2, DB.scalar("SELECT count(*) FROM configurations WHERE customerId = " + customer
                + " AND name IN ('Lobby', 'Lobby copy')"));
    }

    @Test
    public void blankAndOverlongNamesAreRefused() throws Exception {
        String x99 = new String(new char[99]).replace('\0', 'x');
        for (String name : new String[] {"   ", x99 + "xx"}) {
            try {
                save(create(name));
                fail("save '" + name + "'");
            } catch (BadRequestException expected) {
                assertRefusal(expected);
            }
            try {
                resource.copyConfiguration(copy(kiosk, name));
                fail("copy '" + name + "'");
            } catch (BadRequestException expected) {
                assertRefusal(expected);
            }
        }
        assertEquals(0, DB.scalar("SELECT count(*) FROM configurations WHERE customerId = " + customer
                + " AND id <> " + kiosk));
        // 100 characters, as the column counts them, though an emoji is two Java chars.
        assertEquals(Response.ResponseStatus.OK, save(create(x99 + "\uD83D\uDE00")).getStatus());
    }

    /** The console shows a 400's message from the usual ERROR envelope. */
    private static void assertRefusal(BadRequestException e) {
        Response body = (Response) e.getResponse().getEntity();
        assertEquals("ERROR name must be 1 to 100 characters", body.getStatus() + " " + body.getMessage());
    }

    private int named(String name) throws Exception {
        return DB.scalar("SELECT count(*) FROM configurations WHERE customerId = " + customer
                + " AND lower(btrim(name)) = '" + name + "'");
    }

    private ObjectNode read(int id) throws Exception {
        return (ObjectNode) JSON.readTree(JSON.writeValueAsString(resource.getConfigurationById(id).getData()));
    }

    /** A new configuration: the stored one's fields, with no id. */
    private ObjectNode create(String name) throws Exception {
        ObjectNode body = read(kiosk);
        body.remove("id");
        body.put("name", name);
        return body;
    }

    private Response save(ObjectNode body) throws Exception {
        return resource.updateConfiguration(JSON.readValue(body.toString(), Configuration.class));
    }

    private static Configuration copy(int id, String name) {
        Configuration c = new Configuration();
        c.setId(id);
        c.setName(name);
        return c;
    }
}
