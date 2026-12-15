/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.persistence.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hmdm.security.Actor;
import lombok.Getter;

import java.io.Serializable;

/**
 * A row that records who created it ({@link Actor}), set only by {@link #recordActor} where the DAO inserts it. No
 * setters: MyBatis maps SELECT * onto these fields by reflection, and a setter would let a request body or caller
 * claim who created it.
 */
public abstract class CreatedByRow implements Serializable {

    private static final long serialVersionUID = 1L;

    @Getter @JsonIgnore private String origin;
    @Getter @JsonIgnore private Integer createdBy;
    @Getter @JsonIgnore private String createdByLogin;
    @Getter @JsonIgnore private String createdAs;

    /** Overwrites who created this row with {@code a}. */
    public void recordActor(Actor a) {
        this.origin = a.getOrigin();
        this.createdBy = a.getUserId();
        this.createdByLogin = a.getLogin();
        this.createdAs = a.getAs();
    }

    /** Who created this row, as recorded. */
    public Actor actor() {
        return new Actor(origin, createdBy, createdByLogin, createdAs);
    }
}
