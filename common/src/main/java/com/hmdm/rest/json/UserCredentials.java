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

package com.hmdm.rest.json;

import io.swagger.annotations.ApiModel;
import io.swagger.annotations.ApiModelProperty;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.io.Serializable;

@ApiModel(description = "The credentials to be used for authenticating the user to application")
@JsonIgnoreProperties(ignoreUnknown = true)
public class UserCredentials implements Serializable {

    private static final long serialVersionUID = 7107010132749776504L;

    /**
     * <p>The request attribute holding the login a sign-in resource read from these credentials, so that the audit
     * record names the account the sign-in ran for. Set only by the resource, and never holds the password.</p>
     */
    public static final String REQUEST_LOGIN = UserCredentials.class.getName() + ".login";

    @ApiModelProperty("A username to be used for authentication")
    private String login;

    @ApiModelProperty("A password to be used for authentication (raw password when authVersion is 2; MD5 hex for legacy v1)")
    private String password;

    @ApiModelProperty("Wire auth version: 2 for raw TLS-protected password; omitted or 1 for legacy MD5 hex")
    private Integer authVersion;

    @ApiModelProperty(hidden = true)
    @Deprecated
    private String email;

    public UserCredentials() {
    }

    public String getLogin() {
        return this.login;
    }

    public void setLogin(String login) {
        this.login = login;
    }

    public String getPassword() {
        return this.password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public Integer getAuthVersion() {
        return this.authVersion;
    }

    public void setAuthVersion(Integer authVersion) {
        this.authVersion = authVersion;
    }

    @Deprecated
    public String getEmail() {
        return this.email;
    }

    @Deprecated
    public void setEmail(String email) {
        this.email = email;
    }
}
