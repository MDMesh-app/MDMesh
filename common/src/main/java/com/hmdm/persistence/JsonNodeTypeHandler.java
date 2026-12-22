package com.hmdm.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Reads and writes a JSON property of one node type as JSON text (a jsonb column). The statement casts the parameter
 * itself ({@code CAST(#{x} AS jsonb)}): PostgreSQL won't implicitly cast a bound varchar to jsonb. A value of another
 * type is refused rather than read. Registered for every mapper by
 * {@link com.hmdm.guice.module.AbstractPersistenceModule}.
 */
public abstract class JsonNodeTypeHandler<T extends JsonNode> extends BaseTypeHandler<T> {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Class<T> type;

    protected JsonNodeTypeHandler(Class<T> type) {
        this.type = type;
    }

    @Override
    public void setNonNullParameter(PreparedStatement ps, int i, T parameter, JdbcType jdbcType) throws SQLException {
        try {
            ps.setString(i, JSON.writeValueAsString(parameter));
        } catch (JsonProcessingException e) {
            throw new SQLException("cannot serialize JSON", e);
        }
    }

    @Override
    public T getNullableResult(ResultSet rs, String columnName) throws SQLException {
        return parse(rs.getString(columnName), type);
    }

    @Override
    public T getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
        return parse(rs.getString(columnIndex), type);
    }

    @Override
    public T getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
        return parse(cs.getString(columnIndex), type);
    }

    static <T extends JsonNode> T parse(String json, Class<T> type) throws SQLException {
        if (json == null) return null;
        try {
            JsonNode node = JSON.readTree(json);
            if (!type.isInstance(node)) throw new SQLException("not a JSON " + type.getSimpleName() + ": " + node.getNodeType());
            return type.cast(node);
        } catch (JsonProcessingException e) {
            throw new SQLException("cannot parse JSON", e);
        }
    }
}
