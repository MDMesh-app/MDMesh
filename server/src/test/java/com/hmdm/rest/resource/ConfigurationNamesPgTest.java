/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.notification.PushService;
import com.hmdm.event.EventService;
import com.hmdm.persistence.ApplicationDAO;
import com.hmdm.persistence.ApplicationSettingDAO;
import com.hmdm.persistence.CommonDAO;
import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.persistence.domain.User;
import com.hmdm.rest.json.Response;
import com.hmdm.security.LoginThrottle;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import com.hmdm.util.PasswordUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.ClassRule;
import org.junit.Test;

import javax.ws.rs.BadRequestException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/**
 * Configuration names on real PostgreSQL: unique within a customer, ignoring upper and lower case and spaces at either
 * end (only spaces, as the index trims), on create, rename and copy, under concurrent creates and copies, and when a new
 * customer asks for a configuration twice; stored stripped; blank or over 100 characters refused.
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
        String body = create("twice").toString();
        List<String> answers = race(() -> {
            Configuration c = JSON.readValue(body, Configuration.class);
            return () -> resource.updateConfiguration(c);
        });
        assertEquals("configurations named 'twice'", 1, named("twice"));
        for (String answer : answers) assertEquals("ERROR " + DUPLICATE, answer);
    }

    @Test
    public void twoCopiesToOneNameMakeOneConfiguration() throws Exception {
        List<String> answers = race(() -> {
            Configuration c = copy(kiosk, "copied");
            return () -> resource.copyConfiguration(c);
        });
        assertEquals("configurations named 'copied'", 1, named("copied"));
        for (String answer : answers) assertEquals("ERROR " + DUPLICATE, answer);
    }

    @Test
    public void aNameEndingInATabOrNewlineIsAnotherNameAndSavesUnchanged() throws Exception {
        // The index trims spaces only, so "Kiosk\t" is not "Kiosk" and must save as it is; and so "Kiosk \n".
        for (String name : new String[] {"Kiosk\t", "Kiosk \n"}) {
            int id = DB.configuration(customer, name);
            assertEquals(name, Response.ResponseStatus.OK, save(read(id)).getStatus());
            assertEquals(name, DB.text("SELECT name FROM configurations WHERE id = " + id));
        }
    }

    @Test
    public void aNewCustomerAskingForAConfigurationTwiceGetsOneCopy() throws Exception {
        asSuperAdmin(user.getId()).confirmCurrentPassword();      // as CustomerResource does once the password passes
        Customer tenant = tenant(kiosk, kiosk);

        customers().insertCustomer(tenant);

        assertEquals(1, DB.scalar("SELECT count(*) FROM configurations WHERE customerId = " + tenant.getId()));
    }

    @Test
    public void aNewCustomerAskingForTwoConfigurationsWhoseNamesClashIsRefused() throws Exception {
        String md5 = "5F4DCC3B5AA765D61D8327DEB882CF99";
        int caller = DB.user(customer, PgDatabase.ORG_ADMIN, true);
        DB.sql("UPDATE users SET password = '" + PasswordUtil.getHashFromMd5(md5) + "' WHERE id = " + caller);
        asSuperAdmin(caller);
        CustomerResource customerResource = new CustomerResource(customers(), DB.get(UnsecureDAO.class),
                DB.get(UserDAO.class), null, new LoginThrottle("", false,
                "0123456789abcdef0123456789abcdef0123456789abcdef", ""));
        Customer tenant = tenant(kiosk, DB.configuration(DB.customer(), "KIOSK"));
        tenant.setOldPassword(md5);

        Response answer = customerResource.updateCustomer(tenant, null);

        assertEquals("ERROR " + DUPLICATE, answer.getStatus() + " " + answer.getMessage());
    }

    /** The test's customer, with settings for a new customer to start from, and a super-admin of it as the user. */
    private SecurityContext asSuperAdmin(int userId) throws Exception {
        DB.sql("INSERT INTO settings (customerId) VALUES (" + customer + ")");
        User admin = Fakes.superAdmin(userId, customer);
        admin.setLogin(DB.text("SELECT login FROM users WHERE id = " + userId));
        SecurityContext.release();
        SecurityContext.init(admin);
        return SecurityContext.get();
    }

    /** A CustomerDAO whose new customers' files go under target/. */
    private static CustomerDAO customers() {
        return new CustomerDAO(DB.get(CustomerMapper.class), DB.get(ConfigurationMapper.class),
                DB.get(ApplicationMapper.class), DB.get(DeviceMapper.class), DB.get(UserDAO.class),
                DB.get(CommonDAO.class), DB.get(ApplicationSettingDAO.class), "target/config-names-customer-files",
                PgDatabase.ORG_ADMIN, DB.get(EventService.class));
    }

    /** A new customer asking for copies of these configurations, its devices on the first. */
    private Customer tenant(Integer... configurationIds) {
        Customer tenant = new Customer();
        tenant.setName("t" + customer + "x" + configurationIds[1]);
        tenant.setPrefix("t" + configurationIds[1]);
        tenant.setConfigurationIds(configurationIds);
        tenant.setDeviceConfigurationId(configurationIds[0]);
        return tenant;
    }

    /**
     * Six calls at once, each as the test's user and prepared before they start; the answers ("STATUS message") of all
     * but one that succeeded.
     */
    private List<String> race(Callable<Callable<Response>> prepare) throws Exception {
        int n = 6;
        CyclicBarrier start = new CyclicBarrier(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        List<String> answers = new ArrayList<>();
        try {
            List<Future<Response>> calls = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                calls.add(pool.submit(() -> {
                    SecurityContext.init(user);
                    try {
                        Callable<Response> call = prepare.call();
                        start.await();
                        return call.call();
                    } finally {
                        SecurityContext.release();
                    }
                }));
            }
            for (Future<Response> f : calls) answers.add(f.get().getStatus() + " " + f.get().getMessage());
        } finally {
            pool.shutdownNow();
        }
        answers.remove("OK null");
        return answers;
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
        for (String[] name : new String[][] {{"   ", "name must not be blank"},
                {x99 + "xx", "name must be at most 100 characters"}}) {
            try {
                save(create(name[0]));
                fail("save '" + name[0] + "'");
            } catch (BadRequestException expected) {
                assertRefusal(expected, name[1]);
            }
            try {
                resource.copyConfiguration(copy(kiosk, name[0]));
                fail("copy '" + name[0] + "'");
            } catch (BadRequestException expected) {
                assertRefusal(expected, name[1]);
            }
        }
        assertEquals(0, DB.scalar("SELECT count(*) FROM configurations WHERE customerId = " + customer
                + " AND id <> " + kiosk));
        // 100 characters, as the column counts them, though an emoji is two Java chars.
        assertEquals(Response.ResponseStatus.OK, save(create(x99 + "\uD83D\uDE00")).getStatus());
    }

    /** The console shows a 400's message from the usual ERROR envelope. */
    private static void assertRefusal(BadRequestException e, String why) {
        Response body = (Response) e.getResponse().getEntity();
        assertEquals("ERROR " + why, body.getStatus() + " " + body.getMessage());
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
