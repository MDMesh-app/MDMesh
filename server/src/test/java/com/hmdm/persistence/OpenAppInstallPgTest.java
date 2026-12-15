/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.testsupport.PgDatabase;
import liquibase.Liquibase;
import liquibase.Scope;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.ClassLoaderResourceAccessor;
import liquibase.ui.ConsoleUIService;
import org.junit.ClassRule;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * At most one open (pending or delivered) app.install per device and app, on real PostgreSQL: the update ends the
 * duplicates an install already has, and every writer meets the index without an error. Runs when MDMESH_TEST_PG_URL
 * is set ({@link PgDatabase}).
 */
public class OpenAppInstallPgTest {

    private static final String CHANGESET = "26.12.14-agentCommand-one-open-app-install";
    private static final String INDEX = "SELECT count(*) FROM pg_indexes WHERE schemaname = current_schema()"
            + " AND indexname = 'agentcommand_one_open_app_install'";
    private static final String FROM_CHANGESET = "SELECT count(*) FROM databasechangelog WHERE orderexecuted >="
            + " (SELECT orderexecuted FROM databasechangelog WHERE id = '" + CHANGESET + "')";
    private static final int THREADS = 8;
    private static final int ROUNDS = 25;

    @ClassRule
    public static final PgDatabase DB = new PgDatabase("openinstall_it_");

    private static String install(String pkg, int version) {
        return "{\"packageName\":\"" + pkg + "\",\"url\":\"https://mdm.example.test/files/" + pkg + "-" + version
                + ".apk\",\"version\":\"" + version + "\"}";
    }

    @Test
    public void theUpdateEndsAllButTheNewestOpenInstallOfAnApp() throws Exception {
        int fromHere = DB.scalar(FROM_CHANGESET);
        assertTrue("the changeset ran", fromHere > 0);
        try (Connection c = DB.connect()) {
            new Liquibase("liquibase/db.changelog.xml", new ClassLoaderResourceAccessor(),
                    DatabaseFactory.getInstance().findCorrectDatabaseImplementation(new JdbcConnection(c)))
                    .rollback(fromHere, "common,private");
        }
        assertEquals(0, DB.scalar(INDEX));

        devices("oi-1", "oi-2");
        int oldest = row("oi-1", "app.install", install("com.example.pos", 1), "delivered");
        int older = row("oi-1", "app.install", install("com.example.pos", 2), "pending");
        int newest = row("oi-1", "app.install", install("com.example.pos", 3), "pending");
        int done = row("oi-1", "app.install", install("com.example.pos", 1), "done");
        int otherApp = row("oi-1", "app.install", install("com.example.maps", 1), "delivered");
        int otherDevice = row("oi-2", "app.install", install("com.example.pos", 1), "delivered");
        int configApply = row("oi-1", "config.apply", "{\"revision\":\"r1\"}", "pending");
        int notJson = row("oi-1", "app.install", "not json", "pending");
        int notJsonAgain = row("oi-1", "app.install", "not json", "pending");
        int nulChar = row("oi-1", "app.install", "{\"packageName\":\"\\u0000\"}", "pending");
        int nulCharAgain = row("oi-1", "app.install", "{\"packageName\":\"\\u0000\"}", "pending");
        int noPackage = row("oi-1", "app.install", "{\"url\":\"https://mdm.example.test/files/a.apk\"}", "pending");
        int noPackageAgain = row("oi-1", "app.install", "{\"url\":\"https://mdm.example.test/files/a.apk\"}", "pending");
        int number = row("oi-1", "app.install", "{\"packageName\":42}", "pending");
        int numberAgain = row("oi-1", "app.install", "{\"packageName\":42}", "pending");
        int blank = row("oi-1", "app.install", "{\"packageName\":\" \"}", "pending");
        int blankAgain = row("oi-1", "app.install", "{\"packageName\":\" \"}", "pending");
        // Longer than any Android package name, and too long for an index entry.
        String oversized = "{\"packageName\":\"" + randomText(5000) + "\"}";
        int tooLong = row("oi-1", "app.install", oversized, "pending");
        int tooLongAgain = row("oi-1", "app.install", oversized, "pending");

        // What the update says, on the console Liquibase writes to: the server's log.
        ByteArrayOutputStream said = new ByteArrayOutputStream();
        ConsoleUIService console = new ConsoleUIService();
        console.setOutputStream(new PrintStream(said, true, "UTF-8"));
        Scope.child(Scope.Attr.ui.name(), console, DB::migrate);

        assertEquals(1, DB.scalar(INDEX));
        for (int ended : new int[]{oldest, older}) {
            assertEquals("expired|superseded by a newer install of this app", status(ended));
            assertEquals(1, DB.scalar("SELECT count(*) FROM agentCommand WHERE completedAt > 0 AND id = " + ended));
        }
        assertEquals("pending|-", status(newest));
        assertEquals("done|-", status(done));
        assertEquals("delivered|-", status(otherApp));
        assertEquals("delivered|-", status(otherDevice));
        assertEquals("pending|-", status(configApply));
        // No package to key on (the agent refuses these): left as they were, and no reason to stop the update.
        for (int kept : new int[]{notJson, notJsonAgain, nulChar, nulCharAgain, noPackage, noPackageAgain, number,
                numberAgain, blank, blankAgain, tooLong, tooLongAgain}) {
            assertEquals("pending|-", status(kept));
        }
        assertTrue(said.toString("UTF-8"), said.toString("UTF-8").contains("MDMesh: 2 duplicate open app installs "
                + "ended as expired, superseded by a newer install of the same app on the same device"));

        try {
            row("oi-1", "app.install", install("com.example.pos", 4), "delivered");
            fail("the index refuses a second open install of the app");
        } catch (SQLException e) {
            assertEquals("23505", e.getSQLState());
        }
        row("oi-1", "app.install", install("com.example.pos", 4), "failed");   // not open: no limit
        row("oi-1", "app.install", "not json", "pending");                     // no package: no limit
        row("oi-1", "app.install", oversized, "pending");                      // no package Android allows: no limit
    }

    @Test
    public void aNewerInstallFromTheConsoleReplacesTheOpenOne() throws Exception {
        devices("oi-3");
        int open = row("oi-3", "app.install", install("com.example.pos", 1), "delivered");
        int otherApp = row("oi-3", "app.install", install("com.example.maps", 1), "pending");

        AgentCommandDAO commands = DB.get(AgentCommandDAO.class);
        AgentCommand newer = command("oi-3", install("com.example.pos", 2));
        assertTrue(commands.insertNewestInstall(newer));

        assertEquals("expired|superseded by a newer install of this app", status(open));
        assertEquals("pending|-", status(newer.getId()));
        assertEquals("pending|-", status(otherApp));

        // A check-in or a rollout waits for it instead.
        assertFalse(DB.get(RolloutDAO.class).insertIfNotInFlight(command("oi-3", install("com.example.pos", 3))));
        assertEquals(1, open("oi-3", "com.example.pos"));
    }

    @Test
    public void aConsoleInstallThatFailsToGoInLeavesTheOpenOneAsItWas() throws Exception {
        devices("oi-6");
        int open = row("oi-6", "app.install", install("com.example.pos", 1), "delivered");
        // The insert fails after the open install was ended: the two writes are one transaction, so neither stays.
        DB.sql("CREATE FUNCTION oi_refuse() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'refused'; END $$",
                "CREATE TRIGGER oi_refuse BEFORE INSERT ON agentCommand FOR EACH ROW EXECUTE FUNCTION oi_refuse()");
        try {
            DB.get(AgentCommandDAO.class).insertNewestInstall(command("oi-6", install("com.example.pos", 2)));
            fail("the insert went in");
        } catch (RuntimeException expected) {
            assertTrue(String.valueOf(expected), String.valueOf(expected).contains("refused"));
        } finally {
            DB.sql("DROP TRIGGER oi_refuse ON agentCommand", "DROP FUNCTION oi_refuse()");
        }
        assertEquals("delivered|-", status(open));
    }

    @Test
    public void aDeviceDeletedWhileAConsoleInstallReplacesItsOpenOneWaitsForIt() throws Exception {
        devices("oi-7");
        row("oi-7", "app.install", install("com.example.pos", 1), "delivered");
        // The install pauses between ending the open one and its insert, and the delete starts in that pause.
        DB.sql("CREATE FUNCTION oi_pause() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM pg_sleep(2); RETURN NEW; END $$",
                "CREATE TRIGGER oi_pause BEFORE INSERT ON agentCommand FOR EACH ROW EXECUTE FUNCTION oi_pause()");
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            AgentCommandDAO commands = DB.get(AgentCommandDAO.class);
            Future<Boolean> installed = pool.submit(() ->
                    commands.insertNewestInstall(command("oi-7", install("com.example.pos", 2))));
            long deadline = System.currentTimeMillis() + 10_000;
            while (DB.scalar("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database()"
                    + " AND wait_event = 'PgSleep'") == 0) {
                assertTrue("the install reached its pause", System.currentTimeMillis() < deadline);
                Thread.sleep(20);
            }
            DB.sql("DELETE FROM devices WHERE number = 'oi-7'");
            assertTrue(installed.get());
        } finally {
            pool.shutdownNow();
            DB.sql("DROP TRIGGER oi_pause ON agentCommand", "DROP FUNCTION oi_pause()");
        }
        assertEquals(0, DB.scalar("SELECT count(*) FROM agentCommand WHERE deviceNumber = 'oi-7'"));
    }

    @Test
    public void checkInsAndRolloutsAtTheSameMomentQueueOneInstall() throws Exception {
        devices("oi-4");
        RolloutDAO rollouts = DB.get(RolloutDAO.class);
        for (int round = 0; round < ROUNDS; round++) {
            int r = round;
            List<Boolean> queued = race(i -> rollouts.insertIfNotInFlight(command("oi-4", install("com.example.pos",
                    r * THREADS + i))));
            assertEquals("round " + round, 1, Collections.frequency(queued, true));
            assertEquals("round " + round, 1, open("oi-4", "com.example.pos"));
            DB.sql("UPDATE agentCommand SET status = 'done' WHERE deviceNumber = 'oi-4'");
        }
    }

    @Test
    public void installsFromTheConsoleAndCheckInsAtTheSameMomentLeaveOneOpen() throws Exception {
        devices("oi-5");
        AgentCommandDAO commands = DB.get(AgentCommandDAO.class);
        RolloutDAO rollouts = DB.get(RolloutDAO.class);
        row("oi-5", "app.install", install("com.example.pos", 0), "delivered");
        for (int round = 0; round < ROUNDS; round++) {
            int r = round;
            // Half from the console, half from check-ins: none fails, and one is open after.
            List<Boolean> queued = race(i -> {
                AgentCommand cmd = command("oi-5", install("com.example.pos", r * THREADS + i + 1));
                return i % 2 == 0 ? commands.insertNewestInstall(cmd) : rollouts.insertIfNotInFlight(cmd);
            });
            assertTrue("round " + round, queued.contains(true));
            assertEquals("round " + round, 1, open("oi-5", "com.example.pos"));
        }
    }

    private interface Writer {
        boolean write(int thread) throws Exception;
    }

    /** Runs {@code writer} on {@link #THREADS} threads let go at once: what each answered, any exception thrown. */
    private static List<Boolean> race(Writer writer) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Boolean>> answers = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                int thread = i;
                answers.add(pool.submit((Callable<Boolean>) () -> {
                    go.await();
                    return writer.write(thread);
                }));
            }
            go.countDown();
            List<Boolean> out = new ArrayList<>();
            for (Future<Boolean> answer : answers) out.add(answer.get());
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    /** Letters and digits at random: text that doesn't compress, as an index entry would try. */
    private static String randomText(int length) {
        Random random = new Random(7);
        String letters = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) text.append(letters.charAt(random.nextInt(letters.length())));
        return text.toString();
    }

    private static AgentCommand command(String device, String payload) {
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(device);
        cmd.setType("app.install");
        cmd.setPayload(payload);
        cmd.setStatus("pending");
        cmd.setCreatedAt(System.currentTimeMillis());
        return cmd;
    }

    private static void devices(String... numbers) throws SQLException {
        int customer = DB.customer();
        int configuration = DB.configuration(customer, "open-install");
        for (String number : numbers) {
            DB.sql("INSERT INTO devices (number, customerId, configurationId) VALUES ('" + number + "', " + customer
                    + ", " + configuration + ")");
        }
    }

    private static int row(String device, String type, String payload, String status) throws SQLException {
        try (Connection c = DB.connect(); PreparedStatement s = c.prepareStatement("INSERT INTO agentCommand "
                + "(deviceNumber, type, payload, status, createdAt) VALUES (?, ?, ?, ?, 1000) RETURNING id")) {
            s.setString(1, device);
            s.setString(2, type);
            s.setString(3, payload);
            s.setString(4, status);
            try (ResultSet r = s.executeQuery()) {
                r.next();
                return r.getInt(1);
            }
        }
    }

    /** status|detail, a missing detail as '-'. */
    private static String status(int id) throws SQLException {
        return DB.text("SELECT status || '|' || COALESCE(detail, '-') FROM agentCommand WHERE id = " + id);
    }

    private static int open(String device, String pkg) throws SQLException {
        return DB.scalar("SELECT count(*) FROM agentCommand WHERE deviceNumber = '" + device + "' AND type = "
                + "'app.install' AND status IN ('pending', 'delivered') AND payload LIKE '%\"" + pkg + "\"%'");
    }
}
