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

package com.hmdm.rest.resource;

import javax.inject.Inject;
import javax.inject.Singleton;

import com.hmdm.persistence.CommonDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.Settings;
import com.hmdm.util.InputValidation;
import com.hmdm.util.PasswordResetTokens;
import com.hmdm.util.PasswordUtil;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.ApiParam;
import io.swagger.annotations.Authorization;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.rest.json.CurrentPassword;
import com.hmdm.rest.json.Response;
import com.hmdm.security.ConsoleSession;
import com.hmdm.security.LoginThrottle;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import javax.ws.rs.Consumes;
import javax.ws.rs.DELETE;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

@Api(tags = {"User"}, authorizations = {@Authorization("Bearer Token")})
@Singleton
@Path("/private/users")
public class UserResource {

    private static final Logger logger = LoggerFactory.getLogger(UserResource.class);
    private static final String sessionCredentials = "credentials";

    private UserDAO userDAO;
    private CommonDAO settingsDAO;
    private UnsecureDAO unsecureDAO;
    private CurrentPasswordCheck currentPassword;

    /**
     * <p>A constructor required by Swagger.</p>
     */
    public UserResource() {
    }

    /**
     * <p>Constructs new <code>UserResource</code> instance. This implementation does nothing.</p>
     */
    @Inject
    public UserResource(UserDAO userDAO, CommonDAO settingsDAO, UnsecureDAO unsecureDAO, LoginThrottle loginThrottle) {
        this.userDAO = userDAO;
        this.settingsDAO = settingsDAO;
        this.unsecureDAO = unsecureDAO;
        this.currentPassword = new CurrentPasswordCheck(userDAO, unsecureDAO, loginThrottle);
    }

    /** Capabilities are computed by the server; the console never guesses the configured org-admin role ID. */
    @GET
    @Path("/management")
    @Produces(MediaType.APPLICATION_JSON)
    public Response management() {
        return SecurityContext.get().getCurrentUser().map(u -> {
            boolean admin = u.isSuperAdmin() || userDAO.isOrgAdmin(u);
            java.util.Map<String, Boolean> capabilities = new java.util.LinkedHashMap<>();
            capabilities.put("users", admin);
            capabilities.put("roles", u.isSuperAdmin() || (admin && unsecureDAO.isSingleCustomer()));
            return Response.OK(capabilities);
        }).orElse(Response.PERMISSION_DENIED());
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Get user details",
            notes = "Returns the details for the user account referenced by the specified ID.",
            response = User.class
    )
    @GET
    @Path("/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    // This method doesn't seem to be used by the front-end
    public Response getUserDetails(@PathParam("id") @ApiParam("User ID") int id) {
        return SecurityContext.get().getCurrentUser().map(u -> {
            if (u.getId() != id && !SecurityContext.get().hasPermission("settings")) {
            logger.error("Unauthorized attempt to access user details by user " +
                u.getLogin());
                return Response.PERMISSION_DENIED();
            }
            User userDetails;
            try {
                userDetails = u.getId() == id ? userDAO.getUserDetails(id) : userDAO.getManagedUser(id);
            } catch (SecurityException e) {
                logger.warn("Failed to get details of user {}: not allowed for {}", id, u.getLogin());
                return Response.PERMISSION_DENIED();
            }
            if (userDetails == null) {
                return Response.ERROR("error.user.not.found");
            }
            userDetails.setPassword(null);
            return Response.OK(userDetails);
        })
        .orElse(Response.PERMISSION_DENIED());
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Get current user details",
            notes = "Returns the details for the current user account",
            response = User.class
    )
    @GET
    @Path("/current")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response getCurrentUserDetails() {
        return SecurityContext.get().getCurrentUser().map(u -> {
            User userDetails = userDAO.getUserDetails(u.getId());
            userDetails.setPassword(null);
            userDetails.setDeploymentAdmin(unsecureDAO.mayManageDeployment(userDetails));

            return Response.OK(userDetails);
        }).orElse(Response.OK(null));
    }

    // =================================================================================================================
    @ApiOperation(
            value = "List all users",
            notes = "Gets the list of all existing user accounts",
            response = User.class,
            responseContainer = "List"
    )
    @GET
    @Path("/all")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response getUsers(@QueryParam("filter") String filter) {
        return SecurityContext.get().getCurrentUser()
                .map(currentUser -> {
                    if (!SecurityContext.get().hasPermission("settings")) {
                        logger.error("Unauthorized attempt to access user list by user " +
                                currentUser.getLogin());
                        return Response.PERMISSION_DENIED();
                    }
                    List<User> userDetails;
                    if (filter == null || filter.isEmpty()) {
                        userDetails = userDAO.findAllUsers();
                    } else {
                        userDetails = userDAO.findAllUsers("%" + filter + "%");
                    }
                    java.util.function.Predicate<User> manageable = userDAO.manageableAccounts();
                    userDetails.forEach(u -> {
                        u.setPassword(null);
                        u.setAuthToken(null);
                        u.setEditable(!u.getId().equals(currentUser.getId()) && manageable.test(u));
                    });
                    return Response.OK(userDetails);
                })
                .orElse(Response.PERMISSION_DENIED());
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Update password",
            notes = "Updates the password for current user",
            response = User.class
    )
    @PUT
    @Path("/current")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updatePassword(User user, @Context HttpServletRequest req) {
        return SecurityContext.get().getCurrentUser().map(u -> {
            if (!u.getId().equals(user.getId())) {
                logger.warn("Failed to update password: u.getId()=" + u.getId() + ", user.getId()=" + user.getId());
                return Response.PERMISSION_DENIED();
            }

            User dbUser = userDAO.findByLoginOrEmail(u.getLogin());
            Response response = updatePassword(dbUser, user, req);
            if (response.getStatus() == Response.ResponseStatus.OK) {
                keepThisSession(req, dbUser);
            }
            return response;

        }).orElse(Response.PERMISSION_DENIED());
    }

    /**
     * A password change gives the user a new authToken, which ends every session and JWT of the old password
     * (AuthFilter and JWTFilter compare it with the stored one). The session that made the change carries on: it is
     * moved to the new token and to a new id. A JWT caller signs in again.
     */
    private static void keepThisSession(HttpServletRequest req, User changed) {
        HttpSession session = req == null ? null : req.getSession(false);
        Object credentials = session == null ? null : session.getAttribute(sessionCredentials);
        if (credentials instanceof User && changed.getId().equals(((User) credentials).getId())) {
            ((User) credentials).setAuthToken(changed.getAuthToken());
            // null when the session ended meanwhile: nothing to keep, and no new session is started on purpose
            ConsoleSession.renew(req);
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Create or update user",
            notes = "Creates a new user account (if id is not provided) or update existing one otherwise. Creating an "
                    + "account, or changing another account's email or password, takes the caller's current password "
                    + "in oldPassword (MD5, in hex)."
    )
    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateUser(User user, @Context HttpServletRequest req) {
        return SecurityContext.get().getCurrentUser().map(u -> {
            if (!u.getUserRole().isSuperAdmin() && !this.userDAO.isOrgAdmin(u)) {
                logger.warn("Failed to update user {}: must be org admin or superadmin", user.getLogin());
                return Response.PERMISSION_DENIED();
            }
            if (user.getLogin() == null || user.getLogin().trim().isEmpty()) {
                return Response.ERROR("error.user.login");
            }
            user.setLogin(user.getLogin().trim());
            if (user.getEmail() != null) {
                user.setEmail(user.getEmail().trim());      // stored as compared (UserDAO.isEmailChange)
            }
            boolean passwordGiven = user.getNewPassword() != null && !user.getNewPassword().isEmpty();
            if (user.getId() == null && !passwordGiven) {
                return Response.ERROR("error.password.empty");      // required for a new account, optional for an edit
            }
            if (passwordGiven && !PasswordUtil.isValidNewPassword(user.getNewPassword(), user.getAuthVersion())) {
                logger.warn("Failed to update user {}: the new password is invalid for authVersion {}",
                        user.getLogin(), user.getAuthVersion());
                return Response.ERROR("error.password.empty");
            }
            try {
                if (!this.userDAO.canGrantRole(user.getUserRole())) {
                    logger.warn("Failed to update user {}: role not allowed for {}", user.getLogin(), u.getLogin());
                    return Response.PERMISSION_DENIED();
                }
                if (user.getId() != null && user.getId().equals(u.getId())) {
                    // The own account is changed through /details and /current, which check the current password
                    logger.warn("Failed to update user {}: own account", u.getLogin());
                    return Response.PERMISSION_DENIED();
                }
                if (user.getId() == null) {
                    user.setLogin(InputValidation.requireNonBlank(
                            user.getLogin(), InputValidation.MAX_USER_LOGIN,
                            "error.user.login", "error.user.login.tooLong"));
                    user.setName(InputValidation.optionalBounded(
                            user.getName(), InputValidation.MAX_USER_NAME, "error.user.name.tooLong"));
                    user.setEmail(InputValidation.optionalEmail(
                            user.getEmail(), InputValidation.MAX_USER_EMAIL, "error.user.email.invalid"));
                    // Creating an account takes the caller's current password
                    Response refused = currentPassword.refused(u, user.getOldPassword(), user.getAuthVersion(), req);
                    if (refused != null) {
                        logger.warn("Failed to create user {}: current password of {} not accepted",
                                user.getLogin(), u.getLogin());
                        return refused;
                    }
                } else {
                    // Update the persisted account, and only one the caller is allowed to administer
                    User target = this.userDAO.getManagedUser(user.getId());
                    if (target == null) {
                        return Response.ERROR("error.user.not.found");
                    }
                    user.setLogin(InputValidation.requireNonBlank(
                            user.getLogin(), InputValidation.MAX_USER_LOGIN,
                            "error.user.login", "error.user.login.tooLong"));
                    user.setName(InputValidation.optionalBounded(
                            user.getName(), InputValidation.MAX_USER_NAME, "error.user.name.tooLong"));
                    if (UserDAO.isEmailChange(target.getEmail(), user.getEmail())) {
                        user.setEmail(InputValidation.optionalEmail(
                                user.getEmail(), InputValidation.MAX_USER_EMAIL, "error.user.email.invalid"));
                    }
                    user.setCustomerId(target.getCustomerId());
                    user.setPasswordReset(target.isPasswordReset());
                    if (passwordGiven || UserDAO.isEmailChange(target.getEmail(), user.getEmail())) {
                        // Either change takes the caller's current password
                        Response refused = currentPassword.refused(u, user.getOldPassword(), user.getAuthVersion(), req);
                        if (refused != null) {
                            logger.warn("Failed to update user {}: current password of {} not accepted",
                                    target.getLogin(), u.getLogin());
                            return refused;
                        }
                    }
                }
                String userEmail = user.getEmail();
                if (userEmail != null && !userEmail.equals("")) {
                    User dbUser = unsecureDAO.findByEmail(userEmail);
                    if (dbUser != null && !dbUser.getId().equals(user.getId())) {
                        logger.warn("User with email {} already exists, id {}", userEmail, dbUser.getId());
                        return Response.ERROR("error.duplicate.email");
                    }
                }
                Settings settings = Optional.ofNullable(settingsDAO.getSettings()).orElse(new Settings());
                if (user.getId() == null) {
                    User dbUser = unsecureDAO.findByLogin(user.getLogin());
                    if (dbUser != null) {
                        logger.error("Failed to create user {}: duplicate login", user.getLogin());
                        return Response.ERROR("error.duplicate.login");
                    }
                    user.setCustomerId(SecurityContext.get().getCurrentUser().get().getCustomerId());
                    updatePasswordWithReset(user, user.getNewPassword(), user.getAuthVersion(), settings.isPasswordReset());
                    this.userDAO.insert(user);
                } else {
                    User dbUser = unsecureDAO.findByLogin(user.getLogin());
                    if (dbUser != null && !user.getId().equals(dbUser.getId())) {
                        logger.error("Failed to create user {}: duplicate login", user.getLogin());
                        return Response.ERROR("error.duplicate.login");
                    }
                    this.userDAO.updateUserMainDetails(user);
                    // Update password only if it's specified
                    if (passwordGiven) {
                        updatePasswordWithReset(user, user.getNewPassword(), user.getAuthVersion(), settings.isPasswordReset());
                        this.userDAO.updatePassword(user);
                    }
                }

                return Response.OK();
            } catch (ValidationException e) {
                return Response.ERROR(e.getErrorKey());
            } catch (SecurityException e) {
                logger.warn("Failed to update user {}: not allowed for {}", user.getId(), u.getLogin());
                return Response.PERMISSION_DENIED();
            } catch (Exception e) {
                if (loginTakenByAnother(user)) {
                    logger.warn("Failed to save user {}: another request took the login meanwhile", user.getLogin());
                    return Response.ERROR("error.duplicate.login");
                }
                logger.error("Failed to save user {}", user.getLogin(), e);
                return Response.INTERNAL_ERROR();
            }
        }).orElse(Response.PERMISSION_DENIED());
    }

    /** Whether another account has this login now; false when that can't be read either. */
    private boolean loginTakenByAnother(User user) {
        try {
            User other = unsecureDAO.findByLogin(user.getLogin());
            return other != null && !other.getId().equals(user.getId());
        } catch (Exception e) {
            return false;
        }
    }

    private User updatePasswordWithReset(User user, String password, Integer authVersion, boolean reset) {
        user.setTwoFactorSecret(null);
        user.setTwoFactorAccepted(false);
        user.setPassword(PasswordUtil.hashForStorage(password, authVersion));
        user.setAuthToken(PasswordUtil.generateToken());
        if (reset) {
            user.setPasswordReset(true);
            PasswordResetTokens.issue(user, System.currentTimeMillis());
        } else {
            user.setPasswordReset(false);
            PasswordResetTokens.clear(user);
        }
        return user;
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Delete user",
            notes = "Deletes a user account referenced by the specified ID. The body carries the caller's current "
                    + "password: {\"oldPassword\": \"<MD5, in hex>\"}."
    )
    @DELETE
    @Path("/other/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response deleteUser(@PathParam("id") @ApiParam("User ID") int id,
                               @ApiParam("The caller's current password") CurrentPassword body,
                               @Context HttpServletRequest req) {
        return SecurityContext.get().getCurrentUser().map(u -> {
            if (!u.getUserRole().isSuperAdmin() && !this.userDAO.isOrgAdmin(u)) {
                logger.warn("Failed to delete user {}: must be org admin or superadmin", id);
                return Response.PERMISSION_DENIED();
            }
            try {
                // Throws unless the caller is allowed to administer the account
                User target = userDAO.getManagedUser(id);
                if (target == null) {
                    return Response.ERROR("error.user.not.found");
                }
                if (target.getId().equals(u.getId())) {
                    return Response.ERROR("error.user.remove.self");
                }
                // Deleting an account takes the caller's current password
                Response refused = currentPassword.refused(u,
                        body == null ? null : body.getOldPassword(),
                        body == null ? null : body.getAuthVersion(), req);
                if (refused != null) {
                    logger.warn("Failed to delete user {}: current password of {} not accepted",
                            target.getLogin(), u.getLogin());
                    return refused;
                }
                userDAO.deleteUser(id);
                return Response.OK();
            } catch (SecurityException e) {
                logger.warn("Failed to delete user {}: not allowed for {}", id, u.getLogin());
                return Response.PERMISSION_DENIED();
            } catch (Exception e) {
                logger.error("Failed to delete user {}", id, e);
                return Response.INTERNAL_ERROR();
            }
        }).orElse(Response.PERMISSION_DENIED());
    }


    // =================================================================================================================
    @ApiOperation(
            value = "Update user's details",
            notes = "Update user's name and email."
    )
    @PUT
    @Path("/details")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateUserDetails(User user, @Context HttpServletRequest req) {
        return SecurityContext.get().getCurrentUser().map(u -> {
            // Users edit their own details; other accounts are edited by their administrators only
            boolean self = user.getId() == null || user.getId().equals(u.getId());
            if (!self && !u.getUserRole().isSuperAdmin() && !this.userDAO.isOrgAdmin(u)) {
                logger.warn("Failed to update details of user {}: not allowed for {}", user.getId(), u.getLogin());
                return Response.PERMISSION_DENIED();
            }
            User dbUser;
            try {
                dbUser = self ? userDAO.getUserDetails(u.getId()) : userDAO.getManagedUser(user.getId());
            } catch (SecurityException e) {
                logger.warn("Failed to update details of user {}: not allowed for {}", user.getId(), u.getLogin());
                return Response.PERMISSION_DENIED();
            }
            if (dbUser == null) {
                return Response.ERROR("error.user.not.found");
            }
            String email = user.getEmail() == null ? "" : user.getEmail().trim();
            boolean blank = email.isEmpty();
            try {
                InputValidation.optionalBounded(user.getName(), InputValidation.MAX_USER_NAME, "error.user.name.tooLong");
                if (!blank && UserDAO.isEmailChange(dbUser.getEmail(), email)) {
                    email = InputValidation.optionalEmail(email, InputValidation.MAX_USER_EMAIL, "error.user.email.invalid");
                }
            } catch (ValidationException e) {
                return Response.ERROR(e.getErrorKey());
            }
            // Password recovery links go to this address: changing it takes the caller's current password. Removing
            // your own address does not, removing someone else's does. The one rule of UserDAO.isEmailChange, which
            // the DAO checks again.
            boolean changing = UserDAO.isEmailChange(dbUser.getEmail(), email) && (!blank || !self);
            if (changing) {
                Response refused = currentPassword.refused(u, user.getOldPassword(), user.getAuthVersion(), req);
                if (refused != null) {
                    logger.warn("Failed to update email of user {}: current password of {} not accepted",
                            dbUser.getLogin(), u.getLogin());
                    return refused;
                }
            }
            // Null keeps the address as it is under the lock: one changed meanwhile is never put back
            String newEmail = null;
            if (blank) {
                // A removal only when there was an address read: else one set meanwhile would be blanked
                newEmail = UserDAO.isEmailChange(dbUser.getEmail(), "") ? "" : null;
            } else if (changing) {
                // Email must be unique (the lookup ignores case: a case-only change finds this account itself)
                User user2 = unsecureDAO.findByEmail(email);
                if (user2 != null && !user2.getId().equals(dbUser.getId())) {
                    logger.warn("User with email {} already exists, id {}", email, user2.getId());
                    return Response.ERROR("error.duplicate.email");
                }
                newEmail = email;
            }
            try {
                // Name and email only, onto the row as it is now: the role and access read above are never written
                User stored = userDAO.updateUserIdentity(dbUser.getId(), null, user.getName(), newEmail);
                return Response.OK("success.operation.completed", stored);
            } catch (ValidationException e) {
                return Response.ERROR(e.getErrorKey());
            } catch (SecurityException e) {
                // The account changed meanwhile and is beyond the caller now (UserDAO checks again)
                logger.warn("Failed to update details of user {}: not allowed for {}", user.getId(), u.getLogin());
                return Response.PERMISSION_DENIED();
            } catch (Exception e) {
                e.printStackTrace();
                return Response.INTERNAL_ERROR();
            }
        }).orElse(Response.PERMISSION_DENIED());
    }

    // =================================================================================================================
    @ApiOperation(
            value = "List user roles",
            notes = "Gets the list of all available user roles",
            response = UserRole.class,
            responseContainer = "List"
    )
    @GET
    @Path("/roles")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response listUserRoles() {
        try {
            List<UserRole> roles = userDAO.findAllUserRoles();
            return Response.OK(roles);
        } catch (Exception e) {
            logger.error("Failed to list user roles", e);
            return Response.INTERNAL_ERROR();
        }
    }

    @ApiOperation(value = "", hidden = true)
    @GET
    @Path("/superadmin/all/{customerId}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response getCustomerUsersBySuperAdmin(@PathParam("customerId") Integer customerId) {
        if (SecurityContext.get().isSuperAdmin()) {
            return Response.OK(userDAO.findAllCustomerUsers(customerId)
                    .stream()
                    .peek(user -> user.setPassword(null))
                    .collect(Collectors.toList()));
        } else {
            return Response.PERMISSION_DENIED();
        }
    }

    @ApiOperation(value = "", hidden = true)
    @PUT
    @Path("/superadmin/password")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updatePasswordBySuperAdmin(User user, @Context HttpServletRequest req) {
        if (SecurityContext.get().isSuperAdmin()) {
            if (!PasswordUtil.isValidNewPassword(user.getNewPassword(), user.getAuthVersion())) {
                return Response.ERROR("error.password.empty");
            }
            Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                    user.getOldPassword(), user.getAuthVersion(), req);
            if (refused != null) {
                logger.warn("Failed to update password of user {}: current password of {} not accepted", user.getId(),
                        SecurityContext.get().getCurrentUserName());
                return refused;
            }
            user.setNewPassword(PasswordUtil.hashForStorage(user.getNewPassword(), user.getAuthVersion()));
            userDAO.updatePasswordBySuperAdmin(user);
            return Response.OK("success.operation.completed");
        } else {
            logger.warn("Failed to update password for user {}, must be super admin", user.getLogin());
            return Response.PERMISSION_DENIED();
        }
    }

    // A POST, so another site can't switch an admin's session with a link (the SameSite=Lax cookie goes with a
    // cross-site GET navigation, not with a cross-site POST).
    @POST
    @Path("/impersonate/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response login(@PathParam("id") Integer id,
                                        @Context HttpServletRequest req,
                                        @Context HttpServletResponse res) throws IOException {

        return SecurityContext.get().getCurrentUser().map(u -> {
            if (!u.getUserRole().isSuperAdmin() && !this.userDAO.isOrgAdmin(u)) {
                logger.warn("Failed to impersonate as user {}: must be admin", id);
                return Response.PERMISSION_DENIED();
            }
            if (ConsoleSession.isImpersonated(req)) {
                // The new session would name and re-check only this account, not the admin who opened this one
                logger.warn("Failed to impersonate as user {}: already signed in as another account", id);
                return Response.PERMISSION_DENIED();
            }

            User user;
            try {
                // Only an account the caller administers: same customer, and access their own covers
                user = this.userDAO.getManagedUser(id);
            } catch (SecurityException e) {
                logger.warn("Failed to impersonate as user {}: not allowed for {}", id, u.getLogin());
                return Response.PERMISSION_DENIED();
            }
            if (user == null) {
                logger.warn("Failed to impersonate as user {}: user not found", id);
                return Response.ERROR("error.user.not.found");
            }
            if (u.getCustomerId() != user.getCustomerId() && !u.getUserRole().isSuperAdmin()) {
                logger.warn("Failed to impersonate as user {}: belongs to another customer {}", id, u.getCustomerId());
                return Response.PERMISSION_DENIED();
            }
            if (user.getUserRole().isSuperAdmin() && !u.getUserRole().isSuperAdmin()) {
                logger.warn("Failed to impersonate as user {}: must be super admin", id);
                return Response.PERMISSION_DENIED();
            }

            user.setPassword(null);

            ConsoleSession.startImpersonated(req, user, u);

            return Response.OK( user );

        }).orElse(Response.PERMISSION_DENIED());
    }

    private Response updatePassword(User dbUser, User user, HttpServletRequest req) {
        if (user.getNewPassword() == null || user.getOldPassword() == null) {
            logger.warn("Failed to update password for {}: current password not match", user.getLogin());
            return Response.ERROR("error.password.wrong");
        }
        Response refused = currentPassword.refused(dbUser, user.getOldPassword(), user.getAuthVersion(), req);
        if (refused != null) {
            logger.warn("Failed to update password for {}: current password not accepted", user.getLogin());
            return refused;
        }

        if (!PasswordUtil.isValidNewPassword(user.getNewPassword(), user.getAuthVersion())) {
            logger.warn("Failed to update password for {}: new password is invalid for authVersion {}",
                    user.getLogin(), user.getAuthVersion());
            return Response.ERROR("error.password.empty");
        }

        dbUser.setPassword(PasswordUtil.hashForStorage(user.getNewPassword(), user.getAuthVersion()));
        dbUser.setPasswordReset(false);
        PasswordResetTokens.clear(dbUser);
        userDAO.updatePassword(dbUser);     // also issues the new authToken

        logger.info("Password for {} is updated", user.getLogin());
        return Response.OK("success.operation.completed", dbUser);
    }


}
