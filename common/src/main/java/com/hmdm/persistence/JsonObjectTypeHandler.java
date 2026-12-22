package com.hmdm.persistence;

import com.fasterxml.jackson.databind.node.ObjectNode;

import java.sql.SQLException;

/** An {@link ObjectNode} property as a jsonb object column, such as configurations.extensions. */
public class JsonObjectTypeHandler extends JsonNodeTypeHandler<ObjectNode> {

    public JsonObjectTypeHandler() {
        super(ObjectNode.class);
    }

    static ObjectNode parse(String json) throws SQLException {
        return parse(json, ObjectNode.class);
    }
}
