package com.hmdm.persistence.domain;

import java.io.Serializable;

/** A configuration-owned app access rule: one package, by name (not tied to the Library), allowed, hidden or suspended. */
public class ManagedAppAccess implements Serializable {
    private String packageName;
    private String state;
    public String getPackageName() { return packageName; }
    public void setPackageName(String packageName) { this.packageName = packageName; }
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
}
