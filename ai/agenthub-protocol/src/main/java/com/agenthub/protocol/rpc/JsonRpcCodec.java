package com.agenthub.protocol.rpc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/** 无 Spring 依赖的协议 JSON 编解码器，供服务端、插件和 Java 客户端共用。 */
public final class JsonRpcCodec
{
    private final ObjectMapper mapper;

    public JsonRpcCodec()
    {
        this(JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .build());
    }

    public JsonRpcCodec(ObjectMapper mapper)
    {
        if (mapper == null) throw new IllegalArgumentException("ObjectMapper 不能为空");
        this.mapper = mapper.copy()
                .registerModule(new JavaTimeModule())
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    public JsonRpcRequest readRequest(String json)
    {
        final JsonNode root = readTree(json);
        if (root == null || !root.isObject()
                || !"2.0".equals(root.path("jsonrpc").asText(null))
                || !root.path("method").isTextual() || root.path("method").asText().isBlank())
        {
            throw new ProtocolException(JsonRpcErrorCodes.INVALID_REQUEST, "Invalid Request", null);
        }
        JsonNode id = root.has("id") ? root.get("id") : null;
        if (id != null && !id.isNull() && !id.isTextual() && !id.isNumber())
        {
            throw new ProtocolException(JsonRpcErrorCodes.INVALID_REQUEST, "Invalid Request", null);
        }
        JsonNode params = root.get("params");
        if (params != null && !params.isObject())
        {
            throw new ProtocolException(JsonRpcErrorCodes.INVALID_PARAMS,
                    "Invalid params: object expected", null);
        }
        return JsonRpcRequest.of(id, root.get("method").asText(), params);
    }

    /** 读取任意协议 JSON；语法错误统一映射为 JSON-RPC Parse error。 */
    public JsonNode readTree(String json)
    {
        try
        {
            return mapper.readTree(json);
        }
        catch (JsonProcessingException | IllegalArgumentException e)
        {
            throw new ProtocolException(JsonRpcErrorCodes.PARSE_ERROR, "Parse error", null, e);
        }
    }

    public String write(Object value)
    {
        try
        {
            return mapper.writeValueAsString(value);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalArgumentException("协议对象无法序列化", e);
        }
    }

    public JsonNode valueToTree(Object value)
    {
        return mapper.valueToTree(value);
    }

    public <T> T treeToValue(JsonNode value, Class<T> type)
    {
        try
        {
            return mapper.treeToValue(value, type);
        }
        catch (JsonProcessingException | IllegalArgumentException e)
        {
            throw new ProtocolException(JsonRpcErrorCodes.INVALID_PARAMS, "Invalid params", value, e);
        }
    }

    public static final class ProtocolException extends RuntimeException
    {
        private final int code;
        private final JsonNode data;

        public ProtocolException(int code, String message, JsonNode data)
        {
            this(code, message, data, null);
        }

        public ProtocolException(int code, String message, JsonNode data, Throwable cause)
        {
            super(message, cause);
            this.code = code;
            this.data = data;
        }

        public int code() { return code; }
        public JsonNode data() { return data; }
    }
}
