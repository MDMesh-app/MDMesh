/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.persistence;

import com.hmdm.testsupport.PgDatabase;
import com.hmdm.util.CryptoUtil;
import com.hmdm.util.PasswordUtil;
import org.junit.Rule;
import org.junit.Test;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * The 26.12.17-users-default-admin-unset changeset: a database no installer has seeded has no admin that a password,
 * or a session or JWT of an earlier sign-in, opens, new or booted by an older release; a seeded install keeps its
 * password and sessions. Each test migrates a schema of its own.
 *
 * <p>Runs when MDMESH_TEST_PG_URL is set (see AgentEnrollmentTransactionTest for the docker one-liner); with
 * MDMESH_TEST_PG_REQUIRED it fails without one.</p>
 */
public class DefaultAdminChangesetTest {

    private static final String CHANGESET = "26.12.17-users-default-admin-unset";
    /** MD5("admin"), as the clients send it. */
    private static final String ADMIN_MD5 = CryptoUtil.getMD5String("admin");

    @Rule
    public final PgDatabase db = new PgDatabase("default_admin_it_");

    @Test
    public void aNewDatabaseHasNoAdminThatThePasswordAdminOpens() throws Exception {
        // The startup task stores every 32-character row as bcrypt of it, which made the changelog's MD5 a password
        assertEquals(0, db.scalar("SELECT count(*) FROM users WHERE LENGTH(password) = 32"));
        assertNoUserMatchesAdmin();
    }

    @Test
    public void anAdminAnOlderReleaseBootedLosesThePasswordAdminAndItsSignIns() throws Exception {
        // What a boot of 0.6.4 or older left on a database no installer seeded: admin/admin, no settings, no devices.
        // A sign-in stored an authToken, which every session and JWT it issued must match, and a reset link its token.
        db.sql("UPDATE users SET password = '" + PasswordUtil.getHashFromMd5(ADMIN_MD5) + "', authToken = 'signed-in',"
                        + " passwordResetToken = 'reset-link' WHERE login = 'admin'",
                "DELETE FROM databasechangelog WHERE id = '" + CHANGESET + "'");
        assertEquals("0/0", db.text("SELECT (SELECT count(*) FROM settings) || '/' || (SELECT count(*) FROM devices)"));
        assertTrue(PasswordUtil.passwordMatch(ADMIN_MD5, adminPassword()));

        db.migrate();

        assertNoUserMatchesAdmin();
        assertEquals(0, db.scalar("SELECT count(*) FROM users WHERE authToken IS NOT NULL"));
        assertEquals(0, db.scalar("SELECT count(*) FROM users WHERE passwordResetToken IS NOT NULL"));
    }

    /** A seeded install's account still storing the changelog's MD5, which the startup task would make admin/admin. */
    @Test
    public void aSeededInstallLosesTheChangelogsAdminPassword() throws Exception {
        db.sql("UPDATE users SET password = '21232f297a57a5a743894a0e4a801fc3' WHERE login = 'admin'",
                "INSERT INTO settings (customerId) VALUES (" + db.customer() + ")",
                "DELETE FROM databasechangelog WHERE id = '" + CHANGESET + "'");

        db.migrate();

        assertEquals("!unset", adminPassword());
    }

    /** A guard: passes without the changeset too, and fails if it reaches past databases no installer has seeded. */
    @Test
    public void aSeededInstallKeepsItsPassword() throws Exception {
        String chosen = PasswordUtil.getHashFromRaw("chosen at the first sign-in");
        db.sql("UPDATE users SET password = '" + chosen + "', authToken = 'signed-in' WHERE login = 'admin'",
                "INSERT INTO settings (customerId) VALUES (" + db.customer() + ")",
                "DELETE FROM databasechangelog WHERE id = '" + CHANGESET + "'");

        db.migrate();

        assertEquals(chosen, adminPassword());
        assertEquals("signed-in", db.text("SELECT authToken FROM users WHERE login = 'admin'"));
    }

    private String adminPassword() throws Exception {
        return db.text("SELECT password FROM users WHERE login = 'admin'");
    }

    private void assertNoUserMatchesAdmin() throws Exception {
        int users = 0;
        try (Connection c = db.connect(); Statement s = c.createStatement();
             ResultSet r = s.executeQuery("SELECT login, password FROM users")) {
            while (r.next()) {
                users++;
                for (String md5 : new String[]{ADMIN_MD5.toLowerCase(Locale.ROOT), ADMIN_MD5.toUpperCase(Locale.ROOT)}) {
                    assertFalse(r.getString(1) + " signs in with admin", PasswordUtil.passwordMatch(md5, r.getString(2)));
                }
            }
        }
        assertTrue("the changelog's admin is there", users > 0);
    }
}
