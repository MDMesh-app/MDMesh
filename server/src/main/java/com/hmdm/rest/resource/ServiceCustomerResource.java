/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.ServiceCustomerStatus;
import com.hmdm.persistence.domain.SharedOperatingProfile;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.CurrentPassword;
import com.hmdm.rest.json.ServiceCustomerDeleteRequest;
import com.hmdm.rest.json.ServiceCustomerCreateRequest;
import com.hmdm.rest.json.ServiceCustomerSummary;
import com.hmdm.rest.json.ServiceCustomerLimitsRequest;
import com.hmdm.rest.json.SharedOperatingProfileRequest;
import com.hmdm.rest.json.SharedOperatingProfileView;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.LoginThrottle;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Consumes;
import javax.ws.rs.DELETE;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.core.Context;
import javax.servlet.http.HttpServletRequest;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Supported operator surface for shared installations; deliberately separate from legacy CustomerResource. */
@Singleton
@Path("/private/service/customers")
public class ServiceCustomerResource {
    private static final Logger log = LoggerFactory.getLogger(ServiceCustomerResource.class);
    private final CustomerDAO customers;
    private final UnsecureDAO unsecure;
    private final boolean shared;
    private final CurrentPasswordCheck currentPassword;

    @Inject
    public ServiceCustomerResource(CustomerDAO customers, UserDAO users, UnsecureDAO unsecure,
                                   LoginThrottle throttle, @Named("usage.scenario") String usageScenario) {
        this.customers = customers;
        this.unsecure = unsecure;
        this.shared = "shared".equalsIgnoreCase(usageScenario);
        this.currentPassword = new CurrentPasswordCheck(users, unsecure, throttle);
    }

    private boolean allowed() {
        return shared && SecurityContext.get() != null && SecurityContext.get().isSuperAdmin();
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response list() {
        if (!allowed()) return Response.PERMISSION_DENIED();
        List<ServiceCustomerSummary> result = customers.getAllCustomers().stream()
                .filter(customers::isServiceCustomer)
                .map(customer -> new ServiceCustomerSummary(customer, customers.deviceCount(customer.getId()), customers.userCount(customer.getId())))
                .collect(Collectors.toList());
        return Response.OK(result);
    }

    /** The policy boundary is visible only to the Shared platform operator, never to tenant accounts. */
    @GET
    @Path("/profile")
    @Produces(MediaType.APPLICATION_JSON)
    public Response profile() {
        if (!allowed()) return Response.PERMISSION_DENIED();
        return Response.OK(new SharedOperatingProfileView(customers.sharedOperatingProfile(), customers.platformDeviceCount()));
    }

    /**
     * Permanently promotes a trusted Shared installation to the customer-isolating service-provider boundary. It never
     * creates, moves, or deletes tenant data, but ends every session because its access semantics change immediately.
     */
    @POST
    @Path("/profile")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateProfile(SharedOperatingProfileRequest body, @Context HttpServletRequest request) {
        if (!allowed()) return Response.PERMISSION_DENIED();
        SharedOperatingProfile profile = body == null ? null : SharedOperatingProfile.requested(body.getProfile());
        if (profile == null) return Response.ERROR("error.service.profile.invalid");
        if (!body.confirmsPromotion()) return Response.ERROR("error.service.profile.confirmation.required");
        if (!customers.sharedOperatingProfile().canPromoteTo(profile)) return Response.ERROR("error.service.profile.sealed");
        Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                body.getOldPassword(), request);
        if (refused != null) return refused;
        if (customers.platformDeviceCount() > 0) return Response.ERROR("error.service.profile.platform.devices");
        if (!customers.updateSharedOperatingProfile(profile)) return Response.ERROR("error.service.profile.update");
        return Response.OK(new SharedOperatingProfileView(profile, 0));
    }

    /** A tenant can inspect its own plan and usage, but never change it. */
    @GET
    @Path("/plan")
    @Produces(MediaType.APPLICATION_JSON)
    public Response currentPlan() {
        if (!shared || SecurityContext.get() == null) return Response.PERMISSION_DENIED();
        return SecurityContext.get().getCurrentUser().map(user -> {
            Customer customer = customers.findById(user.getCustomerId());
            if (!customers.isServiceCustomer(customer)) return Response.PERMISSION_DENIED();
            return Response.OK(new ServiceCustomerSummary(customer, customers.deviceCount(customer.getId()),
                    customers.ownUserCount(customer.getId())));
        }).orElse(Response.PERMISSION_DENIED());
    }

    /** Export only tenant-safe metadata. Credentials, hashes, tokens, and server file paths never leave this route. */
    @GET
    @Path("/{id}/export")
    @Produces(MediaType.APPLICATION_JSON)
    public Response export(@PathParam("id") int id) {
        if (!allowed()) return Response.PERMISSION_DENIED();
        Customer customer = customers.findById(id);
        if (!customers.isServiceCustomer(customer)) return Response.OBJECT_NOT_FOUND_ERROR();
        ServiceCustomerSummary summary = new ServiceCustomerSummary(customer, customers.deviceCount(id), customers.userCount(id));
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("format", "mdmesh-service-customer-export-v1");
        data.put("customer", summary);
        return Response.OK(data);
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response create(ServiceCustomerCreateRequest body, @Context HttpServletRequest request) {
        if (!allowed()) return Response.PERMISSION_DENIED();
        if (body == null || blank(body.getName()) || blank(body.getEmail()) || blank(body.getAdministratorName()))
            return Response.ERROR("error.service.customer.invalid");
        Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null), body.getOldPassword(), request);
        if (refused != null) return refused;
        Customer customer = new Customer();
        customer.setName(body.getName().trim()); customer.setDescription(body.getDescription());
        customer.setEmail(body.getEmail().trim()); customer.setFirstName(body.getAdministratorName().trim());
        if (customers.getCustomerByName(customer.getName()) != null)
            return Response.DUPLICATE_ENTITY("error.duplicate.customer.name");
        if (customers.getCustomerByEmail(customer.getEmail()) != null)
            return Response.DUPLICATE_ENTITY("error.duplicate.customer.email");
        if (unsecure.findByLogin(CustomerDAO.transliterate(customer.getName())) != null)
            return Response.DUPLICATE_ENTITY("error.duplicate.customer.administrator.login");
        try {
            return Response.OK("credentials shown once", customers.provisionServiceCustomer(customer));
        } catch (RuntimeException e) {
            // The DAO transaction rolls back database writes. Do not turn an
            // operator action into an unstructured HTTP 500.
            log.error("Could not provision service customer {}", customer.getName(), e);
            return Response.ERROR("error.service.customer.provisioning");
        }
    }

    private static boolean blank(String value) { return value == null || value.trim().isEmpty(); }

    @POST
    @Path("/{id}/suspend")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response suspend(@PathParam("id") int id, CurrentPassword password, @Context HttpServletRequest request) {
        return change(id, ServiceCustomerStatus.SUSPENDED, password, request);
    }

    @POST
    @Path("/{id}/resume")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response resume(@PathParam("id") int id, CurrentPassword password, @Context HttpServletRequest request) {
        return change(id, ServiceCustomerStatus.ACTIVE, password, request);
    }

    @POST
    @Path("/{id}/limits")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateLimits(@PathParam("id") int id, ServiceCustomerLimitsRequest body,
                                 @Context HttpServletRequest request) {
        if (!allowed()) return Response.PERMISSION_DENIED();
        if (body == null) return Response.ERROR("error.service.customer.invalid");
        if (body.getDeviceLimit() < 0 || body.getUserLimit() < 0 || body.getApplicationLimit() < 0 || body.getSizeLimit() < 0) {
            return Response.ERROR("error.service.quota.invalid");
        }
        Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                body.getOldPassword(), request);
        if (refused != null) return refused;
        Customer customer = customers.findById(id);
        if (!customers.isServiceCustomer(customer)) return Response.OBJECT_NOT_FOUND_ERROR();
        customer.setDeviceLimit(body.getDeviceLimit());
        customer.setUserLimit(body.getUserLimit());
        customer.setApplicationLimit(body.getApplicationLimit());
        customer.setSizeLimit(body.getSizeLimit());
        return customers.updateServiceCustomerLimits(customer) ? Response.OK() : Response.OBJECT_NOT_FOUND_ERROR();
    }

    @DELETE
    @Path("/{id}")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response delete(@PathParam("id") int id, ServiceCustomerDeleteRequest body, @Context HttpServletRequest request) {
        if (!allowed()) return Response.PERMISSION_DENIED();
        if (body == null) return Response.ERROR("error.service.customer.invalid");
        Customer customer = customers.findById(id);
        if (!customers.isServiceCustomer(customer)) return Response.OBJECT_NOT_FOUND_ERROR();
        Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                body.getOldPassword(), request);
        if (refused != null) return refused;
        if (customers.hasDevices(id) && !body.isTerminateDevices())
            return Response.ERROR("error.service.customer.devices.enrolled");
        customers.removeCustomerById(id);
        return Response.OK();
    }

    private Response change(int id, ServiceCustomerStatus status, CurrentPassword password, HttpServletRequest request) {
        if (!allowed()) return Response.PERMISSION_DENIED();
        Customer customer = customers.findById(id);
        if (!customers.isServiceCustomer(customer)) return Response.OBJECT_NOT_FOUND_ERROR();
        Response refused = currentPassword.refused(SecurityContext.get().getCurrentUser().orElse(null),
                password == null ? null : password.getOldPassword(), request);
        if (refused != null) return refused;
        return customers.updateServiceCustomerStatus(id, status) ? Response.OK() : Response.OBJECT_NOT_FOUND_ERROR();
    }
}
