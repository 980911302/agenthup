package com.agenthub.protocol.rpc;

/** JSON-RPC 2.0 标准错误与 AgentHub 服务端错误。 */
public final class JsonRpcErrorCodes
{
    public static final int PARSE_ERROR = -32700;
    public static final int INVALID_REQUEST = -32600;
    public static final int METHOD_NOT_FOUND = -32601;
    public static final int INVALID_PARAMS = -32602;
    public static final int INTERNAL_ERROR = -32603;

    public static final int SERVER_ERROR = -32000;
    public static final int ACTIVE_RUN_CONFLICT = -32009;

    private JsonRpcErrorCodes() { }
}
