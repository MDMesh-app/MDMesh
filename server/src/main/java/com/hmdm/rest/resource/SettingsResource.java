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
import javax.ws.rs.Consumes;
import javax.ws.rs.GET;
import javax.ws.rs.BadRequestException;
import javax.ws.rs.POST;
import javax.ws.rs.PUT;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.core.MediaType;

import com.hmdm.persistence.ConfigurationDAO;
import com.hmdm.persistence.CustomerDAO;
import com.hmdm.persistence.SqlErrors;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.UserRoleSettingsDAO;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.UserRoleSettings;
import com.hmdm.security.SecurityContext;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import io.swagger.annotations.Authorization;
import com.hmdm.persistence.CommonDAO;
import com.hmdm.persistence.domain.Settings;
import com.hmdm.rest.json.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.Optional;

@Api(tags = {"Settings"}, authorizations = {@Authorization("Bearer Token")})
@Singleton
@Path("/private/settings")
public class SettingsResource {

    private static final Logger log = LoggerFactory.getLogger(SettingsResource.class);

    private CommonDAO commonDAO;
    private UserRoleSettingsDAO userRoleSettingsDAO;
    private UnsecureDAO unsecureDAO;
    private ConfigurationDAO configurationDAO;

    /** The foreign key from settings to the configuration for new devices (26.12.15-configuration-references). */
    private static final Set<String> NEW_DEVICES_KEY =
            Collections.singleton("settings_newdeviceconfigurationid_fkey");

    /**
     * <p>A constructor required by Swagger.</p>
     */
    public SettingsResource() {
    }

    @Inject
    public SettingsResource(CommonDAO commonDAO, UserRoleSettingsDAO userRoleSettingsDAO, UnsecureDAO unsecureDAO,
                            ConfigurationDAO configurationDAO) {
        this.commonDAO = commonDAO;
        this.userRoleSettingsDAO = userRoleSettingsDAO;
        this.unsecureDAO = unsecureDAO;
        this.configurationDAO = configurationDAO;
    }

    /** The configuration for new devices: what GET /newDevices answers, and what PUT takes (configurationId only). */
    public static final class NewDevices {
        /** False on an install with several customers, which has none. */
        public boolean available;
        /** The configuration that new devices, and codes that name none, enroll into; null when there is none. */
        public Integer configurationId;
        /** Its name. */
        public String name;
        /** PUT, clearing it: also stop the codes that name no configuration, which would no longer enroll. */
        public boolean stopCodes;
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Get the configuration for new devices",
            notes = "The configuration that codes made without one, and the launcher's on-demand creation, put new "
                    + "devices in: {available, configurationId, name}. configurationId is null when there is none, and "
                    + "available is false on an install with several customers. Needs settings or edit_devices.",
            response = NewDevices.class
    )
    @GET
    @Path("/newDevices")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getNewDevices() {
        SecurityContext context = SecurityContext.get();
        Optional<Integer> customerId = context.getCurrentCustomerId();
        if (!(context.hasPermission("settings") || context.hasPermission("edit_devices")) || !customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        NewDevices answer = new NewDevices();
        answer.available = unsecureDAO.isSingleCustomer();
        if (answer.available) {
            Integer id = unsecureDAO.newDeviceConfigurationId(customerId.get());
            Configuration configuration = id == null ? null
                    : unsecureDAO.getConfigurationById(id);
            if (configuration != null) {
                answer.configurationId = id;
                answer.name = configuration.getName();
            }
        }
        return Response.OK(answer);
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Set the configuration for new devices",
            notes = "Sets it to {configurationId}, a configuration the user may use, and turns creating new devices "
                    + "on; null sets none and turns it off. No other setting changes. Needs settings; with several "
                    + "customers it can only be cleared. An unknown configuration is refused with "
                    + "error.configuration.not.found. Clearing it while codes that name no configuration still work is "
                    + "refused with error.enrollment.default.codes and their number as data, unless stopCodes is true: "
                    + "then they are stopped with it."
    )
    @PUT
    @Path("/newDevices")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response updateNewDevices(NewDevices body) {
        if (body == null) {
            throw new BadRequestException("a body is required");
        }
        // With several customers it can only be cleared, as /misc does
        if (!SecurityContext.get().hasPermission("settings")
                || (body.configurationId != null && !unsecureDAO.isSingleCustomer())) {
            return Response.PERMISSION_DENIED();
        }
        if (body.configurationId != null && !configurationDAO.hasConfigurationAccess(body.configurationId)) {
            return Response.ERROR("error.configuration.not.found");
        }
        try {
            int codes = commonDAO.saveNewDeviceConfiguration(body.configurationId, body.stopCodes);
            return codes > 0 ? Response.ERROR("error.enrollment.default.codes", codes) : Response.OK();
        } catch (RuntimeException e) {
            // Deleted since the check above
            if (SqlErrors.violates(e, SqlErrors.FOREIGN_KEY_VIOLATION, NEW_DEVICES_KEY)) {
                return Response.ERROR("error.configuration.not.found");
            }
            log.error("Unexpected error when saving the configuration for new devices", e);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Get settings",
            notes = "Gets the current settings",
            response = Settings.class
    )
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Response getSettings() {
        try {
            Settings settings = Optional.ofNullable(this.commonDAO.getSettings()).orElse(new Settings());
            settings.setSingleCustomer(unsecureDAO.isSingleCustomer());
            if (!settings.isSingleCustomer()) {
                this.commonDAO.loadCustomerSettings(settings);
            }
            return Response.OK(settings);
        } catch (Exception e) {
            log.error("Unexpected error when getting the settings for customer", e);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Get user role settings",
            notes = "Gets the current settings for role of the current user",
            response = UserRoleSettings.class
    )
    @GET
    @Path("/userRole/{roleId}")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getUserRoleSettings(@PathParam("roleId") int roleId) {
        try {
            UserRoleSettings settings = this.userRoleSettingsDAO.getUserRoleSettings(roleId);
            if (settings == null) {
                final UserRoleSettings defaultSettings = new UserRoleSettings();
                defaultSettings.setRoleId(roleId);

                settings = defaultSettings;
            }
            return Response.OK(settings);
        } catch (Exception e) {
            log.error("Unexpected error when getting the user role settings for current user", e);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Save default design",
            notes = "Save the settings for Default Design for mobile application",
            response = Settings.class
    )
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/design")
    public Response updateDefaultDesignSettings(Settings settings) {
        if (!SecurityContext.get().hasPermission("settings")) {
            log.error("Unauthorized attempt to update settings by user " +
                    SecurityContext.get().getCurrentUserName());
            return Response.PERMISSION_DENIED();
        }
        try {
            this.commonDAO.saveDefaultDesignSettings(settings);
            return Response.OK();
        } catch (Exception e) {
            log.error("Unexpected error when saving default design settings", e);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Save user role common settings",
            notes = "Save the settings for user roles",
            response = Settings.class
    )
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/userRoles/common")
    public Response updateUserRoleCommonSettings(List<UserRoleSettings> settings) {
        if (!SecurityContext.get().hasPermission("settings")) {
            log.error("Unauthorized attempt to update settings by user " +
                    SecurityContext.get().getCurrentUserName());
            return Response.PERMISSION_DENIED();
        }
        try {
            this.userRoleSettingsDAO.saveCommonSettings(settings);
            return Response.OK();
        } catch (Exception e) {
            log.error("Unexpected error when saving user roles common settings", e);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Save language settings",
            notes = "Save the language settings for MDM web application",
            response = Settings.class
    )
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/lang")
    public Response updateLanguageSettings(Settings settings) {
        if (!SecurityContext.get().hasPermission("settings")) {
            log.error("Unauthorized attempt to update settings by user " +
                    SecurityContext.get().getCurrentUserName());
            return Response.PERMISSION_DENIED();
        }
        try {
            this.commonDAO.saveLanguageSettings(settings);
            return Response.OK();
        } catch (Exception e) {
            log.error("Unexpected error when saving language settings", e);
            return Response.INTERNAL_ERROR();
        }
    }

    // =================================================================================================================
    @ApiOperation(
            value = "Save misc settings",
            notes = "Save the misc settings for MDM web application. Taking away a working configuration for new "
                    + "devices, by turning creating new devices off or leaving none, while codes that name no "
                    + "configuration still work is refused with error.enrollment.default.codes and their number as "
                    + "data; nothing changes. Kept off or none, it saves.",
            response = Settings.class
    )
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    @Path("/misc")
    public Response updateMiscSettings(Settings settings) {
        if (!SecurityContext.get().hasPermission("settings")) {
            log.error("Unauthorized attempt to update settings by user " +
                    SecurityContext.get().getCurrentUserName());
            return Response.PERMISSION_DENIED();
        }
        try {
            if (!unsecureDAO.isSingleCustomer()) {
                // These settings are not allowed to setup in multi-tenant mode
                settings.setCreateNewDevices(false);
                settings.setNewDeviceGroupId(null);
                settings.setNewDeviceConfigurationId(null);
            }
            int codes = this.commonDAO.saveMiscSettings(settings);
            return codes > 0 ? Response.ERROR("error.enrollment.default.codes", codes) : Response.OK();
        } catch (Exception e) {
            log.error("Unexpected error when saving misc settings", e);
            return Response.INTERNAL_ERROR();
        }
    }
}
