/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.security;

import com.hmdm.persistence.domain.User;
import lombok.Value;

/**
 * Who created a row (a command, an enrollment token): read from the request's {@link SecurityContext} where the
 * rows are inserted, so no caller can leave it out or set it.
 *
 * <ul>
 *     <li>{@code server}: no signed-in user (device check-ins, background work). All other fields are null.</li>
 *     <li>{@code user}: the person who signed in, and {@code as} the account they signed in as, if any. An API
 *     token's account counts as the person.</li>
 *     <li>{@code support}: as {@code user}, but the person signed in from another customer (a super-admin).</li>
 * </ul>
 *
 * The context is per thread: an insert moved to another thread comes out as {@code server}.
 */
@Value
public class Actor {
    public static final String SERVER = "server";
    public static final String USER = "user";
    public static final String SUPPORT = "support";

    String origin;
    Integer userId;
    String login;
    /** The login of the account the person signed in as, or null. */
    String as;

    /** Who is acting on this thread now. */
    public static Actor current() {
        SecurityContext ctx = SecurityContext.get();
        User acting = ctx == null ? null : ctx.getCurrentUser().orElse(null);
        if (acting == null) {
            return new Actor(SERVER, null, null, null);
        }
        User signer = ctx.getSignedInBy();
        if (signer == null) {
            return new Actor(USER, acting.getId(), acting.getLogin(), null);
        }
        String origin = signer.getCustomerId() != acting.getCustomerId() ? SUPPORT : USER;
        return new Actor(origin, signer.getId(), signer.getLogin(), acting.getLogin());
    }

    /** Whether the current user may see who created a row by login: holders of {@code settings}. */
    public static boolean loginsVisible() {
        SecurityContext ctx = SecurityContext.get();
        return ctx != null && ctx.hasPermission("settings");
    }
}
