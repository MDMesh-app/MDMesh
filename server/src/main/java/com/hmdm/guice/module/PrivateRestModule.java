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

package com.hmdm.guice.module;

import com.google.inject.servlet.ServletModule;
import com.hmdm.HMDMApplication;
import com.hmdm.rest.filter.PrivateIPFilter;
import com.hmdm.rest.resource.*;
import com.hmdm.rest.filter.AuthFilter;
import com.hmdm.security.jwt.JWTFilter;

import javax.servlet.ServletContext;

public class PrivateRestModule extends ServletModule {
    private final ServletContext context;

    public PrivateRestModule() {
        this(null);
    }

    public PrivateRestModule(ServletContext context) {
        this.context = context;
    }

    protected void configureServlets() {
        this.filter("/rest/private/*").through(JWTFilter.class);
        this.filter("/rest/private/*").through(AuthFilter.class);
        this.filter("/rest/private/*").through(PrivateIPFilter.class);
        ServletContext servletContext = this.context != null ? this.context : this.getServletContext();
        if (HMDMApplication.isSwaggerEnabled(servletContext)) {
            this.filter("/rest/swagger.json", "/rest/swagger.json/*", "/rest/swagger.yaml", "/rest/swagger.yaml/*")
                    .through(JWTFilter.class);
            this.filter("/rest/swagger.json", "/rest/swagger.json/*", "/rest/swagger.yaml", "/rest/swagger.yaml/*")
                    .through(AuthFilter.class);
            this.filter("/rest/swagger.json", "/rest/swagger.json/*", "/rest/swagger.yaml", "/rest/swagger.yaml/*")
                    .through(PrivateIPFilter.class);
        }
        this.bind(DeviceResource.class);
        this.bind(GroupResource.class);
        this.bind(ConfigurationResource.class);
        this.bind(CustomerResource.class);
        this.bind(SettingsResource.class);
        this.bind(ApplicationResource.class);
        this.bind(IconResource.class);
        this.bind(UserResource.class);
        this.bind(FilesResource.class);
        this.bind(IconFileResource.class);
        this.bind(HintResource.class);
        this.bind(UserRoleResource.class);
        this.bind(AgentAdminResource.class);
        this.bind(FDroidResource.class);
        // Eager so AgentWakeHub.INSTANCE is set at boot, before any device WebSocket connects.
        this.bind(com.hmdm.notification.AgentWakeHub.class).asEagerSingleton();
    }
}
