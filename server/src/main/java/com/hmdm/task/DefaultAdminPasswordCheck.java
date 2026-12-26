/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.task;

import com.google.inject.Inject;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.User;
import com.hmdm.util.PasswordUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * <p>Warns in the server log while the account named {@code admin}, or {@code superadmin} (shared mode, which seeded it
 * with admin's password of the time), still has the password {@code admin}, seeded or not: the changelog leaves an
 * unseeded database's admin with no usable password, so an admin/admin left over from an older release or a hand edit
 * is the only match. To be run after the startup migration of MD5 passwords.</p>
 */
public class DefaultAdminPasswordCheck implements Runnable {

    private static final Logger logger = LoggerFactory.getLogger(DefaultAdminPasswordCheck.class);

    private static final String[] DEFAULT_LOGINS = {"admin", "superadmin"};
    /** MD5("admin"), as the clients send it. */
    private static final String DEFAULT_PASSWORD_MD5 = "21232F297A57A5A743894A0E4A801FC3";

    private final UnsecureDAO unsecureDAO;

    @Inject
    public DefaultAdminPasswordCheck(UnsecureDAO unsecureDAO) {
        this.unsecureDAO = unsecureDAO;
    }

    @Override
    public void run() {
        for (String login : DEFAULT_LOGINS) {
            User account = unsecureDAO.findByLogin(login);
            // Compares only: this check never upgrades the stored hash
            if (account != null && PasswordUtil.passwordMatch(DEFAULT_PASSWORD_MD5, account.getPassword())) {
                logger.warn("The account '{}' still has the default password 'admin'. Sign in and change it now: "
                        + "anyone who can reach this server can sign in with it.", login);
            }
        }
    }
}
