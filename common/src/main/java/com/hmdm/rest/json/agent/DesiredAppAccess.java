package com.hmdm.rest.json.agent;

import lombok.Getter;
import lombok.Setter;

@Getter @Setter
public class DesiredAppAccess {
    private String packageName;
    /** {@code hidden} or {@code suspended}. */
    private String state;
}
