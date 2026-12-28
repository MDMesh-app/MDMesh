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
import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.SqlErrors;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.domain.User;
import com.hmdm.rest.json.CurrentPassword;
import com.hmdm.rest.json.CustomerSearchRequest;
import com.hmdm.rest.json.PaginatedData;
import com.hmdm.rest.json.Response;
import com.hmdm.security.ConsoleSession;
import com.hmdm.security.LoginThrottle;
import com.hmdm.security.SecurityContext;
import com.hmdm.service.MailchimpService;
import com.hmdm.util.PasswordUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.ws.rs.Consumes;
import javax.ws.rs.DELETE;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.core.Context;
import javax.ws.rs.core.MediaType;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * <p>$END$</p>
 *
 * @author isv
 */
@Singleton
@Path("/private/customers")
public class CustomerResource {

    private static final Logger log = LoggerFactory.getLogger(CustomerResource.class);

    private CustomerDAO customerDAO;
    private UnsecureDAO unsecureDAO;
    private UserDAO userDAO;
    private MailchimpService mailchimpService;
    private CurrentPasswordCheck currentPassword;

    public CustomerResource() {
    }

    /**
     * <p>Constructs new <code>CustomerResource</code> instance. This implementation does nothing.</p>
     */
    /**
     * @param kioskImages the kiosk background images: held while configurations that use them are copied into a new
     *                    account
     */
    @Inject
    public CustomerResource(CustomerDAO customerDAO, UnsecureDAO unsecureDAO, UserDAO userDAO, MailchimpService mailchimpService,
                            LoginThrottle loginThrottle,
                            com.hmdm.rest.resource.support.KioskBackgroundImageAssets kioskImages) {
        this.customerDAO = customerDAO;
        this.unsecureDAO = unsecureDAO;
        this.userDAO = userDAO;
        this.mailchimpService = mailchimpService;
        this.currentPassword = new CurrentPasswordCheck(userDAO, unsecureDAO, loginThrottle);
        this.kioskImages = kioskImages;
    }

    /** Tests that don't involve kiosk background images. */
    public CustomerResource(CustomerDAO customerDAO, UnsecureDAO unsecureDAO, UserDAO userDAO, MailchimpService mailchimpService,
                            LoginThrottle loginThrottle) {
        this(customerDAO, unsecureDAO, userDAO, mailchimpService, loginThrottle, null);
    }

    private com.hmdm.rest.resource.support.KioskBackgroundImageAssets kioskImages;

    /**
     * Customer accounts are super-admin business. Every route starts here, before it reads or writes anything (the
     * DAO checks again, but a refusal there surfaced as an internal error, and two reads had no check at all).
     */
    private static boolean notSuperAdmin(String what) {
        SecurityContext context = SecurityContext.get();
        if (context != null && context.isSuperAdmin()) {
            return false;
        }
        log.warn("Refused to {} for {}: super-admin only", what, context == null ? "null" : context.getCurrentUserName());
        return true;
    }

    @GET
    @Path("/search")
    @Produces(MediaType.APPLICATION_JSON)
    @Deprecated
    public Response getAllCustomers() {
        if (notSuperAdmin("list customers")) {
            return Response.PERMISSION_DENIED();
        }
        try {
            return Response.OK(this.customerDAO.getAllCustomers());
        } catch (Exception e) {
            log.error("Unexpected error when searching for all customer accounts for", e);
            return Response.INTERNAL_ERROR();
        }
    }

    @GET
    @Path("/search/{value}")
    @Produces(MediaType.APPLICATION_JSON)
    @Deprecated
    public Response searchCustomers(@PathParam("value") String value) {
        if (notSuperAdmin("search customers")) {
            return Response.PERMISSION_DENIED();
        }
        try {
            return Response.OK(this.customerDAO.getAllCustomersByValue(value));
        } catch (Exception e) {
            log.error("Unexpected error when searching customer accounts for: {}", value, e);
            return Response.INTERNAL_ERROR();
        }
    }

    @POST
    @Path("/search")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Deprecated
    public Response searchCustomers(CustomerSearchRequest request) {
        if (notSuperAdmin("search customers")) {
            return Response.PERMISSION_DENIED();
        }
        try {
            PaginatedData<Customer> customers = this.customerDAO.searchCustomers(request);
            return Response.OK(customers);
        } catch (Exception e) {
            log.error("Unexpected error when searching for customer accounts matching: {}", request, e);
            return Response.INTERNAL_ERROR();
        }
    }

    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateCustomer(Customer customer, @Context HttpServletRequest req) {
        if (notSuperAdmin("save a customer")) {
            return Response.PERMISSION_DENIED();
        }
        try {
            Customer dbCustomer = customerDAO.getCustomerByName(customer.getName());
            User dbUser = null;
            if (dbCustomer != null && !dbCustomer.getId().equals(customer.getId())) {
                log.warn("Customer with name {} already exists, id {}", customer.getName(), dbCustomer.getId());
                return Response.DUPLICATE_ENTITY("error.duplicate.customer.name");
            }
            if (customer.getEmail() != null && !customer.getEmail().trim().equals("")) {
                dbCustomer = customerDAO.getCustomerByEmail(customer.getEmail());
                if (dbCustomer != null && !dbCustomer.getId().equals(customer.getId())) {
                    log.warn("Customer with email {} already exists, id {}", customer.getEmail(), dbCustomer.getId());
                    return Response.DUPLICATE_ENTITY("error.duplicate.email");
                }

                dbUser = unsecureDAO.findByEmail(customer.getEmail());
                if (dbUser != null && (customer.getId() == null || dbUser.getCustomerId() != customer.getId())) {
                    log.warn("User with email {} already exists, customer {}", customer.getEmail(), dbUser.getCustomerId());
                    return Response.DUPLICATE_ENTITY("error.duplicate.email");
                }
            }

            if (customer.getId() == null) {
                // Check users with the same name or email
                dbUser = unsecureDAO.findByLogin(customer.getName());
                if (dbUser != null) {
                    log.warn("User with login {} already exists, customer {}", customer.getName(), dbUser.getCustomerId());
                    return Response.DUPLICATE_ENTITY("error.duplicate.customer.name");
                }
                dbUser = unsecureDAO.findByEmail(customer.getEmail());
                if (dbUser != null) {
                    log.warn("User with email {} already exists, customer {}", customer.getEmail(), dbUser.getCustomerId());
                    return Response.DUPLICATE_ENTITY("error.duplicate.email");
                }
                // Creating a customer creates its admin account, which takes the caller's current password
                Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                        customer.getOldPassword(), customer.getAuthVersion(), req);
                if (refused != null) {
                    log.warn("Refused to create customer {}: current password of {} not accepted",
                            customer.getName(), SecurityContext.get().getCurrentUserName());
                    return refused;
                }
                // The kiosk background images of the configurations copied into the new account are held meanwhile.
                List<com.hmdm.rest.resource.support.KioskBackgroundImageAssets.Applied> held = new java.util.ArrayList<>();
                String adminCredentials;
                try {
                    if (kioskImages != null && customer.getConfigurationIds() != null) {
                        for (Integer id : customer.getConfigurationIds()) {
                            com.hmdm.persistence.domain.Configuration c = id == null ? null : unsecureDAO.getConfigurationById(id);
                            if (c != null && c.getBackgroundImageFileId() != null) {
                                held.add(kioskImages.holdExisting(c.getBackgroundImageFileId(), false));
                            }
                        }
                    }
                    adminCredentials = this.customerDAO.insertCustomer(customer);
                } finally {
                    for (com.hmdm.rest.resource.support.KioskBackgroundImageAssets.Applied h : held) h.release();
                }
                if (customer.getEmail() != null && !customer.getEmail().trim().equals("")) {
                    if (mailchimpService.initialize()) {
                        mailchimpService.subscribe(customer, "cloud_demo");
                    }
                }

                Map<String, String> result = new HashMap<>();
                result.put("adminCredentials", adminCredentials);
                return Response.OK(result);
            } else {
                dbCustomer = customerDAO.findById(customer.getId());
                dbUser = dbCustomer != null ? unsecureDAO.findByEmail(dbCustomer.getEmail()) : null;
                if (dbUser != null) {
                    if (UserDAO.isEmailChange(dbUser.getEmail(), customer.getEmail())) {
                        // This is also the email of the customer's admin account, where recovery links go
                        Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                                customer.getOldPassword(), customer.getAuthVersion(), req);
                        if (refused != null) {
                            log.warn("Refused to change the email of customer {}: current password of {} not accepted",
                                    customer.getId(), SecurityContext.get().getCurrentUserName());
                            return refused;
                        }
                    }
                    // Login, name and email only: the admin account's role and access stay as they are in the row
                    this.userDAO.updateUserIdentity(dbUser.getId(), CustomerDAO.transliterate(customer.getName()),
                            customer.getMainUserName(), customer.getEmail());
                }
                this.customerDAO.updateCustomer(customer);
                return Response.OK();
            }
        } catch (com.hmdm.persistence.ValidationException e) {
            return Response.ERROR(e.getErrorKey());
        } catch (Exception e) {
            // Two configurations copied into the new account whose names clash there
            if (SqlErrors.violates(e, SqlErrors.UNIQUE_VIOLATION, ConfigurationResource.NAME_KEY)) {
                return Response.DUPLICATE_ENTITY(ConfigurationResource.DUPLICATE_NAME);
            }
            log.error("Unexpected error when saving customer account {}", customer, e);
            return Response.INTERNAL_ERROR();
        }
    }

    @DELETE
    @Path("/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response removeCustomer(@PathParam("id") Integer id, CurrentPassword body,
                                   @Context HttpServletRequest req) {
        if (notSuperAdmin("delete a customer")) {
            return Response.PERMISSION_DENIED();
        }
        try {
            // Deleting a customer deletes its accounts, which takes the caller's current password
            Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                    body == null ? null : body.getOldPassword(),
                    body == null ? null : body.getAuthVersion(), req);
            if (refused != null) {
                log.warn("Refused to delete customer {}: current password of {} not accepted",
                        id, SecurityContext.get().getCurrentUserName());
                return refused;
            }
            this.customerDAO.removeCustomerById(id);
            return Response.OK();
        } catch (Exception e) {
            log.error("Unexpected error when deleting customer account #{}", id, e);
            return Response.INTERNAL_ERROR();
        }
    }

    @GET
    @Path("/{id}/edit")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getCustomerForUpdate(@PathParam("id") Integer id) {
        if (notSuperAdmin("read a customer")) {
            return Response.PERMISSION_DENIED();
        }
        try {
            final Customer customer = this.customerDAO.findByIdForUpdate(id);
            return Response.OK(customer);
        } catch (Exception e) {
            log.error("Unexpected error when loading customer details for update: #{}", id, e);
            return Response.INTERNAL_ERROR();
        }
    }

    @GET
    @Path("/prefix/{prefix}/used")
    @Produces(MediaType.APPLICATION_JSON)
    public Response validatePrefix(@PathParam("prefix") String prefix) {
        if (notSuperAdmin("check a customer prefix")) {
            return Response.PERMISSION_DENIED();
        }
        try {
            final boolean prefixUsed = this.customerDAO.isPrefixUsed(prefix);
            return Response.OK(prefixUsed);
        } catch (Exception e) {
            log.error("Unexpected error when checking customer prefix {} for usage", prefix, e);
            return Response.INTERNAL_ERROR();
        }
    }

    // A POST, like users/impersonate: a cross-site link can't switch a super-admin's session.
    @POST
    @Path("/impersonate/{id}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response impersonateCustomer(@PathParam("id") Integer id,
                                        @Context HttpServletRequest req,
                                        @Context HttpServletResponse res) throws IOException {
        if (notSuperAdmin("impersonate a customer")) {
            return Response.PERMISSION_DENIED();
        }
        if (ConsoleSession.isImpersonated(req)) {
            log.warn("Failed to impersonate customer {}: already signed in as another account", id);
            return Response.PERMISSION_DENIED();
        }
        try {
            if (SecurityContext.get().isSuperAdmin()) {
                Customer customer = this.customerDAO.findById(id);
                User orgAdmin = this.userDAO.findOrgAdmin(customer.getId());
                if (orgAdmin != null) {
                    // If the org admin didn't log in, we need to generate a token for him
                    if (orgAdmin.getAuthToken() == null || orgAdmin.getAuthToken().length() == 0) {
                        User user = unsecureDAO.findByLoginOrEmail(orgAdmin.getLogin());
                        user.setAuthToken(PasswordUtil.generateToken());
                        unsecureDAO.setAuthTokenUnsecure(user);
                        orgAdmin.setAuthToken(user.getAuthToken());
                    }

                    // Notice: impersonation doesn't work if the password reset token is set
                    // An alternative would be to clear the password reset token, but it seems to be less secure
                    // So let's disable impersonation before the user resets his password by now
                    // The same behavior will be in users/impersonate (called by the org admin)

                    orgAdmin.setPassword(null);

                    ConsoleSession.startImpersonated(req, orgAdmin,
                            SecurityContext.get().getCurrentUser().orElse(null));

                    return Response.OK( orgAdmin );
                } else {
                    log.warn("Failed to impersonate: org admin not found for customer {}", customer.getName());
                    return Response.ERROR("error.notfound.customer.admin");
                }
            } else {
                log.warn("Failed to impersonate: the user must be super admin");
                return Response.PERMISSION_DENIED();
            }
        } catch (Exception e) {
            log.error("Unexpected error when impersonating administrator for customer account: #{}", id, e);
            return Response.INTERNAL_ERROR();
        }
    }
}
