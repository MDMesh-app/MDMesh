/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.inject.Guice;
import com.google.inject.Inject;
import com.google.inject.Injector;
import com.google.inject.name.Names;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.AgentEnrollmentTokenDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentEnrollmentToken;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceLocation;
import com.hmdm.persistence.mapper.AgentCommandMapper;
import com.hmdm.persistence.mapper.AgentDeviceMapper;
import com.hmdm.persistence.mapper.AgentEnrollmentTokenMapper;
import com.hmdm.persistence.mapper.DeviceEventMapper;
import com.hmdm.persistence.mapper.DeviceStateMapper;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.agent.AgentCapabilities;
import com.hmdm.rest.json.agent.AgentCheckInRequest;
import com.hmdm.rest.json.agent.AgentCheckInResponse;
import com.hmdm.rest.json.agent.AgentCommandResult;
import com.hmdm.rest.json.agent.AgentDeviceState;
import com.hmdm.rest.json.agent.AgentTelemetryEvent;
import com.hmdm.rest.resource.support.AppReconciler;
import com.hmdm.rest.resource.support.ConfigReconciler;
import com.hmdm.rest.resource.support.InstallHashes;
import com.hmdm.rest.resource.support.KioskLockoutAlert;
import com.hmdm.security.Actor;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.PgDatabase;
import com.hmdm.util.CryptoUtil;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import org.junit.AfterClass;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.guice.MyBatisModule;
import org.mybatis.guice.datasource.builtin.PooledDataSourceProvider;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * A check-in's events and state against a real PostgreSQL, on the schema the Liquibase changelog makes, through
 * mybatis-guice as the server builds it: the batch's transaction, its rollback, the row-by-row fallback and the column
 * lengths are PostgreSQL's own. Three hooks are added: device_event refuses a detail of {@code refuse-me} (a CHECK
 * constraint, SQL state 23514) and fails a detail of {@code blip} as a deadlock would (40P01, not the data's fault),
 * and device_state fails with the SQL state a check-in gives as its power mode.
 * Skipped without MDMESH_TEST_PG_URL; fails without it when MDMESH_TEST_PG_REQUIRED is set (CI).
 */
public class AgentEventIngestPgTest {

    private static final String URL = System.getenv("MDMESH_TEST_PG_URL");
    private static final String USER = System.getenv("MDMESH_TEST_PG_USER");
    private static final String PASSWORD = System.getenv("MDMESH_TEST_PG_PASSWORD");

    private static String schema;
    private static AgentResource resource;
    private static Injector injector;

    @BeforeClass
    public static void setUpClass() throws Exception {
        boolean configured = URL != null && !URL.isEmpty();
        if (!configured && "true".equals(System.getenv("MDMESH_TEST_PG_REQUIRED"))) {
            fail("MDMESH_TEST_PG_REQUIRED is set but MDMESH_TEST_PG_URL is not: CI must run this test, not skip it");
        }
        Assume.assumeTrue("set MDMESH_TEST_PG_URL to run against PostgreSQL", configured);
        schema = "events_it_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        sql("CREATE SCHEMA " + schema);
        String url = URL + (URL.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        try (Connection c = DriverManager.getConnection(url, user(), password())) {
            Database db = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c));
            new Liquibase("liquibase/db.changelog.xml", new ClassLoaderResourceAccessor(), db).update("common,private");
        }
        // The device the check-ins come from: its history rows reference devices(number).
        sql("INSERT INTO " + schema + ".customers (name, filesDir, prefix) VALUES ('events-it', 'events-it', "
                        + "'events-it')",
                "INSERT INTO " + schema + ".configurations (name, customerId) SELECT 'events-it', id FROM " + schema
                        + ".customers WHERE name = 'events-it'",
                "INSERT INTO " + schema + ".devices (number, customerId, configurationId, lastUpdate, "
                        + "agentSecretHash) SELECT '" + AgentCheckInLimitsTest.DEVICE + "', customerId, id, 0, '"
                        + CryptoUtil.getSHA256String(AgentCheckInLimitsTest.SECRET) + "' FROM " + schema
                        + ".configurations WHERE name = 'events-it'");
        sql("ALTER TABLE " + schema + ".device_event ADD CONSTRAINT refuse_me "
                        + "CHECK (detail IS DISTINCT FROM 'refuse-me')",
                "CREATE FUNCTION " + schema + ".blip() RETURNS trigger AS $$ BEGIN "
                        + "IF NEW.detail = 'blip' THEN RAISE EXCEPTION 'blip' USING ERRCODE = '40P01'; END IF; "
                        + "RETURN NEW; END $$ LANGUAGE plpgsql",
                "CREATE TRIGGER blip BEFORE INSERT ON " + schema + ".device_event FOR EACH ROW EXECUTE PROCEDURE "
                        + schema + ".blip()",
                "CREATE FUNCTION " + schema + ".refuse_state() RETURNS trigger AS $$ BEGIN "
                        + "IF NEW.powerMode ~ '^[0-9A-Z]{5}$' THEN RAISE EXCEPTION 'refused' "
                        + "USING ERRCODE = NEW.powerMode; END IF; RETURN NEW; END $$ LANGUAGE plpgsql",
                "CREATE TRIGGER refuse_state BEFORE INSERT ON " + schema + ".device_state FOR EACH ROW EXECUTE "
                        + "PROCEDURE " + schema + ".refuse_state()");

        Properties props = new Properties();
        props.setProperty("JDBC.driver", "org.postgresql.Driver");
        props.setProperty("JDBC.url", url);
        props.setProperty("JDBC.username", user());
        props.setProperty("JDBC.password", password());
        injector = Guice.createInjector(new MyBatisModule() {
            @Override
            protected void initialize() {
                environmentId("test");
                Names.bindProperties(binder(), props);
                bindDataSourceProviderType(PooledDataSourceProvider.class);
                bindTransactionFactoryType(JdbcTransactionFactory.class);
                addMapperClass(AgentCommandMapper.class);
                addMapperClass(AgentDeviceMapper.class);
                addMapperClass(DeviceStateMapper.class);
                addMapperClass(DeviceEventMapper.class);
                addMapperClass(AgentEnrollmentTokenMapper.class);
            }
        });
        resource = new AgentResource(new AgentCheckInLimitsTest.FakeUnsecureDAO(), null,
                injector.getInstance(AgentCommandDAO.class),
                new AgentCheckInLimitsTest.NoopReconciler(), new AppReconciler(null, null, null, null),
                new AgentCheckInLimitsTest.NoopRequeuer(), new InstallHashes(null, null),
                new KioskLockoutAlert(null, null, null), null);
    }

    @Before
    public void emptyTables() throws Exception {
        sql("TRUNCATE " + schema + ".device_event, " + schema + ".device_state, " + schema + ".device_location, "
                        + schema + ".agentCommand",
                "UPDATE " + schema + ".devices SET lastUpdate = 0, agentCapabilities = NULL, "
                        + "capabilitiesUpdatedAt = NULL, scheduleRevokedAt = NULL");
    }

    @AfterClass
    public static void tearDownClass() throws Exception {
        if (schema != null) sql("DROP SCHEMA " + schema + " CASCADE");
    }

    private static String user() {
        return USER == null ? "postgres" : USER;
    }

    private static String password() {
        return PASSWORD == null ? "" : PASSWORD;
    }

    private static Connection connect() throws Exception {
        return DriverManager.getConnection(URL, user(), password());
    }

    private static void sql(String... statements) throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String st : statements) s.execute(st);
        }
    }

    /** The stored events' types, in insert order. */
    private List<String> stored() throws Exception {
        List<String> types = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT type FROM " + schema + ".device_event ORDER BY id")) {
            while (r.next()) types.add(r.getString(1));
        }
        return types;
    }

    private boolean kioskReturnRecorded() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT count(*) FROM " + schema + ".device_state WHERE kioskReturnGeneration IS NOT NULL")) {
            r.next();
            return r.getLong(1) == 1;
        }
    }

    private static AgentTelemetryEvent event(String type, String detail) {
        AgentTelemetryEvent e = new AgentTelemetryEvent();
        e.setType(type);
        e.setTs(1L);
        e.setDetail(detail);
        return e;
    }

    private Response checkin(String protocolVersion, AgentTelemetryEvent... events) {
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        req.setProtocolVersion(protocolVersion);
        req.setEvents(Arrays.asList(events));
        return checkin(req);
    }

    private static int eventsAccepted(Response r) {
        assertEquals(Response.ResponseStatus.OK, r.getStatus());
        return ((AgentCheckInResponse) r.getData()).getEventsAccepted();
    }

    @Test
    public void storesTheBatchWithItsKioskReturn() throws Exception {
        Response r = checkin("1.12", event("boot", null), event("kioskReturn", "x"), event("lowBattery", "12%"));
        assertEquals(3, eventsAccepted(r));
        assertEquals(Arrays.asList("boot", "kioskReturn", "lowBattery"), stored());
        assertTrue(kioskReturnRecorded());
    }

    @Test
    public void aRefusedRowIsSkippedAndCountedAndTheRestStoredOnce() throws Exception {
        Response r = checkin("1.12", event("boot", null), event("kioskReturn", "x"), event("lowBattery", "refuse-me"),
                event("connectivityChange", "wifi"));
        assertEquals(4, eventsAccepted(r));
        // The refused batch rolled back, so the fallback stores each of the others exactly once.
        assertEquals(Arrays.asList("boot", "kioskReturn", "connectivityChange"), stored());
        assertTrue(kioskReturnRecorded());
    }

    @Test
    public void aBlipInTheFallbackCountsTheEventsBeforeIt() throws Exception {
        Response r = checkin("1.12", event("boot", null), event("lowBattery", "refuse-me"), event("kioskReturn", "x"),
                event("connectivityChange", "blip"), event("boot", "after"));
        // boot stored, lowBattery refused, kioskReturn stored; the blip stops there: the agent resends from it.
        assertEquals(3, eventsAccepted(r));
        assertEquals(Arrays.asList("boot", "kioskReturn"), stored());
    }

    @Test
    public void aBlipInTheBatchStoresNothingAndCountsNothing() throws Exception {
        Response r = checkin("1.12", event("boot", null), event("lowBattery", "blip"));
        assertEquals(0, eventsAccepted(r));
        assertEquals(Collections.emptyList(), stored());
    }

    @Test
    public void aBlipFailsTheCheckInOfAnOlderAgentAndStoresNothing() throws Exception {
        try {
            checkin(null, event("boot", null), event("lowBattery", "blip"));
            fail("an agent before 1.12 drops its whole batch on success: the check-in must fail");
        } catch (PersistenceException expected) {
            assertEquals(Collections.emptyList(), stored());
        }
    }

    @Test
    public void theBatchIsOneTransaction() throws Exception {
        // The kiosk-return evidence is refused after the batch's rows went in: they must go with it, or the fallback
        // stores them a second time.
        sql("ALTER TABLE " + schema + ".device_state ADD CONSTRAINT no_kiosk_return "
                + "CHECK (kioskReturnGeneration IS NULL)");
        try {
            Response r = checkin("1.12", event("boot", null), event("kioskReturn", "x"), event("lowBattery", "12%"));
            assertEquals(3, eventsAccepted(r));
            // The kioskReturn and its evidence are refused together (recordKioskReturn's own transaction).
            assertEquals(Arrays.asList("boot", "lowBattery"), stored());
        } finally {
            sql("ALTER TABLE " + schema + ".device_state DROP CONSTRAINT no_kiosk_return");
        }
    }

    /** The device-sent state strings AgentResource has a storage rule for (storable, validRevision). */
    private static final Set<String> STATE_STRINGS_WITH_A_RULE = new HashSet<>(
            Arrays.asList("androidRelease", "agentVersion", "powerMode", "appliedConfigRevision"));

    /** The device_state column's length, as the changelog left it. */
    private static int columnLength(String column) throws Exception {
        try (Connection c = connect(); PreparedStatement s = c.prepareStatement("SELECT character_maximum_length "
                + "FROM information_schema.columns WHERE table_schema = ? AND table_name = 'device_state' "
                + "AND column_name = ?")) {
            s.setString(1, schema);
            s.setString(2, column.toLowerCase(Locale.ROOT));
            try (ResultSet r = s.executeQuery()) {
                assertTrue("device_state has no column " + column, r.next());
                int length = r.getInt(1);
                assertFalse(column + " is not a VARCHAR(n)", r.wasNull());
                return length;
            }
        }
    }

    /**
     * Checks in with only {@code field} of the state set to {@code value}; returns what device_state holds. From an
     * empty table: the upsert keeps an earlier revision when a check-in reports none it can store.
     */
    private static String storedState(Field field, String value) throws Exception {
        sql("TRUNCATE " + schema + ".device_state");
        AgentDeviceState state = new AgentDeviceState();
        field.setAccessible(true);
        field.set(state, value);
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        req.setState(state);
        Response r = checkin(req);
        assertEquals(field.getName(), Response.ResponseStatus.OK, r.getStatus());
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT " + field.getName() + " FROM " + schema + ".device_state")) {
            assertTrue(rs.next());
            return rs.getString(1);
        }
    }

    @Test
    public void aSnapshotJsonbCannotHoldIsStoredWholeAndItsImeisSearchable() throws Exception {
        // NUL bytes in telemetry keys/values are stripped before storage; other JSONB-incompatible values
        // (such as huge scientific numbers) are stored whole, and in every case the snapshot and its IMEIs persist.
        JsonNodeFactory nodes = JsonNodeFactory.instance;
        List<String> expectedImeis = Arrays.asList("359881234567890", "359889876543210");

        ObjectNode nulValue = nodes.objectNode().put("ssid", "a\0b");
        nulValue.putObject("identity").putArray("imei").add("359881234567890").add("359889876543210");
        assertEquals("{\"ssid\":\"ab\",\"identity\":{\"imei\":[\"359881234567890\",\"359889876543210\"]}}",
                storedTelemetry(nulValue));
        assertEquals(expectedImeis, storedImeis());

        ObjectNode nulKey = nodes.objectNode().put("bad\0key", "model");
        nulKey.putObject("identity").putArray("imei").add("359881234567890").add("359889876543210");
        assertEquals("{\"badkey\":\"model\",\"identity\":{\"imei\":[\"359881234567890\",\"359889876543210\"]}}",
                storedTelemetry(nulKey));
        assertEquals(expectedImeis, storedImeis());

        ObjectNode hugeNumber = nodes.objectNode().put("value", new BigDecimal("1e1000000"));
        hugeNumber.putObject("identity").putArray("imei").add("359881234567890").add("359889876543210");
        assertEquals(hugeNumber.toString(), storedTelemetry(hugeNumber));
        assertEquals(expectedImeis, storedImeis());
    }

    @Test
    public void clampedRepeatedLocationFixIsDeduplicatedInBreadcrumbTrail() throws Exception {
        AtomicLong nowMs = new AtomicLong(1_700_000_000_000L);
        AgentResource timed = resourceAt(nowMs);

        long futureTs = nowMs.get() + 3_600_000L;
        ObjectMapper mapper = new ObjectMapper();

        // First clamped fix is recorded.
        checkInLocation(timed, mapper.readTree(
                "{\"dynamic\":{\"location\":{\"lat\":52.1,\"lon\":4.3,\"accuracyM\":12.5,\"provider\":\"fused\",\"capturedAt\":" + futureTs + "}}}"));
        assertEquals(1, locationCount());

        // Same cached fix repeated 5 seconds later while clock is still skewed is deduplicated.
        nowMs.addAndGet(5_000L);
        checkInLocation(timed, mapper.readTree(
                "{\"dynamic\":{\"location\":{\"lat\":52.1,\"lon\":4.3,\"accuracyM\":12.5,\"provider\":\"fused\",\"capturedAt\":" + futureTs + "}}}"));
        assertEquals(1, locationCount());

        // A moved fix (even still clamped, and with null accuracy/provider) is recorded, then deduplicated on repeat.
        nowMs.addAndGet(5_000L);
        checkInLocation(timed, mapper.readTree(
                "{\"dynamic\":{\"location\":{\"lat\":52.2,\"lon\":4.4,\"capturedAt\":" + futureTs + "}}}"));
        assertEquals(2, locationCount());
        nowMs.addAndGet(5_000L);
        checkInLocation(timed, mapper.readTree(
                "{\"dynamic\":{\"location\":{\"lat\":52.2,\"lon\":4.4,\"capturedAt\":" + futureTs + "}}}"));
        assertEquals(2, locationCount());

        // Once the device reports a valid newer capturedAt at the same coordinates, normal collection resumes.
        nowMs.addAndGet(5_000L);
        checkInLocation(timed, mapper.readTree(
                "{\"dynamic\":{\"location\":{\"lat\":52.2,\"lon\":4.4,\"capturedAt\":" + nowMs.get() + "}}}"));
        assertEquals(3, locationCount());
    }

    /** The resource of a server whose clock shows {@code nowMs}. */
    private static AgentResource resourceAt(AtomicLong nowMs) {
        return resourceAt(nowMs, injector.getInstance(AgentCommandDAO.class));
    }

    private static AgentResource resourceAt(AtomicLong nowMs, AgentCommandDAO commandDAO) {
        Clock testClock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(nowMs.get()); }
        };
        return new AgentResource(new AgentCheckInLimitsTest.FakeUnsecureDAO(), null,
                commandDAO,
                new AgentCheckInLimitsTest.NoopReconciler(), new AppReconciler(null, null, null, null),
                new AgentCheckInLimitsTest.NoopRequeuer(), new InstallHashes(null, null),
                new KioskLockoutAlert(null, null, null), null, testClock);
    }

    /** A check-in's telemetry with a fix the phone stamped {@code capturedAt}. */
    private static JsonNode fix(double lat, long capturedAt) throws Exception {
        return new ObjectMapper().readTree("{\"dynamic\":{\"location\":{\"lat\":" + lat
                + ",\"lon\":4.3,\"capturedAt\":" + capturedAt + "}}}");
    }

    private static void checkInReport(AgentResource target, int battery, String agentVersion, String capability,
                                      JsonNode telemetry) {
        AgentDeviceState state = new AgentDeviceState();
        state.setBattery(battery);
        state.setAgentVersion(agentVersion);
        ObjectNode capabilities = JsonNodeFactory.instance.objectNode();
        capabilities.putArray("device").add(capability);
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        req.setState(state);
        req.setCapabilities(new AgentCapabilities(capabilities));
        req.setTelemetry(telemetry);
        assertEquals(Response.ResponseStatus.OK,
                target.checkin("Bearer " + AgentCheckInLimitsTest.SECRET, null, req).getStatus());
    }

    /** What the console and a rollout read of the device: battery, agent version, capabilities, newest fix. */
    private static String report() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT s.battery || ' ' || s.agentVersion || ' ' || d.agentCapabilities || ' ' || (SELECT lat FROM "
                        + schema + ".device_location ORDER BY capturedAt DESC LIMIT 1) FROM " + schema
                        + ".device_state s JOIN " + schema + ".devices d ON d.number = s.deviceNumber")) {
            assertTrue(rs.next());
            return rs.getString(1);
        }
    }

    /**
     * The server's clock ran two hours ahead and was corrected, while the phone's was right all along: the phone's next
     * report counts at once, with its fix, which is a little older than the check-in that brings it.
     */
    @Test
    public void reportsCountAgainAtOnceAfterTheServersClockWasCorrected() throws Exception {
        long real = System.currentTimeMillis();
        AtomicLong nowMs = new AtomicLong(real + 2 * 3_600_000L);
        AgentResource timed = resourceAt(nowMs);
        checkInReport(timed, 80, "0.6.5", "lock", fix(52.1, real - 10_000));
        assertEquals("80 0.6.5 {\"device\":[\"lock\"]} 52.1", report());

        nowMs.set(real);
        checkInReport(timed, 15, "0.7.0", "reboot", fix(52.2, real - 5_000));
        assertEquals("15 0.7.0 {\"device\":[\"reboot\"]} 52.2", report());
        nowMs.set(real + 1_000);
        checkInReport(timed, 14, "0.7.0", "lock", fix(52.3, real));
        assertEquals("14 0.7.0 {\"device\":[\"lock\"]} 52.3", report());

        // The order of the reports after that is kept: one that was held up still doesn't replace a newer one.
        nowMs.set(real - 30_000);
        checkInReport(timed, 99, "0.6.5", "reboot", fix(52.4, real + 500));
        assertEquals("14 0.7.0 {\"device\":[\"lock\"]} 52.3", report());
        assertEquals("every fix keeps the phone's time", (real - 10_000) + " " + (real - 5_000) + " " + real, trail());
    }

    /**
     * The phone stamps its fixes, so the server never changes their times. Its own clock can be the wrong one: here it
     * runs 12 minutes behind, and two right fixes look like the future's.
     */
    @Test
    public void aClockThatRunsBehindLeavesTheTrailAlone() throws Exception {
        long behind = System.currentTimeMillis();
        storeFix(52.1, behind + 480_000);
        storeFix(52.2, behind + 600_000);
        checkInReport(resourceAt(new AtomicLong(behind)), 80, "0.7.0", "lock", fix(52.3, behind - 5_000));
        assertEquals((behind + 480_000) + " " + (behind + 600_000), trail());
        assertEquals("80 0.7.0 {\"device\":[\"lock\"]} 52.2", report());
    }

    /**
     * A check-in from before the correction is held up while it stores its fix, and the first one after it arrives:
     * they take turns, so neither's state or fix is lost.
     */
    @Test(timeout = 60_000)
    public void checkInsStoreTheirStateAndFixInTurns() throws Exception {
        long real = System.currentTimeMillis();
        AgentResource corrected = resourceAt(new AtomicLong(real));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection watcher = connect()) {
            AtomicReference<Future<?>> second = new AtomicReference<>();
            HeldUpDAO heldUp = injector.getInstance(HeldUpDAO.class);
            heldUp.beforeLocation = () -> {
                second.set(pool.submit(() -> {
                    checkInReport(corrected, 15, "0.7.0", "reboot", fix(52.2, real - 5_000));
                    return null;
                }));
                PgDatabase.awaitLockWaits(watcher, 1, second.get());
                return null;
            };
            checkInReport(resourceAt(new AtomicLong(real + 2 * 3_600_000L), heldUp), 80, "0.6.5", "lock",
                    fix(52.1, real - 10_000));
            second.get().get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals("15 0.7.0 {\"device\":[\"reboot\"]} 52.2", report());
        assertEquals((real - 10_000) + " " + (real - 5_000), trail());
    }

    /**
     * A refused state's fix is stored on its own, here while another check-in has stored the same one and not committed
     * yet: it waits for that check-in and finds the fix there.
     */
    @Test(timeout = 60_000)
    public void aRefusedStatesFixIsNotStoredTwice() throws Exception {
        long real = System.currentTimeMillis();
        JsonNode sameFix = fix(52.1, real - 5_000);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection watcher = connect()) {
            CountDownLatch stored = new CountDownLatch(1);
            CompletableFuture<Void> refusedDone = new CompletableFuture<>();
            HeldUpDAO uncommitted = injector.getInstance(HeldUpDAO.class);
            uncommitted.afterLocation = () -> {
                stored.countDown();
                PgDatabase.awaitLockWaits(watcher, 1, refusedDone);
                return null;
            };
            AtomicReference<Future<?>> valid = new AtomicReference<>();
            // The refused state never gets to its fix, so this runs when the fix is stored on its own.
            HeldUpDAO refused = injector.getInstance(HeldUpDAO.class);
            refused.beforeLocation = () -> {
                valid.set(pool.submit(() -> {
                    checkInReport(resourceAt(new AtomicLong(real), uncommitted), 15, "0.7.0", "lock", sameFix);
                    return null;
                }));
                assertTrue(stored.await(10, TimeUnit.SECONDS));
                return null;
            };
            AgentCheckInRequest req = checkinWithState("22001", 12);
            req.setTelemetry(sameFix);
            try {
                assertEquals(Response.ResponseStatus.OK, resourceAt(new AtomicLong(real), refused)
                        .checkin("Bearer " + AgentCheckInLimitsTest.SECRET, null, req).getStatus());
            } finally {
                refusedDone.complete(null);
            }
            valid.get().get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals("15 0.7.0 {\"device\":[\"lock\"]} 52.1", report());
        assertEquals(String.valueOf(real - 5_000), trail());
    }

    /** Runs {@link #beforeLocation} before it stores a fix and {@link #afterLocation} after it. */
    static class HeldUpDAO extends AgentCommandDAO {
        private Callable<Void> beforeLocation = () -> null;
        private Callable<Void> afterLocation = () -> null;

        @Inject
        HeldUpDAO(AgentCommandMapper commands, AgentDeviceMapper devices, DeviceStateMapper states,
                  DeviceEventMapper events) {
            super(commands, devices, states, events);
        }

        @Override
        public void recordLocation(DeviceLocation location) {
            try {
                beforeLocation.call();
                super.recordLocation(location);
                afterLocation.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** A state the database refuses doesn't take the fix with it. */
    @Test
    public void aRefusedStateStillStoresItsFix() throws Exception {
        long real = System.currentTimeMillis();
        AgentCheckInRequest req = checkinWithState("22001", 12);
        req.setTelemetry(fix(52.1, real));
        assertEquals(Response.ResponseStatus.OK, checkin(req).getStatus());
        assertNull(value("battery", "device_state"));
        assertEquals("52.1", value("lat", "device_location"));
    }

    /** The times of the stored fixes, in the order they were stored. */
    private static String trail() throws Exception {
        return value("string_agg(capturedAt::text, ' ' ORDER BY id)", "device_location");
    }

    private static void storeFix(double lat, long capturedAt) throws Exception {
        sql("INSERT INTO " + schema + ".device_location (deviceNumber, lat, lon, capturedAt, recordedAt) VALUES ('"
                + AgentCheckInLimitsTest.DEVICE + "', " + lat + ", 4.3, " + capturedAt + ", 0)");
    }

    /** Within the tolerance a stored report that is ahead still counts as newer. */
    @Test
    public void aReportSecondsAheadOfTheClockStillOrdersTheNextOnes() throws Exception {
        long real = System.currentTimeMillis();
        AtomicLong nowMs = new AtomicLong(real + 30_000);
        AgentResource timed = resourceAt(nowMs);
        checkInReport(timed, 80, "0.7.0", "lock", fix(52.1, real));
        nowMs.set(real);
        checkInReport(timed, 15, "0.6.5", "reboot", fix(52.2, real - 1));
        assertEquals("80 0.7.0 {\"device\":[\"lock\"]} 52.1", report());
    }

    private static void checkInLocation(AgentResource target, JsonNode telemetry) {
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        req.setState(new AgentDeviceState());
        req.setTelemetry(telemetry);
        assertEquals(Response.ResponseStatus.OK,
                target.checkin("Bearer " + AgentCheckInLimitsTest.SECRET, null, req).getStatus());
    }

    private static int locationCount() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + schema + ".device_location")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    @Test
    public void eachCheckInReplacesTheReportedImeis() throws Exception {
        ObjectNode telemetry = JsonNodeFactory.instance.objectNode();
        telemetry.putObject("identity").putArray("imei").add("359881234567890");
        storedTelemetry(telemetry);
        assertEquals(Collections.singletonList("359881234567890"), storedImeis());
        telemetry.putObject("identity").putArray("imei").add("359889876543210");
        storedTelemetry(telemetry);
        assertEquals(Collections.singletonList("359889876543210"), storedImeis());
        storedTelemetry(JsonNodeFactory.instance.objectNode());
        assertNull(storedImeis());
    }

    /** The server stores no snapshot over its limit, but the IMEIs it names still reach the device search. */
    @Test
    public void anOversizedSnapshotStillStoresItsImeis() throws Exception {
        String before = storedTelemetry(JsonNodeFactory.instance.objectNode());
        assertNull(storedImeis());
        ObjectNode big = JsonNodeFactory.instance.objectNode();
        big.putObject("identity").putArray("imei").add("359881234567890");
        big.put("pad", new String(new char[300_000]).replace('\0', 'x'));
        assertEquals("the oversized snapshot isn't stored", before, storedTelemetry(big));
        assertEquals(Collections.singletonList("359881234567890"), storedImeis());
    }

    /** device_state.reportedImeis of the test device. */
    private static List<String> storedImeis() throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT reportedImeis FROM " + schema + ".device_state")) {
            assertTrue(rs.next());
            java.sql.Array imeis = rs.getArray(1);
            return imeis == null ? null : Arrays.asList((String[]) imeis.getArray());
        }
    }

    @Test
    public void compatibleTelemetryKeepsLiteralEscapesAndUnicode() throws Exception {
        ObjectNode telemetry = JsonNodeFactory.instance.objectNode();
        telemetry.put("literal", "\\u0000");
        telemetry.put("literal\\u0000key", "a\\b");
        telemetry.put("unicode", "ñ\ud83d\ude00\n");
        telemetry.putObject("identity").putArray("imei").add("359881234567890");
        assertEquals(telemetry, new ObjectMapper().readTree(storedTelemetry(telemetry)));
        // A check-in without telemetry keeps what the device last reported.
        assertEquals(telemetry, new ObjectMapper().readTree(storedTelemetry(null)));
    }

    private static String storedTelemetry(JsonNode telemetry) throws Exception {
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        AgentDeviceState state = new AgentDeviceState();
        state.setBattery(73);
        req.setState(state);
        req.setTelemetry(telemetry);
        assertEquals(Response.ResponseStatus.OK, checkin(req).getStatus());
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet rs = s.executeQuery(
                "SELECT battery, telemetry FROM " + schema + ".device_state")) {
            assertTrue(rs.next());
            assertEquals(73, rs.getInt("battery"));
            String stored = rs.getString("telemetry");
            assertFalse(rs.next());
            return stored;
        }
    }

    @Test
    public void everyStateStringFitsItsColumnOrIsIgnored() throws Exception {
        // A value the column can't hold would fail every check-in from the device. A new state field must get a rule
        // here and in AgentResource.
        for (Field f : AgentDeviceState.class.getDeclaredFields()) {
            if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())) continue;
            assertTrue("AgentDeviceState." + f.getName() + " has no storage rule",
                    STATE_STRINGS_WITH_A_RULE.contains(f.getName()));
            int max = columnLength(f.getName());
            // 'a' is a hex digit, so a full-length value is a well-formed revision too.
            String longest = new String(new char[max]).replace('\0', 'a');
            assertEquals(f.getName() + " fits its column", longest, storedState(f, longest));
            assertNull(f.getName() + " one too long", storedState(f, longest + "a"));
            assertNull(f.getName() + " with a NUL", storedState(f, "a\0a"));
        }
    }

    /** A check-in whose state makes device_state fail with {@code sqlState}; null stores it. */
    private static AgentCheckInRequest checkinWithState(String sqlState, int battery) {
        AgentDeviceState state = new AgentDeviceState();
        state.setBattery(battery);
        state.setAndroidRelease("16");
        state.setPowerMode(sqlState);
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        req.setProtocolVersion("1.12");
        req.setState(state);
        req.setEvents(Collections.singletonList(event("boot", null)));
        return req;
    }

    private static Response checkin(AgentCheckInRequest req) {
        return resource.checkin("Bearer " + AgentCheckInLimitsTest.SECRET, null, req);
    }

    private static void queueCommand() throws Exception {
        sql("INSERT INTO " + schema + ".agentCommand (deviceNumber, type, status, createdAt) VALUES ('"
                + AgentCheckInLimitsTest.DEVICE + "', 'device.lock', 'pending', " + System.currentTimeMillis() + ")");
    }

    /** {@code value} of the test device as text, the first row's. */
    private static String value(String value, String table) throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT (" + value + ")::text FROM " + schema + "." + table)) {
            return r.next() ? r.getString(1) : null;
        }
    }

    @Test
    public void aStateTheDatabaseRefusesIsSkippedAndTheCheckInGoesOn() throws Exception {
        for (String sqlState : Arrays.asList("22001", "22003", "22P05", "23514")) {
            emptyTables();
            checkin(checkinWithState(null, 73));
            sql("UPDATE " + schema + ".devices SET lastUpdate = 0");
            queueCommand();

            Response r = checkin(checkinWithState(sqlState, 12));

            assertEquals(sqlState, Response.ResponseStatus.OK, r.getStatus());
            assertEquals(sqlState, 1, ((AgentCheckInResponse) r.getData()).getCommands().size());
            assertEquals(sqlState, "delivered", value("status", "agentCommand"));
            assertEquals(sqlState, Arrays.asList("boot", "boot"), stored());
            assertEquals(sqlState + ": the last state it could store stays", "73", value("battery", "device_state"));
            assertEquals(sqlState + ": it took its commands, so it is online", "true",
                    value("lastUpdate > 0", "devices"));
        }
    }

    @Test
    public void aDatabaseErrorInTheStateWriteFailsTheCheckInAndDoesNotShowTheDeviceOnline() throws Exception {
        for (String sqlState : Arrays.asList("08006", "53200", "57014", "57P03", "40P01", "42703", "25P02")) {
            emptyTables();
            queueCommand();
            try {
                checkin(checkinWithState(sqlState, 12));
                fail(sqlState + " is not the state's fault: the check-in must fail");
            } catch (PersistenceException expected) {
                assertEquals(sqlState, "0", value("lastUpdate", "devices"));
                assertEquals(sqlState, "pending", value("status", "agentCommand"));
            }
        }
    }

    @Test
    public void aRefusedStateLeavesAConcurrentCheckInAlone() throws Exception {
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < 20; i++) {
                emptyTables();
                queueCommand();
                java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
                List<java.util.concurrent.Future<Response>> both = new ArrayList<>();
                for (String sqlState : new String[]{"22001", null}) {
                    both.add(pool.submit(() -> {
                        start.await();
                        return checkin(checkinWithState(sqlState, 73));
                    }));
                }
                int delivered = 0;
                for (java.util.concurrent.Future<Response> one : both) {
                    Response r = one.get(10, java.util.concurrent.TimeUnit.SECONDS);
                    assertEquals(Response.ResponseStatus.OK, r.getStatus());
                    delivered += ((AgentCheckInResponse) r.getData()).getCommands().size();
                }
                assertEquals("delivered once", 1, delivered);
                assertEquals("73", value("battery", "device_state"));
                assertEquals(Arrays.asList("boot", "boot"), stored());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void noStringADeviceSendsFailsItsCheckInOrCostsItItsState() throws Exception {
        // deviceId only looks the device up. Every other String of the request and its parts, as it comes: longer than
        // any column, or with the NUL PostgreSQL refuses. A refused state would be skipped, so its row must be there.
        String tooLong = new String(new char[AgentResource.MAX_RESULT_DETAIL_CHARS + 1]).replace('\0', 'a');
        for (Class<?> part : Arrays.asList(AgentCheckInRequest.class, AgentDeviceState.class, AgentCommandResult.class,
                AgentTelemetryEvent.class)) {
            for (Field f : part.getDeclaredFields()) {
                if (f.getType() != String.class || Modifier.isStatic(f.getModifiers())
                        || f.getName().equals("deviceId")) continue;
                for (String hostile : new String[]{tooLong, "a\0a", "a\ud800"}) {
                    emptyTables();
                    queueCommand();
                    AgentCheckInRequest req = checkinWithState(null, 73);
                    AgentCommandResult result = new AgentCommandResult();
                    result.setCommandId(value("id || '-' || createdAt", "agentCommand"));
                    result.setStatus("accepted");
                    req.setResults(Collections.singletonList(result));
                    f.setAccessible(true);
                    f.set(part == AgentCheckInRequest.class ? req : part == AgentDeviceState.class ? req.getState()
                            : part == AgentCommandResult.class ? result : req.getEvents().get(0), hostile);

                    String what = part.getSimpleName() + "." + f.getName();
                    assertEquals(what, Response.ResponseStatus.OK, checkin(req).getStatus());
                    assertEquals(what, "73", value("battery", "device_state"));
                }
            }
        }
    }

    @Test
    public void aCommandRecordsWhoSentItAndTheHistoryReadsItBack() throws Exception {
        queueCommand();                                     // as a server before 0.7.0 inserts it
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(AgentCheckInLimitsTest.DEVICE);
        cmd.setType("device.reboot");
        cmd.setStatus("pending");
        cmd.setCreatedAt(System.currentTimeMillis());
        SecurityContext.init(Fakes.user(5, 7), Fakes.superAdmin(1, 1));
        try {
            injector.getInstance(AgentCommandDAO.class).insert(cmd);
        } finally {
            SecurityContext.release();
        }
        List<AgentCommand> history = injector.getInstance(AgentCommandDAO.class)
                .listHistory(AgentCheckInLimitsTest.DEVICE, 0L, 10);
        assertEquals(2, history.size());
        assertEquals(new Actor("support", 1, "user1", "user5"), history.get(0).actor());
        assertEquals("not recorded", new Actor(null, null, null, null), history.get(1).actor());
    }

    /** A command inserted and claimed through the real DAO, as the console queues it and a check-in delivers it. */
    private static AgentCommand deliver(String type, boolean configured) {
        AgentCommandDAO dao = injector.getInstance(AgentCommandDAO.class);
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(AgentCheckInLimitsTest.DEVICE);
        cmd.setType(type);
        cmd.setStatus("pending");
        cmd.setCreatedAt(System.currentTimeMillis());
        cmd.setConfigured(configured);
        dao.insert(cmd);
        assertNotNull(dao.claimForDelivery(cmd, System.currentTimeMillis()));
        return cmd;
    }

    /** The device reports {@code cmd} done, as the check-in records it. */
    private static void done(AgentCommand cmd) {
        AgentCommandDAO dao = injector.getInstance(AgentCommandDAO.class);
        dao.markResultWithTime(AgentCheckInLimitsTest.DEVICE, cmd.getId(), "done", null, System.currentTimeMillis());
        dao.recordDone(AgentCheckInLimitsTest.DEVICE, cmd.getId());
    }

    private static String commandValue(String column, AgentCommand cmd) throws Exception {
        return value("SELECT " + column + " FROM " + schema + ".agentCommand WHERE id = " + cmd.getId(), "devices");
    }

    @Test
    public void eachKioskDeliveryStampsItsGenerationAndOnlyTheCurrentConfiguredReturnMarks() throws Exception {
        AgentCommand ring = deliver("device.ring", false);
        assertEquals("false", commandValue("configured", ring));
        assertNull("no generation for a command that doesn't change the kiosk",
                commandValue("deliveredKioskGeneration", ring));

        AgentCommand configured = deliver("kiosk.enter", true);
        AgentCommand exit = deliver("kiosk.exit", false);
        assertEquals("true", commandValue("configured", configured));
        assertEquals("1", commandValue("deliveredKioskGeneration", configured));
        assertEquals("2", commandValue("deliveredKioskGeneration", exit));
        assertEquals("2", value("kioskGeneration", "device_state"));

        done(configured);
        assertNull("an exit went out after it", value("kioskReturnGeneration", "device_state"));

        AgentCommand custom = deliver("kiosk.enter", false);
        done(custom);
        assertNull("a custom kiosk is not the configured one", value("kioskReturnGeneration", "device_state"));

        AgentCommand current = deliver("kiosk.enter", true);
        injector.getInstance(AgentCommandDAO.class).recordDone(AgentCheckInLimitsTest.DEVICE, current.getId());
        assertNull("not done yet", value("kioskReturnGeneration", "device_state"));
        done(current);
        assertEquals("4", value("kioskReturnGeneration", "device_state"));
        done(current);
        assertEquals("a done sent again marks it again", "4", value("kioskReturnGeneration", "device_state"));
    }

    @Test
    public void theClaimHandsOutThePayloadTheRowHoldsAndClaimsItOnce() throws Exception {
        AgentCommandDAO dao = injector.getInstance(AgentCommandDAO.class);
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(AgentCheckInLimitsTest.DEVICE);
        cmd.setType("config.apply");
        cmd.setPayload("{\"revision\":\"r1\"}");
        cmd.setStatus("pending");
        cmd.setCreatedAt(System.currentTimeMillis());
        dao.insert(cmd);
        // Brought up to date after a check-in read the row: the claim takes what the row holds now.
        assertTrue(dao.refreshPending(AgentCheckInLimitsTest.DEVICE, "config.apply", "{\"revision\":\"r2\"}"));

        AgentCommand claimed = dao.claimForDelivery(cmd, 5L);
        assertEquals("{\"revision\":\"r2\"}", claimed.getPayload());
        assertEquals("delivered", commandValue("status", cmd));
        assertEquals("5", commandValue("deliveredAt", cmd));
        assertNull("a command is claimed once", dao.claimForDelivery(cmd, 6L));
        assertEquals("5", commandValue("deliveredAt", cmd));
    }

    /**
     * A check-in refuses a command it read as pending (an install with no hash to give, a configured kiosk with no
     * kiosk to give). When another check-in delivers it meanwhile, the device has it: the refusal leaves it alone, and
     * the device's result counts. With nothing in between, the refusal ends it with the reason.
     */
    @Test
    public void aRefusalEndsOnlyACommandThatIsStillPending() throws Exception {
        for (String type : new String[]{"app.install", "kiosk.enter"}) {
            for (boolean deliveredMeanwhile : new boolean[]{false, true}) {
                emptyTables();
                String what = type + (deliveredMeanwhile ? ", delivered meanwhile" : "");
                AgentCommand cmd = new AgentCommand();
                cmd.setDeviceNumber(AgentCheckInLimitsTest.DEVICE);
                cmd.setType(type);
                cmd.setStatus("pending");
                cmd.setCreatedAt(System.currentTimeMillis());
                cmd.setConfigured("kiosk.enter".equals(type));
                injector.getInstance(AgentCommandDAO.class).insert(cmd);
                AgentCheckInRequest req = new AgentCheckInRequest();
                req.setDeviceId(AgentCheckInLimitsTest.DEVICE);

                Response r = refusing(cmd, deliveredMeanwhile).checkin("Bearer " + AgentCheckInLimitsTest.SECRET,
                        null, req);

                assertEquals(what, 0, ((AgentCheckInResponse) r.getData()).getCommands().size());
                if (!deliveredMeanwhile) {
                    assertEquals(what, "failed", commandValue("status", cmd));
                    assertEquals(what, "refused", commandValue("detail", cmd));
                    continue;
                }
                assertEquals(what, "delivered", commandValue("status", cmd));
                AgentCommandResult done = new AgentCommandResult();
                done.setCommandId(String.valueOf(cmd.getId()));
                done.setStatus("done");
                req.setResults(Collections.singletonList(done));
                checkin(req);
                assertEquals(what + ": the device's result counts", "done", commandValue("status", cmd));
            }
        }
    }

    /**
     * A check-in that refuses {@code cmd} with the reason "refused". With {@code deliveredMeanwhile}, another check-in
     * claims it after this one read its pending commands and before it refuses.
     */
    private static AgentResource refusing(AgentCommand cmd, boolean deliveredMeanwhile) {
        AgentCommandDAO dao = injector.getInstance(AgentCommandDAO.class);
        Runnable beforeRefusal = () -> {
            if (deliveredMeanwhile) assertNotNull(dao.claimForDelivery(cmd, System.currentTimeMillis()));
        };
        ConfigReconciler reconciler = new ConfigReconciler(null, null, Fakes.noExtensionPoints()) {
            @Override public boolean reconcile(Device d, Set<String> t, String rev, String agentVersion,
                                               String configAgentVersion, long now, long receivedAt) { return false; }
            @Override public String configuredKiosk(Device d) throws ConfiguredKioskUnavailable {
                beforeRefusal.run();
                throw new ConfiguredKioskUnavailable("refused");
            }
        };
        InstallHashes hashes = new InstallHashes(null, null) {
            @Override public String forDelivery(AgentCommand c, int customerId) {
                if (c.isConfigured()) return c.getPayload();
                beforeRefusal.run();
                throw new IllegalArgumentException("refused");
            }
        };
        return new AgentResource(new AgentCheckInLimitsTest.FakeUnsecureDAO(), null, dao, reconciler,
                new AppReconciler(null, null, null, null), new AgentCheckInLimitsTest.NoopRequeuer(), hashes,
                new KioskLockoutAlert(null, null, null), null);
    }

    /** One check-in with these results (each {@code <commandId>:<status>}); returns the ids of the commands it got. */
    private static List<String> checkinReporting(String... results) {
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        List<AgentCommandResult> list = new ArrayList<>();
        for (String r : results) {
            AgentCommandResult result = new AgentCommandResult();
            result.setCommandId(r.split(":")[0]);
            result.setStatus(r.split(":")[1]);
            list.add(result);
        }
        req.setResults(list);
        Response r = checkin(req);
        assertEquals(Response.ResponseStatus.OK, r.getStatus());
        assertEquals(results.length, (int) ((AgentCheckInResponse) r.getData()).getResultsAccepted());
        List<String> ids = new ArrayList<>();
        ((AgentCheckInResponse) r.getData()).getCommands().forEach(c -> ids.add(c.getCommandId()));
        return ids;
    }

    /** Leaves the database as restoring a dump from before the first command does: no rows, the row ids start again. */
    private static void restoreToBeforeTheFirstCommand() throws Exception {
        sql("TRUNCATE " + schema + ".agentCommand RESTART IDENTITY");
    }

    @Test
    public void aCommandAfterARestoreHasAnIdNoDeviceHasSeen() throws Exception {
        restoreToBeforeTheFirstCommand();
        command("device.lock", null, "pending", 60_000L);
        List<String> before = checkinReporting();
        restoreToBeforeTheFirstCommand();
        command("device.reboot", null, "pending", 0L);
        List<String> after = checkinReporting();

        assertEquals("the row id repeats", "1", value("id", "agentCommand"));
        assertEquals(1, before.size());
        assertEquals(1, after.size());
        assertNotEquals(before, after);
        assertEquals(value("id || '-' || createdAt", "agentCommand"), after.get(0));
        checkinReporting(after.get(0) + ":done");
        assertEquals("its own result closes it", "done", value("status", "agentCommand"));
    }

    @Test
    public void aResultFromBeforeARestoreLeavesTheNewCommandAlone() throws Exception {
        for (boolean serverBefore070 : new boolean[]{false, true}) {
            restoreToBeforeTheFirstCommand();
            command("device.lock", null, "pending", 60_000L);
            String old = serverBefore070 ? "1" : checkinReporting().get(0);
            restoreToBeforeTheFirstCommand();
            command("device.wipe", null, "pending", 0L);

            assertEquals("the new command still goes out: " + old, 1, checkinReporting(old + ":done").size());
            assertEquals(old, "delivered", value("status", "agentCommand"));
        }
    }

    @Test
    public void aResultWithTheBareIdOfAnOlderServerStillCloses() throws Exception {
        // Delivered before the update to 0.7.0, reported after it; one the server gave up on meanwhile counts too.
        for (String status : new String[]{"delivered", "expired"}) {
            emptyTables();
            command("app.install", null, status, 60_000L);
            assertEquals(status, Collections.emptyList(), checkinReporting(value("id", "agentCommand") + ":done"));
            assertEquals(status, "done", value("status", "agentCommand"));
        }
    }

    /** It ended before any check-in took it, so a bare id with its row id is another command's, from before a restore. */
    @Test
    public void aBareIdDoesNotCloseACommandThatExpiredWaiting() throws Exception {
        command("device.lock", null, "pending", 2L * 60L * 60L * 1000L);
        assertEquals("too old to go out", Collections.emptyList(), checkinReporting());
        assertEquals("expired", value("status", "agentCommand"));

        checkinReporting(value("id", "agentCommand") + ":done");
        assertEquals("expired", value("status", "agentCommand"));
    }

    /** As above, for an install a newer one replaced. */
    @Test
    public void aBareIdDoesNotCloseAnInstallThatWasReplacedWaiting() throws Exception {
        AgentCommand first = install(1);
        install(2);
        assertEquals("expired", commandValue("status", first));

        checkinReporting(first.getId() + ":done");
        assertEquals("expired", commandValue("status", first));
        assertEquals(AgentCommandDAO.SUPERSEDED_INSTALL, commandValue("detail", first));
    }

    /** Queues an install as the console does; the device doesn't report what it requires, so it stays pending. */
    private static AgentCommand install(int versionCode) {
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(AgentCheckInLimitsTest.DEVICE);
        cmd.setType("app.install");
        cmd.setRequiresCapability("app.install");
        cmd.setPayload("{\"packageName\":\"com.example.app\",\"versionCode\":" + versionCode + "}");
        cmd.setStatus("pending");
        cmd.setCreatedAt(System.currentTimeMillis());
        assertTrue(injector.getInstance(AgentCommandDAO.class).insertNewestInstall(cmd));
        return cmd;
    }

    /** A command row as the console queues it, {@code ageMillis} old; one not pending was delivered at once. */
    private static void command(String type, String requires, String status, long ageMillis) throws Exception {
        long at = System.currentTimeMillis() - ageMillis;
        sql("INSERT INTO " + schema + ".agentCommand (deviceNumber, type, requiresCapability, status, createdAt, "
                + "deliveredAt) VALUES ('" + AgentCheckInLimitsTest.DEVICE + "', '" + type + "', "
                + (requires == null ? "NULL" : "'" + requires + "'") + ", '" + status + "', " + at + ", "
                + ("pending".equals(status) ? "NULL" : at) + ")");
    }

    @Test
    public void aCommandThatExpiresWaitingForACapabilitySaysWhichOne() throws Exception {
        long old = 7L * 60L * 60L * 1000L;
        command("device.ring", "device.ring", "pending", old);
        command("device.lock", "device.lock", "pending", old);
        command("device.reboot", null, "pending", old);
        command("app.install", "app.install", "delivered", old);
        command("device.locate", "device.locate", "pending", 0L);
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(AgentCheckInLimitsTest.DEVICE);
        req.setProtocolVersion("1.12");
        req.setCapabilities(new AgentCapabilities(new ObjectMapper().readTree("{\"device\":[\"lock\"]}")));
        assertEquals(Response.ResponseStatus.OK, checkin(req).getStatus());

        assertEquals(Arrays.asList(
                "app.install expired null",
                "device.locate pending null",
                "device.lock expired null",
                "device.reboot expired null",
                "device.ring expired not delivered: the device's agent doesn't report device.ring"), commandRows());
    }

    private static List<String> commandRows() throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(
                "SELECT type, status, detail FROM " + schema + ".agentCommand ORDER BY type")) {
            while (r.next()) rows.add(r.getString(1) + " " + r.getString(2) + " " + r.getString(3));
        }
        return rows;
    }

    @Test
    public void theDatabaseRefusesAnOriginItDoesNotKnow() throws Exception {
        queueCommand();
        assertRefused("UPDATE " + schema + ".agentCommand SET origin = 'admin'");
        assertRefused("INSERT INTO " + schema + ".agentEnrollmentToken (token, customerId, origin) "
                + "SELECT 'unknown-origin', customerId, 'admin' FROM " + schema + ".devices");
    }

    private static void assertRefused(String statement) throws Exception {
        try {
            sql(statement);
            fail(statement);
        } catch (java.sql.SQLException e) {
            assertEquals(statement, "23514", e.getSQLState());
        }
    }

    @Test
    public void anEnrollmentTokenRecordsWhoMintedIt() throws Exception {
        AgentEnrollmentToken token = new AgentEnrollmentToken();
        token.setToken("who-minted-it");
        token.setCustomerId(Integer.parseInt(value("customerId", "devices")));
        token.setCreatedAt(1L);
        token.setMaxUses(1);
        SecurityContext.init(Fakes.user(5, 7));
        try {
            injector.getInstance(AgentEnrollmentTokenDAO.class).insert(token);
        } finally {
            SecurityContext.release();
        }
        assertEquals("user,5,user5,", value("concat_ws(',', origin, createdBy, createdByLogin, "
                + "coalesce(createdAs, ''))", "agentEnrollmentToken WHERE id = " + token.getId()));
    }
}
