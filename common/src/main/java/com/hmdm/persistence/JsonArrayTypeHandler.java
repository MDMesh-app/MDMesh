package com.hmdm.persistence;

import com.fasterxml.jackson.databind.node.ArrayNode;

/** An {@link ArrayNode} property as a jsonb array column, such as configurations.wifiNetworks. */
public class JsonArrayTypeHandler extends JsonNodeTypeHandler<ArrayNode> {

    public JsonArrayTypeHandler() {
        super(ArrayNode.class);
    }
}
