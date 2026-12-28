/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json;

import java.io.Serializable;

/** Response body for POST /private/agent/v1/bulk/sync: live wake counts. */
public class AgentBulkSyncResponse implements Serializable {
    private static final long serialVersionUID = 1L;

    private final int woken;
    private final int notConnected;
    private final int skipped;

    public AgentBulkSyncResponse(int woken, int notConnected, int skipped) {
        this.woken = woken;
        this.notConnected = notConnected;
        this.skipped = skipped;
    }

    public int getWoken() {
        return woken;
    }

    public int getNotConnected() {
        return notConnected;
    }

    public int getSkipped() {
        return skipped;
    }
}
