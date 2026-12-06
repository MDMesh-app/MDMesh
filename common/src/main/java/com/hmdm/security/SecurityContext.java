/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.security;

import com.hmdm.persistence.domain.User;

import java.util.Optional;

/**
 * <p>A security context set for the current request processing thread.</p>
 *
 * @author isv
 */
public class SecurityContext {

    /**
     * <p>A thread-local context.</p>
     */
    private static ThreadLocal<SecurityContext> ctx = new ThreadLocal<>();

    /**
     * <p>A reference to current user associated with request being processed.</p>
     */
    private final User currentUser;

    /**
     * <p>A reference to current user associated with request being processed.</p>
     */
    private final Integer customerId;

    /** Whether this request gave the current user's password; a context lasts for one request. */
    private boolean currentPasswordConfirmed;
    /** Whether this request's super-admin is allowed to cross customer boundaries (trusted-family only). */
    private boolean crossCustomerSuperAdminAccess = true;
    private Boolean resourceDeletionAllowed;

    public void setResourceDeletionAllowed(boolean allowed) {
        resourceDeletionAllowed = allowed;
    }

    public boolean isResourceDeletionAllowed() {
        return !Boolean.FALSE.equals(resourceDeletionAllowed);
    }

    public Boolean getResourceDeletionAllowed() {
        return resourceDeletionAllowed;
    }

    /** The account that signed in as {@link #currentUser}, or null. Package-private: the row carries its secrets. */
    private User signedInBy;

    /**
     * <p>Constructs new <code>SecurityContext</code> instance.</p>
     */
    private SecurityContext(User currentUser) {
        this.currentUser = currentUser;
        this.customerId = currentUser.getCustomerId();
    }

    /**
     * <p>Constructs new <code>SecurityContext</code> instance.</p>
     */
    private SecurityContext(Integer customerId) {
        this.currentUser = null;
        this.customerId = customerId;
    }

    /**
     * <p>Initializes the context at the start of processing the incoming request.</p>
     *
     * @param currentUser a reference to current user associated with request being processed.
     */
    public static void init(User currentUser) {
        ctx.set(new SecurityContext(currentUser));
    }

    /**
     * <p>Initializes the context at the start of processing the incoming request.</p>
     *
     * @param customerId a reference to current user associated with request being processed.
     */
    public static void init(Integer customerId) {
        ctx.set(new SecurityContext(customerId));
    }

    /** As {@link #init(User)}, in a session where {@code signedInBy} signed in as {@code currentUser} (or null). */
    public static void init(User currentUser, User signedInBy) {
        SecurityContext c = new SecurityContext(currentUser);
        c.signedInBy = signedInBy;
        ctx.set(c);
    }

    public static SecurityContext get() {
        return ctx.get();
    }

    /**
     * <p>Releases the context after finishing processing the incoming request.</p>
     */
    public static void release() {
        ctx.remove();
    }

    /**
     * <p>Gets the current user associated with processed request.</p>
     *
     * @return an optional reference to current user.
     */
    public Optional<User> getCurrentUser() {
        return Optional.ofNullable(this.currentUser);
    }

    /** Records that this request gave the current user's password, and that it was right. */
    public void confirmCurrentPassword() {
        this.currentPasswordConfirmed = true;
    }

    /** True when this request gave the current user's password ({@link #confirmCurrentPassword}). */
    public boolean isCurrentPasswordConfirmed() {
        return this.currentPasswordConfirmed;
    }

    /** The account that signed in as the current user, or null ({@link Actor} reads it). */
    User getSignedInBy() {
        return this.signedInBy;
    }

    /**
     * <p>Gets the user name for logging purposes</p>
     */
    public String getCurrentUserName() {
        return getCurrentUser()
                .map(u -> u.getLogin())
                .orElse("null");
    }

    /**
     * <p>Gets the current customer ID associated with processed request.</p>
     *
     * @return an optional reference to current customer ID.
     */
    public Optional<Integer> getCurrentCustomerId() {
        return Optional.ofNullable(this.customerId);
    }

    /**
     * <p>Checks if current user is granted a Super Admin role.</p>
     *
     * @return <code>true</code> if current user is granted SUPER ADMIN role; <code>false</code> otherwise.
     */
    public boolean isSuperAdmin() {
        return getCurrentUser().map(u -> u.getUserRole().isSuperAdmin()).orElse(false);
    }

    /** Applies the Shared operating-profile boundary after authentication has loaded the authoritative user. */
    public void setCrossCustomerSuperAdminAccess(boolean allowed) {
        this.crossCustomerSuperAdminAccess = allowed;
    }

    /** Set by the authenticated request's Shared profile boundary. */
    public boolean isServiceProviderOperator() {
        return isSuperAdmin() && !crossCustomerSuperAdminAccess;
    }

    /** Customer-data access, centrally profile-aware. Role administration remains governed by {@link #isSuperAdmin()}. */
    public boolean canAccessCustomer(int targetCustomerId) {
        return getCurrentUser().map(u -> u.getCustomerId() == targetCustomerId ||
                (u.isSuperAdmin() && crossCustomerSuperAdminAccess)).orElse(false);
    }

    /** True when the current user may reach every device of the customer (super-admin, or not limited to groups). */
    public boolean canReachAllDevices() {
        return getCurrentUser().map(u -> u.isSuperAdmin() || u.isAllDevicesAvailable()).orElse(false);
    }

    /**
     * <p>Checks if current user is granted specified permission.</p>
     *
     * @param permission a permission to check for granting.
     * @return <code>true</code> if current user is granted a specified permission; <code>false</code> otherwise.
     */
    public boolean hasPermission(String permission) {
        return isSuperAdmin() ||
                getCurrentUser()
                        .map(u -> u.getUserRole()
                                .getPermissions()
                                .stream()
                                .anyMatch(p -> p.getName().equalsIgnoreCase(permission))
                        ).orElse(false);
    }
}
