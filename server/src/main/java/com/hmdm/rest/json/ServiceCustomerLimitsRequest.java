/* Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0. */
package com.hmdm.rest.json;

/** Superadmin-only Service Mode plan update. Limits are non-negative; zero means unlimited. */
public class ServiceCustomerLimitsRequest extends CurrentPassword {
    private int deviceLimit;
    private int userLimit;
    private int applicationLimit;
    private int sizeLimit;

    public int getDeviceLimit() { return deviceLimit; }
    public void setDeviceLimit(int deviceLimit) { this.deviceLimit = deviceLimit; }
    public int getUserLimit() { return userLimit; }
    public void setUserLimit(int userLimit) { this.userLimit = userLimit; }
    public int getApplicationLimit() { return applicationLimit; }
    public void setApplicationLimit(int applicationLimit) { this.applicationLimit = applicationLimit; }
    public int getSizeLimit() { return sizeLimit; }
    public void setSizeLimit(int sizeLimit) { this.sizeLimit = sizeLimit; }
}
