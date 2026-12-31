// Derived from Headwind MDM (Apache-2.0); modified by the MDMesh contributors.
package com.hmdm.auth;

import com.hmdm.persistence.domain.User;

public interface HmdmAuthInterface {
    User findUser(String login);
    boolean authenticate(User user, String password);

    /**
     * Authenticates {@code user} using the wire {@code authVersion} (null/1: legacy MD5 hex; 2: raw password).
     * Implementations that do not override this method receive {@code password} as-is via
     * {@link #authenticate(User, String)}.
     */
    default boolean authenticate(User user, String password, Integer authVersion) {
        return authenticate(user, password);
    }
}
